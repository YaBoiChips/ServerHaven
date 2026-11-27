package serverhaven.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Reads and writes whitelist.json, and turns player names into the UUIDs the server needs. */
public final class Whitelist {
    public record Entry(String uuid, String name) {}

    private static final Pattern VALID_NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

    private Whitelist() {}

    public static boolean isValidName(String name) {
        return name != null && VALID_NAME.matcher(name).matches();
    }

    public static List<Entry> read(Path serverDir) throws IOException {
        Path file = serverDir.resolve("whitelist.json");
        List<Entry> out = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return out;
        }
        String text = Files.readString(file, StandardCharsets.UTF_8).strip();
        if (text.isEmpty()) {
            return out;
        }
        try {
            for (Object o : Json.asArray(Json.parse(text))) {
                Map<String, Object> m = Json.asObject(o);
                String name = Json.asString(m.get("name"));
                if (name != null) {
                    String uuid = Json.asString(m.get("uuid"));
                    out.add(new Entry(uuid == null ? "" : uuid, name));
                }
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("whitelist.json isn't valid JSON: " + e.getMessage(), e);
        }
        return out;
    }

    /** Writes the file in the same shape the server uses. */
    public static void write(Path serverDir, List<Entry> entries) throws IOException {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            sb.append(i == 0 ? "\n" : ",\n")
                    .append("  {\n")
                    .append("    \"uuid\": ").append(Json.quote(e.uuid())).append(",\n")
                    .append("    \"name\": ").append(Json.quote(e.name())).append('\n')
                    .append("  }");
        }
        sb.append(entries.isEmpty() ? "]" : "\n]").append('\n');
        Files.writeString(serverDir.resolve("whitelist.json"), sb, StandardCharsets.UTF_8);
    }

    /** Finds the account for a name. */
    public static Optional<Entry> resolve(String name, boolean onlineMode) throws IOException {
        if (!onlineMode) {
            return Optional.of(new Entry(offlineUuid(name).toString(), name));
        }
        return MojangApi.lookupPlayer(name);
    }

    /** Whether the server at this path verifies players with Mojang (the default). */
    public static boolean isOnlineMode(Path propertiesFile) {
        try {
            if (Files.isRegularFile(propertiesFile)) {
                return !"false".equalsIgnoreCase(PropertiesFile.load(propertiesFile).get("online-mode"));
            }
        } catch (IOException ignored) { }
        return true;
    }

    public static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /** Turns Mojang's 32-character hex id into the dashed UUID form. */
    static String dashed(String hex) {
        return hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16)
                + "-" + hex.substring(16, 20) + "-" + hex.substring(20);
    }
}
