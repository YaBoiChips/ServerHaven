package serverhaven.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Modpacks: a Modrinth {@code .mrpack} or a CurseForge pack {@code .zip}. A pack lists the mods to download and holds
 * a folder of config files to copy in. Importing puts them into a server of the matching loader and Minecraft version,
 * leaving out the mods that are for the game client only.
 */
public final class Modpack {
    public enum Format { MODRINTH, CURSEFORGE }

    /** One file of a pack. For a CurseForge pack, only the ids are known until {@link #resolve}. */
    public record Entry(String path, String title, String url, String algo, String hash, long size, boolean clientOnly,
                        long projectId, long fileId, String page, String note) {}

    public record Pack(Format format, Path file, String name, String version, String author, String minecraft,
                       ServerType loader, String loaderName, String loaderVersion, List<Entry> files, boolean resolved) {
        public long clientOnlyCount() {
            return files.stream().filter(Entry::clientOnly).count();
        }

        public String describe() {
            return name + (version.isEmpty() ? "" : " " + version);
        }
    }

    public record Options(boolean turnOffExisting) {}

    public record Result(int mods, int configFiles, List<String> clientOnly, List<ModInstaller.Manual> manual,
                         Map<String, String> failed, List<String> turnedOff) {}

    /** Parts of a pack's override folder that belong to the game client, or that would damage the server. */
    private static final Set<String> SKIP_FIRST = Set.of("resourcepacks", "shaderpacks", "screenshots", "saves", "logs",
            "crash-reports", "libraries", "versions", "mods-backup", "old-mods");
    private static final Set<String> SKIP_FILES = Set.of("options.txt", "optionsof.txt", "optionsshaders.txt", "servers.dat",
            "servers.dat_old", "realms_persistence.json", "usercache.json", "server.properties", "eula.txt", "ops.json",
            "whitelist.json", "banned-players.json", "banned-ips.json", "serverhaven.properties", "serverhaven-installed.properties",
            "server.jar", "user_jvm_args.txt", "run.bat", "run.sh", "fabric-server-launch.jar", "fabric-server-launcher.properties");
    private static final long MAX_MANIFEST = 16L * 1024 * 1024;
    private static final long MAX_EXTRACTED = 4L * 1024 * 1024 * 1024;
    private static final int MAX_FILES = 6000;

    private Modpack() {}

    // --- reading --------------------------------------------------------------------------------------------

    /** Reads a pack's list of files. No download happens, and nothing is changed. */
    public static Pack read(Path file) throws IOException {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry mr = zip.getEntry("modrinth.index.json");
            if (mr != null) {
                return readModrinth(file, Json.asObject(parseEntry(zip, mr)));
            }
            ZipEntry cf = zip.getEntry("manifest.json");
            if (cf != null) {
                return readCurseForge(file, Json.asObject(parseEntry(zip, cf)));
            }
        } catch (java.util.zip.ZipException e) {
            throw new IOException("That file isn't a zip, so it isn't a modpack.", e);
        }
        throw new IOException("That isn't a modpack Server Haven can import. It has to be a Modrinth .mrpack or a CurseForge pack .zip.");
    }

    private static Object parseEntry(ZipFile zip, ZipEntry e) throws IOException {
        if (e.getSize() > MAX_MANIFEST) {
            throw new IOException("The pack's file list is too big to be real.");
        }
        try (InputStream in = zip.getInputStream(e)) {
            String text = new String(in.readNBytes((int) MAX_MANIFEST), StandardCharsets.UTF_8);
            return Json.parse(text.startsWith("﻿") ? text.substring(1) : text);
        } catch (IllegalArgumentException ex) {
            throw new IOException("The pack's file list couldn't be read. " + ex.getMessage(), ex);
        }
    }

    private static Pack readModrinth(Path file, Map<String, Object> root) throws IOException {
        Map<String, Object> deps = Json.asObject(root.get("dependencies"));
        String minecraft = str(deps.get("minecraft"));
        ServerType loader = null;
        String loaderName = "no mod loader";
        String loaderVersion = "";
        for (Map.Entry<String, Object> d : deps.entrySet()) {
            switch (d.getKey()) {
                case "forge" -> { loader = ServerType.FORGE; loaderName = "Forge"; loaderVersion = str(d.getValue()); }
                case "neoforge" -> { loader = ServerType.NEOFORGE; loaderName = "NeoForge"; loaderVersion = str(d.getValue()); }
                case "fabric-loader" -> { loader = ServerType.FABRIC; loaderName = "Fabric"; loaderVersion = str(d.getValue()); }
                case "quilt-loader" -> { loader = null; loaderName = "Quilt"; loaderVersion = str(d.getValue()); }
                default -> { }
            }
        }
        List<Object> files = Json.asArray(root.get("files"));
        if (files.size() > MAX_FILES) {
            throw new IOException("The pack lists " + files.size() + " files, which is more than Server Haven will import.");
        }
        List<Entry> out = new ArrayList<>();
        for (Object o : files) {
            Map<String, Object> f = Json.asObject(o);
            String path = str(f.get("path"));
            Map<String, Object> hashes = Json.asObject(f.get("hashes"));
            String algo = "SHA-512";
            String hash = Json.asString(hashes.get("sha512"));
            if (hash == null) {
                algo = "SHA-1";
                hash = Json.asString(hashes.get("sha1"));
            }
            String url = null;
            for (Object u : Json.asArray(f.get("downloads"))) {
                if (u instanceof String s && (url == null || Http.downloadAllowed(s) && !Http.downloadAllowed(url))) {
                    url = s;
                }
            }
            boolean clientOnly = "unsupported".equals(Json.asString(Json.asObject(f.get("env")).get("server")));
            String name = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
            String note = url == null ? "The pack gives no download for this file." : null;
            out.add(new Entry(path, stripJar(name), url, algo, hash, Json.asLong(f.get("fileSize"), -1), clientOnly, 0, 0, "", note));
        }
        String name = str(root.get("name"));
        return new Pack(Format.MODRINTH, file, name.isEmpty() ? stripExt(file) : name, str(root.get("versionId")), "",
                minecraft, loader, loaderName, loaderVersion, out, true);
    }

    private static Pack readCurseForge(Path file, Map<String, Object> root) throws IOException {
        Map<String, Object> mc = Json.asObject(root.get("minecraft"));
        String minecraft = str(mc.get("version"));
        ServerType loader = null;
        String loaderName = "no mod loader";
        String loaderVersion = "";
        List<Object> loaders = Json.asArray(mc.get("modLoaders"));
        Map<String, Object> chosen = loaders.isEmpty() ? Map.of() : Json.asObject(loaders.get(0));
        for (Object l : loaders) {
            if (Boolean.TRUE.equals(Json.asObject(l).get("primary"))) {
                chosen = Json.asObject(l);
            }
        }
        String id = str(chosen.get("id"));
        int dash = id.indexOf('-');
        String kind = (dash < 0 ? id : id.substring(0, dash)).toLowerCase(Locale.ROOT);
        loaderVersion = dash < 0 ? "" : id.substring(dash + 1);
        switch (kind) {
            case "forge" -> { loader = ServerType.FORGE; loaderName = "Forge"; }
            case "neoforge" -> { loader = ServerType.NEOFORGE; loaderName = "NeoForge"; }
            case "fabric" -> { loader = ServerType.FABRIC; loaderName = "Fabric"; }
            case "quilt" -> loaderName = "Quilt";
            default -> { }
        }
        List<Object> files = Json.asArray(root.get("files"));
        if (files.size() > MAX_FILES) {
            throw new IOException("The pack lists " + files.size() + " files, which is more than Server Haven will import.");
        }
        List<Entry> out = new ArrayList<>();
        for (Object o : files) {
            Map<String, Object> f = Json.asObject(o);
            long project = Json.asLong(f.get("projectID"), 0);
            long fileId = Json.asLong(f.get("fileID"), 0);
            if (project > 0 && fileId > 0) {
                out.add(new Entry("", "mod " + project, null, null, null, -1, false, project, fileId,
                        "https://www.curseforge.com/projects/" + project, null));
            }
        }
        String name = str(root.get("name"));
        return new Pack(Format.CURSEFORGE, file, name.isEmpty() ? stripExt(file) : name, str(root.get("version")),
                str(root.get("author")), minecraft, loader, loaderName, loaderVersion, out, false);
    }

    /**
     * Asks CurseForge about every file of a CurseForge pack (its name, download address and whether it is for the client
     * only). A Modrinth pack already says all of that, so it comes back as it is.
     */
    public static Pack resolve(Pack pack) throws IOException {
        if (pack.resolved()) {
            return pack;
        }
        List<Long> ids = pack.files().stream().map(Entry::fileId).toList();
        Map<Long, CurseForge.File> files = CurseForge.filesById(ids);
        Map<Long, CurseForge.Mod> mods = CurseForge.modsById(pack.files().stream().map(Entry::projectId).distinct().toList());
        List<Entry> out = new ArrayList<>();
        for (Entry e : pack.files()) {
            CurseForge.File f = files.get(e.fileId());
            CurseForge.Mod m = mods.get(e.projectId());
            String page = m == null ? e.page() : m.page();
            String title = m == null ? e.title() : m.name();
            if (f == null) {
                out.add(new Entry("", title, null, null, null, -1, false, e.projectId(), e.fileId(), page,
                        "CurseForge no longer has this file."));
                continue;
            }
            String note = f.url() == null ? "Its author doesn't let other apps download it." : null;
            out.add(new Entry("mods/" + f.fileName(), title, f.url(), "SHA-1", f.sha1(), f.size(), f.clientOnly(),
                    e.projectId(), e.fileId(), page, note));
        }
        return new Pack(pack.format(), pack.file(), pack.name(), pack.version(), pack.author(), pack.minecraft(), pack.loader(),
                pack.loaderName(), pack.loaderVersion(), out, true);
    }

    // --- does it fit this server ----------------------------------------------------------------------------

    /** Why the pack can't go into this server, or null if it can. */
    public static String problemFor(Pack pack, ServerProfile profile) {
        ServerType type = profile.type();
        if (type != ServerType.FORGE && type != ServerType.FABRIC && type != ServerType.NEOFORGE) {
            return "Modpacks go into Forge, Fabric or NeoForge servers. This one is " + type.displayName() + ".";
        }
        if (pack.loader() == null) {
            return "This pack needs " + pack.loaderName() + ", which Server Haven can't run.";
        }
        if (pack.loader() != type) {
            return "This pack is for " + pack.loaderName() + ", but this server is " + type.displayName()
                    + ". Make a " + pack.loaderName() + " server for Minecraft " + pack.minecraft() + " and import it there.";
        }
        if (!pack.minecraft().isEmpty() && !pack.minecraft().equals(profile.version())) {
            return "This pack is for Minecraft " + pack.minecraft() + ", but this server is " + profile.version()
                    + ". Make a " + type.displayName() + " server for Minecraft " + pack.minecraft() + " and import it there.";
        }
        return null;
    }

    /** Things worth knowing that don't stop the import: the pack wants another loader version than the server has. */
    public static String warningFor(Pack pack, ServerProfile profile) {
        // A server records its loader as "loader 0.16.9" or "version 47.2.0"; a pack gives just the number.
        String have = profile.build().replaceFirst("^(loader|version) ", "").strip();
        if (!pack.loaderVersion().isEmpty() && !have.isEmpty() && !have.equals(pack.loaderVersion())) {
            return "The pack was made for " + pack.loaderName() + " " + pack.loaderVersion() + " and this server runs " + have
                    + ". That usually works, but if the server crashes, that is the first thing to try.";
        }
        return null;
    }

    // --- importing ------------------------------------------------------------------------------------------

    /** Downloads the pack's mods and copies its config files into the server's folder. The server must be stopped. */
    public static Result install(Pack pack, ServerProfile profile, Options options, ServerManager.Progress progress)
            throws IOException {
        String problem = problemFor(pack, profile);
        if (problem != null) {
            throw new IOException(problem);
        }
        if (!pack.resolved()) {
            throw new IllegalStateException("resolve the pack first");
        }
        Path dir = profile.dir().toAbsolutePath().normalize();
        Path mods = ModFolder.folderOf(profile);
        Files.createDirectories(mods);
        List<String> turnedOff = new ArrayList<>();
        Map<String, String> failed = Collections.synchronizedMap(new LinkedHashMap<>());
        if (options.turnOffExisting()) {
            for (ModFolder.Entry e : ModFolder.scan(mods)) {
                if (e.enabled()) {
                    try {
                        ModFolder.setEnabled(mods, e.fileName(), false);
                        turnedOff.add(e.title());
                    } catch (IOException ex) {
                        failed.put(e.title(), "Couldn't turn it off: " + ex.getMessage());
                    }
                }
            }
        }

        InstalledIndex index = InstalledIndex.load(profile.dir());
        List<String> clientOnly = Collections.synchronizedList(new ArrayList<>());
        List<ModInstaller.Manual> manual = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger installedMods = new AtomicInteger();
        AtomicInteger finished = new AtomicInteger();
        List<Entry> work = new ArrayList<>();
        for (Entry e : pack.files()) {
            if (e.clientOnly()) {
                clientOnly.add(e.title());
            } else {
                work.add(e);
            }
        }

        ExecutorService pool = Executors.newFixedThreadPool(4, task -> {
            Thread t = new Thread(task, "modpack-download");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Entry e : work) {
                futures.add(pool.submit(() -> {
                    try {
                        boolean added = fetch(e, dir, index, clientOnly, manual, failed);
                        if (added) {
                            installedMods.incrementAndGet();
                        }
                    } finally {
                        int done = finished.incrementAndGet();
                        if (progress != null) {
                            progress.update("Downloading mods... " + done + " of " + work.size(), 0.85 * done / Math.max(1, work.size()));
                        }
                    }
                }));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (java.util.concurrent.ExecutionException ex) {
                    // already recorded per file
                }
            }
        } catch (InterruptedException e) {
            // Wait for the downloads to let go of their files, so that whoever cancelled can delete the folder.
            pool.shutdownNow();
            try {
                pool.awaitTermination(10, TimeUnit.SECONDS);
            } catch (InterruptedException again) {
                // Cancelled twice: stop waiting.
            }
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Cancelled.");
        } finally {
            pool.shutdownNow();
        }

        if (progress != null) {
            progress.update("Copying the pack's settings...", 0.9);
        }
        int configs = extractOverrides(pack, dir, clientOnly, failed);
        index.save();
        return new Result(installedMods.get(), configs, clientOnly, manual, failed, turnedOff);
    }

    /** Downloads one file of the pack; returns whether it was installed. */
    private static boolean fetch(Entry e, Path dir, InstalledIndex index, List<String> clientOnly,
                                 List<ModInstaller.Manual> manual, Map<String, String> failed) {
        try {
            if (e.url() == null) {
                manual.add(new ModInstaller.Manual(e.title(), e.page()));
                return false;
            }
            Path target = safeTarget(dir, e.path());
            if (target == null) {
                failed.put(e.title(), "The pack puts this file somewhere it shouldn't (" + e.path() + "), so it was skipped.");
                return false;
            }
            if (!Http.downloadAllowed(e.url())) {
                failed.put(e.title(), "Server Haven only downloads from the official sites, and this file is on "
                        + URI.create(e.url()).getHost() + ".");
                return false;
            }
            Files.createDirectories(target.getParent());
            Downloader.download(e.url(), target, e.hash() == null ? null : e.algo(), e.hash(), e.size(), (done, total) -> { });
            if (isJar(target) && ModInfo.isClientOnly(target)) {
                Files.deleteIfExists(target);
                clientOnly.add(e.title());
                return false;
            }
            if (isJar(target) && e.projectId() > 0) {
                index.put(target.getFileName().toString(), new InstalledIndex.Item("curseforge", Long.toString(e.projectId()),
                        Long.toString(e.fileId()), e.title()));
            } else if (isJar(target)) {
                // A Modrinth pack's download address is cdn.modrinth.com/data/<project>/versions/<version>/<file>, so the
                // mod is remembered as a Modrinth one and the Find page shows it as installed.
                String[] ids = modrinthIds(e.url());
                if (ids != null) {
                    index.put(target.getFileName().toString(), new InstalledIndex.Item("modrinth", ids[0], ids[1], e.title()));
                }
            }
            return true;
        } catch (IOException | RuntimeException ex) {
            failed.put(e.title(), ex.getMessage() == null ? ex.toString() : ex.getMessage());
            return false;
        }
    }

    /** The project and version ids in a Modrinth download address, or null if it isn't one. */
    static String[] modrinthIds(String url) {
        try {
            URI uri = URI.create(url);
            if (!"cdn.modrinth.com".equalsIgnoreCase(uri.getHost())) {
                return null;
            }
            String[] parts = uri.getRawPath().split("/");
            // "", "data", project, "versions", version, file
            if (parts.length >= 6 && parts[1].equals("data") && parts[3].equals("versions") && !parts[2].isEmpty() && !parts[4].isEmpty()) {
                return new String[] {parts[2], parts[4]};
            }
        } catch (IllegalArgumentException ignored) { }
        return null;
    }

    private static int extractOverrides(Pack pack, Path dir, List<String> clientOnly, Map<String, String> failed) throws IOException {
        List<String> prefixes = pack.format() == Format.MODRINTH ? List.of("overrides/", "server-overrides/") : List.of(overridesFolder(pack));
        int copied = 0;
        long total = 0;
        try (ZipFile zip = new ZipFile(pack.file().toFile())) {
            for (String prefix : prefixes) {
                Enumeration<? extends ZipEntry> all = zip.entries();
                while (all.hasMoreElements()) {
                    ZipEntry z = all.nextElement();
                    String name = z.getName().replace('\\', '/');
                    if (z.isDirectory() || !name.startsWith(prefix) || name.length() == prefix.length()) {
                        continue;
                    }
                    String relative = name.substring(prefix.length());
                    Path target = safeTarget(dir, relative);
                    if (target == null) {
                        continue;
                    }
                    Files.createDirectories(target.getParent());
                    Path part = target.resolveSibling(target.getFileName() + ".part");
                    try (InputStream in = zip.getInputStream(z)) {
                        long size = copyLimited(in, part, MAX_EXTRACTED - total);
                        total += size;
                        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException ex) {
                        Files.deleteIfExists(part);
                        failed.put(relative, ex.getMessage());
                        continue;
                    }
                    if (isJar(target) && ModInfo.isClientOnly(target)) {
                        Files.deleteIfExists(target);
                        clientOnly.add(target.getFileName().toString());
                        continue;
                    }
                    copied++;
                }
            }
        }
        return copied;
    }

    private static String overridesFolder(Pack pack) throws IOException {
        try (ZipFile zip = new ZipFile(pack.file().toFile())) {
            ZipEntry manifest = zip.getEntry("manifest.json");
            String folder = manifest == null ? "overrides" : str(Json.asObject(parseEntry(zip, manifest)).get("overrides"));
            folder = folder.isEmpty() ? "overrides" : folder.replace('\\', '/');
            return folder.endsWith("/") ? folder : folder + "/";
        }
    }

    private static long copyLimited(InputStream in, Path to, long limit) throws IOException {
        long n = 0;
        try (var out = Files.newOutputStream(to)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                n += read;
                if (n > limit) {
                    throw new IOException("The pack unpacks to more than Server Haven will write.");
                }
                out.write(buffer, 0, read);
            }
        }
        return n;
    }

    /**
     * Where a pack's file goes in the server folder, or null if it must not be written: outside the folder, in a
     * folder that only the game client uses, or one of the server's own files.
     */
    static Path safeTarget(Path serverDir, String relative) {
        if (relative == null || relative.isBlank()) {
            return null;
        }
        String r = relative.replace('\\', '/');
        if (r.startsWith("/") || r.matches("^[A-Za-z]:.*")) {
            return null;
        }
        Path target;
        try {
            target = serverDir.resolve(r).normalize();
        } catch (java.nio.file.InvalidPathException e) {
            return null;
        }
        if (!target.startsWith(serverDir) || target.equals(serverDir)) {
            return null;
        }
        Path rel = serverDir.relativize(target);
        String first = rel.getName(0).toString().toLowerCase(Locale.ROOT);
        String last = rel.getFileName().toString().toLowerCase(Locale.ROOT);
        if (SKIP_FIRST.contains(first) || rel.getNameCount() == 1 && SKIP_FILES.contains(last) || last.startsWith("minecraft_server")) {
            return null;
        }
        return target;
    }

    private static boolean isJar(Path p) {
        return p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    private static String str(Object o) {
        String s = Json.asString(o);
        return s == null ? "" : s.strip();
    }

    private static String stripJar(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".jar") ? name.substring(0, name.length() - 4) : name;
    }

    private static String stripExt(Path file) {
        String n = file.getFileName().toString();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }
}
