package serverhaven.core;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The picture a mod calls its icon. A mod jar names it in its descriptor (the {@code icon} of a fabric.mod.json, the
 * {@code logoFile} of a mods.toml or mcmod.info) and carries the file itself, so nothing is downloaded. Plugins for
 * Bukkit, Spigot and Paper have no icon. A mod found on Modrinth has one at an address ({@link #download}).
 */
public final class ModIcon {
    private static final String NOT_SHOWN = "That isn't a picture Server Haven can show (WebP and SVG aren't supported).";
    private static final int MAX_ENTRY_BYTES = 2 * 1024 * 1024;
    private static final int MAX_DESCRIPTOR_BYTES = 512 * 1024;
    private static final Pattern LOGO_FILE = Pattern.compile("(?m)^\\s*logoFile\\s*=\\s*[\"']([^\"'\\r\\n]+)[\"']");

    private ModIcon() {}

    /** The icon the jar carries, scaled down to at most 64 x 64, or null if it has none or it can't be read. */
    public static BufferedImage read(Path jar) {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            String path = iconPath(zip);
            if (path == null) {
                return null;
            }
            byte[] data = bytes(zip, path, MAX_ENTRY_BYTES);
            return data == null ? null : Images.decode(data);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Downloads a mod's icon from an official download host (cdn.modrinth.com), scaled down to at most 64 x 64. */
    public static BufferedImage download(String url) throws IOException {
        if (url == null || !Http.downloadAllowed(url)) {
            throw new IOException("Server Haven only loads icons from the official sites (over https)" + hostNote(url));
        }
        String path = URI.create(url).getPath();
        String lower = path == null ? "" : path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".webp") || lower.endsWith(".svg")) {
            throw new IOException(NOT_SHOWN); // don't download what can't be shown
        }
        BufferedImage image = Images.decode(Http.getBytes(url, MAX_ENTRY_BYTES));
        if (image == null) {
            throw new IOException(NOT_SHOWN);
        }
        return image;
    }

    /** ", and this one is on example.com." for an address that has a host, else just a full stop. */
    private static String hostNote(String url) {
        try {
            String host = url == null ? null : URI.create(url).getHost();
            return host == null || host.isEmpty() ? "." : ", and this one is on " + host + ".";
        } catch (IllegalArgumentException e) {
            return ".";
        }
    }

    // --- finding the icon in a jar ----------------------------------------------------------------------------

    static String iconPath(ZipFile zip) throws IOException {
        String text;
        if ((text = text(zip, "fabric.mod.json")) != null) {
            return fabric(Json.asObject(Json.parse(text)).get("icon"));
        }
        if ((text = text(zip, "quilt.mod.json")) != null) {
            Map<String, Object> loader = Json.asObject(Json.asObject(Json.parse(text)).get("quilt_loader"));
            return fabric(Json.asObject(loader.get("metadata")).get("icon"));
        }
        String toml = text(zip, "META-INF/neoforge.mods.toml");
        if (toml == null) {
            toml = text(zip, "META-INF/mods.toml");
        }
        if (toml != null) {
            Matcher m = LOGO_FILE.matcher(toml);
            return m.find() ? clean(m.group(1)) : null;
        }
        if ((text = text(zip, "mcmod.info")) != null) {
            Object root = Json.parse(text);
            List<Object> mods = root instanceof List<?> ? Json.asArray(root) : Json.asArray(Json.asObject(root).get("modList"));
            for (Object o : mods) {
                String logo = Json.asString(Json.asObject(o).get("logoFile"));
                if (logo != null && !logo.isBlank()) {
                    return clean(logo);
                }
            }
        }
        return null;
    }

    /** A Fabric icon is a path, or a map from a size ("16", "128") to a path; the biggest one wins. */
    private static String fabric(Object icon) {
        if (icon instanceof String s) {
            return clean(s);
        }
        String best = null;
        long bestSize = -1;
        for (Map.Entry<String, Object> e : Json.asObject(icon).entrySet()) {
            String path = Json.asString(e.getValue());
            long size = parseSize(e.getKey());
            if (path != null && size > bestSize) {
                best = path;
                bestSize = size;
            }
        }
        return best == null ? null : clean(best);
    }

    private static long parseSize(String key) {
        try {
            return Long.parseLong(key.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String clean(String path) {
        String p = path.strip().replace('\\', '/');
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        return p.isEmpty() ? null : p;
    }

    // --- reading from the zip --------------------------------------------------------------------------------

    private static String text(ZipFile zip, String name) throws IOException {
        byte[] data = bytes(zip, name, MAX_DESCRIPTOR_BYTES);
        if (data == null) {
            return null;
        }
        String s = new String(data, StandardCharsets.UTF_8);
        return s.startsWith("﻿") ? s.substring(1) : s;
    }

    /** The bytes of an entry, or null if it is missing, a folder, or bigger than {@code max}. */
    private static byte[] bytes(ZipFile zip, String name, int max) throws IOException {
        ZipEntry e = zip.getEntry(name);
        if (e == null || e.isDirectory() || e.getSize() > max) {
            return null;
        }
        try (InputStream in = zip.getInputStream(e)) {
            byte[] data = in.readNBytes(max + 1);
            return data.length > max ? null : data;
        }
    }
}
