package serverhaven.core;

import java.awt.image.BufferedImage;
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
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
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
        default void onIcon() {}
        default void onAutoRestart() {}

        /** The server stopped by itself, and a plugin or mod is to blame. Called from a background thread. */
        default void onCrash(CrashAnalyzer.Analysis analysis) {}
    }

    /** How long a graceful stop gets before the process is killed. */
    private static final long STOP_GRACE_SECONDS = 90;
    /** How long after being asked to stop a server that is still going can be asked again. */
    private static final Duration STOP_RETRY_AFTER = Duration.ofSeconds(5);
    private static final int MAX_LOG_LINES = 5000;
    private static final Duration RESTART_DELAY = Duration.ofSeconds(5);
    private static final Duration STABLE_AFTER = Duration.ofMinutes(2);
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "auto-restart");
        thread.setDaemon(true);
        return thread;
    });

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
    /** Jobs waiting for the process to exit; guarded by this. */
    private final List<Runnable> afterExit = new ArrayList<>();
    /** The port this server was started on; 0 while it isn't running. */
    private volatile int activePort;
    /** The resource pack being served for this run, if any. */
    private ResourcePackHost.Handle packHandle;
    private volatile BufferedImage icon;
    private volatile boolean iconLoaded;

    /** How long after it stops by itself the server is started again. */
    volatile Duration restartDelay = RESTART_DELAY;
    /** How long a restarted server has to keep running to count as having started properly. */
    volatile Duration stableAfter = STABLE_AFTER;
    /** Whether this run was asked to stop, by Server Haven or from the console. */
    private volatile boolean stopRequested;
    /** When {@link #stop} last asked the server, as {@link System#nanoTime}; guarded by this. */
    private long stopAskedAt;
    /** What the last crash was blamed on, until the server is started again. */
    private volatile CrashAnalyzer.Analysis lastCrash;
    /** Whether Server Haven started this run itself, after a crash or on a timer, rather than the user. */
    private boolean startedAutomatically;
    private boolean restartAutomatically;
    private volatile Instant runningSince;
    private volatile boolean autoRestartGaveUp;
    private volatile Instant recoveryAt;
    private ScheduledFuture<?> recovery;
    private ScheduledFuture<?> scheduleCheck;

    public ServerInstance(ServerProfile profile) {
        this.profile = profile;
    }

    public ServerProfile profile() {
        return profile;
    }

    public String name() {
        return profile.name();
    }

    /** The server's server-icon.png, or null if it has none or it can't be read. */
    public BufferedImage icon() {
        if (!iconLoaded) {
            icon = ServerIcon.load(profile.dir());
            iconLoaded = true;
        }
        return icon;
    }

    /** Re-reads server-icon.png and tells the listeners. */
    public void refreshIcon() {
        icon = ServerIcon.load(profile.dir());
        iconLoaded = true;
        for (Listener l : listeners) {
            l.onIcon();
        }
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
    public void start(int ramMb) throws IOException {
        launch(ramMb, false);
    }

    private synchronized void launch(int ramMb, boolean automatically) throws IOException {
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
        restartAutomatically = false;
        stopRequested = false;
        lastCrash = null;
        startedAutomatically = automatically;
        runningSince = null;
        boolean hadGivenUp = autoRestartGaveUp;
        autoRestartGaveUp = false;
        cancelRecovery();
        scheduleCheck = TIMER.scheduleWithFixedDelay(this::checkSchedule, 1, 1, TimeUnit.SECONDS);
        note("Starting " + profile.name() + " (" + profile.typeAndVersion() + ", " + ramMb + " MB)");
        setState(State.STARTING);
        if (hadGivenUp) {
            fireAutoRestart();
        }

        Thread reader = new Thread(() -> pump(p), "console-" + profile.name());
        reader.setDaemon(true);
        reader.start();
    }

    /**
     * Asks the server to save and shut down; kills it if it hasn't stopped after a grace period. A server that is still
     * starting can miss the request and carry on, so one that hasn't stopped a few seconds later can be asked again.
     */
    public void stop() {
        Process p;
        synchronized (this) {
            p = process;
            if (!canStop()) {
                return;
            }
            boolean again = state == State.STOPPING;
            stopRequested = true;
            stopAskedAt = System.nanoTime();
            if (again) {
                // Pressing Stop while it is restarting means stop, so it isn't started again afterwards.
                restartPending = false;
                restartAutomatically = false;
            } else {
                setState(State.STOPPING);
            }
            sendCommand("stop");
            if (again) {
                return;
            }
        }
        Thread watchdog = new Thread(() -> {
            try {
                // Counted from the last time it was asked, so that a server asked again still has time to save.
                for (long left = graceLeft(); left > 0; left = graceLeft()) {
                    if (p.waitFor(left, TimeUnit.NANOSECONDS)) {
                        return;
                    }
                }
                if (p.isAlive()) {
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

    /** Whether {@link #stop} would ask the server now: it is up, or it was asked a while ago and is still going. */
    public synchronized boolean canStop() {
        return process != null && untilStopAgain().isZero();
    }

    /** How long until a server that is stopping can be asked again; zero if it can be now, or it isn't stopping. */
    public synchronized Duration untilStopAgain() {
        if (state != State.STOPPING) {
            return Duration.ZERO;
        }
        Duration left = STOP_RETRY_AFTER.minus(Duration.ofNanos(System.nanoTime() - stopAskedAt));
        return left.isNegative() ? Duration.ZERO : left;
    }

    private synchronized long graceLeft() {
        return stopAskedAt + TimeUnit.SECONDS.toNanos(STOP_GRACE_SECONDS) - System.nanoTime();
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
        // Asked to stop first: asking again, on a server already stopping, would drop a pending restart.
        stop();
        restartPending = true;
        restartAutomatically = false;
    }

    private synchronized void scheduledRestart() {
        if (process == null || state != State.RUNNING) {
            return;
        }
        restartPending = true;
        restartAutomatically = true;
        stop();
    }

    /** Ends the process immediately. */
    public synchronized void kill() {
        restartPending = false;
        stopRequested = true;
        cancelRecovery();
        if (process != null) {
            note("Killing the server process.");
            process.destroyForcibly();
        }
    }

    /** What the last crash was blamed on, or null if the last run didn't crash, or the crash wasn't a plugin's or mod's fault. */
    public CrashAnalyzer.Analysis lastCrash() {
        return lastCrash;
    }

    /** Sends the console command that reloads the server (see {@link ServerType#reloadCommand}). */
    public boolean reload() {
        return sendCommand(profile.type().reloadCommand());
    }

    /**
     * Runs {@code task} once the server process has exited, before the server is started again if it is being
     * restarted; or right away if it isn't running. Files the server had open can be changed in the task.
     */
    public void afterExit(Runnable task) {
        synchronized (this) {
            if (process != null) {
                afterExit.add(task);
                return;
            }
        }
        task.run();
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
        if (command.strip().equalsIgnoreCase("stop")) {
            stopRequested = true;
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
        boolean restartAuto;
        boolean asked;
        boolean ourRestart;
        boolean steady;
        List<Runnable> exitJobs;
        synchronized (this) {
            if (process != p) {
                return;
            }
            exitJobs = new ArrayList<>(afterExit);
            afterExit.clear();
            process = null;
            stdin = null;
            activePort = 0;
            if (packHandle != null) {
                packHandle.close();
                packHandle = null;
            }
            players.clear();
            restart = restartPending;
            restartAuto = restartAutomatically;
            restartPending = false;
            restartAutomatically = false;
            asked = stopRequested;
            ourRestart = startedAutomatically;
            Instant up = runningSince;
            steady = up != null && Duration.between(up, Instant.now()).compareTo(stableAfter) >= 0;
            if (scheduleCheck != null) {
                scheduleCheck.cancel(false);
                scheduleCheck = null;
            }
        }
        note("Server process exited (code " + exitCode + ").");
        for (Runnable job : exitJobs) {
            try {
                job.run();
            } catch (RuntimeException e) {
                note("A job waiting for the server to stop failed: " + e.getMessage());
            }
        }
        firePlayers();
        if (!asked && exitCode != 0 && profile.type().extrasFolder() != null) {
            List<String> logCopy = new ArrayList<>();
            withLog(logCopy::addAll);
            Instant ranSince = startedAt;
            Thread analysis = new Thread(() -> {
                try {
                    CrashAnalyzer.Analysis found = CrashAnalyzer.analyze(profile, logCopy, ranSince);
                    if (found != null) {
                        if (java.util.Objects.equals(startedAt, ranSince)) {
                            lastCrash = found;
                        }
                        for (Listener l : listeners) {
                            l.onCrash(found);
                        }
                    }
                } catch (RuntimeException ignored) { }
            }, "crash-analysis-" + profile.name());
            analysis.setDaemon(true);
            analysis.start();
        }
        setState(State.STOPPED);

        if (restart) {
            try {
                launch(profile.ramMb(), restartAuto);
            } catch (IOException | RuntimeException e) {
                note("Couldn't restart: " + e.getMessage());
            }
        } else if (!asked) {
            recoverFromStop(exitCode, ourRestart, steady);
        }
    }

    /** Starts the server again after it stopped by itself, unless it was just restarted and stopped again straight away. */
    private void recoverFromStop(int exitCode, boolean ourRestart, boolean steady) {
        if (!profile.autoRestart().enabled()) {
            return;
        }
        if (ourRestart && !steady) {
            autoRestartGaveUp = true;
            note("The server stopped again soon after Server Haven restarted it, so it stays stopped until you start it "
                    + "yourself. The log above shows why.");
            fireAutoRestart();
            return;
        }
        Duration delay = restartDelay;
        synchronized (this) {
            if (process != null || state != State.STOPPED) {
                return;
            }
            recoveryAt = Instant.now().plus(delay);
            recovery = TIMER.schedule(this::recover, delay.toMillis(), TimeUnit.MILLISECONDS);
        }
        note("The server stopped by itself (exit code " + exitCode + "). Restarting it in " + delay.toSeconds()
                + " seconds...");
        fireAutoRestart();
    }

    private void recover() {
        synchronized (this) {
            recovery = null;
            recoveryAt = null;
            if (process != null || state != State.STOPPED || stopRequested) {
                return;
            }
        }
        if (!profile.autoRestart().enabled()) {
            note("Auto restart was turned off, so the server stays stopped.");
            fireAutoRestart();
            return;
        }
        try {
            launch(profile.ramMb(), true);
        } catch (IOException | RuntimeException e) {
            autoRestartGaveUp = true;
            note("Couldn't restart: " + e.getMessage());
            fireAutoRestart();
        }
    }

    /** Stops auto restart from starting the server again, for when Server Haven is closing. */
    public synchronized void cancelAutoRestart() {
        stopRequested = true;
        cancelRecovery();
    }

    private synchronized void cancelRecovery() {
        if (recovery != null) {
            recovery.cancel(false);
            recovery = null;
        }
        recoveryAt = null;
    }

    private void checkSchedule() {
        try {
            AutoRestart setting = profile.autoRestart();
            Instant since = startedAt;
            if (!setting.scheduled() || state != State.RUNNING || stopRequested || since == null) {
                return;
            }
            if (Duration.between(since, Instant.now()).compareTo(setting.every()) >= 0) {
                note("Scheduled restart (" + AutoRestart.label(setting.every()).toLowerCase(Locale.ROOT) + ").");
                scheduledRestart();
            }
        } catch (RuntimeException e) {
            note("Auto restart hit a problem: " + e);
        }
    }

    /** Whether the server stopped by itself and is about to be started again. */
    public boolean autoRestartPending() {
        return recoveryAt != null;
    }

    /** Whether the server stopped again soon after an automatic restart, so it won't be restarted again by itself. */
    public boolean autoRestartGaveUp() {
        return autoRestartGaveUp;
    }

    /** How long until the timer restarts the server, or null when there is no timer or the server isn't running. */
    public Duration untilScheduledRestart() {
        AutoRestart setting = profile.autoRestart();
        Instant since = startedAt;
        if (!setting.scheduled() || state != State.RUNNING || since == null) {
            return null;
        }
        Duration left = setting.every().minus(Duration.between(since, Instant.now()));
        return left.isNegative() ? Duration.ZERO : left;
    }

    private void handleLine(String line) {
        appendLog(line);

        if (state == State.STARTING && DONE.matcher(line).find()) {
            runningSince = Instant.now();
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

    private void fireAutoRestart() {
        for (Listener l : listeners) {
            l.onAutoRestart();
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
