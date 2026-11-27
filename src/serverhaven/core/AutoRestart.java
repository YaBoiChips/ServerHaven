package serverhaven.core;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.List;

/** Whether a server starts itself again when it stops by itself, and optionally also restarts on a timer. */
public record AutoRestart(boolean enabled, Duration every) {
    public static final AutoRestart OFF = new AutoRestart(false, null);
    public static final List<Duration> INTERVALS = List.of(
            Duration.ofHours(1), Duration.ofHours(8), Duration.ofHours(12), Duration.ofHours(24), Duration.ofHours(48));

    public AutoRestart {
        if (every != null && (every.isZero() || every.isNegative())) {
            every = null;
        }
    }

    /** Whether the server is also restarted on a timer, rather than only when it stops by itself. */
    public boolean scheduled() {
        return enabled && every != null;
    }

    /** "When stopped" for no timer, otherwise "Every 8 hours". */
    public static String label(Duration every) {
        if (every == null) {
            return "When stopped";
        }
        long minutes = every.toMinutes();
        if (minutes < 1) {
            return "Every " + every.toSeconds() + " seconds";
        }
        if (minutes % 60 == 0) {
            long hours = minutes / 60;
            return hours == 1 ? "Every 1 hour" : "Every " + hours + " hours";
        }
        return "Every " + minutes + " minutes";
    }

    /** Reads the setting back from the two values saved in the server's settings file. */
    static AutoRestart parse(String enabled, String every) {
        Duration interval = null;
        if (every != null && !every.isBlank()) {
            try {
                interval = Duration.parse(every.strip());
            } catch (DateTimeParseException ignored) { }
        }
        return new AutoRestart(enabled != null && enabled.strip().equalsIgnoreCase("true"), interval);
    }

    /** The timer as saved in the server's settings file: blank for none, otherwise like PT8H. */
    String everyText() {
        return every == null ? "" : every.toString();
    }
}
