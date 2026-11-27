package serverhaven.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.FileSystemLoopException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.DoubleConsumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Worlds on disk. */
public final class Worlds {
    private Worlds() {}

    /** A Minecraft world is a folder with a level.dat in it. */
    public static boolean isWorld(Path dir) {
        return Files.isDirectory(dir) && Files.isRegularFile(dir.resolve("level.dat"));
    }

    /** The names of the worlds in a server's folder, alphabetically. */
    public static List<String> list(Path serverDir) {
        List<String> out = new ArrayList<>();
        if (serverDir != null && Files.isDirectory(serverDir)) {
            try (Stream<Path> dirs = Files.list(serverDir)) {
                dirs.filter(Worlds::isWorld).map(p -> p.getFileName().toString()).forEach(out::add);
            } catch (IOException ignored) { }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    /**
     * A folder name for a world being added to {@code serverDir}: {@code wanted} with characters a server can't use
     * replaced, and a number added if the folder already exists.
     */
    public static String freeName(Path serverDir, String wanted) {
        String base = wanted.strip().replaceAll("[^A-Za-z0-9 _.\\-]", "_").replaceAll("^[^A-Za-z0-9]+", "");
        base = base.replaceAll("\\.+$", "");
        if (base.length() > 56) {
            base = base.substring(0, 56);
        }
        if (base.isBlank() || ServerOptions.levelNameProblem(base) != null) {
            base = "world";
        }
        String name = base;
        for (int i = 2; Files.exists(serverDir.resolve(name)); i++) {
            name = base + "-" + i;
        }
        return name;
    }

    /**
     * Copies the world in {@code source} into {@code serverDir}, under a name that isn't taken yet, and says what the
     * new folder is called.
     */
    public static String copyInto(Path serverDir, Path source) throws IOException {
        if (!isWorld(source)) {
            throw new IOException(source + " isn't a Minecraft world: it has no level.dat.");
        }
        String name = freeName(serverDir, source.getFileName().toString());
        Path target = serverDir.resolve(name);
        Path partial = serverDir.resolve(name + ".copying");
        deleteTree(partial);
        try {
            Files.walkFileTree(source, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    Files.createDirectories(partial.resolve(source.relativize(dir).toString()));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (!file.getFileName().toString().equals("session.lock")) {
                        Files.copy(file, partial.resolve(source.relativize(file).toString()), StandardCopyOption.COPY_ATTRIBUTES);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
            Files.move(partial, target);
        } catch (IOException | RuntimeException e) {
            deleteTree(partial);
            throw e;
        }
        return name;
    }

    /**
     * The world folders that belong to a server, by name: the one {@code level-name} points at, the {@code _nether} and
     * {@code _the_end} folders Bukkit-style servers keep beside it, and any other folder with a world in it.
     */
    public static List<String> ofServer(Path serverDir, String levelName) {
        List<String> bases = new ArrayList<>();
        if (levelName != null && !levelName.isBlank()) {
            bases.add(levelName.strip());
        }
        bases.addAll(list(serverDir));
        List<String> candidates = new ArrayList<>();
        for (String base : bases) {
            candidates.add(base);
            candidates.add(base + "_nether");
            candidates.add(base + "_the_end");
        }
        Map<String, String> found = new LinkedHashMap<>();
        for (String name : candidates) {
            Path dir = childOf(serverDir, name);
            if (dir != null && Files.isDirectory(dir) && looksLikeWorld(dir)) {
                found.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
            }
        }
        return new ArrayList<>(found.values());
    }

    /** How many bytes of files the worlds hold, for telling the user what to expect. */
    public static long size(Path serverDir, List<String> worlds) {
        long[] total = {0};
        for (String world : worlds) {
            try {
                Files.walkFileTree(serverDir.resolve(world), EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE,
                        new SimpleFileVisitor<>() {
                            @Override
                            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                                total[0] += attrs.size();
                                return FileVisitResult.CONTINUE;
                            }

                            @Override
                            public FileVisitResult visitFileFailed(Path file, IOException e) {
                                return FileVisitResult.CONTINUE;
                            }
                        });
            } catch (IOException ignored) { }
        }
        return total[0];
    }

    /**
     * A name for a zip of a server's worlds in {@code dir}: the server's name and today's date and time, with a number
     * added if that is taken.
     */
    public static Path archiveFile(Path dir, String serverName) {
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm"));
        String base = serverName + " world " + stamp;
        Path file = dir.resolve(base + ".zip");
        for (int i = 2; Files.exists(file); i++) {
            file = dir.resolve(base + " (" + i + ").zip");
        }
        return file;
    }

    /**
     * Zips the given world folders of {@code serverDir} into {@code zip}, each as a top-level folder of the archive, so
     * unzipping it into a server's folder puts the worlds back.
     */
    public static Path zip(Path serverDir, List<String> worlds, Path zip, DoubleConsumer progress) throws IOException {
        List<Path> dirs = new ArrayList<>();
        List<Path> files = new ArrayList<>();
        for (String world : worlds) {
            Files.walkFileTree(serverDir.resolve(world), EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                            dirs.add(dir);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            if (!file.getFileName().toString().equals("session.lock")) {
                                files.add(file);
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
                            if (e instanceof FileSystemLoopException) {
                                return FileVisitResult.CONTINUE;
                            }
                            throw e;
                        }
                    });
        }
        long total = 0;
        for (Path f : files) {
            total += Files.size(f);
        }

        Files.createDirectories(zip.toAbsolutePath().getParent());
        Path partial = zip.resolveSibling(zip.getFileName() + ".partial");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(partial))) {
            for (Path d : dirs) {
                ZipEntry entry = new ZipEntry(entryName(serverDir, d) + "/");
                entry.setTime(Files.getLastModifiedTime(d).toMillis());
                out.putNextEntry(entry);
                out.closeEntry();
            }
            byte[] buffer = new byte[256 * 1024];
            long done = 0;
            long lastReport = System.nanoTime();
            for (Path f : files) {
                ZipEntry entry = new ZipEntry(entryName(serverDir, f));
                entry.setTime(Files.getLastModifiedTime(f).toMillis());
                out.putNextEntry(entry);
                try (InputStream in = Files.newInputStream(f)) {
                    for (int n; (n = in.read(buffer)) > 0; ) {
                        if (Thread.currentThread().isInterrupted()) {
                            throw new InterruptedIOException("Zipping was cancelled.");
                        }
                        out.write(buffer, 0, n);
                        done += n;
                        long now = System.nanoTime();
                        if (progress != null && total > 0 && now - lastReport > 100_000_000L) {
                            lastReport = now;
                            progress.accept(Math.min(1.0, (double) done / total));
                        }
                    }
                }
                out.closeEntry();
            }
            if (progress != null) {
                progress.accept(1.0);
            }
        } catch (ClosedByInterruptException e) {
            Files.deleteIfExists(partial);
            throw new InterruptedIOException("Zipping was cancelled.");
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(partial);
            throw e;
        }
        Files.move(partial, zip, StandardCopyOption.REPLACE_EXISTING);
        return zip;
    }

    private static String entryName(Path serverDir, Path path) {
        return serverDir.relativize(path).toString().replace('\\', '/');
    }

    /** {@code serverDir/name} if {@code name} is a plain folder name, and not something like {@code ../x}. */
    private static Path childOf(Path serverDir, String name) {
        if (name.equals(".") || name.equals("..")) {
            return null;
        }
        try {
            Path child = serverDir.resolve(name);
            return serverDir.equals(child.getParent()) ? child : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static boolean looksLikeWorld(Path dir) {
        return isWorld(dir) || Files.isDirectory(dir.resolve("region"))
                || Files.isDirectory(dir.resolve("DIM-1")) || Files.isDirectory(dir.resolve("DIM1"));
    }

    private static void deleteTree(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted((a, b) -> b.getNameCount() - a.getNameCount()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) { }
    }
}
