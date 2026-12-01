package serverhaven.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Installs a downloaded update. Server Haven can't replace its own files while it runs, so it starts a small PowerShell
 * helper and then exits. The helper waits for Server Haven to be gone, runs the installer (Windows asks for permission,
 * because the program lives in Program Files), and then opens Server Haven again, whatever happened. How it went is
 * written to a small file that the next start reads, so a refused permission prompt doesn't go unnoticed.
 *
 * <p>The installer is the same .msi people install from. It replaces the old version in place and leaves the servers alone,
 * because they live in the user's own folder.
 */
public final class UpdateInstaller {
    /** A copy of Server Haven put on this PC by the installer: the launcher that starts it, and the folder it is in. */
    public record Installation(Path launcher, Path dir) {}

    /** How the helper process is started. Tests replace it to look at the command instead of running it. */
    public interface Starter {
        void start(List<String> command) throws IOException;
    }

    /** What happened the last time an update was installed, as the helper wrote it down. */
    public record Outcome(String version, String status, String detail) {
        public boolean installed() {
            return status.equals("installed");
        }
    }

    public static volatile Starter starter = command -> {
        Process p = new ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        p.getOutputStream().close();
    };

    private UpdateInstaller() {}

    /**
     * Where this copy was installed, or null when it wasn't (it runs from a jar or a development folder), in which case it
     * can't update itself. The installer's launcher says where it is in {@code jpackage.app-path}.
     */
    public static Installation installed() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            return null;
        }
        Path launcher;
        String told = System.getProperty("jpackage.app-path");
        if (told != null && !told.isBlank()) {
            launcher = Path.of(told);
        } else {
            Path runtime = Path.of(System.getProperty("java.home"));
            launcher = runtime.getParent() == null ? null : runtime.getParent().resolve("Server Haven.exe");
        }
        if (launcher == null || !Files.isRegularFile(launcher) || launcher.getParent() == null) {
            return null;
        }
        Path dir = launcher.getParent();
        if (!Files.isDirectory(dir.resolve("app")) || !Files.isDirectory(dir.resolve("runtime"))) {
            return null;
        }
        return new Installation(launcher.toAbsolutePath(), dir.toAbsolutePath());
    }

    /**
     * Starts the helper, which waits for this program (and the launcher that started it, which holds files of its own) to end.
     * The caller has to end the program right afterwards.
     */
    public static void launch(Path msi, String version) throws IOException {
        Installation installation = installed();
        if (installation == null) {
            throw new IOException("This copy of Server Haven wasn't put here by the installer, so it can't update itself.");
        }
        List<Long> waitFor = new ArrayList<>();
        ProcessHandle me = ProcessHandle.current();
        waitFor.add(me.pid());
        me.parent().ifPresent(parent -> {
            String name = parent.info().command().map(c -> Path.of(c).getFileName().toString()).orElse("");
            if (name.equalsIgnoreCase(installation.launcher().getFileName().toString())) {
                waitFor.add(parent.pid());
            }
        });
        launch(msi, version, waitFor);
    }

    /** Starts the helper, which first waits for the processes with these ids to end. */
    static void launch(Path msi, String version, List<Long> waitFor) throws IOException {
        Installation installation = installed();
        if (installation == null) {
            throw new IOException("This copy of Server Haven wasn't put here by the installer, so it can't update itself.");
        }
        if (!Files.isRegularFile(msi)) {
            throw new IOException("The downloaded installer is gone: " + msi);
        }

        boolean elevate = !"false".equalsIgnoreCase(System.getProperty("serverhaven.update.elevate", "true"));
        String installer = System.getProperty("serverhaven.update.msiexec", "msiexec.exe");
        Path dir = Updates.updateDir();
        Files.createDirectories(dir);
        Path script = dir.resolve("update-" + version + ".ps1");
        // Windows PowerShell reads a script as ANSI unless it starts with a byte order mark.
        Files.writeString(script, "\uFEFF" + script(msi, version, installation, waitFor, elevate, installer, dir.resolve("install.log")),
                StandardCharsets.UTF_8);

        Path powershell = Path.of(System.getenv().getOrDefault("SystemRoot", "C:\\Windows"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        starter.start(List.of(Files.isRegularFile(powershell) ? powershell.toString() : "powershell.exe", "-NoProfile", "-NonInteractive",
                "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-File", script.toString()));
    }

    /** The helper's script. Every value is put in a single-quoted PowerShell string, so no path can change what the script does. */
    static String script(Path msi, String version, Installation installation, List<Long> waitFor, boolean elevate, String installer, Path log) {
        StringBuilder ids = new StringBuilder();
        for (long id : waitFor) {
            ids.append(ids.length() > 0 ? ", " : "").append(id);
        }
        String msiArgs = "@('/i', " + quote("\"" + msi + "\"") + ", '/passive', '/norestart', " + quote("INSTALLDIR=\"" + installation.dir() + "\"")
                + ", '/l*v', " + quote("\"" + log + "\"") + ")";
        return String.join("\r\n",
                "$ErrorActionPreference = 'Continue'",
                "$status = 'failed'",
                "$detail = ''",
                "foreach ($id in @(" + ids + ")) {",
                "    try { Wait-Process -Id $id -Timeout 120 -ErrorAction SilentlyContinue } catch { }",
                "}",
                "try {",
                "    $p = Start-Process -FilePath " + quote(installer) + " -ArgumentList " + msiArgs + (elevate ? " -Verb RunAs" : "")
                        + " -Wait -PassThru -ErrorAction Stop",
                "    $detail = 'exit code ' + $p.ExitCode",
                "    if ($p.ExitCode -eq 0 -or $p.ExitCode -eq 3010) { $status = 'installed' }",
                "} catch {",
                "    $status = 'cancelled'",
                "    $detail = ($_.Exception.Message -replace '[\\r\\n]+', ' ')",
                "}",
                "try { [System.IO.File]::WriteAllLines(" + quote(resultFile().toString()) + ", [string[]]@("
                        + quote("version=" + version) + ", ('status=' + $status), ('detail=' + $detail))) } catch { }",
                "if ($status -eq 'installed') { Remove-Item -LiteralPath " + quote(msi.toString()) + " -Force -ErrorAction SilentlyContinue }",
                "Start-Process -FilePath " + quote(installation.launcher().toString()) + " -WorkingDirectory " + quote(installation.dir().toString()),
                "");
    }

    private static String quote(String s) {
        return "'" + s.replace("'", "''") + "'";
    }

    static Path resultFile() {
        return Path.of(System.getProperty("user.home"), "ServerHaven", "update-result.txt");
    }

    /** What the helper wrote down after the last update, if anything; it is read once and then removed. */
    public static Optional<Outcome> takeResult() {
        Path file = resultFile();
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            String version = "";
            String status = "";
            String detail = "";
            for (String line : Files.readString(file, StandardCharsets.UTF_8).replace("\uFEFF", "").split("\\R")) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    String value = line.substring(eq + 1).strip();
                    switch (line.substring(0, eq).strip()) {
                        case "version" -> version = value;
                        case "status" -> status = value;
                        case "detail" -> detail = value;
                        default -> { }
                    }
                }
            }
            return status.isEmpty() ? Optional.empty() : Optional.of(new Outcome(version, status, detail));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        } finally {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) { }
        }
    }
}
