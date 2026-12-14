package serverhaven.core;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

/** Finds the servers under the servers folder and remembers where that folder is. */
public final class ServerManager {
    private static final Path HOME = Path.of(System.getProperty("user.home"), "ServerHaven");
    private static final Path CONFIG = HOME.resolve("config.properties");
    private static final Set<String> RESERVED_NAMES = Set.of(
            "con", "prn", "aux", "nul",
            "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

    /** Kept in the servers folder, so each folder has its own order. One server name per line. */
    private static final String ORDER_FILE = "serverhaven-order.txt";

    private final List<ServerInstance> servers = new CopyOnWriteArrayList<>();
    private final List<Runnable> changeListeners = new CopyOnWriteArrayList<>();
    /** The order the user dragged the server list into; empty if they never have. */
    private volatile List<String> savedOrder = List.of();
    /** Servers still being set up, by lower-case name, with the port each one is going to use. */
    private final Map<String, Integer> planned = new ConcurrentHashMap<>();
    private Path rootDir;

    public ServerManager() {
        this.rootDir = loadRootDir();
        reload();
    }

    public Path rootDir() {
        return rootDir;
    }

    public List<ServerInstance> servers() {
        return List.copyOf(servers);
    }

    /**
     * Sets a name and port aside for a server that is about to be set up, so that a second setup started while the
     * first is still running can't take the same folder or port.
     */
    public void plan(String serverName, int port) {
        planned.put(key(serverName), port);
    }

    /** Releases what {@link #plan} set aside, once the server exists or the setup is over. */
    public void unplan(String serverName) {
        planned.remove(key(serverName));
    }

    private static String key(String serverName) {
        return serverName.strip().toLowerCase(Locale.ROOT);
    }

    /** The lowest port from 25565 up that none of the servers is set to use, for a new server to start with. */
    public int suggestPort() {
        Set<Integer> used = new java.util.HashSet<>(planned.values());
        for (ServerInstance s : servers) {
            used.add(s.configuredPort());
        }
        int port = ServerOptions.DEFAULT_PORT;
        while (used.contains(port) && port < ServerOptions.MAX_PORT) {
            port++;
        }
        return port;
    }

    public void addChangeListener(Runnable listener) {
        changeListeners.add(listener);
    }

    /** Tells the listeners (the server list) that something about a server changed, such as its version. */
    public void touch() {
        fireChanged();
    }

    public boolean anyActive() {
        return servers.stream().anyMatch(ServerInstance::isActive);
    }

    /** Re-reads the servers folder, keeping the instances (and running processes) we already have. */
    public final void reload() {
        Map<Path, ServerInstance> known = new HashMap<>();
        for (ServerInstance s : servers) {
            known.put(s.profile().dir(), s);
        }
        List<ServerInstance> found = new ArrayList<>();
        if (Files.isDirectory(rootDir)) {
            try (Stream<Path> dirs = Files.list(rootDir)) {
                dirs.filter(Files::isDirectory)
                        .filter(ServerProfile::isServerDir)
                        .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                        .forEach(dir -> {
                            ServerInstance existing = known.get(dir);
                            if (existing != null) {
                                found.add(existing);
                                return;
                            }
                            try {
                                found.add(new ServerInstance(ServerProfile.load(dir)));
                            } catch (IOException ignored) { }
                        });
            } catch (IOException ignored) { }
        }
        servers.clear();
        servers.addAll(found);
        savedOrder = loadOrder();
        fireChanged();
    }

    /**
     * How to sort server names for the list: in the order the user dragged them into, with any name that isn't part of
     * that (a newer server) after them, alphabetically. All alphabetical if they never dragged.
     */
    public Comparator<String> listOrder() {
        Map<String, Integer> place = new HashMap<>();
        for (String name : savedOrder) {
            place.putIfAbsent(key(name), place.size());
        }
        return Comparator.<String>comparingInt(name -> place.getOrDefault(key(name), Integer.MAX_VALUE))
                .thenComparing(ServerManager::key);
    }

    /** Remembers the order of the list. It is kept until Server Haven closes even if it can't be written to disk. */
    public void saveListOrder(List<String> names) throws IOException {
        savedOrder = List.copyOf(names);
        Files.createDirectories(rootDir);
        Files.write(rootDir.resolve(ORDER_FILE), savedOrder, StandardCharsets.UTF_8);
    }

    private List<String> loadOrder() {
        Path file = rootDir.resolve(ORDER_FILE);
        if (Files.isRegularFile(file)) {
            try {
                return Files.readAllLines(file, StandardCharsets.UTF_8).stream().filter(line -> !line.isBlank()).toList();
            } catch (IOException ignored) { }
        }
        return List.of();
    }

    /** Takes a deleted server out of the order, so a new one with the same name doesn't take over its place. */
    private void forgetPlace(String serverName) {
        List<String> rest = savedOrder.stream().filter(name -> !key(name).equals(key(serverName))).toList();
        if (rest.size() < savedOrder.size()) {
            try {
                saveListOrder(rest);
            } catch (IOException ignored) { }
        }
    }

    public void setRootDir(Path newRoot) throws IOException {
        Files.createDirectories(newRoot);
        Files.createDirectories(HOME);
        Properties p = new Properties();
        p.setProperty("serversDir", newRoot.toAbsolutePath().toString());
        try (Writer w = Files.newBufferedWriter(CONFIG, StandardCharsets.UTF_8)) {
            p.store(w, "Server Haven settings");
        }
        rootDir = newRoot.toAbsolutePath();
        reload();
    }

    /** Adds a freshly created server to the list. */
    public void add(ServerInstance instance) {
        if (!servers.contains(instance)) {
            servers.add(instance);
            servers.sort(Comparator.comparing(s -> s.name().toLowerCase(Locale.ROOT)));
            fireChanged();
        }
    }

    /** How far a long job has got: a line to show, and 0 to 1 (or -1 when there's no way to tell). */
    public interface Progress {
        void update(String message, double fraction);
    }

    /** Where the zip of a deleted server's world goes unless the user picks another folder. */
    public Path defaultArchiveDir() {
        return HOME.resolve("saved-worlds");
    }

    /** The world folders of {@code server} that would be kept, by name. */
    public List<String> worldsOf(ServerInstance server) {
        return Worlds.ofServer(server.profile().dir().toAbsolutePath().normalize(), levelNameOf(server.profile()));
    }

    /** Returns why {@code server} can't be deleted right now, or null if it can */
    public String deleteProblem(ServerInstance server) {
        if (server.state() != ServerInstance.State.STOPPED) {
            return "Stop \"" + server.name() + "\" before deleting it.";
        }
        Path dir = server.profile().dir().toAbsolutePath().normalize();
        if (!rootDir.toAbsolutePath().normalize().equals(dir.getParent())) {
            return "\"" + server.name() + "\" isn't in the servers folder, so Server Haven won't delete it.\n" + dir;
        }
        if (!ServerProfile.isServerDir(dir)) {
            return "\"" + dir + "\" doesn't look like a Server Haven server any more, so it won't be deleted.";
        }
        return null;
    }

    /** Deletes a stopped server: its whole folder, worlds included. */
    public Path delete(ServerInstance server, Path archiveDir, Progress progress) throws IOException {
        String problem = deleteProblem(server);
        if (problem != null) {
            throw new IOException(problem);
        }
        Path dir = server.profile().dir().toAbsolutePath().normalize();
        Path zip = null;
        if (archiveDir != null) {
            Path target = archiveDir.toAbsolutePath().normalize();
            if (target.startsWith(dir)) {
                throw new IOException("The zip can't be saved inside the server's own folder, because that is being deleted.\n"
                        + "Pick another folder.");
            }
            List<String> worlds = worldsOf(server);
            if (!worlds.isEmpty()) {
                Files.createDirectories(target);
                zip = Worlds.zip(dir, worlds, Worlds.archiveFile(target, server.name()),
                        fraction -> report(progress, "Zipping the world...", fraction));
                if (Thread.currentThread().isInterrupted()) {
                    Files.deleteIfExists(zip);
                    throw new InterruptedIOException("Cancelled.");
                }
            }
        }
        report(progress, "Deleting the server's files...", -1);
        List<String> left = FileTrees.delete(dir, dir.resolve(ServerProfile.META_FILE));
        if (!left.isEmpty()) {
            StringBuilder message = new StringBuilder("Couldn't delete everything in the server's folder. These are still there:");
            left.stream().limit(5).forEach(line -> message.append("\n  ").append(line));
            if (left.size() > 5) {
                message.append("\n  ...and ").append(left.size() - 5).append(" more");
            }
            message.append("\n\nClose whatever is using them and delete the server again.");
            if (zip != null) {
                message.append("\nYour world was saved to ").append(zip).append('.');
            }
            throw new IOException(message.toString());
        }
        servers.remove(server);
        forgetPlace(server.name());
        fireChanged();
        return zip;
    }

    private static void report(Progress progress, String message, double fraction) {
        if (progress != null) {
            progress.update(message, fraction);
        }
    }

    private static String levelNameOf(ServerProfile profile) {
        try {
            if (Files.isRegularFile(profile.propertiesPath())) {
                return ServerOptions.from(PropertiesFile.load(profile.propertiesPath())).levelName();
            }
        } catch (IOException ignored) { }
        return ServerOptions.DEFAULT_LEVEL_NAME;
    }

    public Path dirFor(String serverName) {
        return rootDir.resolve(serverName.strip());
    }

    /** Returns a message describing the problem, or null if the name is fine */
    public String validateName(String raw) {
        String name = raw == null ? "" : raw.strip();
        if (name.isEmpty()) {
            return "Give the server a name.";
        }
        if (name.length() > 40) {
            return "Keep the name to 40 characters or fewer.";
        }
        if (!name.matches("[A-Za-z0-9][A-Za-z0-9 _.\\-]*") || name.endsWith(".")) {
            return "Use letters, numbers, spaces, '-', '_' or '.', starting with a letter or number.";
        }
        if (RESERVED_NAMES.contains(name.toLowerCase(Locale.ROOT))) {
            return "\"" + name + "\" is a reserved name on Windows. Pick another.";
        }
        if (Files.exists(dirFor(name)) || planned.containsKey(key(name))) {
            return "There's already a server (or folder) called \"" + name + "\".";
        }
        return null;
    }

    /** Asks every running server to stop and waits for them, killing any that don't finish in time. */
    public void stopAll(long timeoutMs) {
        servers.forEach(ServerInstance::cancelAutoRestart);
        List<ServerInstance> active = servers.stream().filter(ServerInstance::isActive).toList();
        for (ServerInstance s : active) {
            s.stop();
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        for (ServerInstance s : active) {
            try {
                long left = Math.max(1, deadline - System.currentTimeMillis());
                if (!s.awaitState(ServerInstance.State.STOPPED, left)) {
                    s.kill();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                s.kill();
            }
        }
    }

    private void fireChanged() {
        for (Runnable r : changeListeners) {
            r.run();
        }
    }

    private static Path loadRootDir() {
        Path fallback = HOME.resolve("servers");
        if (Files.isRegularFile(CONFIG)) {
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(CONFIG, StandardCharsets.UTF_8)) {
                p.load(r);
                String dir = p.getProperty("serversDir");
                if (dir != null && !dir.isBlank()) {
                    return Path.of(dir);
                }
            } catch (IOException | RuntimeException ignored) { }
        }
        return fallback;
    }
}
