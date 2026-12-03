package serverhaven.core;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The mods a new server is to have when it is started for the first time: a modpack, mods picked on Modrinth and jar
 * files from this PC, in any mix. {@link ServerSetup} installs them before that first start, so the world is made with
 * them. A pack goes in first, then the files, then the picked mods with whatever they require; something that is
 * already there by then isn't put in a second time, because a mod loader won't start with two of the same mod.
 */
public record StartingMods(Modpack.Pack pack, List<Modrinth.Project> mods, List<Path> files) {
    public static final StartingMods NONE = new StartingMods(null, List.of(), List.of());

    public StartingMods {
        mods = List.copyOf(mods);
        files = List.copyOf(files);
    }

    /**
     * How it went. {@code installed} counts the mods and files that were put in, {@code configFiles} the pack's settings
     * files. Anything in {@code manual} or {@code failed} was asked for and is not in the server.
     */
    public record Report(int installed, int configFiles, List<String> clientOnly, List<String> alreadyThere,
                         List<ModInstaller.Manual> manual, Map<String, String> failed) {
        public boolean complete() {
            return manual.isEmpty() && failed.isEmpty();
        }

        /** How many of the things that were asked for are missing. */
        public int missing() {
            return manual.size() + failed.size();
        }

        /** Nothing could be done at all, for the reason given. */
        public static Report nothing(String why) {
            return new Report(0, 0, List.of(), List.of(), List.of(), Map.of("The mods", why));
        }

        public String summary() {
            return "Installed " + installed + (installed == 1 ? " mod or file" : " mods and files")
                    + (configFiles > 0 ? ", " + configFiles + (configFiles == 1 ? " settings file" : " settings files") : "")
                    + (missing() > 0 ? "; " + missing() + (missing() == 1 ? " is missing" : " are missing") : "");
        }
    }

    public boolean isEmpty() {
        return pack == null && mods.isEmpty() && files.isEmpty();
    }

    /**
     * Why these can't go into a new server of this type and Minecraft version, or null if they can. A null version (not
     * chosen yet) is not checked.
     */
    public String problemFor(ServerType type, String mcVersion) {
        if (isEmpty()) {
            return null;
        }
        if (!Modrinth.supports(type)) {
            return "Mods need a Forge, Fabric or NeoForge server.";
        }
        if (pack == null) {
            return null;
        }
        if (pack.loader() == null) {
            return "This modpack needs " + pack.loaderName() + ", which Server Haven can't run.";
        }
        if (pack.loader() != type) {
            return "This modpack is for " + pack.loaderName() + ", not " + type.displayName() + ".";
        }
        if (mcVersion != null && !pack.minecraft().isEmpty() && !pack.minecraft().equals(mcVersion)) {
            return "This modpack is for Minecraft " + pack.minecraft() + ", not " + mcVersion + ".";
        }
        return null;
    }

    /** Fails if the pack's file or one of the jar files has gone since it was chosen. */
    public void checkFiles() throws IOException {
        if (pack != null && !Files.isRegularFile(pack.file())) {
            throw new IOException("The modpack file " + pack.file() + " isn't there any more.");
        }
        for (Path file : files) {
            if (!Files.isRegularFile(file)) {
                throw new IOException("The mod file " + file + " isn't there any more.");
            }
        }
    }

    /**
     * Puts everything into the server's mods folder. What can't be installed is listed in the report instead of stopping
     * the rest; the only reason to give up is being cancelled.
     */
    public Report install(ServerProfile profile, ServerManager.Progress progress) throws IOException {
        Tally tally = new Tally();
        Path folder = ModFolder.folderOf(profile);
        if (folder == null || !Modrinth.supports(profile.type())) {
            throw new IOException("Mods need a Forge, Fabric or NeoForge server.");
        }
        Files.createDirectories(folder);
        double packShare = pack == null ? 0 : mods.isEmpty() ? 0.98 : 0.8;
        if (pack != null) {
            installPack(profile, scaled(progress, 0, packShare), tally);
        }
        checkCancelled();
        installFiles(folder, tally);
        if (!mods.isEmpty()) {
            installPicked(profile, folder, scaled(progress, packShare, 1), tally);
        }
        return new Report(tally.installed, tally.configFiles, tally.clientOnly, tally.alreadyThere, tally.manual, tally.failed);
    }

    private static final class Tally {
        int installed;
        int configFiles;
        final List<String> clientOnly = new ArrayList<>();
        final List<String> alreadyThere = new ArrayList<>();
        final List<ModInstaller.Manual> manual = new ArrayList<>();
        final Map<String, String> failed = new LinkedHashMap<>();
    }

    private void installPack(ServerProfile profile, ServerManager.Progress progress, Tally tally) throws IOException {
        try {
            Modpack.Pack ready = Modpack.resolve(pack);
            Modpack.Result r = Modpack.install(ready, profile, new Modpack.Options(false), progress);
            tally.installed += r.mods();
            tally.configFiles += r.configFiles();
            tally.clientOnly.addAll(r.clientOnly());
            tally.manual.addAll(r.manual());
            tally.failed.putAll(r.failed());
        } catch (InterruptedIOException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            tally.failed.put(pack.describe(), message(e));
        }
    }

    private void installFiles(Path folder, Tally tally) throws IOException {
        Set<String> ids = modIds(folder);
        for (Path file : files) {
            String name = file.getFileName().toString();
            try {
                if (!ModFolder.isJarName(name)) {
                    tally.failed.put(name, "It isn't a .jar file.");
                    continue;
                }
                if (ModInfo.isClientOnly(file)) {
                    tally.clientOnly.add(name);
                    continue;
                }
                String id = ModInfo.read(file).id().toLowerCase(Locale.ROOT);
                if (Files.exists(folder.resolve(name)) || !id.isEmpty() && ids.contains(id)) {
                    tally.alreadyThere.add(name);
                    continue;
                }
                Files.copy(file, folder.resolve(name));
                ids.add(id);
                tally.installed++;
            } catch (IOException e) {
                tally.failed.put(name, "It couldn't be copied: " + message(e));
            }
        }
    }

    private void installPicked(ServerProfile profile, Path folder, ServerManager.Progress progress, Tally tally) throws IOException {
        String loader = Modrinth.loaderName(profile.type());
        InstalledIndex index = InstalledIndex.load(profile.dir());
        Map<String, ModInstaller.Download> wanted = new LinkedHashMap<>();
        for (Modrinth.Project project : mods) {
            checkCancelled();
            if (index.findProject("modrinth", project.id()) != null) {
                tally.alreadyThere.add(project.title());
                continue;
            }
            report(progress, "Looking up " + project.title() + "...", -1);
            try {
                Modrinth.Version version = Modrinth.newest(project.id(), loader, profile.version());
                if (version == null) {
                    tally.failed.put(project.title(), "Modrinth has no version for " + profile.type().displayName() + " "
                            + profile.version() + ".");
                    continue;
                }
                ModInstaller.Plan plan = ModInstaller.planModrinth(new Modrinth.Candidate(project, version), profile, index);
                for (ModInstaller.Download d : plan.downloads()) {
                    if (d.dependency()) {
                        wanted.putIfAbsent(d.projectId(), d);
                    } else {
                        wanted.put(d.projectId(), d);
                    }
                }
                if (!plan.notes().isEmpty()) {
                    tally.failed.put("Something " + project.title() + " needs", String.join(" ", plan.notes()));
                }
            } catch (InterruptedIOException e) {
                throw e;
            } catch (IOException e) {
                tally.failed.put(project.title(), message(e));
            }
        }
        checkCancelled();

        List<ModInstaller.Download> downloads = new ArrayList<>();
        for (ModInstaller.Download d : wanted.values()) {
            if (d.fileName() != null && Files.exists(folder.resolve(d.fileName()))) {
                tally.alreadyThere.add(d.title());
            } else {
                downloads.add(d);
            }
        }
        if (downloads.isEmpty()) {
            return;
        }

        Set<String> idsBefore = modIds(folder);
        Set<String> jarsBefore = new HashSet<>();
        for (ModFolder.Entry e : ModFolder.scan(folder)) {
            jarsBefore.add(e.fileName());
        }
        ModInstaller.Outcome outcome = ModInstaller.install(downloads, profile, progress);
        tally.installed += outcome.installed().size();
        tally.clientOnly.addAll(outcome.clientOnly());
        tally.manual.addAll(outcome.manual());
        tally.failed.putAll(outcome.failed());

        // A pack or a file from this PC can hold the same mod under another file name, which only shows once it is here.
        InstalledIndex after = InstalledIndex.load(profile.dir());
        boolean changed = false;
        for (ModFolder.Entry e : ModFolder.scan(folder)) {
            String id = e.info().id().toLowerCase(Locale.ROOT);
            if (jarsBefore.contains(e.fileName()) || id.isEmpty() || !idsBefore.contains(id)) {
                continue;
            }
            InstalledIndex.Item item = after.get(e.fileName());
            Files.delete(folder.resolve(e.fileName()));
            after.remove(e.fileName());
            changed = true;
            tally.installed--;
            tally.alreadyThere.add(item == null ? e.title() : item.title());
        }
        if (changed) {
            after.save();
        }
    }

    private static Set<String> modIds(Path folder) throws IOException {
        Set<String> ids = new HashSet<>();
        for (ModFolder.Entry e : ModFolder.scan(folder)) {
            if (!e.info().id().isEmpty()) {
                ids.add(e.info().id().toLowerCase(Locale.ROOT));
            }
        }
        return ids;
    }

    private static ServerManager.Progress scaled(ServerManager.Progress progress, double from, double to) {
        return (text, fraction) -> report(progress, text, fraction < 0 ? -1 : from + (to - from) * fraction);
    }

    private static void report(ServerManager.Progress progress, String text, double fraction) {
        if (progress != null) {
            progress.update(text, fraction);
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Cancelled.");
        }
    }

    private static String message(Exception e) {
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }
}
