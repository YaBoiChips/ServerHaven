package serverhaven.core;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The part of CurseForge (api.curseforge.com) that importing a CurseForge modpack needs: a pack lists its mods by
 * number, and only CurseForge can say what those numbers are and where to download them. CurseForge answers only apps
 * that have an API key, which Server Haven carries for all its users (see {@link ApiKeys}), so this is used for
 * CurseForge packs and for nothing else. Finding mods to install uses {@link Modrinth}, which needs no key.
 */
public final class CurseForge {
    /** This build of Server Haven has no API key. */
    public static final class MissingKeyException extends IOException {
        private static final long serialVersionUID = 1L;

        public MissingKeyException() {
            super("This copy of Server Haven was built without a CurseForge key, so it can't read CurseForge modpacks. "
                    + "Modpacks from Modrinth (.mrpack) still work.");
        }
    }

    /** CurseForge turned the API key down. */
    public static final class KeyRejectedException extends IOException {
        private static final long serialVersionUID = 1L;

        public KeyRejectedException() {
            super("CurseForge didn't accept the key this copy of Server Haven uses. It may have been withdrawn, so look for a newer "
                    + "version of Server Haven. Modpacks from Modrinth (.mrpack) still work.");
        }
    }

    /** One downloadable file of a mod. {@code url} is null when the author doesn't let other apps download it. */
    public record File(long id, long modId, String displayName, String fileName, String url, String sha1, long size,
                       List<String> gameVersions) {
        /** CurseForge tags a file "Client" or "Server" (or both) when its author says where it runs. */
        public boolean clientOnly() {
            return gameVersions.contains("Client") && !gameVersions.contains("Server");
        }
    }

    public record Mod(long id, String name, String website) {
        public String page() {
            return website.isEmpty() ? "https://www.curseforge.com/projects/" + id : website;
        }
    }

    private CurseForge() {}

    static String base() {
        return System.getProperty("serverhaven.curseforge.url", "https://api.curseforge.com");
    }

    /** Looks up files by id, in one request. A file that CurseForge no longer has is missing from the result. */
    public static Map<Long, File> filesById(List<Long> ids) throws IOException {
        Map<Long, File> out = new HashMap<>();
        for (int from = 0; from < ids.size(); from += 200) {
            List<Long> part = ids.subList(from, Math.min(ids.size(), from + 200));
            String body = "{\"fileIds\":[" + part.stream().map(String::valueOf).collect(Collectors.joining(",")) + "]}";
            for (Object o : Json.asArray(Json.asObject(call(base() + "/v1/mods/files", body)).get("data"))) {
                File f = parseFile(Json.asObject(o));
                if (f != null) {
                    out.put(f.id(), f);
                }
            }
        }
        return out;
    }

    /** Looks up mods by id, in one request. */
    public static Map<Long, Mod> modsById(List<Long> ids) throws IOException {
        Map<Long, Mod> out = new HashMap<>();
        for (int from = 0; from < ids.size(); from += 200) {
            List<Long> part = ids.subList(from, Math.min(ids.size(), from + 200));
            String body = "{\"modIds\":[" + part.stream().map(String::valueOf).collect(Collectors.joining(",")) + "]}";
            for (Object o : Json.asArray(Json.asObject(call(base() + "/v1/mods", body)).get("data"))) {
                Mod m = parseMod(Json.asObject(o));
                if (m != null) {
                    out.put(m.id(), m);
                }
            }
        }
        return out;
    }

    // --- reading answers ------------------------------------------------------------------------------------

    static Mod parseMod(Map<String, Object> o) {
        long id = Json.asLong(o.get("id"), 0);
        String name = Json.asString(o.get("name"));
        if (id == 0 || name == null) {
            return null;
        }
        String website = Json.asString(Json.asObject(o.get("links")).get("websiteUrl"));
        return new Mod(id, name, website == null ? "" : website);
    }

    static File parseFile(Map<String, Object> o) {
        long id = Json.asLong(o.get("id"), 0);
        String fileName = Json.asString(o.get("fileName"));
        if (id == 0 || fileName == null) {
            return null;
        }
        String sha1 = null;
        for (Object h : Json.asArray(o.get("hashes"))) {
            Map<String, Object> hash = Json.asObject(h);
            if (Json.asLong(hash.get("algo"), 0) == 1) {
                sha1 = Json.asString(hash.get("value"));
            }
        }
        List<String> versions = new java.util.ArrayList<>();
        for (Object v : Json.asArray(o.get("gameVersions"))) {
            if (v instanceof String s) {
                versions.add(s);
            }
        }
        String display = Json.asString(o.get("displayName"));
        return new File(id, Json.asLong(o.get("modId"), 0), display == null ? fileName : display, fileName,
                Json.asString(o.get("downloadUrl")), sha1, Json.asLong(o.get("fileLength"), -1), versions);
    }

    // --- talking to the server ------------------------------------------------------------------------------

    private static Object call(String url, String postBody) throws IOException {
        String key = ApiKeys.curseForge();
        if (key.isEmpty()) {
            throw new MissingKeyException();
        }
        Http.Response r = Http.postJson(url, Map.of("x-api-key", key), postBody);
        if (r.status() == 401 || r.status() == 403) {
            throw new KeyRejectedException();
        }
        if (r.status() == 429) {
            throw new IOException("CurseForge asks to slow down. Try again in a minute.");
        }
        if (r.status() != 200) {
            throw new IOException("CurseForge answered HTTP " + r.status() + ".");
        }
        return Http.parse(r.body(), "CurseForge");
    }
}
