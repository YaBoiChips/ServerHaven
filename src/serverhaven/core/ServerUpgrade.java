package serverhaven.core;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Moves a server to a newer Minecraft version (or to the newest build of the version it is on): works out what the
 * mods, plugins and data packs would do on that version ({@link AddonCheck}), and then, when asked, backs up the worlds,
 * installs the new server software, updates the add-ons that have a version for it, and turns off the ones that don't.
 *
 * <p>Nothing about the server changes until {@link #apply}; before that {@link #prepare} only looks things up. The
 * server's settings are written only once the new software is in place, so a failed upgrade leaves the server as it was.
 */
public final class ServerUpgrade {
    /** Where the download for a Minecraft version comes from. A seam for tests; normally {@link ServerSources}. */
    public interface Software {
        ServerSources.Source resolve(ServerType type, McVersion version, String build) throws IOException;
    }

    public static volatile Software software = ServerSources::resolve;

    /** Where the old server.jar is kept when a new one replaces it. */
    public static final String OLD_SERVER_FOLDER = "old-server";

    /** What an upgrade would do: the server as it is now, where it would go, and what each add-on would do. */
    public record Plan(ServerProfile profile, McVersion target, String buildId, ServerSources.Source source, AddonCheck.Report addons) {
        public boolean sameVersion() {
            return target.id().equals(profile.version());
        }

        /** Whether the server software itself changes: another Minecraft version, or another build of the same one. */
        public boolean softwareChanges() {
            return !sameVersion() || !source.build().equals(profile.build());
        }
    }

    /**
     * What the user chose. {@code skipUpdates} are the keys ({@link AddonCheck.Item#key}) of add-ons that could be updated
     * but are to be left as they are, and {@code turnOff} those of add-ons that can't be updated and are to be turned off.
     * {@code backupDir} is where the zip of the worlds goes, or null for no backup.
     */
    public record Options(Path backupDir, Set<String> skipUpdates, Set<String> turnOff) {}

    public record Result(String from, String to, boolean softwareChanged, Path backup, Path savedJar, String java,
                         ModInstaller.Outcome addons, ModInstaller.Outcome dataPacks, List<String> turnedOff,
                         Map<String, String> notTurnedOff) {}

    private ServerUpgrade() {}

    /**
     * The versions a server of {@code type} on {@code currentId} could move to: those newer than it, newest first.
     * {@code supported} is every version the type can run, newest first ({@link ServerSources#versions}).
     */
    public static List<McVersion> newerVersions(ServerType type, String currentId, List<McVersion> supported, boolean snapshots) {
        int at = -1;
        for (int i = 0; i < supported.size(); i++) {
            if (supported.get(i).id().equals(currentId)) {
                at = i;
                break;
            }
        }
        List<McVersion> newer = at < 0 ? supported : supported.subList(0, at);
        List<McVersion> out = new ArrayList<>();
        for (McVersion v : newer) {
            if (v.isRelease() || snapshots && type.offersSnapshots()) {
                out.add(v);
            }
        }
        return out;
    }

    /** Looks up the download for the target and what every add-on would do there. Changes nothing. */
    public static Plan prepare(ServerProfile profile, McVersion target, String buildId, ServerManager.Progress progress)
            throws IOException {
        report(progress, "Looking up " + profile.type().displayName() + " for Minecraft " + target.id() + "...", -1);
        ServerSources.Source source = software.resolve(profile.type(), target, buildId);
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Cancelled.");
        }
        AddonCheck.Report addons = AddonCheck.check(profile, target.id(), progress);
        return new Plan(profile.copy(), target, buildId, source, addons);
    }

    // --- doing it -------------------------------------------------------------------------------------------

    /** Carries out the plan on a stopped server. */
    public static Result apply(ServerInstance server, Plan plan, Options options, ServerManager.Progress progress)
            throws IOException {
        if (server.state() != ServerInstance.State.STOPPED) {
            throw new IOException("Stop \"" + server.name() + "\" before updating it.");
        }
        ServerProfile live = server.profile();
        if (!live.version().equals(plan.profile().version()) || !live.type().equals(plan.profile().type())) {
            throw new IOException("The server changed since it was checked. Check it again.");
        }
        Path dir = live.dir();
        String from = live.version();
        String to = plan.target().id();

        // 1. A copy of the worlds, because Minecraft can't open a world in an older version once a newer one has changed it.
        Path backup = null;
        if (options.backupDir() != null && plan.softwareChanges() && !plan.sameVersion()) {
            List<String> worlds = Worlds.ofServer(dir.toAbsolutePath().normalize(), live.levelName());
            if (!worlds.isEmpty()) {
                Files.createDirectories(options.backupDir());
                report(progress, "Saving a copy of the world...", 0);
                backup = Worlds.zip(dir, worlds, Worlds.archiveFile(options.backupDir(), live.name() + "-before-" + to),
                        fraction -> report(progress, "Saving a copy of the world...", fraction * 0.2));
                if (Thread.currentThread().isInterrupted()) {
                    Files.deleteIfExists(backup);
                    throw new InterruptedIOException("Cancelled.");
                }
            }
        }

        // 2. The new server software, on a Java it runs on. The settings are written only when this has worked.
        boolean softwareChanged = plan.softwareChanges();
        Path savedJar = null;
        String java = "unchanged";
        if (softwareChanged) {
            ServerProfile next = live.copy();
            next.setVersion(to);
            next.setBuild(plan.source().build());
            java = chooseJava(next, plan.source(), progress);
            savedJar = installSoftware(next, plan, progress);
            live.setVersion(next.version());
            live.setBuild(next.build());
            live.setLaunch(next.launch());
            live.setJavaMajor(next.javaMajor());
            live.setJavaPath(next.javaPath());
            live.save();
        }

        // 3. The add-ons that have a version for it, and what to do with the ones that don't.
        report(progress, "Updating mods, plugins and data packs...", 0.7);
        List<ModInstaller.Download> jars = new ArrayList<>();
        List<ModInstaller.Download> packs = new ArrayList<>();
        List<AddonCheck.Item> jarItems = new ArrayList<>();
        List<AddonCheck.Item> packItems = new ArrayList<>();
        Set<String> queued = new java.util.HashSet<>();
        for (AddonCheck.Item item : plan.addons().withStatus(AddonCheck.Status.UPDATE)) {
            if (options.skipUpdates().contains(item.key())) {
                continue;
            }
            boolean pack = item.kind() == AddonCheck.Kind.DATA_PACK;
            List<ModInstaller.Download> into = pack ? packs : jars;
            (pack ? packItems : jarItems).add(item);
            into.add(item.download());
            for (ModInstaller.Download need : item.needs()) {
                if (queued.add(item.kind() + "|" + need.source() + "|" + need.projectId())) {
                    into.add(need);
                }
            }
        }
        // A file that was put in the folder by hand isn't in Server Haven's list. It is written in first, as the older file of
        // the project, so that the installer moves it away instead of leaving it next to its replacement.
        if (!jarItems.isEmpty()) {
            recordOlderFiles(InstalledIndex.load(dir), jarItems);
        }
        if (!packItems.isEmpty()) {
            recordOlderFiles(InstalledIndex.loadDataPacks(dir), packItems);
        }
        ModInstaller.Outcome jarOutcome = jars.isEmpty() ? empty() : ModInstaller.install(jars, live, (m, f) -> report(progress, m, 0.7 + 0.2 * Math.max(0, f)));
        ModInstaller.Outcome packOutcome = packs.isEmpty() ? empty() : ModInstaller.installDataPacks(packs, live, (m, f) -> report(progress, m, 0.9 + 0.05 * Math.max(0, f)));

        List<String> turnedOff = new ArrayList<>();
        Map<String, String> notTurnedOff = new LinkedHashMap<>();
        if (!plan.sameVersion()) {
            report(progress, "Turning off what can't be updated...", 0.95);
            for (AddonCheck.Item item : plan.addons().cannotUpdate()) {
                if (!options.turnOff().contains(item.key())) {
                    continue;
                }
                try {
                    if (item.kind() == AddonCheck.Kind.DATA_PACK) {
                        DataPacks.setEnabled(DataPacks.folderOf(live), item.fileName(), false);
                    } else {
                        ModFolder.setEnabled(ModFolder.folderOf(live), item.fileName(), false);
                    }
                    turnedOff.add(item.title());
                } catch (IOException e) {
                    notTurnedOff.put(item.title(), e.getMessage());
                }
            }
        }
        report(progress, "Done.", 1);
        return new Result(from, to, softwareChanged, backup, savedJar, java, jarOutcome, packOutcome, turnedOff, notTurnedOff);
    }

    private static void recordOlderFiles(InstalledIndex index, List<AddonCheck.Item> updating) throws IOException {
        boolean changed = false;
        for (AddonCheck.Item item : updating) {
            ModInstaller.Download d = item.download();
            if (index.findProject(d.source(), d.projectId()) == null) {
                index.put(item.fileName(), new InstalledIndex.Item(d.source(), d.projectId(), "", item.title()));
                changed = true;
            }
        }
        if (changed) {
            index.save();
        }
    }

    private static ModInstaller.Outcome empty() {
        return new ModInstaller.Outcome(List.of(), List.of(), List.of(), List.of(), Map.of());
    }

    /**
     * Keeps the Java the server has if it suits the new version, else finds or downloads one that does. Records the choice
     * in {@code next}.
     */
    private static String chooseJava(ServerProfile next, ServerSources.Source source, ServerManager.Progress progress) throws IOException {
        ServerType type = next.type();
        int target = JavaRuntimes.target(source.javaMajor());
        int maxUpdate = JavaRuntimes.maxUpdate(type, next.version());
        next.setJavaMajor(source.javaMajor());

        Optional<JavaRuntimes.Installation> current = JavaRuntimes.inspectExecutable(next.javaExecutable());
        if (current.isPresent() && current.get().major() >= target && JavaRuntimes.accepts(type, target, current.get().major())
                && !JavaRuntimes.exceedsLimit(current.get(), maxUpdate)) {
            return "Java " + current.get().version() + " (kept)";
        }
        report(progress, "Setting up Java " + target + "...", 0.2);
        JavaRuntimes.Installation java = JavaRuntimes.ensure(type, source.javaMajor(), maxUpdate, new JavaRuntimes.Listener() {
            @Override
            public void status(String detail) {
                report(progress, detail, 0.2);
            }

            @Override
            public void progress(long done, long total) {
                report(progress, "Downloading Java " + target + "...", total > 0 ? 0.2 + 0.1 * done / total : 0.2);
            }
        });
        boolean own = java.home().equals(Path.of(System.getProperty("java.home")));
        next.setJavaPath(own ? "" : java.executable().toString());
        return "Java " + java.version() + (java.managed() ? " (installed by Server Haven)" : own ? " (Server Haven's own)" : " (found on this PC)");
    }

    /**
     * Downloads and installs the new server software in the folder. The old server.jar is copied to {@code old-server}
     * first (the path of the copy is returned, or null if there was none), and put back if anything fails.
     */
    private static Path installSoftware(ServerProfile next, Plan plan, ServerManager.Progress progress) throws IOException {
        ServerSources.Source source = plan.source();
        Path dir = next.dir();
        Path jar = next.jarPath();
        Path saved = null;
        if (Files.isRegularFile(jar)) {
            Path old = dir.resolve(OLD_SERVER_FOLDER);
            Files.createDirectories(old);
            String name = "server-" + plan.profile().version() + ".jar";
            saved = old.resolve(name);
            for (int i = 1; Files.exists(saved); i++) {
                saved = old.resolve(i + "-" + name);
            }
            Files.copy(jar, saved);
        }
        boolean installer = source.kind() != ServerSources.Kind.JAR;
        Path download = installer ? dir.resolve(ServerInstaller.INSTALLER_NAME) : dir.resolve(ServerProfile.JAR_NAME + ".new");
        try {
            String what = switch (source.kind()) {
                case JAR -> "server.jar";
                case BUILD_TOOLS -> "BuildTools";
                case FORGE_INSTALLER, NEOFORGE_INSTALLER -> "the installer";
            };
            report(progress, "Downloading " + what + "...", 0.3);
            Downloader.download(source.url(), download, source.hashAlgorithm(), source.hash(), source.size(),
                    (done, total) -> report(progress, "Downloading " + what + "...", total > 0 ? 0.3 + 0.1 * done / total : 0.3));
            if (installer) {
                report(progress, next.type() == ServerType.SPIGOT ? "Building Spigot. This takes several minutes..."
                        : "Running the installer. This takes a few minutes...", 0.4);
                String hint = source.build().startsWith("version ") ? source.build().substring("version ".length()).strip() : "";
                next.setLaunch(ServerInstaller.install(source.kind(), next, download, line -> report(progress, line, 0.4), hint));
            } else {
                Files.move(download, jar, StandardCopyOption.REPLACE_EXISTING);
                next.setLaunch(ServerProfile.DEFAULT_LAUNCH);
            }
        } catch (InterruptedException e) {
            putBack(saved, jar, download);
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Cancelled.");
        } catch (IOException | RuntimeException e) {
            putBack(saved, jar, download);
            throw e;
        }
        return saved;
    }

    private static void putBack(Path saved, Path jar, Path download) {
        try {
            Files.deleteIfExists(download);
            if (saved != null) {
                Files.copy(saved, jar, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) { }
    }

    private static void report(ServerManager.Progress progress, String message, double fraction) {
        if (progress != null) {
            progress.update(message, fraction);
        }
    }
}
