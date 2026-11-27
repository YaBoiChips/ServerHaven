package serverhaven.core;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Talks to Mojang's public endpoints: the version manifest, per-version metadata and profile lookup. */
public final class MojangApi {
    private static final String MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
    /** The first release whose server asks for the EULA. */
    private static final String FIRST_SUPPORTED_RELEASE = "1.7.10";

    /** What we need to know to download and run a version's server. */
    public record ServerJar(String url, String sha1, long size, int javaMajor) {}

    private record Response(int status, String body) {}

    private MojangApi() {}

    /** Opens a GET connection with sensible timeouts. */
    static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(30_000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "ServerHaven/1.0");
        return c;
    }

    /** Turns low-level network failures into a message a person can act on. */
    static IOException friendly(IOException e, String url) {
        String host = URI.create(url).getHost();
        if (e instanceof UnknownHostException || e instanceof ConnectException || e instanceof SocketTimeoutException) {
            return new IOException("Couldn't reach " + host + ". Check your internet connection.", e);
        }
        return e;
    }

    /** All installable versions, newest first. */
    public static List<McVersion> fetchVersions() throws IOException {
        Map<String, Object> root = Json.asObject(parse(getOk(MANIFEST)));
        List<Object> all = Json.asArray(root.get("versions"));

        String cutoff = null;
        for (Object o : all) {
            Map<String, Object> v = Json.asObject(o);
            if (FIRST_SUPPORTED_RELEASE.equals(Json.asString(v.get("id")))) {
                cutoff = Json.asString(v.get("releaseTime"));
            }
        }

        List<McVersion> out = new ArrayList<>();
        for (Object o : all) {
            Map<String, Object> v = Json.asObject(o);
            String id = Json.asString(v.get("id"));
            String type = Json.asString(v.get("type"));
            String url = Json.asString(v.get("url"));
            String time = Json.asString(v.get("releaseTime"));
            if (id == null || url == null || time == null) {
                continue;
            }
            if (!"release".equals(type) && !"snapshot".equals(type)) {
                continue;
            }
            if (cutoff != null && time.compareTo(cutoff) < 0) {
                continue;
            }
            out.add(new McVersion(id, type, url, time));
        }
        if (out.isEmpty()) {
            throw new IOException("Mojang's version list was empty or in an unexpected format.");
        }
        return out;
    }

    /** Looks up the server.jar download for a version. */
    public static ServerJar fetchServerJar(McVersion version) throws IOException {
        Map<String, Object> root = Json.asObject(parse(getOk(version.url())));
        Map<String, Object> server = Json.asObject(Json.asObject(root.get("downloads")).get("server"));
        String url = Json.asString(server.get("url"));
        String sha1 = Json.asString(server.get("sha1"));
        if (url == null || sha1 == null) {
            throw new IOException("Minecraft " + version.id() + " has no downloadable server.jar.");
        }
        int java = (int) Json.asLong(Json.asObject(root.get("javaVersion")).get("majorVersion"), 8);
        return new ServerJar(url, sha1, Json.asLong(server.get("size"), -1), java);
    }

    /** Finds a Minecraft account by name. */
    public static Optional<Whitelist.Entry> lookupPlayer(String name) throws IOException {
        String url = "https://api.mojang.com/users/profiles/minecraft/" + URLEncoder.encode(name, StandardCharsets.UTF_8);
        Response r = get(url);
        if (r.status() == 404 || r.status() == 204) {
            return Optional.empty();
        }
        if (r.status() == 429) {
            throw new IOException("Mojang is rate-limiting profile lookups. Try again in a minute.");
        }
        if (r.status() != 200) {
            throw new IOException("Mojang's profile service returned HTTP " + r.status() + ".");
        }
        Map<String, Object> body = Json.asObject(parse(r.body()));
        String id = Json.asString(body.get("id"));
        String realName = Json.asString(body.get("name"));
        if (id == null || realName == null || id.length() != 32) {
            return Optional.empty();
        }
        return Optional.of(new Whitelist.Entry(Whitelist.dashed(id), realName));
    }

    /** GETs a URL and returns its body; anything other than HTTP 200 is an error. */
    static String getOk(String url) throws IOException {
        Response r = get(url);
        if (r.status() != 200) {
            throw new IOException("HTTP " + r.status() + " from " + URI.create(url).getHost());
        }
        return r.body();
    }

    /** Like {@link #getOk}, but a missing file (404) gives null. */
    static String getOrNull(String url) throws IOException {
        Response r = get(url);
        if (r.status() == 404) {
            return null;
        }
        if (r.status() != 200) {
            throw new IOException("HTTP " + r.status() + " from " + URI.create(url).getHost());
        }
        return r.body();
    }

    private static Response get(String url) throws IOException {
        HttpURLConnection c = open(url);
        try {
            int status = c.getResponseCode();
            try (InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream()) {
                String body = in == null ? "" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
                return new Response(status, body);
            }
        } catch (IOException e) {
            throw friendly(e, url);
        } finally {
            c.disconnect();
        }
    }

    private static Object parse(String body) throws IOException {
        try {
            return Json.parse(body);
        } catch (IllegalArgumentException e) {
            throw new IOException("Mojang sent a response we couldn't read. " + e.getMessage(), e);
        }
    }
}
