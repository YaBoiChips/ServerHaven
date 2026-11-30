package serverhaven.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * What a plugin or mod jar says about itself: its name, version and a one-line description, read from the file the
 * jar carries for its loader (plugin.yml for Bukkit, fabric.mod.json, mods.toml for Forge and NeoForge, or the old
 * mcmod.info). Any of the three may be blank.
 */
public record ModInfo(String name, String version, String description, String id) {
    public static final ModInfo NONE = new ModInfo("", "", "", "");

    public ModInfo(String name, String version, String description) {
        this(name, version, description, "");
    }

    private static final int MAX_DESCRIPTOR_BYTES = 512 * 1024;
    private static final int MAX_TEXT = 300;

    /** Reads the jar's descriptor; a jar that can't be read, or has none, gives {@link #NONE}. */
    public static ModInfo read(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            String text;
            if ((text = entry(zip, "plugin.yml")) != null || (text = entry(zip, "paper-plugin.yml")) != null) {
                return fromYaml(text);
            }
            if ((text = entry(zip, "fabric.mod.json")) != null) {
                return fromFabric(text);
            }
            String toml = entry(zip, "META-INF/neoforge.mods.toml");
            if (toml == null) {
                toml = entry(zip, "META-INF/mods.toml");
            }
            if (toml != null) {
                ModInfo info = fromToml(toml);
                if (info.version().isEmpty()) {
                    String manifest = entry(zip, "META-INF/MANIFEST.MF");
                    String fromManifest = manifest == null ? "" : manifestVersion(manifest);
                    return new ModInfo(info.name(), fromManifest, info.description(), info.id());
                }
                return info;
            }
            if ((text = entry(zip, "mcmod.info")) != null) {
                return fromMcmod(text);
            }
        } catch (IOException | RuntimeException ignored) { }
        return NONE;
    }

    /**
     * Whether the jar says it is for the game client only: {@code "environment": "client"} in a Fabric mod, or the same
     * under {@code minecraft} in a Quilt mod. A server that loads such a mod may crash, so imports leave these out.
     */
    public static boolean isClientOnly(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            String fabric = entry(zip, "fabric.mod.json");
            if (fabric != null) {
                return "client".equals(Json.asString(Json.asObject(Json.parse(fabric)).get("environment")));
            }
            String quilt = entry(zip, "quilt.mod.json");
            if (quilt != null) {
                Map<String, Object> minecraft = Json.asObject(Json.asObject(Json.parse(quilt)).get("minecraft"));
                return "client".equals(Json.asString(minecraft.get("environment")));
            }
        } catch (IOException | RuntimeException ignored) { }
        return false;
    }

    private static String entry(ZipFile zip, String name) throws IOException {
        ZipEntry e = zip.getEntry(name);
        if (e == null || e.getSize() > MAX_DESCRIPTOR_BYTES) {
            return null;
        }
        try (InputStream in = zip.getInputStream(e)) {
            String s = new String(in.readNBytes(MAX_DESCRIPTOR_BYTES), StandardCharsets.UTF_8);
            return s.startsWith("﻿") ? s.substring(1) : s;
        }
    }

    /** The top-level {@code name:}, {@code version:} and {@code description:} lines of a plugin.yml. */
    static ModInfo fromYaml(String text) {
        Map<String, String> top = new HashMap<>();
        for (String line : text.split("\\R")) {
            if (line.isEmpty() || line.charAt(0) == ' ' || line.charAt(0) == '\t' || line.charAt(0) == '#') {
                continue;
            }
            int colon = line.indexOf(':');
            if (colon > 0) {
                top.putIfAbsent(line.substring(0, colon).strip(), unquote(line.substring(colon + 1).strip()));
            }
        }
        return new ModInfo(clean(top.get("name")), clean(top.get("version")), clean(top.get("description")), clean(top.get("name")));
    }

    static ModInfo fromFabric(String text) {
        Map<String, Object> o = Json.asObject(Json.parse(text));
        String name = clean(Json.asString(o.get("name")));
        if (name.isEmpty()) {
            name = clean(Json.asString(o.get("id")));
        }
        return new ModInfo(name, clean(Json.asString(o.get("version"))), clean(Json.asString(o.get("description"))), clean(Json.asString(o.get("id"))));
    }

    /** The first {@code [[mods]]} table of a mods.toml. */
    static ModInfo fromToml(String text) {
        String[] lines = text.split("\\R");
        boolean inMods = false;
        Map<String, String> kv = new HashMap<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.startsWith("[")) {
                if (inMods && !kv.isEmpty()) {
                    break;
                }
                inMods = line.startsWith("[[mods]]");
                continue;
            }
            int eq = line.indexOf('=');
            if (!inMods || line.startsWith("#") || eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).strip();
            String raw = line.substring(eq + 1).strip();
            if (!List.of("displayName", "version", "modId", "description").contains(key)) {
                continue;
            }
            if (raw.startsWith("'''") || raw.startsWith("\"\"\"")) {
                String delimiter = raw.substring(0, 3);
                StringBuilder body = new StringBuilder(raw.substring(3));
                while (body.indexOf(delimiter) < 0 && i + 1 < lines.length) {
                    body.append('\n').append(lines[++i]);
                }
                int end = body.indexOf(delimiter);
                String content = end < 0 ? body.toString() : body.substring(0, end);
                kv.putIfAbsent(key, content.lines().map(String::strip).filter(s -> !s.isEmpty()).findFirst().orElse(""));
            } else {
                kv.putIfAbsent(key, tomlValue(raw));
            }
        }
        String name = clean(kv.get("displayName"));
        if (name.isEmpty()) {
            name = clean(kv.get("modId"));
        }
        return new ModInfo(name, clean(kv.get("version")), clean(kv.get("description")), clean(kv.get("modId")));
    }

    /** The first entry of an old Forge mcmod.info, which is either a list of mods or an object holding {@code modList}. */
    static ModInfo fromMcmod(String text) {
        Object root = Json.parse(text);
        List<Object> mods = root instanceof List<?> ? Json.asArray(root) : Json.asArray(Json.asObject(root).get("modList"));
        if (mods.isEmpty()) {
            return NONE;
        }
        Map<String, Object> first = Json.asObject(mods.get(0));
        return new ModInfo(clean(Json.asString(first.get("name"))), clean(Json.asString(first.get("version"))),
                clean(Json.asString(first.get("description"))), clean(Json.asString(first.get("modid"))));
    }

    private static String manifestVersion(String manifest) {
        for (String line : manifest.split("\\R")) {
            if (line.regionMatches(true, 0, "Implementation-Version:", 0, 23)) {
                return clean(line.substring(23).strip());
            }
        }
        return "";
    }

    private static String tomlValue(String raw) {
        if (raw.startsWith("\"") || raw.startsWith("'")) {
            char quote = raw.charAt(0);
            int end = raw.indexOf(quote, 1);
            while (quote == '"' && end > 0 && raw.charAt(end - 1) == '\\') {
                end = raw.indexOf(quote, end + 1);
            }
            return end < 0 ? raw.substring(1) : raw.substring(1, end);
        }
        int hash = raw.indexOf('#');
        return (hash < 0 ? raw : raw.substring(0, hash)).strip();
    }

    private static String unquote(String value) {
        if (value.length() >= 2 && (value.startsWith("'") && value.endsWith("'") || value.startsWith("\"") && value.endsWith("\""))) {
            return value.substring(1, value.length() - 1);
        }
        int hash = value.indexOf(" #");
        return hash < 0 ? value : value.substring(0, hash).strip();
    }

    /** Blank for missing values, YAML block markers and build-time placeholders such as ${version}. */
    private static String clean(String value) {
        if (value == null) {
            return "";
        }
        String v = value.strip();
        if (v.isEmpty() || v.contains("${") || v.equals(">") || v.equals("|") || v.equals(">-") || v.equals("|-")) {
            return "";
        }
        return v.length() > MAX_TEXT ? v.substring(0, MAX_TEXT - 3) + "..." : v;
    }
}
