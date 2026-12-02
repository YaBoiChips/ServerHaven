package serverhaven.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Turns a downloaded installer into a server that can start: runs the Forge / NeoForge installer or Spigot's
 * BuildTools, then works out which command launches the result.
 */
public final class ServerInstaller {
    /** What the downloaded installer is saved as inside the server folder until it has been run. */
    public static final String INSTALLER_NAME = "installer.jar";

    private static final long LOADER_INSTALL_TIMEOUT_MS = 30 * 60_000L;
    private static final long BUILD_TOOLS_TIMEOUT_MS = 60 * 60_000L;
    private static final String BUILD_DIR = ".buildtools";
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[;\\d]*[A-Za-z]");

    private ServerInstaller() {}

    /** Installs the server in the profile's folder. */
    public static String install(ServerSources.Kind kind, ServerProfile profile, Path installer, Consumer<String> output)
            throws IOException, InterruptedException {
        return install(kind, profile, installer, output, "");
    }

    /**
     * Installs the server in the profile's folder. {@code loaderVersion} is the Forge or NeoForge version being installed
     * (like "52.0.31"): a folder that has had an older one installed holds the launch files of both, and this says which
     * to use. Blank when there is only one.
     */
    public static String install(ServerSources.Kind kind, ServerProfile profile, Path installer, Consumer<String> output,
                                 String loaderVersion) throws IOException, InterruptedException {
        return switch (kind) {
            case JAR -> ServerProfile.DEFAULT_LAUNCH;
            case FORGE_INSTALLER -> installLoader("Forge", profile, installer, output, loaderVersion);
            case NEOFORGE_INSTALLER -> installLoader("NeoForge", profile, installer, output, loaderVersion);
            case BUILD_TOOLS -> buildSpigot(profile, installer, output);
        };
    }

    private static String installLoader(String name, ServerProfile profile, Path installer, Consumer<String> output, String hint)
            throws IOException, InterruptedException {
        Path dir = profile.dir();
        output.accept("Running the " + name + " installer. It downloads libraries, so this takes a few minutes.");
        int exit = run(List.of(profile.javaExecutable(), "-jar", installer.toString(), "--installServer"),
                dir, output, LOADER_INSTALL_TIMEOUT_MS);
        if (exit != 0) {
            throw new IOException("The " + name + " installer failed (exit code " + exit + "). The log shows why; "
                    + "a wrong Java version is the usual cause.");
        }
        String launch = detectLoaderLaunch(dir, name, hint);
        Files.deleteIfExists(installer);
        Files.deleteIfExists(dir.resolve(INSTALLER_NAME + ".log"));
        return launch;
    }

    /** Finds how an installed Forge or NeoForge starts. */
    static String detectLoaderLaunch(Path dir, String name) throws IOException {
        return detectLoaderLaunch(dir, name, "");
    }

    /** As above; when the folder holds more than one install, {@code hint} (a loader version) picks the one to start. */
    static String detectLoaderLaunch(Path dir, String name, String hint) throws IOException {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        String preferred = windows ? "win_args.txt" : "unix_args.txt";
        String other = windows ? "unix_args.txt" : "win_args.txt";

        Path libraries = dir.resolve("libraries");
        if (Files.isDirectory(libraries)) {
            Optional<Path> argFile = findArgumentFile(libraries, preferred, hint);
            if (argFile.isEmpty()) {
                argFile = findArgumentFile(libraries, other, hint);
            }
            if (argFile.isPresent()) {
                String relative = dir.relativize(argFile.get()).toString().replace('\\', '/');
                boolean jvmArgs = Files.isRegularFile(dir.resolve("user_jvm_args.txt"));
                return (jvmArgs ? "@user_jvm_args.txt " : "") + "@" + relative;
            }
        }

        try (Stream<Path> files = Files.list(dir)) {
            List<String> jars = new ArrayList<>(files
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith("forge-") && n.endsWith(".jar") && !n.contains("installer"))
                    .sorted(Comparator.comparing((String n) -> !hint.isBlank() && !n.contains(hint))
                            .thenComparing((String n) -> n.contains("universal") || n.contains("shim")).thenComparing(n -> n))
                    .toList());
            if (!jars.isEmpty()) {
                return "-jar " + jars.get(0);
            }
        }
        throw new IOException("The " + name + " installer finished, but Server Haven couldn't find how to start what it installed.");
    }

    private static Optional<Path> findArgumentFile(Path libraries, String fileName, String hint) throws IOException {
        try (Stream<Path> files = Files.walk(libraries, 8)) {
            return files.filter(p -> p.getFileName().toString().equals(fileName))
                    .sorted(Comparator.comparing((Path p) -> !matchesVersion(libraries.relativize(p), hint))
                            .thenComparing((Path p) -> !isLoaderLibrary(libraries.relativize(p)))
                            .thenComparing(p -> p.toString().length()))
                    .findFirst();
        }
    }

    /** Whether a library path names {@code version} as a whole folder name or as the end of one ("1.21.1-52.0.31"). */
    private static boolean matchesVersion(Path relative, String version) {
        if (version == null || version.isBlank()) {
            return false;
        }
        String path = "/" + relative.toString().replace('\\', '/');
        return path.contains("/" + version + "/") || path.contains("-" + version + "/");
    }

    private static boolean isLoaderLibrary(Path relative) {
        String path = relative.toString().replace('\\', '/');
        return path.startsWith("net/minecraftforge/") || path.startsWith("net/neoforged/");
    }

    private static String buildSpigot(ServerProfile profile, Path buildTools, Consumer<String> output)
            throws IOException, InterruptedException {
        Path dir = profile.dir();
        Path work = dir.resolve(BUILD_DIR);
        Files.createDirectories(work);
        Files.move(buildTools, work.resolve("BuildTools.jar"), StandardCopyOption.REPLACE_EXISTING);

        String version = profile.version();
        output.accept("Building Spigot " + version + " with BuildTools. This downloads and compiles Minecraft's "
                + "code, so expect 5-10 minutes the first time.");
        int exit = run(List.of(profile.javaExecutable(), "-jar", "BuildTools.jar", "--rev", version,
                "--output-dir", dir.toString()), work, output, BUILD_TOOLS_TIMEOUT_MS);
        if (exit != 0) {
            throw new IOException("BuildTools failed (exit code " + exit + "). The log shows why; a Java version "
                    + "BuildTools doesn't support for Minecraft " + version + " is the usual cause.");
        }

        Path built = dir.resolve("spigot-" + version + ".jar");
        if (!Files.isRegularFile(built)) {
            throw new IOException("BuildTools finished, but spigot-" + version + ".jar wasn't created.");
        }
        Files.move(built, profile.jarPath(), StandardCopyOption.REPLACE_EXISTING);
        ServerSetup.deleteRecursively(work);
        return ServerProfile.DEFAULT_LAUNCH;
    }

    /** Runs a command, passing each line it prints to {@code output}, until it exits. */
    static int run(List<String> command, Path cwd, Consumer<String> output, long timeoutMs)
            throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command)
                .directory(cwd.toFile())
                .redirectErrorStream(true)
                .start();
        try {
            process.getOutputStream().close();
        } catch (IOException ignored) { }

        Thread pump = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), outputCharset()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    line = ANSI.matcher(line).replaceAll("").stripTrailing();
                    if (!line.isBlank()) {
                        output.accept(line);
                    }
                }
            } catch (IOException ignored) { }
        }, "installer-output");
        pump.setDaemon(true);
        pump.start();

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        try {
            while (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                if (System.nanoTime() > deadline) {
                    killTree(process);
                    throw new IOException("The installer ran for more than " + timeoutMs / 60_000 + " minutes, so it was stopped.");
                }
            }
        } catch (InterruptedException e) {
            killTree(process);
            throw e;
        }
        pump.join(3_000);
        return process.exitValue();
    }

    private static void killTree(Process process) {
        List<ProcessHandle> children = process.descendants().toList();
        children.forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try {
            process.waitFor(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Charset outputCharset() {
        try {
            return Charset.forName(System.getProperty("native.encoding", Charset.defaultCharset().name()));
        } catch (RuntimeException e) {
            return Charset.defaultCharset();
        }
    }
}
