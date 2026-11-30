package serverhaven.core;

import java.util.Locale;

/** The kinds of Minecraft server ServerHaven can set up. */
public enum ServerType {
    VANILLA("Vanilla", "Mojang's official server. No plugins or mods.",
            "The unmodified server from Mojang. Nothing to add, nothing to break.",
            true, false, null),
    SPIGOT("Spigot", "Plugin server, built on your PC (5-10 minutes).",
            "Runs Spigot's BuildTools, which downloads and compiles the server on this PC. "
                    + "Slow the first time, but it's the only official way to get Spigot. Plugins go in the plugins folder.",
            false, true, "plugins"),
    FORGE("Forge", "Mod loader. Its installer downloads libraries.",
            "Runs the Forge installer, which downloads the libraries it needs (a few minutes). Mods go in the mods folder.",
            false, true, "mods"),
    FABRIC("Fabric", "Lightweight mod loader (mods go in /mods).",
            "A small, fast mod loader. Needs the Fabric API mod for most Fabric mods. Mods go in the mods folder.",
            true, false, "mods"),
    NEOFORGE("NeoForge", "Modern Forge fork. Installer downloads libraries.",
            "Runs the NeoForge installer, which downloads the libraries it needs (a few minutes). Mods go in the mods folder.",
            false, true, "mods"),
    PAPER("Paper", "Fast plugin server (Spigot plugins work).",
            "A fast, well-maintained fork of Spigot. Runs Bukkit and Spigot plugins. Plugins go in the plugins folder.",
            true, false, "plugins");

    private final String displayName;
    private final String blurb;
    private final String description;
    private final boolean snapshots;
    private final boolean installer;
    private final String extrasFolder;

    ServerType(String displayName, String blurb, String description, boolean snapshots, boolean installer,
               String extrasFolder) {
        this.displayName = displayName;
        this.blurb = blurb;
        this.description = description;
        this.snapshots = snapshots;
        this.installer = installer;
        this.extrasFolder = extrasFolder;
    }

    public String displayName() {
        return displayName;
    }

    /** One short line shown under the selector. */
    public String blurb() {
        return blurb;
    }

    /** A longer explanation, for a tooltip. */
    public String description() {
        return description;
    }

    /** Whether snapshots / pre-releases are available for this type. */
    public boolean offersSnapshots() {
        return snapshots;
    }

    /** True if what we download is an installer that has to be run before the server can start. */
    public boolean needsInstall() {
        return installer;
    }

    /** Whether there is a list of the server software's own versions to choose from (vanilla has just one). */
    public boolean hasBuildList() {
        return this != VANILLA;
    }

    /** Whether the user can pick from that list. */
    public boolean canChooseBuild() {
        return this != VANILLA && this != SPIGOT;
    }

    /** What to call the thing being chosen, e.g. "Forge version". */
    public String buildLabel() {
        return switch (this) {
            case VANILLA -> "";
            case SPIGOT -> "Spigot build";
            case PAPER -> "Paper build";
            case FABRIC -> "Loader version";
            case FORGE -> "Forge version";
            case NEOFORGE -> "NeoForge version";
        };
    }

    /** "plugins" or "mods", or null for vanilla. */
    public String extrasFolder() {
        return extrasFolder;
    }

    /** "Plugins" or "Mods", the name of the tab that lists them, or null for vanilla. */
    public String extrasTitle() {
        return extrasFolder == null ? null : Character.toUpperCase(extrasFolder.charAt(0)) + extrasFolder.substring(1);
    }

    /**
     * Whether this server software can load and unload plugins while it runs (Spigot and Paper, with /reload). Mod
     * loaders only read their mods when they start.
     */
    public boolean reloadsPlugins() {
        return this == SPIGOT || this == PAPER;
    }

    /**
     * The console command that reloads the server: plugins and their settings on Spigot and Paper (which ask for
     * "confirm"), data packs and functions everywhere else.
     */
    public String reloadCommand() {
        return reloadsPlugins() ? "reload confirm" : "reload";
    }

    /** How long the first run may take. */
    public long firstRunTimeoutMs() {
        return this == VANILLA ? 180_000 : 420_000;
    }

    /** The name stored in serverhaven.properties. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Reads a stored name; anything unknown (or missing, for servers made before types existed) is vanilla. */
    public static ServerType fromId(String id) {
        if (id != null) {
            for (ServerType t : values()) {
                if (t.id().equalsIgnoreCase(id.strip())) {
                    return t;
                }
            }
        }
        return VANILLA;
    }

    @Override
    public String toString() {
        return displayName;
    }
}
