package serverhaven.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Reads ops.json, the list of players the server treats as operators. */
public final class Ops {
    private Ops() {}

    /** The operators' names in lowercase. */
    public static Set<String> names(Path serverDir) {
        Set<String> out = new TreeSet<>();
        Path file = serverDir.resolve("ops.json");
        try {
            if (!Files.isRegularFile(file)) {
                return out;
            }
            String text = Files.readString(file, StandardCharsets.UTF_8).strip();
            if (text.isEmpty()) {
                return out;
            }
            for (Object o : Json.asArray(Json.parse(text))) {
                Map<String, Object> entry = Json.asObject(o);
                String name = Json.asString(entry.get("name"));
                if (name != null) {
                    out.add(name.toLowerCase(Locale.ROOT));
                }
            }
        } catch (IOException | IllegalArgumentException e) { }
        return out;
    }
}
