package serverhaven.core;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One Minecraft server: owns the child process, its log buffer, its lifecycle state and the list of online players. */
public final class ServerInstance {
    public enum State { STOPPED, STARTING, RUNNING, STOPPING }

    /** Receives the server's log lines, state changes and player list. */
    public interface Listener {
        default void onLine(String line) {}
        default void onState(State state) {}
        default void onPlayers(List<String> players) {}
    }

    /** How long a graceful stop gets before the process is killed. */
    private static final long STOP_GRACE_SECONDS = 90;
    private static final int MAX_LOG_LINES = 5000;

    private static final Pattern DONE = Pattern.compile("Done \\([\\d.,]+s\\)!");
    private static final Pattern JOINED = Pattern.compile("\\]: ([\\w.]{1,17}) joined the game\\s*$");
    private static final Pattern LEFT = Pattern.compile("\\]: ([\\w.]{1,17}) left the game\\s*$");
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[;\\d]*[A-Za-z]");

    private final ServerProfile profile;
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    private final Object logLock = new Object();
    private final Deque<String> log = new ArrayDeque<>();

    private final Object stateLock = new Object();
    private volatile State state = State.STOPPED;

    private final Set<String> players = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private Process process;
    private BufferedWriter stdin;
    private volatile Instant startedAt;
    private volatile boolean restartPending;
    /** The port this server was started on; 0 while it isn't running. */
    private volatile int activePort;
    /** The resource pack being served for this run, if any. */
    private ResourcePackHost.Handle packHandle;

    public ServerInstance(ServerProfile profile) {
        this.profile = profile;
    }

    public ServerProfile profile() {
        return profile;
    }

    public String name() {
        return profile.name();
    }

    public State state() {
        return state;
    }

    public boolean isActive() {
        return state != State.STOPPED;
    }

    public Duration uptime() {
        Instant s = startedAt;
        return s == null || state == State.STOPPED ? Duration.ZERO : Duration.between(s, Instant.now());
    }

    /** The port in server.properties now: what the server uses the next time it starts. */
    public int configuredPort() {
        try {
            if (Files.isRegularFile(profile.propertiesPath())) {
                return ServerOptions.from(PropertiesFile.load(profile.propertiesPath())).port();
            }
        } catch (IOException ignored) { }
        return ServerOptions.DEFAULT_PORT;
    }

    /** The address in server.properties the server listens on ({@code server-ip}), or blank for every address. */
    public String configuredAddress() {
        try {
            if (Files.isRegularFile(profile.propertiesPath())) {
                String ip = PropertiesFile.load(profile.propertiesPath()).get("server-ip");
                return ip == null ? "" : ip.strip();
            }
        } catch (IOException ignored) { }
        return "";
    }

    /** The port the server is using: the one it was started on while it runs, otherwise the configured one. */
    public int port() {
        int running = activePort;
        return state != State.STOPPED && running > 0 ? running : configuredPort();
    }

    public synchronized List<String> players() {
        return new ArrayList<>(players);
    }

    /** Registers a listener and returns the log so far, with no lines lost or repeated in between. */
    public List<String> attach(Listener listener) {
        synchronized (logLock) {
            listeners.add(listener);
            return new ArrayList<>(log);
        }
    }

    public void detach(Listener listener) {
        listeners.remove(listener);
    }

    /** Runs {@code action} with a copy of the log while no new line can arrive. */
    public void withLog(java.util.function.Consumer<List<String>> action) {
        synchronized (logLock) {
            action.accept(new ArrayList<>(log));
        }
    }

    public void clearLog() {
        synchronized (logLock) {
            log.clear();
        }
    }

    /** Adds a line written by ServerHaven itself rather than the server. */
    public void note(String message) {
        appendLog("[Server Haven] " + message);
    }

    private void appendLog(String line) {
        synchronized (logLock) {
            log.addLast(line);
            if (log.size() > MAX_LOG_LINES) {
                log.removeFirst();
            }
            for (Listener l : listeners) {
                l.onLine(line);
            }
        }
    }

    public void start() throws IOException {
        start(profile.ramMb());
    }

    /** Launches the server jar with the given heap size. */
    public synchronized void start(int ramMb) throws IOException {
        if (state != State.STOPPED) {
            throw new IllegalStateException("The server is already " + state.name().toLowerCase() + ".");
        }
        if (!Files.isRegularFile(profile.dir().resolve(profile.launchTarget()))) {
            throw new IOException(profile.launchTarget() + " is missing from " + profile.dir());
        }
        if (!profile.javaPath().isBlank() && !Files.isRegularFile(java.nio.file.Path.of(profile.javaPath()))) {
            throw new IOException("The Java this server uses is gone: " + profile.javaPath()
                    + ". Choose another under Java executable in this server's Settings, or clear the field to use "
                    + "Server Haven's own Java.");
        }
        if (profile.javaPath().isBlank() && profile.javaMajor() > Runtime.version().feature()) {
            throw new IOException("Minecraft " + profile.version() + " needs Java " + profile.javaMajor()
                    + " or newer, but Server Haven is running on Java " + Runtime.version().feature()
                    + ". Install a newer Java and set its path in this server's Settings.");
        }

        ResourcePackHost.Handle pack = ResourcePacks.apply(profile, this::note);
        int port = configuredPort();

        List<String> command = new ArrayList<>();
        command.add(profile.javaExecutable());
        command.add("-Xms" + ramMb + "M");
        command.add("-Xmx" + ramMb + "M");
        command.add("-Dlog4j2.formatMsgNoLookups=true");
        command.addAll(profile.launchArguments());
        command.add("nogui");
        Process p;
        try {
            p = new ProcessBuilder(command)
                    .directory(profile.dir().toFile())
                    .redirectErrorStream(true)
                    .start();
        } catch (IOException | RuntimeException e) {
            if (pack != null) {
                pack.close();
            }
            throw e;
        }

        process = p;
        packHandle = pack;
        activePort = port;
        stdin = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
        startedAt = Instant.now();
        players.clear();
        restartPending = false;
        note("Starting " + profile.name() + " (" + profile.typeAndVersion() + ", " + ramMb + " MB)");
        setState(State.STARTING);

        Thread reader = new Thread(() -> pump(p), "console-" + profile.name());
        reader.setDaemon(true);
        reader.start();
    }

    /** Asks the server to save and shut down; kills it if it hasn't stopped after a grace period. */
    public void stop() {
        Process p;
        synchronized (this) {
            p = process;
            if (p == null || state == State.STOPPING) {
                return;
            }
            setState(State.STOPPING);
            sendCommand("stop");
        }
        Thread watchdog = new Thread(() -> {
            try {
                if (!p.waitFor(STOP_GRACE_SECONDS, TimeUnit.SECONDS)) {
                    note("The server didn't stop within " + STOP_GRACE_SECONDS + "s - forcing it to quit.");
                    p.destroyForcibly();
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, "stop-watchdog-" + profile.name());
        watchdog.setDaemon(true);
        watchdog.start();
    }

    /** Stops the server, then starts it again once the process has fully exited. */
    public synchronized void restart() {
        if (process == null) {
            try {
                start();
            } catch (IOException e) {
                note("Couldn't start: " + e.getMessage());
            }
            return;
        }
        restartPending = true;
        stop();
    }

    /** Ends the process immediately. */
    public synchronized void kill() {
        restartPending = false;
        if (process != null) {
            note("Killing the server process.");
            process.destroyForcibly();
        }
    }

    /** Sends a console command, as if typed into the server's terminal. */
    public synchronized boolean sendCommand(String command) {
        if (stdin == null) {
            return false;
        }
        try {
            stdin.write(command);
            stdin.write('\n');
            stdin.flush();
        } catch (IOException e) {
            return false;
        }
        appendLog("> " + command);
        return true;
    }

    /** Blocks until the server reaches {@code target}, or the timeout passes. */
    public boolean awaitState(State target, long timeoutMs) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        synchronized (stateLock) {
            while (state != target) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    return false;
                }
                TimeUnit.NANOSECONDS.timedWait(stateLock, left);
            }
        }
        return true;
    }

    private void pump(Process p) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                handleLine(ANSI.matcher(line).replaceAll(""));
            }
        } catch (IOException ignored) { }

        int exitCode;
        try {
            exitCode = p.waitFor();
        } catch (InterruptedException e) {
            exitCode = -1;
        }

        boolean restart;
        synchronized (this) {
            if (process != p) {
                return;
            }
            process = null;
            stdin = null;
            activePort = 0;
            if (packHandle != null) {
                packHandle.close();
                packHandle = null;
            }
            players.clear();
            restart = restartPending;
            restartPending = false;
        }
        note("Server process exited (code " + exitCode + ").");
        firePlayers();
        setState(State.STOPPED);

        if (restart) {
            try {
                start();
            } catch (IOException | RuntimeException e) {
                note("Couldn't restart: " + e.getMessage());
            }
        }
    }

    private void handleLine(String line) {
        appendLog(line);

        if (state == State.STARTING && DONE.matcher(line).find()) {
            setState(State.RUNNING);
            return;
        }
        Matcher m = JOINED.matcher(line);
        if (m.find()) {
            synchronized (this) {
                players.add(m.group(1));
            }
            firePlayers();
            return;
        }
        m = LEFT.matcher(line);
        if (m.find()) {
            synchronized (this) {
                players.remove(m.group(1));
            }
            firePlayers();
        }
    }

    private void setState(State next) {
        synchronized (stateLock) {
            state = next;
            stateLock.notifyAll();
        }
        for (Listener l : listeners) {
            l.onState(next);
        }
    }

    private void firePlayers() {
        List<String> snapshot = players();
        for (Listener l : listeners) {
            l.onPlayers(snapshot);
        }
    }

    @Override
    public String toString() {
        return profile.name();
    }
}
