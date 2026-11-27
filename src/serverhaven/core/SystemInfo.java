package serverhaven.core;

import java.lang.management.ManagementFactory;

public final class SystemInfo {
    private SystemInfo() {}

    /** Physical RAM in MB, or 8192 if the JVM can't tell us. */
    public static int totalMemoryMb() {
        try {
            if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
                long bytes = os.getTotalMemorySize();
                if (bytes > 0) {
                    return (int) Math.min(Integer.MAX_VALUE, bytes / (1024 * 1024));
                }
            }
        } catch (RuntimeException | LinkageError ignored) { }
        return 8192;
    }
}
