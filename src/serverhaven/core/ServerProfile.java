package serverhaven.core;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** ServerHaven's own per-server settings, stored next to the server in serverhaven.properties. */
public final class ServerProfile {
    public static final String META_FILE = "serverhaven.properties";
    public static final String JAR_NAME = "server.jar";
    /** The launch arguments used unless an installer worked out something else. */
    public static final String DEFAULT_LAUNCH = "-jar " + JAR_NAME;

    private final Path dir;
    private String version;
    private int ramMb;
    private int javaMajor;
    private String javaPath;
    private ServerType type = ServerType.VANILLA;
    private String build = "";
    private String launch = DEFAULT_LAUNCH;
    private String resourcePack = "";
    private String packAddress = "";
    private volatile AutoRestart autoRestart = AutoRestart.OFF;

    public ServerProfile(Path dir, String version, int ramMb, int javaMajor, String javaPath) {
        this.dir = dir;
        this.version = version;
        this.ramMb = ramMb;
        this.javaMajor = javaMajor;
        this.javaPath = javaPath == null ? "" : javaPath;
    }

    public static boolean isServerDir(Path dir) {
        return Files.isRegularFile(dir.resolve(META_FILE));
    }

    /** Loads a server's profile from its settings file. */
    public static ServerProfile load(Path dir) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(dir.resolve(META_FILE), StandardCharsets.UTF_8)) {
            p.load(r);
        }
        ServerProfile profile = new ServerProfile(
                dir,
                p.getProperty("version", "unknown"),
                intOr(p.getProperty("ramMb"), 2048),
                intOr(p.getProperty("javaMajor"), 8),
                p.getProperty("javaPath", ""));
        profile.type = ServerType.fromId(p.getProperty("type"));
        profile.build = p.getProperty("build", "");
        String launch = p.getProperty("launch", "").strip();
        profile.launch = launch.isEmpty() ? DEFAULT_LAUNCH : launch;
        profile.resourcePack = p.getProperty("resourcePack", "").strip();
        profile.packAddress = p.getProperty("packAddress", "").strip();
        profile.autoRestart = AutoRestart.parse(p.getProperty("autoRestart"), p.getProperty("autoRestartEvery"));
        return profile;
    }

    public void save() throws IOException {
        Properties p = new Properties();
        p.setProperty("version", version);
        p.setProperty("type", type.id());
        p.setProperty("build", build);
        p.setProperty("launch", launch);
        p.setProperty("ramMb", Integer.toString(ramMb));
        p.setProperty("javaMajor", Integer.toString(javaMajor));
        p.setProperty("javaPath", javaPath);
        p.setProperty("resourcePack", resourcePack);
        p.setProperty("packAddress", packAddress);
        p.setProperty("autoRestart", Boolean.toString(autoRestart.enabled()));
        p.setProperty("autoRestartEvery", autoRestart.everyText());
        try (Writer w = Files.newBufferedWriter(dir.resolve(META_FILE), StandardCharsets.UTF_8)) {
            p.store(w, "Server Haven server settings");
        }
    }

    public Path dir() {
        return dir;
    }

    public String name() {
        return dir.getFileName().toString();
    }

    public Path jarPath() {
        return dir.resolve(JAR_NAME);
    }

    public Path propertiesPath() {
        return dir.resolve("server.properties");
    }

    /** The Minecraft version. */
    public String version() {
        return version;
    }

    /** Moves the server to another Minecraft version (see {@link ServerUpgrade}). */
    public void setVersion(String version) {
        this.version = version;
    }

    /** The name of the world folder, from {@code level-name} in server.properties ("world" when there is none). */
    public String levelName() {
        try {
            if (Files.isRegularFile(propertiesPath())) {
                return ServerOptions.from(PropertiesFile.load(propertiesPath())).levelName();
            }
        } catch (IOException | RuntimeException ignored) { }
        return ServerOptions.DEFAULT_LEVEL_NAME;
    }

    /** A copy of these settings that can be changed without touching this one (nothing is saved until {@link #save}). */
    public ServerProfile copy() {
        ServerProfile c = new ServerProfile(dir, version, ramMb, javaMajor, javaPath);
        c.type = type;
        c.build = build;
        c.launch = launch;
        c.resourcePack = resourcePack;
        c.packAddress = packAddress;
        c.autoRestart = autoRestart;
        return c;
    }

    public ServerType type() {
        return type;
    }

    public void setType(ServerType type) {
        this.type = type;
    }

    /** "Paper 1.21.4", "Vanilla 1.21.4": how the server is named in lists. */
    public String typeAndVersion() {
        return type.displayName() + " " + version;
    }

    /** A note on the exact build, like "build 232" or "loader 0.20.1". */
    public String build() {
        return build;
    }

    public void setBuild(String build) {
        this.build = build == null ? "" : build;
    }

    /**
     * The arguments that go between the memory options and {@code nogui}, space separated: {@code -jar server.jar} for
     * most servers, or {@code @user_jvm_args.txt @libraries/.../win_args.txt} for modern Forge and NeoForge.
     */
    public String launch() {
        return launch;
    }

    public void setLaunch(String launch) {
        this.launch = launch == null || launch.isBlank() ? DEFAULT_LAUNCH : launch.strip();
    }

    public List<String> launchArguments() {
        return new ArrayList<>(List.of(launch.split("\\s+")));
    }

    /** The file the launch arguments run (the jar, or the last argument file), relative to the server folder. */
    public String launchTarget() {
        String target = JAR_NAME;
        List<String> args = launchArguments();
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("-jar") && i + 1 < args.size()) {
                target = args.get(i + 1);
            } else if (a.startsWith("@")) {
                target = a.substring(1);
            }
        }
        return target;
    }

    public int ramMb() {
        return ramMb;
    }

    public void setRamMb(int ramMb) {
        this.ramMb = ramMb;
    }

    /** The Java version this Minecraft version needs at minimum. */
    public int javaMajor() {
        return javaMajor;
    }

    public void setJavaMajor(int javaMajor) {
        this.javaMajor = javaMajor;
    }

    /** A custom java executable, or blank to use the one ServerHaven runs on. */
    public String javaPath() {
        return javaPath;
    }

    public void setJavaPath(String javaPath) {
        this.javaPath = javaPath == null ? "" : javaPath.strip();
    }

    /** A folder or zip file on this PC that is the server's resource pack, or blank for none. */
    public String resourcePack() {
        return resourcePack;
    }

    public void setResourcePack(String resourcePack) {
        this.resourcePack = resourcePack == null ? "" : resourcePack.strip();
    }

    /**
     * The host (and optionally port) players download the resource pack from, or blank for this PC's network address.
     */
    public String packAddress() {
        return packAddress;
    }

    public void setPackAddress(String packAddress) {
        this.packAddress = packAddress == null ? "" : packAddress.strip();
    }

    /** Whether, and when, the server starts itself again. */
    public AutoRestart autoRestart() {
        return autoRestart;
    }

    public void setAutoRestart(AutoRestart autoRestart) {
        this.autoRestart = autoRestart == null ? AutoRestart.OFF : autoRestart;
    }

    public String javaExecutable() {
        if (!javaPath.isBlank()) {
            return javaPath;
        }
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        return Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString();
    }

    private static int intOr(String s, int fallback) {
        try {
            return s == null ? fallback : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
