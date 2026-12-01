package serverhaven.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Which version of Server Haven this is, and how version numbers compare. */
public final class AppVersion {
    /** "1.2", "1.2.3", "v1.2.3" or "1.2.3-beta": up to four numbers, and anything after a dash is ignored. */
    private static final Pattern NUMBERS = Pattern.compile("^[vV]?(\\d{1,6}(?:\\.\\d{1,6}){0,3})(?:[-+].*)?$");

    private AppVersion() {}

    /**
     * The version of this copy. An installed copy is told its version by the installer's launcher
     * ({@code jpackage.app-version}); a copy run from a jar or an IDE reads {@code version.txt}. The
     * {@code serverhaven.version} property overrides both, for testing.
     */
    public static String current() {
        for (String candidate : new String[] {System.getProperty("serverhaven.version"), System.getProperty("jpackage.app-version"), fromResource()}) {
            if (candidate != null && parse(candidate) != null) {
                return candidate.strip();
            }
        }
        return "0.0.0";
    }

    private static String fromResource() {
        try (InputStream in = AppVersion.class.getResourceAsStream("version.txt")) {
            if (in != null) {
                return new String(in.readNBytes(256), StandardCharsets.UTF_8).strip();
            }
        } catch (IOException ignored) { }
        return null;
    }

    /** The numbers in a version, or null when {@code version} doesn't look like one. */
    public static int[] parse(String version) {
        if (version == null) {
            return null;
        }
        Matcher m = NUMBERS.matcher(version.strip());
        if (!m.matches()) {
            return null;
        }
        String[] parts = m.group(1).split("\\.");
        int[] numbers = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            numbers[i] = Integer.parseInt(parts[i]);
        }
        return numbers;
    }

    /** Negative when {@code a} is older than {@code b}, 0 when they are the same version, positive when it is newer. */
    public static int compare(String a, String b) {
        int[] x = parse(a);
        int[] y = parse(b);
        if (x == null || y == null) {
            throw new IllegalArgumentException("Not a version number: " + (x == null ? a : b));
        }
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int left = i < x.length ? x[i] : 0;
            int right = i < y.length ? y[i] : 0;
            if (left != right) {
                return Integer.compare(left, right);
            }
        }
        return 0;
    }

    /** Whether {@code candidate} is a later version than this copy. Anything that isn't a version number never is. */
    public static boolean isNewer(String candidate) {
        return parse(candidate) != null && compare(candidate, current()) > 0;
    }

    /** The version as plain numbers without a leading v or a suffix, e.g. "1.2.3". */
    public static String clean(String version) {
        int[] numbers = parse(version);
        if (numbers == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (int n : numbers) {
            sb.append(sb.length() > 0 ? "." : "").append(n);
        }
        return sb.toString();
    }
}
