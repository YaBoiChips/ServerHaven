package serverhaven.core;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/** Deleting whole folders and saying what could not be deleted. */
final class FileTrees {
    private FileTrees() {}

    /** Deletes {@code dir} and everything inside it. */
    static List<String> delete(Path dir, Path last) throws IOException {
        List<String> failures = new ArrayList<>();
        if (!Files.exists(dir)) {
            return failures;
        }
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                if (!d.equals(dir) && (attrs.isSymbolicLink() || attrs.isOther())) {
                    remove(d, failures);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (!file.equals(last)) {
                    remove(file, failures);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                failures.add(file + " (" + reason(e) + ")");
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path d, IOException e) {
                if (!d.equals(dir) && failures.isEmpty()) {
                    remove(d, failures);
                } else if (!d.equals(dir)) {
                    try {
                        Files.deleteIfExists(d);
                    } catch (IOException ignored) { }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        if (failures.isEmpty()) {
            if (last != null) {
                remove(last, failures);
            }
            if (failures.isEmpty()) {
                remove(dir, new ArrayList<>());
            }
        }
        return failures;
    }

    /** Deletes one file or empty folder, trying a few times. */
    private static void remove(Path path, List<String> failures) {
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                Files.deleteIfExists(path);
                return;
            } catch (AccessDeniedException e) {
                last = e;
                path.toFile().setWritable(true);
            } catch (IOException e) {
                last = e;
            }
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        failures.add(path + " (" + reason(last) + ")");
    }

    private static String reason(IOException e) {
        if (e == null) {
            return "interrupted";
        }
        if (e instanceof AccessDeniedException) {
            return "in use or not allowed";
        }
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
