package serverhaven.core;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Looks at a server's mods or plugins and its data packs and says, for each one, whether it will work on another Minecraft
 * version: a file is found on Modrinth, Hangar or CurseForge by its checksum (or by what Server Haven recorded when it
 * installed it), and that site is asked for the project's newest file for the version. Nothing is changed here.
 */
public final class AddonCheck {
    public enum Kind {
        MOD("Mod"), PLUGIN("Plugin"), DATA_PACK("Data pack");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public enum Status {
        /** A newer file works on the version and can be downloaded. */
        UPDATE,
        /** The file it already has works on the version, so it stays as it is. */
        COMPATIBLE,
        /** The site has no file of it for the version. */
        NO_VERSION,
        /** A file for the version exists, but its author doesn't let other apps download it. */
        MANUAL,
        /** Not found on any site, so there is no telling. */
        UNKNOWN
    }

    /**
     * One file of the server. {@code download} is the file that would replace it (for UPDATE), and {@code needs} are
     * files the new one requires that the server doesn't have. {@code folder} is a data pack that is a folder, which can't
     * be turned off by renaming it.
     */
    public record Item(Kind kind, String fileName, String title, Status status, String current, String latest, String detail,
                       String page, ModInstaller.Download download, List<ModInstaller.Download> needs, boolean folder) {
        /** Identifies the file within a report. */
        public String key() {
            return kind.name() + ":" + fileName.toLowerCase(Locale.ROOT);
        }

        public boolean canTurnOff() {
            return !folder;
        }
    }

    /** What was found for a move from Minecraft {@code from} to {@code to} (which may be the same version). */
    public record Report(String from, String to, List<Item> items, List<String> notes) {
        public boolean sameVersion() {
            return from.equals(to);
        }

        public List<Item> withStatus(Status... wanted) {
            Set<Status> set = Set.of(wanted);
            return items.stream().filter(i -> set.contains(i.status())).toList();
        }

        /** What can't be updated: no version for it, a file to get by hand, or not found anywhere. */
        public List<Item> cannotUpdate() {
            return withStatus(Status.NO_VERSION, Status.MANUAL, Status.UNKNOWN);
        }
    }

    /** What a pass over one kind of files needs to know. */
    private record Ctx(Kind kind, String target, boolean same, List<String> loaders, String extension, int curseLoader,
                       boolean hangar, InstalledIndex index, String forWhat) {
        String noun() {
            return kind == Kind.DATA_PACK ? "data pack" : kind == Kind.MOD ? "mod" : "plugin";
        }
    }

    /** One file to look up. */
    private record FileRef(String name, String title, Path path, String version, InstalledIndex.Item indexed) {}

    private record Attempt<T>(T value, IOException error) {}

    private AddonCheck() {}

    /**
     * Checks everything in the server's plugins or mods folder and its world's datapacks folder against Minecraft
     * {@code target}. Files that are turned off aren't looked at.
     */
    public static Report check(ServerProfile profile, String target, ServerManager.Progress progress) throws IOException {
        ServerType type = profile.type();
        boolean same = target.equals(profile.version());
        List<Item> items = new ArrayList<>();
        List<String> notes = new ArrayList<>();

        Path folder = ModFolder.folderOf(profile);
        if (folder != null) {
            say(progress, "Reading the " + type.extrasFolder() + " folder...");
            List<FileRef> files = new ArrayList<>();
            int off = 0;
            InstalledIndex index = InstalledIndex.load(profile.dir());
            for (ModFolder.Entry e : ModFolder.scan(folder)) {
                if (e.enabled()) {
                    files.add(new FileRef(e.jarName(), e.title(), folder.resolve(e.fileName()), e.info().version(), index.get(e.jarName())));
                } else {
                    off++;
                }
            }
            boolean mods = "mods".equals(type.extrasFolder());
            List<String> loaders = mods ? List.of(Modrinth.loaderName(type))
                    : type == ServerType.PAPER ? List.of("paper", "spigot", "bukkit") : List.of("spigot", "bukkit");
            items.addAll(checkFiles(new Ctx(mods ? Kind.MOD : Kind.PLUGIN, target, same, loaders, ".jar", CurseForge.loaderType(type),
                    !mods, index, type.displayName() + " " + target), files, progress));
            if (off > 0) {
                notes.add(off + " turned-off " + (mods ? "mod" : "plugin") + (off == 1 ? " wasn't" : "s weren't")
                        + " looked at and " + (off == 1 ? "stays" : "stay") + " as " + (off == 1 ? "it is." : "they are."));
            }
        }

        say(progress, "Reading the data packs...");
        List<FileRef> packs = new ArrayList<>();
        InstalledIndex packIndex = InstalledIndex.loadDataPacks(profile.dir());
        int packsOff = 0;
        for (DataPacks.Entry e : DataPacks.scan(DataPacks.folderOf(profile))) {
            if (!e.enabled()) {
                packsOff++;
            } else if (e.folder()) {
                items.add(new Item(Kind.DATA_PACK, e.packName(), e.title(), Status.UNKNOWN, "", "",
                        "It is a folder, not a zip, so Server Haven can't look it up.", "", null, List.of(), true));
            } else {
                packs.add(new FileRef(e.packName(), e.title(), DataPacks.folderOf(profile).resolve(e.fileName()), "", packIndex.get(e.packName())));
            }
        }
        items.addAll(checkFiles(new Ctx(Kind.DATA_PACK, target, same, List.of(Modrinth.DATA_PACK_LOADER), ".zip", 0, false, packIndex,
                "Minecraft " + target), packs, progress));
        if (packsOff > 0) {
            notes.add(packsOff + " turned-off data pack" + (packsOff == 1 ? " wasn't" : "s weren't") + " looked at and "
                    + (packsOff == 1 ? "stays" : "stay") + " as " + (packsOff == 1 ? "it is." : "they are."));
        }

        items.sort(Comparator.comparing((Item i) -> i.kind().ordinal()).thenComparing(i -> i.status().ordinal())
                .thenComparing(i -> i.title().toLowerCase(Locale.ROOT)));
        return new Report(profile.version(), target, items, notes);
    }

    // --- one kind of file -----------------------------------------------------------------------------------

    private static List<Item> checkFiles(Ctx ctx, List<FileRef> files, ServerManager.Progress progress) throws IOException {
        List<Item> out = new ArrayList<>();
        if (files.isEmpty()) {
            return out;
        }
        cancelPoint();
        Map<String, String> sha1 = new LinkedHashMap<>();
        for (FileRef f : files) {
            sha1.put(f.name(), FileHash.hex(f.path(), "SHA-1"));
        }
        List<String> hashes = sha1.values().stream().distinct().toList();

        say(progress, "Asking Modrinth about the " + ctx.noun() + "s...");
        Map<String, Modrinth.Version> known = Modrinth.versionsByHash(hashes, "sha1");
        cancelPoint();
        Map<String, Modrinth.Version> newest = known.isEmpty() ? Map.of()
                : Modrinth.updatesByHash(hashes, "sha1", ctx.loaders(), ctx.target(), ctx.extension());
        Map<String, Modrinth.Project> projects = known.isEmpty() ? Map.of()
                : Modrinth.projectsById(known.values().stream().map(Modrinth.Version::projectId).distinct().toList());
        // The projects that are in the folder already, so that what an update needs isn't added a second time.
        Set<String> present = new HashSet<>();
        known.values().forEach(v -> present.add(v.projectId()));
        ctx.index().all().values().stream().filter(i -> i.source().equals("modrinth")).forEach(i -> present.add(i.projectId()));

        List<FileRef> rest = new ArrayList<>();
        Map<String, Set<String>> needsInstalled = new LinkedHashMap<>();
        Map<String, String> fileOfProject = new LinkedHashMap<>();
        for (FileRef f : files) {
            String hash = sha1.get(f.name());
            Modrinth.Version cur = known.get(hash);
            if (cur == null) {
                rest.add(f);
            } else {
                cancelPoint();
                fileOfProject.put(cur.projectId(), f.name());
                out.add(modrinthItem(ctx, f, cur, newest.get(hash), projects.get(cur.projectId()), present, needsInstalled));
            }
        }
        blockOnStuckNeeds(ctx, out, needsInstalled, fileOfProject);

        if (ctx.hangar() && !rest.isEmpty()) {
            say(progress, "Asking Hangar about the plugins Modrinth doesn't know...");
            List<Callable<Item>> jobs = new ArrayList<>();
            for (FileRef f : rest) {
                jobs.add(() -> hangarItem(ctx, f));
            }
            List<Attempt<Item>> results = inParallel(jobs);
            List<FileRef> left = new ArrayList<>();
            for (int i = 0; i < rest.size(); i++) {
                Attempt<Item> a = results.get(i);
                if (a.error() != null) {
                    out.add(unknown(ctx, rest.get(i), "Couldn't ask Hangar about it: " + a.error().getMessage()));
                } else if (a.value() == null) {
                    left.add(rest.get(i));
                } else {
                    out.add(a.value());
                }
            }
            rest = left;
        }

        List<FileRef> curse = rest.stream().filter(f -> f.indexed() != null && f.indexed().source().equals("curseforge")).toList();
        if (!curse.isEmpty()) {
            say(progress, "Asking CurseForge...");
            out.addAll(curseItems(ctx, curse));
        }
        for (FileRef f : rest) {
            if (!curse.contains(f)) {
                out.add(unknown(ctx, f, null));
            }
        }
        return out;
    }

    /**
     * An update whose new version needs a mod or plugin that is on the server already, but that has no version for the target
     * of its own, can't be used either: the one it needs would have to be turned off.
     */
    private static void blockOnStuckNeeds(Ctx ctx, List<Item> items, Map<String, Set<String>> needsInstalled,
                                          Map<String, String> fileOfProject) {
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            Set<String> needed = needsInstalled.get(it.fileName());
            if (it.status() != Status.UPDATE || needed == null) {
                continue;
            }
            for (String projectId : needed) {
                String depFile = fileOfProject.get(projectId);
                Item dep = depFile == null ? null : items.stream().filter(x -> x.fileName().equals(depFile)).findFirst().orElse(null);
                if (dep != null && dep.status() != Status.UPDATE && dep.status() != Status.COMPATIBLE) {
                    items.set(i, new Item(it.kind(), it.fileName(), it.title(), Status.NO_VERSION, it.current(), it.latest(),
                            "Its newer version needs " + dep.title() + ", which has no version for " + ctx.forWhat() + ".",
                            it.page(), null, List.of(), false));
                    break;
                }
            }
        }
    }

    private static Item modrinthItem(Ctx ctx, FileRef f, Modrinth.Version cur, Modrinth.Version lat, Modrinth.Project p,
                                     Set<String> present, Map<String, Set<String>> needsInstalled) throws IOException {
        String title = p == null ? f.title() : p.title();
        String page = p == null ? "https://modrinth.com/project/" + cur.projectId() : p.page();
        if (ctx.same()) {
            if (lat == null || lat.id().equals(cur.id())) {
                return item(ctx, f, title, Status.COMPATIBLE, cur.number(), cur.number(), "Up to date.", page, null, List.of());
            }
        } else {
            if (cur.supports(ctx.target())) {
                return item(ctx, f, title, Status.COMPATIBLE, cur.number(), cur.number(),
                        "Already works with Minecraft " + ctx.target() + ".", page, null, List.of());
            }
            if (lat == null) {
                return item(ctx, f, title, Status.NO_VERSION, cur.number(), "",
                        "Modrinth has no version of it for " + ctx.forWhat() + ".", page, null, List.of());
            }
        }

        // The newer file may need something the server doesn't have yet.
        List<ModInstaller.Download> needs = new ArrayList<>();
        for (Modrinth.Dependency dep : lat.dependencies()) {
            if (!dep.required()) {
                continue;
            }
            String projectId = dep.projectId();
            Modrinth.Version pinned = null;
            if (projectId == null) {
                pinned = dep.versionId() == null ? null : Modrinth.version(dep.versionId());
                if (pinned == null) {
                    continue;
                }
                projectId = pinned.projectId();
            }
            if (present.contains(projectId)) {
                needsInstalled.computeIfAbsent(f.name(), k -> new LinkedHashSet<>()).add(projectId);
                continue;
            }
            Modrinth.Version file = pinned != null ? pinned : Modrinth.newest(projectId, ctx.loaders().get(0), ctx.target(), ctx.extension());
            Modrinth.Project needed = Modrinth.projectsById(List.of(projectId)).get(projectId);
            String neededName = needed == null ? projectId : needed.title();
            if (file == null) {
                return item(ctx, f, title, Status.NO_VERSION, cur.number(), lat.number(),
                        "Its newer version needs " + neededName + ", which has no version for " + ctx.forWhat() + ".", page, null, List.of());
            }
            needs.add(ModInstaller.fromModrinth(neededName, needed == null ? "https://modrinth.com/project/" + projectId : needed.page(), file, true));
        }
        ModInstaller.Download download = ModInstaller.fromModrinth(title, page, lat, false);
        return item(ctx, f, title, Status.UPDATE, cur.number(), lat.number(),
                ctx.same() ? "A newer version is out." : "Version " + lat.number() + " works with Minecraft " + ctx.target() + ".",
                page, download, needs);
    }

    /** A plugin looked up on Hangar by its checksum or by what was recorded when it was installed; null if Hangar doesn't know it. */
    private static Item hangarItem(Ctx ctx, FileRef f) throws IOException {
        String sha256 = FileHash.hex(f.path(), "SHA-256");
        Hangar.Project project;
        InstalledIndex.Item indexed = f.indexed();
        if (indexed != null && indexed.source().equals("hangar") && indexed.projectId().indexOf('/') > 0) {
            String id = indexed.projectId();
            String slug = id.substring(id.indexOf('/') + 1);
            project = new Hangar.Project(id.substring(0, id.indexOf('/')), slug, indexed.title().isBlank() ? slug : indexed.title(), "", 0);
        } else {
            project = Hangar.projectByHash(sha256);
        }
        if (project == null) {
            return null;
        }
        Hangar.Release r = Hangar.latest(project.slug(), ctx.target());
        if (r == null) {
            return item(ctx, f, project.name(), Status.NO_VERSION, f.version(), "",
                    "Hangar has no version of it for Minecraft " + ctx.target() + ".", project.page(), null, List.of());
        }
        if (sha256.equalsIgnoreCase(r.sha256())) {
            return item(ctx, f, project.name(), Status.COMPATIBLE, f.version(), r.name(),
                    ctx.same() ? "Up to date." : "It is the newest version, and it is the one listed for Minecraft " + ctx.target() + ".",
                    project.page(), null, List.of());
        }
        ModInstaller.Download d = ModInstaller.fromHangar(project, r);
        if (d.url() == null) {
            return item(ctx, f, project.name(), Status.MANUAL, f.version(), r.name(),
                    "Version " + r.name() + " is for Minecraft " + ctx.target() + ", but its author hosts the file elsewhere, "
                            + "so you have to download it from their page.", d.page(), d, List.of());
        }
        return item(ctx, f, project.name(), Status.UPDATE, f.version(), r.name(),
                ctx.same() ? "A newer version is out." : "Version " + r.name() + " is listed for Minecraft " + ctx.target() + ".",
                project.page(), d, List.of());
    }

    /** Files that came from a CurseForge modpack: Server Haven recorded the mod and file, which is what CurseForge is asked about. */
    private static List<Item> curseItems(Ctx ctx, List<FileRef> files) throws InterruptedIOException {
        List<Item> out = new ArrayList<>();
        try {
            List<Long> modIds = new ArrayList<>();
            List<Long> fileIds = new ArrayList<>();
            for (FileRef f : files) {
                modIds.add(parseId(f.indexed().projectId()));
                fileIds.add(parseId(f.indexed().fileId()));
            }
            Map<Long, CurseForge.File> current = CurseForge.filesById(fileIds.stream().filter(id -> id > 0).distinct().toList());
            Map<Long, CurseForge.Mod> mods = CurseForge.modsById(modIds.stream().filter(id -> id > 0).distinct().toList());
            List<Callable<CurseForge.File>> jobs = new ArrayList<>();
            for (int i = 0; i < files.size(); i++) {
                long modId = modIds.get(i);
                jobs.add(() -> modId > 0 ? CurseForge.newestFile(modId, ctx.target(), ctx.curseLoader()) : null);
            }
            List<Attempt<CurseForge.File>> newest = inParallel(jobs);
            for (int i = 0; i < files.size(); i++) {
                FileRef f = files.get(i);
                Attempt<CurseForge.File> a = newest.get(i);
                if (a.error() != null) {
                    out.add(unknown(ctx, f, "Couldn't ask CurseForge about it: " + a.error().getMessage()));
                    continue;
                }
                CurseForge.Mod mod = mods.get(modIds.get(i));
                String title = mod != null ? mod.name() : f.indexed().title().isBlank() ? f.title() : f.indexed().title();
                String page = mod != null ? mod.page() : "https://www.curseforge.com/projects/" + modIds.get(i);
                out.add(curseItem(ctx, f, title, page, current.get(fileIds.get(i)), a.value(), fileIds.get(i)));
            }
        } catch (InterruptedIOException e) {
            throw e;
        } catch (IOException e) {
            for (FileRef f : files) {
                out.add(unknown(ctx, f, "Couldn't ask CurseForge about it: " + e.getMessage()));
            }
        }
        return out;
    }

    private static Item curseItem(Ctx ctx, FileRef f, String title, String page, CurseForge.File cur, CurseForge.File lat, long curId) {
        String current = cur == null ? f.version() : cur.displayName();
        if (ctx.same()) {
            if (lat == null || lat.id() <= curId) {
                return item(ctx, f, title, Status.COMPATIBLE, current, current, "Up to date.", page, null, List.of());
            }
        } else {
            if (cur != null && cur.gameVersions().contains(ctx.target())) {
                return item(ctx, f, title, Status.COMPATIBLE, current, current, "Already works with Minecraft " + ctx.target() + ".",
                        page, null, List.of());
            }
            if (lat == null) {
                return item(ctx, f, title, Status.NO_VERSION, current, "", "CurseForge has no file of it for " + ctx.forWhat() + ".",
                        page, null, List.of());
            }
        }
        if (!lat.fileName().toLowerCase(Locale.ROOT).endsWith(ctx.extension())) {
            return item(ctx, f, title, Status.NO_VERSION, current, "", "Its newest file (" + lat.fileName() + ") isn't a " + ctx.extension()
                    .substring(1) + " file, so Server Haven can't install it.", page, null, List.of());
        }
        ModInstaller.Download d = ModInstaller.fromCurseForge(title, page, lat, false);
        if (d.url() == null) {
            return item(ctx, f, title, Status.MANUAL, current, lat.displayName(),
                    "A file for Minecraft " + ctx.target() + " exists, but its author doesn't let other apps download it, "
                            + "so you have to get it from CurseForge.", page, d, List.of());
        }
        return item(ctx, f, title, Status.UPDATE, current, lat.displayName(),
                ctx.same() ? "A newer file is out." : lat.displayName() + " works with Minecraft " + ctx.target() + ".", page, d, List.of());
    }

    private static Item item(Ctx ctx, FileRef f, String title, Status status, String current, String latest, String detail, String page,
                             ModInstaller.Download download, List<ModInstaller.Download> needs) {
        return new Item(ctx.kind(), f.name(), title, status, current == null ? "" : current, latest == null ? "" : latest, detail, page,
                download, needs, false);
    }

    private static Item unknown(Ctx ctx, FileRef f, String detail) {
        String sites = ctx.kind() == Kind.PLUGIN ? "Modrinth or Hangar" : "Modrinth";
        return item(ctx, f, f.title(), Status.UNKNOWN, f.version(), "", detail != null ? detail
                : "Server Haven couldn't find this file on " + sites + ", so it can't tell whether a version for Minecraft "
                + ctx.target() + " exists.", "", null, List.of());
    }

    private static long parseId(String s) {
        try {
            return Long.parseLong(s.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // --- helpers --------------------------------------------------------------------------------------------

    private static void say(ServerManager.Progress progress, String message) {
        if (progress != null) {
            progress.update(message, -1);
        }
    }

    private static void cancelPoint() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Cancelled.");
        }
    }

    /** Runs the lookups a few at a time, keeping each one's result or the failure it ended with, in the order given. */
    private static <T> List<Attempt<T>> inParallel(List<Callable<T>> jobs) throws InterruptedIOException {
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(6, jobs.size())), task -> {
            Thread t = new Thread(task, "addon-lookup");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> job : jobs) {
                futures.add(pool.submit(job));
            }
            List<Attempt<T>> out = new ArrayList<>();
            for (Future<T> future : futures) {
                try {
                    out.add(new Attempt<>(future.get(), null));
                } catch (ExecutionException e) {
                    out.add(new Attempt<>(null, e.getCause() instanceof IOException io ? io : new IOException(String.valueOf(e.getCause()))));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Cancelled.");
                }
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }
}
