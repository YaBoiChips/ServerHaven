package serverhaven.core;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Makes sure a server runs on the Java version its Minecraft version was built for. */
public final class JavaRuntimes {
    /** A Java installation that can run servers. */
    public record Installation(int major, String version, Path home, boolean jdk, boolean managed) {
        public Path executable() {
            return home.resolve("bin").resolve(exeName("java"));
        }

        /** The update number of a Java 8 ("1.8.0_312" -> 312), or 0 when the version doesn't have one. */
        public int update() {
            return updateOf(version);
        }

        public String describe() {
            return "Java " + version + (managed ? " (installed by Server Haven)" : " at " + home);
        }
    }

    /** Receives what {@link #ensure} is doing, for the setup screen. */
    public interface Listener {
        void status(String detail);

        void progress(long done, long total);
    }

    private static final String ADOPTIUM_API = "https://api.adoptium.net/v3/assets/latest/";
    private static final String ADOPTIUM_RELEASE_API = "https://api.adoptium.net/v3/assets/release_name/eclipse/";

    /** Passed where there is no limit on the Java 8 update. */
    public static final int NO_LIMIT = Integer.MAX_VALUE;

    /** The newest Java 8 update the early Forge builds for Minecraft 1.16 can run on. */
    private static final int OLD_FORGE_LAST_JAVA8_UPDATE = 312;
    private static final String OLD_FORGE_JAVA8_RELEASE = "jdk8u312-b07";
    private static final Pattern MINECRAFT_1_16 = Pattern.compile("^1\\.16(\\.\\d+)?$");
    private static final Pattern JAVA8_UPDATE = Pattern.compile("(?:^1\\.8\\.0_|^8\\.0\\.)(\\d+)");
    private static final Pattern RELEASE_VERSION = Pattern.compile("JAVA_VERSION\\s*=\\s*\"?([^\"\\r\\n]+)\"?");
    private static final Pattern VERSION_OUTPUT = Pattern.compile("version \"([^\"]+)\"");
    private static final Object INSTALL_LOCK = new Object();

    private JavaRuntimes() {}

    /** The Java to run a Minecraft version that Mojang says needs {@code mojangMajor}. */
    public static int target(int mojangMajor) {
        if (mojangMajor <= 8) {
            return 8;
        }
        if (mojangMajor <= 17) {
            return 17;
        }
        if (mojangMajor <= 21) {
            return 21;
        }
        if (mojangMajor <= 25) {
            return 25;
        }
        return mojangMajor;
    }

    /** Whether a Java of version {@code candidate} is a good choice for a server needing {@code target}. */
    public static boolean accepts(ServerType type, int target, int candidate) {
        if (candidate == target) {
            return true;
        }
        if (candidate < target) {
            return false;
        }
        return target >= 17 && (type == ServerType.VANILLA || type == ServerType.PAPER || type == ServerType.FABRIC);
    }

    /** The newest Java 8 update a server can run on, or {@link #NO_LIMIT}. */
    public static int maxUpdate(ServerType type, String minecraftVersion) {
        if (type == ServerType.FORGE && minecraftVersion != null && MINECRAFT_1_16.matcher(minecraftVersion.strip()).matches()) {
            return OLD_FORGE_LAST_JAVA8_UPDATE;
        }
        return NO_LIMIT;
    }

    /** True if {@code java} is a Java 8 newer than {@code maxUpdate} allows. */
    public static boolean exceedsLimit(Installation java, int maxUpdate) {
        return java.major() == 8 && java.update() > maxUpdate;
    }

    /** "1.8.0_312" -> 312; "8.0.312" -> 312; 0 if the version doesn't carry an update number. */
    static int updateOf(String version) {
        Matcher m = JAVA8_UPDATE.matcher(version == null ? "" : version.strip());
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /** A quick guess at the Java a Minecraft version id needs, for hints before anything has been looked up. */
    public static OptionalInt guessRequired(String minecraftVersion) {
        if (minecraftVersion == null) {
            return OptionalInt.empty();
        }
        Matcher m = Pattern.compile("^1\\.(\\d+)(?:\\.(\\d+))?").matcher(minecraftVersion);
        if (m.find()) {
            int minor = Integer.parseInt(m.group(1));
            int patch = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            if (minor <= 16) {
                return OptionalInt.of(8);
            }
            if (minor < 20 || (minor == 20 && patch < 5)) {
                return OptionalInt.of(17);
            }
            return OptionalInt.of(21);
        }
        if (Pattern.compile("^\\d{2}\\.\\d+").matcher(minecraftVersion).find()) {
            return OptionalInt.of(25);
        }
        return OptionalInt.empty();
    }

    /** Where ServerHaven keeps the runtimes it downloaded itself. */
    public static Path managedDir() {
        String override = System.getProperty("serverhaven.javaDir");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        return Path.of(System.getProperty("user.home"), "ServerHaven", "java");
    }

    /** Every Java installation that can be found, without starting any of them. */
    public static List<Installation> installed() {
        Map<Path, Installation> found = new LinkedHashMap<>();
        Path managed = managedDir();
        List<Path> candidates = new ArrayList<>();
        scan(managed, 5, candidates);
        List<Path> own = new ArrayList<>();
        own.add(Path.of(System.getProperty("java.home")));
        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) {
            own.add(Path.of(javaHome));
        }
        for (Path dir : pathEntries()) {
            if (Files.isRegularFile(dir.resolve(exeName("java"))) && dir.getParent() != null) {
                own.add(dir.getParent());
            }
        }
        candidates.addAll(own);
        for (Root root : roots()) {
            scan(root.dir(), root.depth(), candidates);
        }

        for (Path home : candidates) {
            Path key = canonical(home);
            if (found.containsKey(key)) {
                continue;
            }
            inspect(home, isUnder(key, managed)).ifPresent(i -> found.put(key, i));
        }
        return new ArrayList<>(found.values());
    }

    /** The best installed Java for a server, or empty if none is right. */
    public static Optional<Installation> find(ServerType type, int target) {
        return find(type, target, NO_LIMIT);
    }

    /** As {@link #find(ServerType, int)}, ignoring Java 8 updates newer than {@code maxUpdate}. */
    public static Optional<Installation> find(ServerType type, int target, int maxUpdate) {
        boolean needJdk = needsJdk(type);
        return installed().stream()
                .filter(i -> accepts(type, target, i.major()))
                .filter(i -> !needJdk || i.jdk())
                .filter(i -> !exceedsLimit(i, maxUpdate))
                .min(Comparator
                        .comparing((Installation i) -> i.major() != target)
                        .thenComparingInt(Installation::major)
                        .thenComparing((a, b) -> compareVersions(b.version(), a.version())));
    }

    /** Looks at a java executable the user picked and says what it is, or empty if that can't be told. */
    public static Optional<Installation> inspectExecutable(String executable) {
        if (executable == null || executable.isBlank()) {
            return Optional.empty();
        }
        Path exe = Path.of(executable.strip());
        Path bin = exe.getParent();
        if (!Files.isRegularFile(exe) || bin == null || bin.getParent() == null) {
            return Optional.empty();
        }
        return inspect(bin.getParent(), false);
    }

    /** Spigot's BuildTools compiles code, which needs a JDK rather than just a runtime. */
    private static boolean needsJdk(ServerType type) {
        return type == ServerType.SPIGOT;
    }

    /**
     * Returns the Java to run a {@code type} server for a Minecraft version whose Mojang-declared Java is {@code
     * mojangMajor}: one that's already installed, or else a downloaded one.
     */
    public static Installation ensure(ServerType type, int mojangMajor, Listener listener) throws IOException {
        return ensure(type, mojangMajor, NO_LIMIT, listener);
    }

    /**
     * As {@link #ensure(ServerType, int, Listener)}, for a server that can't run on a Java 8 newer than {@code
     * maxUpdate}.
     */
    public static Installation ensure(ServerType type, int mojangMajor, int maxUpdate, Listener listener) throws IOException {
        int target = target(mojangMajor);
        synchronized (INSTALL_LOCK) {
            Optional<Installation> existing = find(type, target, maxUpdate);
            if (existing.isPresent()) {
                return existing.get();
            }
            return download(target, needsJdk(type), maxUpdate, listener);
        }
    }

    /** Downloads the newest Temurin {@code major} from Adoptium into {@link #managedDir()} and returns it. */
    static Installation download(int major, boolean jdk, Listener listener) throws IOException {
        return download(major, jdk, NO_LIMIT, listener);
    }

    /** As above, but a Java 8 old enough for {@code maxUpdate} where the limit asks for one. */
    static Installation download(int major, boolean jdk, int maxUpdate, Listener listener) throws IOException {
        String os = osName();
        String arch = archName();
        boolean limited = major == 8 && maxUpdate < NO_LIMIT;
        String release = limited && maxUpdate >= OLD_FORGE_LAST_JAVA8_UPDATE ? OLD_FORGE_JAVA8_RELEASE : null;
        Download pkg = adoptiumPackage(major, jdk ? "jdk" : "jre", os, arch, release);
        if (pkg == null && !jdk) {
            pkg = adoptiumPackage(major, "jdk", os, arch, release);
        }
        if (pkg == null && release != null) {
            release = null;
            pkg = adoptiumPackage(major, jdk ? "jdk" : "jre", os, arch, null);
            if (pkg == null && !jdk) {
                pkg = adoptiumPackage(major, "jdk", os, arch, null);
            }
        }
        if (pkg == null) {
            throw new IOException("There's no Java " + major + " download for " + os + " " + arch + ". Install Java " + major
                    + " yourself and choose it under \"Java executable\".");
        }

        Path managed = managedDir();
        Files.createDirectories(managed);
        Path archive = managed.resolve(".download-" + pkg.name());
        Path partial = managed.resolve(".partial-" + major);
        String folder = release != null ? "temurin-8u" + OLD_FORGE_LAST_JAVA8_UPDATE : "temurin-" + major;
        Path target = managed.resolve(folder + (pkg.jdk() ? "-jdk" : "-jre"));
        listener.status(release != null
                ? "Downloading Java 8u" + OLD_FORGE_LAST_JAVA8_UPDATE + " (" + pkg.size() / 1048576
                        + " MB). Forge for Minecraft 1.16 doesn't run on the newest Java 8."
                : "Downloading Java " + major + " (" + pkg.size() / 1048576 + " MB). Minecraft needs it and this PC has none.");
        try {
            Downloader.download(pkg.link(), archive, "SHA-256", pkg.checksum(), pkg.size(), listener::progress);
            listener.status("Unpacking Java " + major + "...");
            deleteTree(partial);
            Files.createDirectories(partial);
            if (pkg.name().endsWith(".zip")) {
                unzip(archive, partial);
            } else {
                untar(archive, partial);
            }
            if (!isUnderHome(partial)) {
                throw new IOException("The downloaded Java " + major + " didn't contain a java program.");
            }
            deleteTree(target);
            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            deleteTree(partial);
            throw e;
        } finally {
            Files.deleteIfExists(archive);
        }

        List<Path> homes = new ArrayList<>();
        scan(target, 5, homes);
        for (Path home : homes) {
            Optional<Installation> i = inspect(home, true);
            if (i.isPresent()) {
                return i.get();
            }
        }
        throw new IOException("Java " + major + " was unpacked, but Server Haven couldn't run it.");
    }

    private record Download(String name, String link, String checksum, long size, boolean jdk) {}

    /** Returns the download, or null if Adoptium has none for this platform */
    private static Download adoptiumPackage(int major, String image, String os, String arch, String releaseName)
            throws IOException {
        String url = releaseName == null
                ? ADOPTIUM_API + major + "/hotspot?architecture=" + arch + "&image_type=" + image + "&os=" + os + "&vendor=eclipse"
                : ADOPTIUM_RELEASE_API + releaseName + "?architecture=" + arch + "&image_type=" + image + "&os=" + os
                        + "&project=jdk";
        String body = MojangApi.getOrNull(url);
        if (body == null) {
            return null;
        }
        Object parsed;
        try {
            parsed = Json.parse(body);
        } catch (IllegalArgumentException e) {
            throw new IOException("Adoptium sent a response we couldn't read. " + e.getMessage(), e);
        }
        List<Object> binaries = new ArrayList<>();
        if (releaseName == null) {
            for (Object release : Json.asArray(parsed)) {
                binaries.add(Json.asObject(release).get("binary"));
            }
        } else {
            binaries.addAll(Json.asArray(Json.asObject(parsed).get("binaries")));
        }
        String wantedEnd = os.equals("windows") ? ".zip" : ".tar.gz";
        for (Object binary : binaries) {
            Map<String, Object> pack = Json.asObject(Json.asObject(binary).get("package"));
            String link = Json.asString(pack.get("link"));
            String name = Json.asString(pack.get("name"));
            String checksum = Json.asString(pack.get("checksum"));
            if (link != null && name != null && name.endsWith(wantedEnd)) {
                return new Download(name, link, checksum, Json.asLong(pack.get("size"), -1), image.equals("jdk"));
            }
        }
        return null;
    }

    private static void unzip(Path archive, Path into) throws IOException {
        Path root = into.toAbsolutePath().normalize();
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(Files.newInputStream(archive)))) {
            ZipEntry entry;
            byte[] buffer = new byte[64 * 1024];
            while ((entry = zip.getNextEntry()) != null) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Cancelled");
                }
                String name = stripFirstFolder(entry.getName());
                if (name.isEmpty()) {
                    continue;
                }
                Path out = root.resolve(name).normalize();
                if (!out.startsWith(root)) {
                    throw new IOException("The Java download contains a file outside its folder (" + entry.getName() + ").");
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(out);
                    continue;
                }
                Files.createDirectories(out.getParent());
                try (OutputStream os = Files.newOutputStream(out)) {
                    int n;
                    while ((n = zip.read(buffer)) != -1) {
                        os.write(buffer, 0, n);
                    }
                }
            }
        }
    }

    /** Unpacks a .tar.gz archive. */
    private static void untar(Path archive, Path into) throws IOException {
        Process p = new ProcessBuilder("tar", "-xzf", archive.toString(), "--strip-components=1", "-C", into.toString())
                .redirectErrorStream(true)
                .start();
        try {
            if (!p.waitFor(5, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new IOException("Unpacking Java took too long.");
            }
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Cancelled");
        }
        if (p.exitValue() != 0) {
            throw new IOException("Couldn't unpack the Java download (tar exit code " + p.exitValue() + ").");
        }
    }

    /** "jdk-17.0.2+8-jre/bin/java.exe" -> "bin/java.exe": the archive's top folder is dropped. */
    private static String stripFirstFolder(String entryName) {
        String name = entryName.replace('\\', '/');
        int slash = name.indexOf('/');
        return slash < 0 ? "" : name.substring(slash + 1);
    }

    private static boolean isUnderHome(Path dir) {
        List<Path> homes = new ArrayList<>();
        scan(dir, 5, homes);
        return !homes.isEmpty();
    }

    private record Root(Path dir, int depth) {}

    private static List<Root> roots() {
        List<Root> roots = new ArrayList<>();
        Path userHome = Path.of(System.getProperty("user.home"));
        roots.add(new Root(userHome.resolve(".jdks"), 4));
        roots.add(new Root(userHome.resolve(".gradle").resolve("jdks"), 3));
        roots.add(new Root(userHome.resolve(".sdkman").resolve("candidates").resolve("java"), 2));
        roots.add(new Root(userHome.resolve(".minecraft").resolve("runtime"), 5));
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            for (String env : new String[] {"ProgramFiles", "ProgramW6432", "ProgramFiles(x86)"}) {
                String pf = System.getenv(env);
                if (pf == null || pf.isBlank()) {
                    continue;
                }
                for (String vendor : new String[] {"Java", "Eclipse Adoptium", "Eclipse Foundation", "Microsoft", "Zulu",
                        "Amazon Corretto", "BellSoft", "Semeru", "AdoptOpenJDK", "OpenJDK"}) {
                    roots.add(new Root(Path.of(pf, vendor), 2));
                }
            }
            String local = System.getenv("LOCALAPPDATA");
            if (local != null && !local.isBlank()) {
                roots.add(new Root(Path.of(local, "Programs", "Eclipse Adoptium"), 2));
                roots.add(new Root(Path.of(local, "Packages", "Microsoft.4297127D64EC6_8wekyb3d8bbwe", "LocalCache",
                        "Local", "runtime"), 5));
            }
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.isBlank()) {
                roots.add(new Root(Path.of(appData, ".minecraft", "runtime"), 5));
            }
        } else if (os.contains("mac")) {
            roots.add(new Root(Path.of("/Library/Java/JavaVirtualMachines"), 3));
            roots.add(new Root(userHome.resolve("Library").resolve("Java").resolve("JavaVirtualMachines"), 3));
        } else {
            roots.add(new Root(Path.of("/usr/lib/jvm"), 2));
            roots.add(new Root(Path.of("/usr/java"), 2));
        }
        return roots;
    }

    private static List<Path> pathEntries() {
        List<Path> out = new ArrayList<>();
        String path = System.getenv("PATH");
        if (path != null) {
            for (String entry : path.split(java.io.File.pathSeparator)) {
                if (!entry.isBlank()) {
                    try {
                        out.add(Path.of(entry.strip().replace("\"", "")));
                    } catch (RuntimeException ignored) { }
                }
            }
        }
        return out;
    }

    /** Collects every directory under {@code root} (up to {@code depth} levels) that contains bin/java. */
    private static void scan(Path root, int depth, List<Path> out) {
        try {
            if (!Files.isDirectory(root)) {
                return;
            }
            if (Files.isRegularFile(root.resolve("bin").resolve(exeName("java")))) {
                out.add(root);
                return;
            }
            if (depth <= 0) {
                return;
            }
            try (DirectoryStream<Path> children = Files.newDirectoryStream(root, p -> Files.isDirectory(p))) {
                for (Path child : children) {
                    scan(child, depth - 1, out);
                }
            }
        } catch (IOException | SecurityException ignored) { }
    }

    /** Works out what the Java at {@code home} is: from its release file, or by asking it as a last resort. */
    private static Optional<Installation> inspect(Path home, boolean managed) {
        Path java = home.resolve("bin").resolve(exeName("java"));
        if (!Files.isRegularFile(java)) {
            return Optional.empty();
        }
        String version = versionFromReleaseFile(home);
        if (version == null) {
            version = versionFromRunning(java);
        }
        if (version == null) {
            return Optional.empty();
        }
        int major = majorOf(version);
        if (major <= 0) {
            return Optional.empty();
        }
        boolean jdk = Files.isRegularFile(home.resolve("bin").resolve(exeName("javac")));
        return Optional.of(new Installation(major, version, home, jdk, managed));
    }

    private static String versionFromReleaseFile(Path home) {
        Path release = home.resolve("release");
        if (!Files.isRegularFile(release)) {
            return null;
        }
        try {
            Matcher m = RELEASE_VERSION.matcher(Files.readString(release, StandardCharsets.ISO_8859_1));
            return m.find() ? m.group(1).strip() : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static String versionFromRunning(Path java) {
        try {
            Process p = new ProcessBuilder(java.toString(), "-version").redirectErrorStream(true).start();
            try {
                p.getOutputStream().close();
            } catch (IOException ignored) { }
            StringBuilder out = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.ISO_8859_1))) {
                String line;
                while ((line = r.readLine()) != null && out.length() < 4000) {
                    out.append(line).append('\n');
                }
            }
            if (!p.waitFor(10, TimeUnit.SECONDS)) {
                p.destroyForcibly();
            }
            Matcher m = VERSION_OUTPUT.matcher(out);
            return m.find() ? m.group(1) : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** "1.8.0_392" -> 8, "17.0.2" -> 17, "26" -> 26, "21-ea" -> 21; 0 if it isn't a version. */
    static int majorOf(String version) {
        Matcher m = Pattern.compile("^(\\d+)(?:\\.(\\d+))?").matcher(version.strip());
        if (!m.find()) {
            return 0;
        }
        int first = Integer.parseInt(m.group(1));
        if (first == 1 && m.group(2) != null) {
            return Integer.parseInt(m.group(2));
        }
        return first;
    }

    /** Numeric comparison of dotted versions such as 17.0.2 and 1.8.0_392. */
    static int compareVersions(String a, String b) {
        String[] x = a.split("[._+\\-]");
        String[] y = b.split("[._+\\-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length ? number(x[i]) : 0;
            long q = i < y.length ? number(y[i]) : 0;
            if (p != q) {
                return Long.compare(p, q);
            }
        }
        return 0;
    }

    private static long number(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static String exeName(String program) {
        return isWindows() ? program + ".exe" : program;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static String osName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("win") ? "windows" : os.contains("mac") ? "mac" : "linux";
    }

    private static String archName() throws IOException {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (arch.equals("amd64") || arch.equals("x86_64")) {
            return "x64";
        }
        if (arch.equals("aarch64") || arch.equals("arm64")) {
            return "aarch64";
        }
        throw new IOException("Server Haven can't download Java for a " + arch + " processor. Install Java yourself and "
                + "choose it under \"Java executable\".");
    }

    private static Path canonical(Path p) {
        try {
            return p.toRealPath();
        } catch (IOException | RuntimeException e) {
            return p.toAbsolutePath().normalize();
        }
    }

    private static boolean isUnder(Path path, Path dir) {
        return path.startsWith(canonical(dir));
    }

    private static void deleteTree(Path dir) {
        ServerSetup.deleteRecursively(dir);
    }
}
