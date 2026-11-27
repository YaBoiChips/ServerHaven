package serverhaven.core;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The server.properties settings ServerHaven manages. */
public record ServerOptions(String motd, int maxPlayers, int viewDistance, int simulationDistance,
                            int spawnProtection, boolean allowFlight, boolean allowNether, boolean commandBlocks,
                            boolean whitelist, int port, GameMode gameMode, Difficulty difficulty, String levelName) {
    /** The mode new players start in. */
    public enum GameMode {
        SURVIVAL("Survival"), CREATIVE("Creative"), ADVENTURE("Adventure"), SPECTATOR("Spectator");

        private final String label;

        GameMode(String label) {
            this.label = label;
        }

        /** The name server.properties uses: "survival". */
        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** Understands both the names and the numbers old servers write (0 to 3). */
        public static GameMode parse(String value, GameMode fallback) {
            return (GameMode) parseEnum(values(), value, fallback);
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** How hard the world is. */
    public enum Difficulty {
        PEACEFUL("Peaceful"), EASY("Easy"), NORMAL("Normal"), HARD("Hard");

        private final String label;

        Difficulty(String label) {
            this.label = label;
        }

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Difficulty parse(String value, Difficulty fallback) {
            return (Difficulty) parseEnum(values(), value, fallback);
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public static final int MIN_SIMULATION_DISTANCE = 3;
    public static final int MAX_SIMULATION_DISTANCE = 32;
    public static final int MAX_SPAWN_PROTECTION = 1000;
    /** The lowest port a server can be given. */
    public static final int MIN_PORT = 25565;
    /** The highest port a server can be given. */
    public static final int MAX_PORT = 65535;
    public static final int DEFAULT_PORT = MIN_PORT;
    public static final String DEFAULT_LEVEL_NAME = "world";

    /** Folders a server keeps its own things in, which a world can't take the name of. */
    private static final Set<String> RESERVED_FOLDERS = Set.of(
            "libraries", "logs", "mods", "plugins", "config", "crash-reports", "versions", "cache", "resourcepacks",
            "defaultconfigs", "kubejs");
    private static final Set<String> RESERVED_NAMES = Set.of(
            "con", "prn", "aux", "nul",
            "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");
    private static final Pattern LEVEL_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9 _.\\-]{0,63}");
    private static final Pattern MINOR_VERSION = Pattern.compile("^1\\.(\\d+)");

    public static final ServerOptions DEFAULTS = new ServerOptions("A Minecraft Server", 20, 10, 10, 16, false, true,
            false, false, DEFAULT_PORT, GameMode.SURVIVAL, Difficulty.EASY, DEFAULT_LEVEL_NAME);

    /** The settings from before port, game mode, difficulty and world were managed: those four take their defaults. */
    public ServerOptions(String motd, int maxPlayers, int viewDistance, int simulationDistance, int spawnProtection,
                         boolean allowFlight, boolean allowNether, boolean commandBlocks, boolean whitelist) {
        this(motd, maxPlayers, viewDistance, simulationDistance, spawnProtection, allowFlight, allowNether,
                commandBlocks, whitelist, DEFAULT_PORT, GameMode.SURVIVAL, Difficulty.EASY, DEFAULT_LEVEL_NAME);
    }

    public static ServerOptions from(PropertiesFile props) {
        String motd = props.get("motd");
        String level = props.get("level-name");
        return new ServerOptions(
                motd == null ? DEFAULTS.motd : motd.replace("\r", "").replace("\n", "\\n"),
                intOr(props.get("max-players"), DEFAULTS.maxPlayers),
                intOr(props.get("view-distance"), DEFAULTS.viewDistance),
                intOr(props.get("simulation-distance"), DEFAULTS.simulationDistance),
                intOr(props.get("spawn-protection"), DEFAULTS.spawnProtection),
                boolOr(props.get("allow-flight"), DEFAULTS.allowFlight),
                boolOr(props.get("allow-nether"), DEFAULTS.allowNether),
                boolOr(props.get("enable-command-block"), DEFAULTS.commandBlocks),
                boolOr(props.get("white-list"), DEFAULTS.whitelist),
                portOr(props.get("server-port")),
                GameMode.parse(props.get("gamemode"), DEFAULTS.gameMode),
                Difficulty.parse(props.get("difficulty"), DEFAULTS.difficulty),
                level == null || level.isBlank() ? DEFAULT_LEVEL_NAME : level.strip());
    }

    /** Writes these settings into {@code props}. */
    public void applyTo(PropertiesFile props, String versionId) {
        props.set("motd", motd.replace("\\n", "\n"));
        props.set("max-players", Integer.toString(maxPlayers));
        props.set("view-distance", Integer.toString(viewDistance));
        props.set("simulation-distance", Integer.toString(simulationDistance));
        props.set("spawn-protection", Integer.toString(spawnProtection));
        props.set("allow-flight", Boolean.toString(allowFlight));
        props.set("allow-nether", Boolean.toString(allowNether));
        props.set("enable-command-block", Boolean.toString(commandBlocks));
        props.set("white-list", Boolean.toString(whitelist));
        props.set("enforce-whitelist", Boolean.toString(whitelist));
        props.set("server-port", Integer.toString(port));
        props.set("gamemode", usesNumbers(props.get("gamemode"), versionId)
                ? Integer.toString(gameMode.ordinal()) : gameMode.id());
        props.set("difficulty", usesNumbers(props.get("difficulty"), versionId)
                ? Integer.toString(difficulty.ordinal()) : difficulty.id());
        props.set("level-name", levelName == null || levelName.isBlank() ? DEFAULT_LEVEL_NAME : levelName.strip());
    }

    /** The same settings with only the whitelist switch changed. */
    public ServerOptions withWhitelist(boolean on) {
        return new ServerOptions(motd, maxPlayers, viewDistance, simulationDistance, spawnProtection, allowFlight,
                allowNether, commandBlocks, on, port, gameMode, difficulty, levelName);
    }

    /** Why {@code name} can't be a world's folder name, or null if it can. */
    public static String levelNameProblem(String name) {
        String n = name == null ? "" : name.strip();
        if (n.isEmpty()) {
            return "Give the world a folder name.";
        }
        if (!LEVEL_NAME.matcher(n).matches() || n.endsWith(".") || n.contains("..")) {
            return "A world folder name can use letters, numbers, spaces, '-', '_' and '.', "
                    + "starting with a letter or number, up to 64 characters.";
        }
        if (RESERVED_NAMES.contains(n.toLowerCase(Locale.ROOT))) {
            return "\"" + n + "\" is a reserved name on Windows. Pick another.";
        }
        if (RESERVED_FOLDERS.contains(n.toLowerCase(Locale.ROOT))) {
            return "\"" + n + "\" is a folder the server uses for something else. Pick another name.";
        }
        return null;
    }

    /** Whether Minecraft {@code versionId} has a simulation distance setting. */
    public static boolean supportsSimulationDistance(String versionId) {
        if (versionId == null || !versionId.startsWith("1.")) {
            return true;
        }
        int end = 2;
        while (end < versionId.length() && Character.isDigit(versionId.charAt(end))) {
            end++;
        }
        if (end == 2) {
            return true;
        }
        return Integer.parseInt(versionId.substring(2, end)) >= 18;
    }

    /** Whether game mode and difficulty are written as numbers rather than names. */
    private static boolean usesNumbers(String existing, String versionId) {
        if (existing != null && !existing.isBlank()) {
            return existing.strip().matches("\\d+");
        }
        Matcher m = MINOR_VERSION.matcher(versionId == null ? "" : versionId);
        return m.find() && Integer.parseInt(m.group(1)) < 14;
    }

    private static Enum<?> parseEnum(Enum<?>[] values, String value, Enum<?> fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String v = value.strip();
        for (Enum<?> e : values) {
            if (e.name().equalsIgnoreCase(v)) {
                return e;
            }
        }
        if (v.matches("\\d")) {
            int n = Integer.parseInt(v);
            if (n < values.length) {
                return values[n];
            }
        }
        return fallback;
    }

    private static int portOr(String s) {
        int p = intOr(s, DEFAULT_PORT);
        return p >= 1 && p <= 65535 ? p : DEFAULT_PORT;
    }

    private static int intOr(String s, int fallback) {
        try {
            return s == null ? fallback : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** Reads a boolean setting, keeping the default for a missing or unreadable value. */
    private static boolean boolOr(String s, boolean fallback) {
        return s == null ? fallback : "true".equalsIgnoreCase(s.trim());
    }
}
