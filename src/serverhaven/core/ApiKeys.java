package serverhaven.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The CurseForge API key, needed only to import a CurseForge modpack (finding mods uses Modrinth, which needs no key).
 * CurseForge gives every developer or user their own key, so the app doesn't ship one: it is read from the
 * {@code CURSEFORGE_API_KEY} environment variable, or from a file in the Server Haven folder that the modpack import
 * writes when the key is pasted in. It is never put in the source or in a server's folder.
 */
public final class ApiKeys {
    public static final String ENV = "CURSEFORGE_API_KEY";

    private ApiKeys() {}

    static Path curseForgeFile() {
        return Path.of(System.getProperty("user.home"), "ServerHaven", "curseforge-api-key.txt");
    }

    /** The key, or an empty string if there is none. */
    public static String curseForge() {
        String env = System.getenv(ENV);
        if (env != null && !env.isBlank()) {
            return env.strip();
        }
        try {
            Path file = curseForgeFile();
            if (Files.isRegularFile(file)) {
                return Files.readString(file, StandardCharsets.UTF_8).strip();
            }
        } catch (IOException ignored) { }
        return "";
    }

    public static boolean hasCurseForge() {
        return !curseForge().isEmpty();
    }

    /** Remembers the key for next time. A blank key forgets it. */
    public static void saveCurseForge(String key) throws IOException {
        Path file = curseForgeFile();
        String clean = key == null ? "" : key.strip();
        if (clean.isEmpty()) {
            Files.deleteIfExists(file);
            return;
        }
        if (clean.length() > 200 || clean.chars().anyMatch(c -> c < 0x21 || c > 0x7e)) {
            throw new IOException("That doesn't look like a CurseForge API key. Paste only the key.");
        }
        Files.createDirectories(file.getParent());
        Files.writeString(file, clean + System.lineSeparator(), StandardCharsets.UTF_8);
    }
}
