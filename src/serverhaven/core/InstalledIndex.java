package serverhaven.core;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Which jars in a server's plugins or mods folder Server Haven installed, and from where: the project and file ids
 * the site uses. That is how the Find tab knows what is already installed and when a newer file is available. It is
 * kept in {@code serverhaven-installed.properties} in the server's folder, by jar name (without any .disabled).
 */
public final class InstalledIndex {
    public static final String FILE = "serverhaven-installed.properties";

    public record Item(String source, String projectId, String fileId, String title) {
        String encode() {
            return String.join("|", clean(source), clean(projectId), clean(fileId), clean(title));
        }

        static Item decode(String value) {
            String[] p = value.split("\\|", 4);
            return p.length < 4 ? null : new Item(p[0], p[1], p[2], p[3]);
        }

        private static String clean(String s) {
            return s == null ? "" : s.replace("|", "/").replace("\n", " ").replace("\r", " ");
        }
    }

    private final Path file;
    private final Map<String, Item> items = new TreeMap<>();

    private InstalledIndex(Path file) {
        this.file = file;
    }

    /** Reads the index of the server in {@code serverDir}; a missing or unreadable file is an empty index. */
    public static InstalledIndex load(Path serverDir) {
        InstalledIndex index = new InstalledIndex(serverDir.resolve(FILE));
        if (Files.isRegularFile(index.file)) {
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(index.file, StandardCharsets.UTF_8)) {
                p.load(r);
                for (String key : p.stringPropertyNames()) {
                    Item item = Item.decode(p.getProperty(key));
                    if (item != null) {
                        index.items.put(key, item);
                    }
                }
            } catch (IOException | RuntimeException ignored) { }
        }
        return index;
    }

    private static String key(String jarName) {
        String n = jarName.endsWith(ModFolder.DISABLED) ? jarName.substring(0, jarName.length() - ModFolder.DISABLED.length()) : jarName;
        return n.toLowerCase(Locale.ROOT);
    }

    public synchronized Item get(String jarName) {
        return items.get(key(jarName));
    }

    /** The jar (lower case, as kept) and item of a project that was installed from {@code source}, or null. */
    public synchronized Map.Entry<String, Item> findProject(String source, String projectId) {
        for (Map.Entry<String, Item> e : items.entrySet()) {
            if (e.getValue().source().equals(source) && e.getValue().projectId().equals(projectId)) {
                return e;
            }
        }
        return null;
    }

    public synchronized void put(String jarName, Item item) {
        items.put(key(jarName), item);
    }

    public synchronized void remove(String jarName) {
        items.remove(key(jarName));
    }

    public synchronized void save() throws IOException {
        Properties p = new Properties();
        items.forEach((k, v) -> p.setProperty(k, v.encode()));
        Path part = file.resolveSibling(FILE + ".part");
        try (Writer w = Files.newBufferedWriter(part, StandardCharsets.UTF_8)) {
            p.store(w, "Jars installed by Server Haven");
        }
        Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
    }
}
