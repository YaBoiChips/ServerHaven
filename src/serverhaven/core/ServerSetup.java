package serverhaven.core;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Builds a new server end to end: create the folder, make sure the right Java for that Minecraft version is available
 * (downloading one if the PC has none), download the server (for Forge, NeoForge and Spigot an installer that is then
 * run to produce it), run it once so it generates its files, apply the chosen settings, put in the modpack or mods that
 * were asked for, get the EULA accepted, then run it for real.
 */
public final class ServerSetup {
    /** Where the download for a server comes from. A seam for tests; normally {@link ServerSources}. */
    public static volatile ServerUpgrade.Software software = ServerSources::resolve;

    public enum Step {
        CREATE("Create the server folder"),
        /** Finds the Java this Minecraft version needs on the PC, or downloads it. */
        JAVA("Set up Java"),
        DOWNLOAD("Download server.jar"),
        /** Only for types that need it: running an installer, or building the server. */
        INSTALL("Install the server"),
        GENERATE("Run once to generate files"),
        CONFIGURE("Apply your settings"),
        /** Only when a modpack or mods were asked for. They go in before the server's first real start. */
        MODS("Install your mods"),
        EULA("Accept the Minecraft EULA"),
        LAUNCH("Start the server");

        private final String label;

        Step(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        /** The title of this step for a given kind of server. */
        public String label(ServerType type) {
            return switch (this) {
                case DOWNLOAD -> switch (type) {
                    case FORGE, NEOFORGE -> "Download the installer";
                    case SPIGOT -> "Download BuildTools";
                    default -> label;
                };
                case INSTALL -> switch (type) {
                    case FORGE -> "Install Forge";
                    case NEOFORGE -> "Install NeoForge";
                    case SPIGOT -> "Build Spigot";
                    default -> label;
                };
                default -> label;
            };
        }
    }

    public enum Status { PENDING, RUNNING, DONE, FAILED, SKIPPED }

    /** Progress callbacks. */
    public interface Ui {
        void stepChanged(Step step, Status status, String detail);

        void downloadProgress(long done, long total);

        /** The server process exists now, so the UI can start showing its output. */
        void instanceCreated(ServerInstance instance);

        /** Blocks until the user answers the EULA prompt. */
        boolean askEula() throws InterruptedException;

        /** A line printed by an installer or by BuildTools while it runs. */
        default void output(String line) {}

        /**
         * Called just before the server is started for real, so the UI can warn about something that is likely to make
         * it fail (such as its port being taken).
         */
        default boolean confirmStart(ServerInstance instance) throws InterruptedException {
            return true;
        }

        /** How far a long step that reports it (installing mods) has got; {@code fraction} is -1 when unknown. */
        default void stepProgress(Step step, String detail, double fraction) {}

        /**
         * Some of the mods that were asked for aren't in the server. Whether to start it anyway: its world would then
         * be made without them, so the answer is no unless someone says yes.
         */
        default boolean confirmMissingMods(ServerInstance instance, StartingMods.Report report) throws InterruptedException {
            return false;
        }
    }

    public record Request(
            Path dir,
            McVersion version,
            ServerType type,
            String build,
            ServerOptions options,
            int ramMb,
            String javaPath,
            List<String> whitelist,
            String resourcePack,
            String packAddress,
            BufferedImage icon,
            StartingMods mods) {
        public Request {
            mods = mods == null ? StartingMods.NONE : mods;
        }

        /** Without a modpack or mods. */
        public Request(Path dir, McVersion version, ServerType type, String build, ServerOptions options, int ramMb,
                       String javaPath, List<String> whitelist, String resourcePack, String packAddress, BufferedImage icon) {
            this(dir, version, type, build, options, ramMb, javaPath, whitelist, resourcePack, packAddress, icon, StartingMods.NONE);
        }

        /** Without an icon. */
        public Request(Path dir, McVersion version, ServerType type, String build, ServerOptions options, int ramMb,
                       String javaPath, List<String> whitelist, String resourcePack, String packAddress) {
            this(dir, version, type, build, options, ramMb, javaPath, whitelist, resourcePack, packAddress, null);
        }

        /** Without a resource pack. */
        public Request(Path dir, McVersion version, ServerType type, String build, ServerOptions options, int ramMb,
                       String javaPath, List<String> whitelist) {
            this(dir, version, type, build, options, ramMb, javaPath, whitelist, "", "");
        }

        /** A vanilla server on ServerHaven's own Java. */
        public Request(Path dir, McVersion version, ServerOptions options, int ramMb, List<String> whitelist) {
            this(dir, version, ServerType.VANILLA, "", options, ramMb, "", whitelist);
        }
    }

    /** {@code mods} is what happened to the mods that were asked for, or null if none were. */
    public record Result(ServerInstance instance, boolean launched, boolean eulaDeclined, boolean heldForMods,
                         StartingMods.Report mods) {
        public Result(ServerInstance instance, boolean launched) {
            this(instance, launched, !launched, false, null);
        }
    }

    private ServerSetup() {}

    public static Result run(Request req, Ui ui) throws IOException, InterruptedException {
        ServerInstance instance = null;
        boolean discardOnFailure = true;
        Step step = Step.CREATE;
        ServerType type = req.type();
        try {
            ui.stepChanged(step, Status.RUNNING, req.dir().toString());
            if (Files.exists(req.dir())) {
                throw new IOException("The folder " + req.dir() + " already exists.");
            }
            // Better to find out now than after the server has been downloaded and installed.
            String modsProblem = req.mods().problemFor(type, req.version().id());
            if (modsProblem != null) {
                throw new IOException(modsProblem);
            }
            req.mods().checkFiles();
            Files.createDirectories(req.dir());
            ServerProfile profile = new ServerProfile(req.dir(), req.version().id(), req.ramMb(), 8, req.javaPath());
            profile.setType(type);
            profile.save();
            ui.stepChanged(step, Status.DONE, req.dir().toString());

            step = Step.JAVA;
            ui.stepChanged(step, Status.RUNNING,
                    "Looking up " + type.displayName() + " for Minecraft " + req.version().id() + "...");
            ServerSources.Source source = software.resolve(type, req.version(), req.build());
            profile.setJavaMajor(source.javaMajor());
            profile.setBuild(source.build());
            String javaDetail = chooseJava(req, profile, source, ui);
            profile.save();
            ui.stepChanged(step, Status.DONE, javaDetail);

            step = Step.DOWNLOAD;
            Path downloaded = type.needsInstall() ? req.dir().resolve(ServerInstaller.INSTALLER_NAME) : profile.jarPath();
            ui.stepChanged(step, Status.RUNNING, "Downloading " + describeDownload(source.kind()) + "...");
            Downloader.download(source.url(), downloaded, source.hashAlgorithm(), source.hash(), source.size(),
                    ui::downloadProgress);
            ui.stepChanged(step, Status.DONE,
                    (source.hash() == null ? "Downloaded " : "Verified ") + formatMb(Files.size(downloaded)));

            if (type.needsInstall()) {
                step = Step.INSTALL;
                ui.stepChanged(step, Status.RUNNING, type == ServerType.SPIGOT
                        ? "Compiling Spigot. This takes several minutes..."
                        : "Running the installer. This takes a few minutes...");
                profile.setLaunch(ServerInstaller.install(source.kind(), profile, downloaded, ui::output));
                profile.save();
                ui.stepChanged(step, Status.DONE, "Ready to start");
            }

            step = Step.GENERATE;
            ui.stepChanged(step, Status.RUNNING, type == ServerType.VANILLA
                    ? "Running the server once..."
                    : "Running the server once. It may download Minecraft first...");
            instance = new ServerInstance(profile);
            ui.instanceCreated(instance);
            instance.start(Math.min(req.ramMb(), 1024));
            if (!instance.awaitState(ServerInstance.State.STOPPED, type.firstRunTimeoutMs())) {
                instance.note("The first run didn't exit on its own; stopping it.");
                instance.stop();
                if (!instance.awaitState(ServerInstance.State.STOPPED, 30_000)) {
                    instance.kill();
                    instance.awaitState(ServerInstance.State.STOPPED, 10_000);
                }
            }
            if (!Files.isRegularFile(profile.propertiesPath())) {
                if (!Files.isRegularFile(req.dir().resolve("eula.txt"))) {
                    throw new IOException("The server exited before it got as far as writing its files, so it didn't "
                            + "start. The log shows why; the Java version is the usual cause (it ran on "
                            + describeJava(profile) + ").");
                }
                instance.note("This server only writes server.properties after the EULA is accepted, "
                        + "so Server Haven creates it now.");
                PropertiesFile.empty().save(profile.propertiesPath());
                ui.stepChanged(step, Status.DONE, "eula.txt created (server.properties follows from your settings)");
            } else {
                ui.stepChanged(step, Status.DONE, "server.properties and eula.txt created");
            }

            step = Step.CONFIGURE;
            ui.stepChanged(step, Status.RUNNING, "Editing server.properties...");
            PropertiesFile props = PropertiesFile.load(profile.propertiesPath());
            req.options().applyTo(props, req.version().id());
            props.save(profile.propertiesPath());
            profile.setResourcePack(req.resourcePack());
            profile.setPackAddress(req.packAddress());
            profile.save();
            if (req.icon() != null) {
                ServerIcon.write(req.dir(), req.icon());
                instance.refreshIcon();
            }

            List<String> unresolved = new ArrayList<>();
            if (req.options().whitelist() && !req.whitelist().isEmpty()) {
                ui.stepChanged(step, Status.RUNNING, "Looking up whitelisted players...");
                unresolved = writeWhitelist(profile, req.whitelist(), instance);
            }
            ui.stepChanged(step, Status.DONE, describe(req));

            StartingMods.Report mods = null;
            if (!req.mods().isEmpty()) {
                step = Step.MODS;
                ui.stepChanged(step, Status.RUNNING, "Installing...");
                mods = installMods(req, profile, ui);
                note(instance, mods);
                // The pack may carry an icon of its own; the one the user chose wins.
                if (req.icon() != null) {
                    ServerIcon.write(req.dir(), req.icon());
                }
                instance.refreshIcon();
                ui.stepChanged(step, mods.complete() ? Status.DONE : Status.FAILED, mods.summary());
            }
            // From here on the server is worth keeping. Until now, cancelling or failing deletes it.
            discardOnFailure = false;

            step = Step.EULA;
            ui.stepChanged(step, Status.RUNNING, "Waiting for your answer...");
            if (!ui.askEula()) {
                ui.stepChanged(step, Status.FAILED, "Declined");
                ui.stepChanged(Step.LAUNCH, Status.SKIPPED, "Needs the EULA");
                instance.note("EULA declined. The server is set up but can't start until you accept it.");
                return new Result(instance, false, true, false, mods);
            }
            Eula.accept(req.dir());
            ui.stepChanged(step, Status.DONE, "eula=true");

            step = Step.LAUNCH;
            ui.stepChanged(step, Status.RUNNING, "Starting with " + req.ramMb() + " MB...");
            if (mods != null && !mods.complete() && !ui.confirmMissingMods(instance, mods)) {
                ui.stepChanged(step, Status.SKIPPED, "Waiting for the missing mods");
                instance.note("The server wasn't started, so you can add what's missing first. Press Start when it's ready.");
                return new Result(instance, false, false, true, mods);
            }
            if (!ui.confirmStart(instance)) {
                ui.stepChanged(step, Status.SKIPPED, "Not started");
                instance.note("The server is set up but wasn't started. Press Start on its page when it's ready.");
                return new Result(instance, false, false, false, mods);
            }
            instance.start(req.ramMb());
            ui.stepChanged(step, Status.DONE, "Server process started");

            if (!unresolved.isEmpty()) {
                addToWhitelistWhenReady(instance, unresolved);
            }
            return new Result(instance, true, false, false, mods);
        } catch (InterruptedIOException e) {
            discardPartialServer(instance, req.dir(), discardOnFailure);
            throw new InterruptedException("Setup cancelled");
        } catch (InterruptedException e) {
            discardPartialServer(instance, req.dir(), discardOnFailure);
            throw e;
        } catch (IOException | RuntimeException e) {
            ui.stepChanged(step, Status.FAILED, e.getMessage());
            discardPartialServer(instance, req.dir(), discardOnFailure);
            throw e;
        }
    }

    /** Installs the pack and mods. Only being cancelled stops the setup; anything else is part of the report. */
    private static StartingMods.Report installMods(Request req, ServerProfile profile, Ui ui)
            throws IOException, InterruptedException {
        Modpack.Pack pack = req.mods().pack();
        String warning = pack == null ? null : Modpack.warningFor(pack, profile);
        if (warning != null) {
            ui.output("Note: " + warning);
        }
        StartingMods.Report report;
        try {
            report = req.mods().install(profile, (text, fraction) -> ui.stepProgress(Step.MODS, text, fraction));
        } catch (InterruptedIOException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            report = StartingMods.Report.nothing(e.getMessage() == null ? e.toString() : e.getMessage());
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Setup cancelled");
        }
        return report;
    }

    /** Writes what happened to the mods into the server's console, where it stays after the setup page is gone. */
    private static void note(ServerInstance instance, StartingMods.Report mods) {
        instance.note(mods.summary() + ", before the first start.");
        if (!mods.clientOnly().isEmpty()) {
            instance.note("Left out, because only the game client uses " + (mods.clientOnly().size() == 1 ? "it" : "them")
                    + ": " + String.join(", ", mods.clientOnly()));
        }
        if (!mods.alreadyThere().isEmpty()) {
            instance.note("Already there, so not put in twice: " + String.join(", ", mods.alreadyThere()));
        }
        mods.failed().forEach((title, why) -> instance.note("Couldn't install " + title + ": " + why));
        for (ModInstaller.Manual m : mods.manual()) {
            // A pack doesn't always say where a file it can't download comes from.
            instance.note("Download " + m.title() + " yourself and put it in the mods folder"
                    + (m.page() == null || m.page().isBlank() ? "." : ": " + m.page()));
        }
    }

    /** Decides which Java the server runs on and records it in the profile. */
    private static String chooseJava(Request req, ServerProfile profile, ServerSources.Source source, Ui ui)
            throws IOException {
        ServerType type = req.type();
        int target = JavaRuntimes.target(source.javaMajor());
        int maxUpdate = JavaRuntimes.maxUpdate(type, req.version().id());
        String game = type.displayName() + " " + req.version().id();

        if (!req.javaPath().isBlank()) {
            JavaRuntimes.Installation chosen = JavaRuntimes.inspectExecutable(req.javaPath()).orElseThrow(() ->
                    new IOException("Server Haven couldn't tell which Java version " + req.javaPath() + " is. "
                            + "Choose a java executable, or clear the field and Server Haven picks the right one."));
            if (chosen.major() < target) {
                throw new IOException(game + " needs Java " + target + " or newer, but the Java you chose is version "
                        + chosen.major() + ". Choose another, or clear the field and Server Haven picks the right one.");
            }
            if (!JavaRuntimes.accepts(type, target, chosen.major())) {
                ui.output("Warning: " + game + " is built for Java " + target + ", and the Java you chose is version "
                        + chosen.major() + ". If the server won't start, clear the Java field so Server Haven can pick the right one.");
            } else if (JavaRuntimes.exceedsLimit(chosen, maxUpdate)) {
                ui.output("Warning: " + game + " is known to fail on Java 8 updates newer than 8u" + maxUpdate
                        + ", and the Java you chose is " + chosen.version() + ". If the server won't start, clear the Java field "
                        + "so Server Haven can download one that works.");
            }
            profile.setJavaPath(req.javaPath());
            return "Using the Java you chose (" + chosen.version() + ")";
        }

        JavaRuntimes.Installation java = JavaRuntimes.ensure(type, source.javaMajor(), maxUpdate, new JavaRuntimes.Listener() {
            @Override
            public void status(String detail) {
                ui.stepChanged(Step.JAVA, Status.RUNNING, detail);
            }

            @Override
            public void progress(long done, long total) {
                ui.downloadProgress(done, total);
            }
        });
        ui.output(game + " runs on Java " + target + ". Using " + java.describe() + ".");
        boolean own = java.home().equals(Path.of(System.getProperty("java.home")));
        profile.setJavaPath(own ? "" : java.executable().toString());
        return "Java " + java.version() + (java.managed() ? " (installed by Server Haven)" : own ? " (Server Haven's own)" : " (found on this PC)");
    }

    /** Writes whitelist.json for the names we can look up now. */
    private static List<String> writeWhitelist(ServerProfile profile, List<String> names, ServerInstance log)
            throws IOException {
        boolean online = Whitelist.isOnlineMode(profile.propertiesPath());
        List<Whitelist.Entry> entries = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        for (String name : names) {
            try {
                Optional<Whitelist.Entry> entry = Whitelist.resolve(name, online);
                if (entry.isPresent()) {
                    entries.add(entry.get());
                    log.note("Whitelisted " + entry.get().name());
                } else {
                    log.note("No Minecraft account named \"" + name + "\" - skipped.");
                }
            } catch (InterruptedIOException e) {
                throw e;
            } catch (IOException e) {
                log.note("Couldn't look up \"" + name + "\" (" + e.getMessage() + "). Will ask the server to add it.");
                unresolved.add(name);
            }
        }
        Whitelist.write(profile.dir(), entries);
        return unresolved;
    }

    private static void addToWhitelistWhenReady(ServerInstance instance, List<String> names) {
        Thread t = new Thread(() -> {
            try {
                if (instance.awaitState(ServerInstance.State.RUNNING, 300_000)) {
                    for (String name : names) {
                        instance.sendCommand("whitelist add " + name);
                    }
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, "whitelist-" + instance.name());
        t.setDaemon(true);
        t.start();
    }

    /** Stops any process we started and, if asked, deletes the half-built server folder. */
    private static void discardPartialServer(ServerInstance instance, Path dir, boolean deleteFolder) {
        boolean wasInterrupted = Thread.interrupted();
        try {
            if (instance != null && instance.isActive()) {
                instance.kill();
                instance.awaitState(ServerInstance.State.STOPPED, 15_000);
            }
        } catch (InterruptedException ignored) { }
        if (deleteFolder) {
            deleteRecursively(dir);
        }
        if (wasInterrupted) {
            Thread.currentThread().interrupt();
        }
    }

    static void deleteRecursively(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                    Files.deleteIfExists(d);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) { }
    }

    private static String describeJava(ServerProfile profile) {
        return JavaRuntimes.inspectExecutable(profile.javaExecutable())
                .map(i -> "Java " + i.version())
                .orElse("the Java at " + profile.javaExecutable());
    }

    private static String describe(Request req) {
        ServerOptions o = req.options();
        return "view distance " + o.viewDistance() + ", " + o.maxPlayers() + " players"
                + (o.whitelist() ? ", whitelist on" : "");
    }

    private static String describeDownload(ServerSources.Kind kind) {
        return switch (kind) {
            case JAR -> "server.jar";
            case BUILD_TOOLS -> "BuildTools";
            case FORGE_INSTALLER, NEOFORGE_INSTALLER -> "the installer";
        };
    }

    private static String formatMb(long bytes) {
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
