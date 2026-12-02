package serverhaven.core;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Installs mods from Modrinth, plugins from Hangar and data packs from Modrinth or CurseForge: works out what has to be
 * downloaded (the file and the mods it requires), downloads each from an official site, checks its checksum, and puts it
 * in the server's plugins, mods or datapacks folder. A file that the author doesn't let other apps download is listed
 * for the user to get from the site.
 */
public final class ModInstaller {
    /** One file to put into the folder. {@code url} is null when it can't be downloaded from here. */
    public record Download(String title, String fileName, String url, String algo, String hash, long size, String page,
                           String source, String projectId, String fileId, boolean dependency) {}

    /** What to install, and what the user should be told about. */
    public record Plan(List<Download> downloads, List<String> notes) {}

    /** Something the user has to get from the site themselves. */
    public record Manual(String title, String page) {}

    public record Outcome(List<String> installed, List<String> replaced, List<Manual> manual, List<String> clientOnly,
                          Map<String, String> failed) {
        public boolean ok() {
            return failed.isEmpty() && manual.isEmpty();
        }
    }

    /** Where a download goes: its folder, the list of what Server Haven put there, and what a file there is called. */
    private record Target(Path folder, InstalledIndex index, String extension, boolean dropClientOnly) {}

    private ModInstaller() {}

    // --- planning -------------------------------------------------------------------------------------------

    /** The mod, and every mod it requires that isn't installed yet. */
    public static Plan planModrinth(Modrinth.Candidate c, ServerProfile profile, InstalledIndex index) throws IOException {
        String loader = Modrinth.loaderName(profile.type());
        if (loader == null) {
            throw new IOException(profile.type().displayName() + " servers don't use mods.");
        }
        // What is already in the folder: a required mod that is there (turned on) doesn't have to be installed again.
        Set<String> haveFiles = new HashSet<>();
        Set<String> haveIds = new HashSet<>();
        try {
            Path folder = ModFolder.folderOf(profile);
            if (folder != null && Files.isDirectory(folder)) {
                for (ModFolder.Entry e : ModFolder.scan(folder)) {
                    if (e.enabled()) {
                        haveFiles.add(e.jarName().toLowerCase(Locale.ROOT));
                        haveIds.add(e.info().id().toLowerCase(Locale.ROOT));
                    }
                }
            }
        } catch (IOException ignored) { }
        return planModrinth(c, loader, ".jar", profile.version(), "mod", profile.type().displayName() + " " + profile.version(),
                haveFiles, haveIds, index);
    }

    /** The data pack, and every data pack it requires that isn't installed yet. */
    public static Plan planModrinthDataPack(Modrinth.Candidate c, ServerProfile profile) throws IOException {
        Set<String> haveFiles = new HashSet<>();
        try {
            for (DataPacks.Entry e : DataPacks.scan(DataPacks.folderOf(profile))) {
                if (e.enabled() && !e.folder()) {
                    haveFiles.add(e.packName().toLowerCase(Locale.ROOT));
                }
            }
        } catch (IOException ignored) { }
        return planModrinth(c, Modrinth.DATA_PACK_LOADER, ".zip", profile.version(), "data pack", "Minecraft " + profile.version(),
                haveFiles, new HashSet<>(), InstalledIndex.loadDataPacks(profile.dir()));
    }

    private static Plan planModrinth(Modrinth.Candidate c, String loader, String extension, String mcVersion, String noun,
                                     String forWhat, Set<String> haveFiles, Set<String> haveIds, InstalledIndex index)
            throws IOException {
        List<Download> downloads = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        downloads.add(fromModrinth(c.project().title(), c.project().page(), c.version(), false));

        // Something Server Haven installed earlier counts as there only while its file still is.
        java.util.function.Predicate<String> installed = id -> {
            var e = index.findProject("modrinth", id);
            return e != null && haveFiles.contains(e.getKey());
        };
        Set<String> seen = new HashSet<>();
        seen.add(c.project().id());
        Deque<Modrinth.Version> queue = new ArrayDeque<>();
        queue.add(c.version());
        List<Modrinth.Version> found = new ArrayList<>();
        while (!queue.isEmpty() && found.size() < 20) {
            Modrinth.Version v = queue.poll();
            for (Modrinth.Dependency dep : v.dependencies()) {
                if (!dep.required()) {
                    continue;
                }
                Modrinth.Version file;
                String projectId = dep.projectId();
                if (projectId == null) {
                    // Only a specific version is named, so that is the one it needs.
                    file = dep.versionId() == null ? null : Modrinth.version(dep.versionId());
                    if (file == null) {
                        continue;
                    }
                    projectId = file.projectId();
                    if (!seen.add(projectId) || installed.test(projectId)) {
                        continue;
                    }
                } else {
                    if (!seen.add(projectId) || installed.test(projectId)) {
                        continue;
                    }
                    file = Modrinth.newest(projectId, loader, mcVersion, extension);
                    if (file == null) {
                        notes.add("It also needs the " + noun + " " + projectId + ", but Modrinth has no version of that for "
                                + forWhat + ". https://modrinth.com/project/" + projectId);
                        continue;
                    }
                }
                found.add(file);
                queue.add(file);
            }
        }
        if (!found.isEmpty()) {
            Map<String, Modrinth.Project> names = Modrinth.projectsById(found.stream().map(Modrinth.Version::projectId).distinct().toList());
            for (Modrinth.Version v : found) {
                Modrinth.Project p = names.get(v.projectId());
                if (haveFiles.contains(v.fileName().toLowerCase(Locale.ROOT))
                        || p != null && !p.slug().isEmpty() && haveIds.contains(p.slug().toLowerCase(Locale.ROOT))) {
                    continue;
                }
                downloads.add(fromModrinth(p == null ? v.name() : p.title(),
                        p == null ? "https://modrinth.com/project/" + v.projectId() : p.page(), v, true));
            }
        }
        return new Plan(downloads, notes);
    }

    static Download fromModrinth(String title, String page, Modrinth.Version v, boolean dependency) {
        boolean sha512 = v.sha512() != null;
        return new Download(title, v.fileName(), v.url(), sha512 ? "SHA-512" : "SHA-1", sha512 ? v.sha512() : v.sha1(), v.size(),
                page, "modrinth", v.projectId(), v.id(), dependency);
    }

    /** A file of a project on CurseForge ({@code url} is null when its author doesn't let other apps download it). */
    static Download fromCurseForge(String title, String page, CurseForge.File f, boolean dependency) {
        return new Download(title, f.fileName(), f.url(), "SHA-1", f.sha1(), f.size(), page, "curseforge",
                Long.toString(f.modId()), Long.toString(f.id()), dependency);
    }

    /** A release of a plugin on Hangar ({@code url} is null when the file is hosted elsewhere). */
    static Download fromHangar(Hangar.Project project, Hangar.Release r) {
        String page = r.url() == null && r.externalUrl() != null ? r.externalUrl() : project.page();
        String fileName = r.fileName() == null ? project.slug() + "-" + r.name() + ".jar" : r.fileName();
        return new Download(project.name(), fileName, r.url(), "SHA-256", r.sha256(), r.size(), page,
                "hangar", project.owner() + "/" + project.slug(), r.name(), false);
    }

    /** The plugin; plugins it requires are only mentioned, because Hangar lists them by name. */
    public static Plan planHangar(Hangar.Candidate c, List<ModFolder.Entry> installed) {
        Hangar.Release r = c.release();
        List<String> notes = new ArrayList<>();
        for (Hangar.Dependency d : r.dependencies()) {
            if (d.required() && installed.stream().noneMatch(e -> e.info().id().equalsIgnoreCase(d.name()))) {
                notes.add("It also needs the plugin " + d.name() + (d.externalUrl() == null ? "." : ": " + d.externalUrl()));
            }
        }
        return new Plan(List.of(fromHangar(c.project(), r)), notes);
    }

    /** The data pack from CurseForge. CurseForge doesn't say what a pack requires, so there is only the one file. */
    public static Plan planCurseForgeDataPack(CurseForge.DataPackCandidate c) {
        return new Plan(List.of(fromCurseForge(c.pack().name(), c.pack().page(), c.file(), false)), List.of());
    }

    // --- installing -----------------------------------------------------------------------------------------

    /** Downloads and installs every file of the plan that can be, and reports what happened to each. */
    public static Outcome install(List<Download> items, ServerProfile profile, ServerManager.Progress progress) throws IOException {
        Path folder = ModFolder.folderOf(profile);
        if (folder == null) {
            throw new IOException("This server has no plugins or mods folder.");
        }
        boolean mods = "mods".equals(profile.type().extrasFolder());
        return installInto(items, new Target(folder, InstalledIndex.load(profile.dir()), ".jar", mods), progress);
    }

    /** As {@link #install}, but into the datapacks folder of the server's world. */
    public static Outcome installDataPacks(List<Download> items, ServerProfile profile, ServerManager.Progress progress)
            throws IOException {
        return installInto(items, new Target(DataPacks.folderOf(profile), InstalledIndex.loadDataPacks(profile.dir()), ".zip", false),
                progress);
    }

    private static Outcome installInto(List<Download> items, Target target, ServerManager.Progress progress) throws IOException {
        Path folder = target.folder();
        Files.createDirectories(folder);
        InstalledIndex index = target.index();
        List<String> installed = new ArrayList<>();
        List<String> replaced = new ArrayList<>();
        List<Manual> manual = new ArrayList<>();
        List<String> clientOnly = new ArrayList<>();
        Map<String, String> failed = new LinkedHashMap<>();

        for (int i = 0; i < items.size(); i++) {
            Download d = items.get(i);
            double base = i / (double) items.size();
            if (progress != null) {
                progress.update("Downloading " + d.title() + "...", base);
            }
            if (d.url() == null) {
                manual.add(new Manual(d.title(), d.page()));
                continue;
            }
            if (!Http.downloadAllowed(d.url())) {
                failed.put(d.title(), "Server Haven only downloads from the official sites, and this file is on "
                        + URI.create(d.url()).getHost() + ".");
                continue;
            }
            String problem = fileNameProblem(d.fileName(), target.extension());
            if (problem != null) {
                failed.put(d.title(), problem);
                continue;
            }
            try {
                installOne(d, target, replaced, installed, clientOnly, progress, base, 1.0 / items.size());
            } catch (InterruptedIOException e) {
                index.save();
                throw e;
            } catch (IOException e) {
                failed.put(d.title(), e.getMessage());
            }
        }
        index.save();
        return new Outcome(installed, replaced, manual, clientOnly, failed);
    }

    private static void installOne(Download d, Target t, List<String> replaced, List<String> installed, List<String> clientOnly,
                                   ServerManager.Progress progress, double base, double share) throws IOException {
        Path folder = t.folder();
        InstalledIndex index = t.index();
        Path target = folder.resolve(d.fileName());
        Path off = folder.resolve(d.fileName() + ModFolder.DISABLED);
        Map.Entry<String, InstalledIndex.Item> old = index.findProject(d.source(), d.projectId());
        if (old != null && old.getValue().fileId().equals(d.fileId()) && (Files.exists(target) || Files.exists(off))) {
            installed.add(d.title() + " (already installed)");
            return;
        }
        boolean sameName = old != null && old.getKey().equals(d.fileName().toLowerCase(Locale.ROOT));
        if (!sameName && (Files.exists(target) || Files.exists(off))) {
            throw new IOException("A file called " + d.fileName() + " is already in the folder, and Server Haven didn't put it there.");
        }

        Path archived = null;
        String oldName = null;
        if (old != null) {
            oldName = fileOfKey(folder, old.getKey());
            if (oldName != null) {
                try {
                    archived = ModFolder.archive(folder, oldName);
                } catch (IOException e) {
                    throw new IOException("The older version (" + oldName + ") is in use, so it can't be replaced now. "
                            + "Stop the server and try again.", e);
                }
            }
        }
        try {
            Downloader.download(d.url(), target, d.hash() == null ? null : d.algo(), d.hash(), d.size(),
                    (done, total) -> {
                        if (progress != null && total > 0) {
                            progress.update("Downloading " + d.title() + "...", base + share * done / total);
                        }
                    });
            if (t.dropClientOnly() && ModInfo.isClientOnly(target)) {
                Files.deleteIfExists(target);
                restore(archived, folder, oldName);
                clientOnly.add(d.title());
                return;
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(target);
            restore(archived, folder, oldName);
            throw e instanceof IOException io ? io : new IOException(e.getMessage(), e);
        }
        if (old != null) {
            index.remove(old.getKey());
            if (oldName != null) {
                replaced.add(d.title() + " (the older " + oldName + " was moved to old-" + folder.getFileName() + ")");
            }
        }
        index.put(d.fileName(), new InstalledIndex.Item(d.source(), d.projectId(), d.fileId(), d.title()));
        installed.add(d.title());
    }

    private static void restore(Path archived, Path folder, String oldName) {
        if (archived != null && oldName != null) {
            try {
                Files.move(archived, folder.resolve(oldName));
            } catch (IOException ignored) { }
        }
    }

    /** The real file name (turned on or off) in the folder for an index key, which is lower case. */
    private static String fileOfKey(Path folder, String key) throws IOException {
        if (!Files.isDirectory(folder)) {
            return null;
        }
        try (var files = Files.newDirectoryStream(folder)) {
            for (Path p : files) {
                String name = p.getFileName().toString();
                String bare = name.endsWith(ModFolder.DISABLED) ? name.substring(0, name.length() - ModFolder.DISABLED.length()) : name;
                if (bare.toLowerCase(Locale.ROOT).equals(key)) {
                    return name;
                }
            }
        }
        return null;
    }

    /** A message if {@code name} can't safely be used as the name of a downloaded jar, else null. */
    static String fileNameProblem(String name) {
        return fileNameProblem(name, ".jar");
    }

    /** A message if {@code name} can't safely be used as the name of a downloaded file that ends in {@code extension}, else null. */
    static String fileNameProblem(String name, String extension) {
        if (name == null || name.isBlank() || name.length() > 150 || name.contains("..") || !name.equals(name.strip())
                || name.chars().anyMatch(c -> c < 0x20 || "<>:\"/\\|?*".indexOf(c) >= 0)) {
            return "The site gave a file name that can't be used: " + name;
        }
        if (!name.toLowerCase(Locale.ROOT).endsWith(extension)) {
            return "\"" + name + "\" isn't a " + extension.substring(1) + " file, so it can't be installed here.";
        }
        return null;
    }
}
