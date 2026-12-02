package serverhaven.core;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The data packs of a server's world: zips (or folders) in {@code <world>/datapacks}. The server loads every pack in
 * there when the world opens. A zip is turned off by adding {@code .disabled} to its name, which the server ignores,
 * the same way {@link ModFolder} does it for jars. A pack that is a folder can't be turned off that way.
 */
public final class DataPacks {
    private DataPacks() {}

    /** One data pack in the folder. */
    public record Entry(String fileName, boolean enabled, boolean folder, long size, Instant modified) {
        /** The file name as it is when turned on. */
        public String packName() {
            return enabled ? fileName : fileName.substring(0, fileName.length() - ModFolder.DISABLED.length());
        }

        /** What to call it: the file name without .zip. */
        public String title() {
            String n = packName();
            return !folder && n.regionMatches(true, n.length() - 4, ".zip", 0, 4) ? n.substring(0, n.length() - 4) : n;
        }
    }

    /** The folder the server reads data packs from: {@code datapacks} inside the world folder named in server.properties. */
    public static Path folderOf(ServerProfile profile) {
        return profile.dir().resolve(profile.levelName()).resolve("datapacks");
    }

    /** Every data pack in {@code folder}, sorted by name. A folder that doesn't exist yet has none. */
    public static List<Entry> scan(Path folder) throws IOException {
        List<Entry> out = new ArrayList<>();
        if (!Files.isDirectory(folder)) {
            return out;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder)) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (name.startsWith(".")) {
                    continue;
                }
                if (Files.isDirectory(file)) {
                    if (Files.isRegularFile(file.resolve("pack.mcmeta"))) {
                        out.add(new Entry(name, true, true, 0, Files.getLastModifiedTime(file).toInstant()));
                    }
                } else if (Files.isRegularFile(file) && (isZipName(name) || isDisabledName(name))) {
                    out.add(new Entry(name, !isDisabledName(name), false, Files.size(file), Files.getLastModifiedTime(file).toInstant()));
                }
            }
        }
        out.sort(Comparator.comparing((Entry e) -> e.title().toLowerCase(Locale.ROOT)).thenComparing(Entry::fileName));
        return out;
    }

    /** Turns a zip pack on or off by renaming it, and returns its new path (the same rules as {@link ModFolder#setEnabled}). */
    public static Path setEnabled(Path folder, String fileName, boolean enable) throws IOException {
        if (fileName.isBlank() || !fileName.equals(Path.of(fileName).getFileName().toString())) {
            throw new IOException("\"" + fileName + "\" isn't a file name.");
        }
        boolean off = isDisabledName(fileName);
        if (!off && !isZipName(fileName)) {
            throw new IOException("\"" + fileName + "\" is a folder, not a zip, so it can't be turned off here. "
                    + "Move it out of the datapacks folder instead.");
        }
        Path from = folder.resolve(fileName);
        if (enable != off) {
            return from;
        }
        String target = enable ? fileName.substring(0, fileName.length() - ModFolder.DISABLED.length()) : fileName + ModFolder.DISABLED;
        Path to = folder.resolve(target);
        if (Files.exists(to)) {
            throw new ModFolder.NameTakenException("There is already a file called \"" + target + "\" in that folder. "
                    + "Delete or rename one of the two first.");
        }
        try {
            return Files.move(from, to);
        } catch (FileAlreadyExistsException e) {
            throw new ModFolder.NameTakenException("There is already a file called \"" + target + "\" in that folder.");
        }
    }

    static boolean isDisabledName(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".zip" + ModFolder.DISABLED);
    }

    static boolean isZipName(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".zip");
    }
}
