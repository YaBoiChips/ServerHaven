package serverhaven.core;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * What the user has chosen about updates, and when Server Haven last looked. It lives in its own file so it can't be lost when
 * the servers folder setting is saved. Reading and writing never fail loudly: a settings file that can't be used just
 * means the defaults.
 */
public final class UpdateSettings {
    /** How long after one look the next automatic look waits. */
    static final long INTERVAL_MS = 20L * 60 * 60 * 1000;

    private UpdateSettings() {}

    private static Path file() {
        return Path.of(System.getProperty("user.home"), "ServerHaven", "update.properties");
    }

    private static Properties load() {
        Properties p = new Properties();
        if (Files.isRegularFile(file())) {
            try (Reader r = Files.newBufferedReader(file(), StandardCharsets.UTF_8)) {
                p.load(r);
            } catch (IOException | RuntimeException ignored) { }
        }
        return p;
    }

    private static void save(Properties p) {
        try {
            Files.createDirectories(file().getParent());
            try (Writer w = Files.newBufferedWriter(file(), StandardCharsets.UTF_8)) {
                p.store(w, "Server Haven update settings");
            }
        } catch (IOException | RuntimeException ignored) { }
    }

    /** Whether Server Haven looks for a newer version by itself when it starts. On unless the user turned it off. */
    public static boolean autoCheck() {
        return !"false".equalsIgnoreCase(load().getProperty("autoCheck", "true").strip());
    }

    public static void setAutoCheck(boolean on) {
        Properties p = load();
        p.setProperty("autoCheck", Boolean.toString(on));
        save(p);
    }

    /** Whether it is time for the next automatic look: they are on, and the last one was long enough ago. */
    public static boolean dueForCheck() {
        if (!autoCheck()) {
            return false;
        }
        try {
            long last = Long.parseLong(load().getProperty("lastCheck", "0").strip());
            long now = System.currentTimeMillis();
            return last > now || now - last >= INTERVAL_MS;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    public static void markChecked() {
        Properties p = load();
        p.setProperty("lastCheck", Long.toString(System.currentTimeMillis()));
        save(p);
    }

    /** The version the user asked not to be told about again, or "". */
    public static String skipped() {
        return load().getProperty("skipped", "").strip();
    }

    public static void skip(String version) {
        Properties p = load();
        p.setProperty("skipped", version == null ? "" : version.strip());
        save(p);
    }
}
