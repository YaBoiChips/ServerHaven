package serverhaven.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The CurseForge API key, needed only to import a CurseForge modpack (finding mods uses Modrinth, which needs no key).
 * Server Haven uses one key for all its users and never asks for one. It is kept in the resource file
 * {@code curseforge.key} next to this class, which is packed into the program when it is built. That file is listed in
 * .gitignore so the key doesn't end up in the repository; a build made from a fresh checkout has no key until the file is
 * added, and says so when a CurseForge pack is imported. A key in the {@code CURSEFORGE_API_KEY} environment variable, or in
 * {@code ServerHaven/curseforge-api-key.txt} in the user's home folder, is used instead of the built-in one (for example to
 * test with another key). The key is never put in a server's folder.
 */
public final class ApiKeys {
    public static final String ENV = "CURSEFORGE_API_KEY";
    private static final String BUILT_IN = "curseforge.key";

    private ApiKeys() {}

    static Path curseForgeFile() {
        return Path.of(System.getProperty("user.home"), "ServerHaven", "curseforge-api-key.txt");
    }

    /** The key to use, or an empty string if this build has none. */
    public static String curseForge() {
        String env = System.getenv(ENV);
        if (env != null && !env.isBlank()) {
            return env.strip();
        }
        try {
            Path file = curseForgeFile();
            if (Files.isRegularFile(file)) {
                String own = Files.readString(file, StandardCharsets.UTF_8).strip();
                if (!own.isEmpty()) {
                    return own;
                }
            }
        } catch (IOException ignored) { }
        return builtIn();
    }

    /** The key packed into the program: the first line of {@code curseforge.key} that isn't blank or a # comment. */
    static String builtIn() {
        try (InputStream in = ApiKeys.class.getResourceAsStream(BUILT_IN)) {
            if (in == null) {
                return "";
            }
            for (String line : new String(in.readNBytes(4096), StandardCharsets.UTF_8).split("\\R")) {
                String key = line.strip();
                if (key.startsWith("﻿")) {
                    key = key.substring(1).strip();
                }
                if (!key.isEmpty() && !key.startsWith("#")) {
                    return key;
                }
            }
        } catch (IOException ignored) { }
        return "";
    }
}
