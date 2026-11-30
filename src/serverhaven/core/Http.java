package serverhaven.core;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/** Small JSON-over-HTTP helpers and the list of hosts mods and plugins may be downloaded from. */
final class Http {
    record Response(int status, String body) {}

    private static final int MAX_BODY = 32 * 1024 * 1024;

    private Http() {}

    static Response get(String url, Map<String, String> headers) throws IOException {
        return send(url, headers, null);
    }

    static Response postJson(String url, Map<String, String> headers, String json) throws IOException {
        return send(url, headers, json);
    }

    private static Response send(String url, Map<String, String> headers, String json) throws IOException {
        HttpURLConnection c = MojangApi.open(url);
        try {
            c.setRequestProperty("Accept", "application/json");
            headers.forEach(c::setRequestProperty);
            if (json != null) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
            }
            int status = c.getResponseCode();
            try (InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream()) {
                String body = in == null ? "" : new String(in.readNBytes(MAX_BODY), StandardCharsets.UTF_8);
                return new Response(status, body);
            }
        } catch (IOException e) {
            throw MojangApi.friendly(e, url);
        } finally {
            c.disconnect();
        }
    }

    /** The bytes at {@code url}, which must be 200 OK and no bigger than {@code max}. */
    static byte[] getBytes(String url, int max) throws IOException {
        HttpURLConnection c = MojangApi.open(url);
        try {
            int status = c.getResponseCode();
            if (status != 200) {
                throw new IOException("The server answered HTTP " + status + ".");
            }
            if (c.getContentLengthLong() > max) {
                throw new IOException("That file is too big.");
            }
            try (InputStream in = c.getInputStream()) {
                byte[] data = in.readNBytes(max + 1);
                if (data.length > max) {
                    throw new IOException("That file is too big.");
                }
                return data;
            }
        } catch (IOException e) {
            throw MojangApi.friendly(e, url);
        } finally {
            c.disconnect();
        }
    }

    static Object parse(String body, String who) throws IOException {
        try {
            return Json.parse(body);
        } catch (IllegalArgumentException e) {
            throw new IOException(who + " sent an answer that couldn't be read. " + e.getMessage(), e);
        }
    }

    /**
     * Whether a file may be downloaded from this address: https from a download host of CurseForge, Modrinth, Hangar,
     * GitHub or GitLab. {@code serverhaven.allowed.hosts} (comma separated) adds more, for testing.
     */
    static boolean downloadAllowed(String url) {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String extra = System.getProperty("serverhaven.allowed.hosts", "");
            for (String h : extra.split(",")) {
                if (!h.isBlank() && h.strip().equalsIgnoreCase(host)) {
                    return scheme.equals("http") || scheme.equals("https");
                }
            }
            if (!scheme.equals("https")) {
                return false;
            }
            return host.equals("cdn.modrinth.com") || host.equals("github.com") || host.equals("raw.githubusercontent.com")
                    || host.equals("gitlab.com") || host.equals("hangarcdn.papermc.io") || host.equals("hangar.papermc.io")
                    || host.equals("forgecdn.net") || host.endsWith(".forgecdn.net") || host.equals("release-assets.githubusercontent.com")
                    || host.equals("objects.githubusercontent.com");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
