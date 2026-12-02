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
                       List<String> gameVersions, int releaseType) {
        /** CurseForge tags a file "Client" or "Server" (or both) when its author says where it runs. */
        public boolean clientOnly() {
            return gameVersions.contains("Client") && !gameVersions.contains("Server");
        }

        /** Whether this is a finished release (CurseForge's type 1), as opposed to a beta (2) or alpha (3). */
        public boolean release() {
            return releaseType == 1;
        }
    }

    /** A data pack's project, as a search lists it. */
    public record DataPack(long id, String name, String summary, String author, long downloads, String website, String logoUrl,
                           List<FileRef> files) {
        public String page() {
            return website.isEmpty() ? "https://www.curseforge.com/projects/" + id : website;
        }
    }

    /** One of the files CurseForge names in a project for a Minecraft version, before the file itself is looked up. */
    public record FileRef(long fileId, String gameVersion, int releaseType) {}

    /** A data pack together with the file that would be installed. */
    public record DataPackCandidate(DataPack pack, File file) {}

    public record DataPackPage(List<DataPackCandidate> items, int next, boolean more) {}

    /** CurseForge's number for the Minecraft game and for its "Data Packs" class. */
    private static final int GAME_MINECRAFT = 432;
    private static final int CLASS_DATA_PACKS = 6945;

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

    /** CurseForge's number for the loader of a server type (Forge 1, Fabric 4, NeoForge 6), or 0 for a type that has none. */
    public static int loaderType(ServerType type) {
        return switch (type) {
            case FORGE -> 1;
            case FABRIC -> 4;
            case NEOFORGE -> 6;
            default -> 0;
        };
    }

    /**
     * Data packs whose name matches {@code query} (the most downloaded first when it is blank) that have a file for {@code
     * mcVersion}, each with that file. A pack whose newest file for the version isn't a zip is left out.
     */
    public static DataPackPage searchDataPacks(String query, String mcVersion, int index, int limit) throws IOException {
        boolean blank = query == null || query.isBlank();
        String url = base() + "/v1/mods/search?gameId=" + GAME_MINECRAFT + "&classId=" + CLASS_DATA_PACKS + "&gameVersion=" + enc(mcVersion)
                + "&pageSize=" + limit + "&index=" + index + "&sortField=" + (blank ? 6 : 2) + "&sortOrder=desc"
                + (blank ? "" : "&searchFilter=" + enc(query.strip()));
        Map<String, Object> root = Json.asObject(call(url, null));
        List<DataPack> packs = new java.util.ArrayList<>();
        for (Object o : Json.asArray(root.get("data"))) {
            DataPack p = parseDataPack(Json.asObject(o), mcVersion);
            if (p != null) {
                packs.add(p);
            }
        }
        Map<String, Object> paging = Json.asObject(root.get("pagination"));
        int next = index + (int) Json.asLong(paging.get("resultCount"), packs.size());
        boolean more = next < Json.asLong(paging.get("totalCount"), 0) && !Json.asArray(root.get("data")).isEmpty();

        Map<Long, File> files = filesById(packs.stream().map(p -> p.files().get(0).fileId()).distinct().toList());
        List<DataPackCandidate> items = new java.util.ArrayList<>();
        for (DataPack p : packs) {
            File f = files.get(p.files().get(0).fileId());
            if (f != null && f.fileName().toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
                items.add(new DataPackCandidate(p, f));
            }
        }
        return new DataPackPage(items, next, more);
    }

    /**
     * The newest file of a project that CurseForge lists for Minecraft {@code gameVersion} (and, if {@code loaderType} isn't
     * 0, that loader): a release if there is one, else the newest beta or alpha. Null if there is none.
     */
    public static File newestFile(long modId, String gameVersion, int loaderType) throws IOException {
        String url = base() + "/v1/mods/" + modId + "/files?gameVersion=" + enc(gameVersion) + (loaderType == 0 ? "" : "&modLoaderType=" + loaderType)
                + "&pageSize=50";
        File best = null;
        for (Object o : Json.asArray(Json.asObject(call(url, null)).get("data"))) {
            File f = parseFile(Json.asObject(o));
            if (f == null || f.clientOnly() || !f.gameVersions().contains(gameVersion)) {
                continue;
            }
            if (best == null || (f.release() && !best.release()) || (f.release() == best.release() && f.id() > best.id())) {
                best = f;
            }
        }
        return best;
    }

    // --- reading answers ------------------------------------------------------------------------------------

    /** The project, with its files for {@code mcVersion} best first; null if it has none for that version. */
    static DataPack parseDataPack(Map<String, Object> o, String mcVersion) {
        long id = Json.asLong(o.get("id"), 0);
        String name = Json.asString(o.get("name"));
        if (id == 0 || name == null) {
            return null;
        }
        List<FileRef> files = new java.util.ArrayList<>();
        for (Object f : Json.asArray(o.get("latestFilesIndexes"))) {
            Map<String, Object> m = Json.asObject(f);
            long fileId = Json.asLong(m.get("fileId"), 0);
            if (fileId != 0 && mcVersion.equals(Json.asString(m.get("gameVersion")))) {
                files.add(new FileRef(fileId, mcVersion, (int) Json.asLong(m.get("releaseType"), 1)));
            }
        }
        if (files.isEmpty()) {
            return null;
        }
        files.sort((a, b) -> a.releaseType() != b.releaseType() ? Integer.compare(a.releaseType(), b.releaseType()) : Long.compare(b.fileId(), a.fileId()));
        String author = "";
        for (Object a : Json.asArray(o.get("authors"))) {
            author = Json.asString(Json.asObject(a).get("name"));
            break;
        }
        Map<String, Object> logo = Json.asObject(o.get("logo"));
        String logoUrl = Json.asString(logo.get("thumbnailUrl"));
        if (logoUrl == null) {
            logoUrl = Json.asString(logo.get("url"));
        }
        String website = Json.asString(Json.asObject(o.get("links")).get("websiteUrl"));
        String summary = Json.asString(o.get("summary"));
        return new DataPack(id, name, summary == null ? "" : summary, author == null ? "" : author, Json.asLong(o.get("downloadCount"), 0),
                website == null ? "" : website, logoUrl, files);
    }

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
                Json.asString(o.get("downloadUrl")), sha1, Json.asLong(o.get("fileLength"), -1), versions,
                (int) Json.asLong(o.get("releaseType"), 1));
    }

    // --- talking to the server ------------------------------------------------------------------------------

    /** Asks CurseForge: a POST of {@code postBody}, or a GET when it is null. */
    private static Object call(String url, String postBody) throws IOException {
        String key = ApiKeys.curseForge();
        if (key.isEmpty()) {
            throw new MissingKeyException();
        }
        Http.Response r = postBody == null ? Http.get(url, Map.of("x-api-key", key)) : Http.postJson(url, Map.of("x-api-key", key), postBody);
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

    private static String enc(String s) {
        return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
    }
}
