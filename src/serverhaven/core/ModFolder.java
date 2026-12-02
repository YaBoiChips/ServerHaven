package serverhaven.core;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * The plugins or mods of a server: the jars in its plugins or mods folder. A jar is turned off by adding
 * {@code .disabled} to the end of its file name, which every server software ignores, and turned back on by taking
 * that off again.
 */
public final class ModFolder {
    public static final String DISABLED = ".disabled";

    private ModFolder() {}

    /** One jar in the folder. */
    public record Entry(String fileName, boolean enabled, ModInfo info, long size, Instant modified) {
        /** The file name as it is when turned on. */
        public String jarName() {
            return enabled ? fileName : fileName.substring(0, fileName.length() - DISABLED.length());
        }

        /** What to call it: its own name if the jar has one, else the file name. */
        public String title() {
            if (!info.name().isEmpty()) {
                return info.name();
            }
            String jar = jarName();
            return jar.regionMatches(true, jar.length() - 4, ".jar", 0, 4) ? jar.substring(0, jar.length() - 4) : jar;
        }
    }

    /** The target name was already taken, so the jar wasn't renamed. */
    public static final class NameTakenException extends IOException {
        private static final long serialVersionUID = 1L;

        public NameTakenException(String message) {
            super(message);
        }
    }

    /** The plugins or mods folder of a server, or null for a type that has none. */
    public static Path folderOf(ServerProfile profile) {
        String folder = profile.type().extrasFolder();
        return folder == null ? null : profile.dir().resolve(folder);
    }

    /** Every jar in {@code folder}, turned on or off, sorted by name. A folder that doesn't exist yet is empty. */
    public static List<Entry> scan(Path folder) throws IOException {
        List<Entry> out = new ArrayList<>();
        if (!Files.isDirectory(folder)) {
            return out;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                boolean off = isDisabledName(name);
                if (!Files.isRegularFile(file) || !(off || isJarName(name))) {
                    continue;
                }
                out.add(new Entry(name, !off, ModInfo.read(file), Files.size(file), Files.getLastModifiedTime(file).toInstant()));
            }
        }
        out.sort(Comparator.comparing((Entry e) -> e.title().toLowerCase(Locale.ROOT)).thenComparing(Entry::fileName));
        return out;
    }

    /**
     * Turns a jar on or off by renaming it, and returns its new path. Does nothing if it is already as asked. Fails if
     * the name it would get is taken, or if the operating system won't rename the file, which is what Windows does
     * while a running server has the jar open.
     */
    public static Path setEnabled(Path folder, String fileName, boolean enable) throws IOException {
        if (fileName.isBlank() || !fileName.equals(Path.of(fileName).getFileName().toString())) {
            throw new IOException("\"" + fileName + "\" isn't a file name.");
        }
        boolean off = isDisabledName(fileName);
        if (!off && !isJarName(fileName)) {
            throw new IOException("\"" + fileName + "\" isn't a jar file.");
        }
        Path from = folder.resolve(fileName);
        if (enable != off) {
            return from;
        }
        String target = enable ? fileName.substring(0, fileName.length() - DISABLED.length()) : fileName + DISABLED;
        Path to = folder.resolve(target);
        if (Files.exists(to)) {
            throw new NameTakenException("There is already a file called \"" + target + "\" in that folder. "
                    + "Delete or rename one of the two first.");
        }
        try {
            return Files.move(from, to);
        } catch (FileAlreadyExistsException e) {
            throw new NameTakenException("There is already a file called \"" + target + "\" in that folder.");
        }
    }

    /**
     * Moves a jar (turned on or off) out of the folder, into {@code old-<folder name>} next to it, so that nothing loads
     * it but it can still be got back. Used when a newer file replaces it.
     */
    public static Path archive(Path folder, String fileName) throws IOException {
        if (fileName.isBlank() || !fileName.equals(Path.of(fileName).getFileName().toString())) {
            throw new IOException("\"" + fileName + "\" isn't a file name.");
        }
        Path dir = folder.resolveSibling("old-" + folder.getFileName());
        Files.createDirectories(dir);
        Path to = dir.resolve(fileName);
        for (int i = 1; Files.exists(to); i++) {
            to = dir.resolve(i + "-" + fileName);
        }
        return Files.move(folder.resolve(fileName), to);
    }

    /**
     * Keeps trying to turn jars off until whatever has them open lets go, for up to {@code timeoutMs}. A server that
     * reloads its plugins closes them all for a moment, which is the chance this waits for. Returns a message for each
     * jar that is still on, by file name; the map is empty if every one was turned off.
     */
    public static Map<String, String> disableWhenReleased(Path folder, List<String> fileNames, long timeoutMs)
            throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        List<String> left = new ArrayList<>(fileNames);
        Map<String, String> failed = new java.util.LinkedHashMap<>();
        while (!left.isEmpty()) {
            for (java.util.Iterator<String> it = left.iterator(); it.hasNext(); ) {
                String name = it.next();
                try {
                    setEnabled(folder, name, false);
                    it.remove();
                } catch (NameTakenException | NoSuchFileException e) {
                    failed.put(name, e instanceof NoSuchFileException ? "The file is gone." : e.getMessage());
                    it.remove();
                } catch (IOException busy) {
                    // still open; try again
                }
            }
            if (left.isEmpty()) {
                break;
            }
            if (System.nanoTime() > end) {
                left.forEach(name -> failed.put(name, "The server kept the file open."));
                break;
            }
            Thread.sleep(4);
        }
        return failed;
    }

    static boolean isDisabledName(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".jar" + DISABLED);
    }

    static boolean isJarName(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".jar");
    }
}
