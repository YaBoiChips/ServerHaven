package serverhaven.core;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Modrinth (api.modrinth.com), used to find and install mods for Forge, Fabric and NeoForge servers. Its API is open,
 * so unlike CurseForge it needs no key. Only mods that have a version for the server's Minecraft version and loader
 * are listed, and mods that Modrinth marks as unsupported on servers (the ones for the game client only) are left out.
 */
public final class Modrinth {
    public record Dependency(String projectId, String versionId, boolean required) {}

    /** One version of a project: the file to download and what it needs. */
    public record Version(String id, String projectId, String name, String number, String type, String fileName, String url,
                          String sha512, String sha1, long size, List<Dependency> dependencies, List<String> gameVersions,
                          List<String> loaders) {
        /** Whether this is a finished release, as opposed to a beta or alpha. */
        public boolean release() {
            return "release".equalsIgnoreCase(type);
        }

        /** Whether the author lists this version as working with Minecraft {@code mcVersion}. */
        public boolean supports(String mcVersion) {
            return gameVersions.contains(mcVersion);
        }
    }

    public record Project(String id, String slug, String title, String description, String author, long downloads,
                          boolean clientOnly, String iconUrl) {
        public String page() {
            return "https://modrinth.com/mod/" + (slug.isEmpty() ? id : slug);
        }
    }

    /** A project together with the version that would be installed. */
    public record Candidate(Project project, Version version) {}

    /** One screenful of results. {@code next} is where to continue from; {@code hidden} counts client-only mods left out. */
    public record Page(List<Candidate> items, int next, boolean more, int hidden) {}

    private Modrinth() {}

    static String base() {
        return System.getProperty("serverhaven.modrinth.url", "https://api.modrinth.com");
    }

    /** Modrinth's name for a mod loader, or null for a server type that has no mods. */
    public static String loaderName(ServerType type) {
        return switch (type) {
            case FORGE -> "forge";
            case FABRIC -> "fabric";
            case NEOFORGE -> "neoforge";
            default -> null;
        };
    }

    public static boolean supports(ServerType type) {
        return loaderName(type) != null;
    }

    /**
     * Mods whose name matches {@code query} (the most downloaded first when it is blank) that have a version for
     * {@code mcVersion} and the loader of {@code type}, and are not for the game client only.
     */
    public static Page search(String query, ServerType type, String mcVersion, int offset, int limit) throws IOException {
        String loader = loaderName(type);
        if (loader == null) {
            throw new IOException(type.displayName() + " servers don't use mods.");
        }
        boolean blank = query == null || query.isBlank();
        String q = blank ? "" : query.strip();
        return searchProjects(q, modFacets(loader, mcVersion, "server_side!=unsupported"), loader, ".jar", mcVersion, offset, limit, true,
                () -> clientOnlyCount(q, loader, mcVersion));
    }

    /**
     * Data packs whose name matches {@code query} (the most downloaded first when it is blank) that have a version for
     * {@code mcVersion}. A data pack works on every kind of server, so there is no loader to match.
     */
    public static Page searchDataPacks(String query, String mcVersion, int offset, int limit) throws IOException {
        boolean blank = query == null || query.isBlank();
        String facets = "[[\"project_type:datapack\"],[\"versions:" + facet(mcVersion) + "\"]]";
        return searchProjects(blank ? "" : query.strip(), facets, DATA_PACK_LOADER, ".zip", mcVersion, offset, limit, false, null);
    }

    /** The loader Modrinth lists data pack versions under. */
    public static final String DATA_PACK_LOADER = "datapack";

    private static Page searchProjects(String q, String facets, String loader, String extension, String mcVersion, int offset, int limit,
                                       boolean serverSideOnly, java.util.concurrent.Callable<Integer> hiddenJob) throws IOException {
        boolean blank = q.isEmpty();
        String url = searchUrl(q, facets, blank ? "downloads" : "relevance", offset, limit);

        ExecutorService pool = pool(limit + 1);
        try {
            Future<Integer> hidden = offset == 0 && hiddenJob != null ? pool.submit(hiddenJob) : null;
            Map<String, Object> root = Json.asObject(get(url));
            List<Project> projects = new ArrayList<>();
            for (Object o : Json.asArray(root.get("hits"))) {
                Map<String, Object> h = Json.asObject(o);
                String id = Json.asString(h.get("project_id"));
                String title = Json.asString(h.get("title"));
                if (id == null || title == null || serverSideOnly && "unsupported".equals(Json.asString(h.get("server_side")))) {
                    continue;
                }
                projects.add(new Project(id, orEmpty(Json.asString(h.get("slug"))), title, orEmpty(Json.asString(h.get("description"))),
                        orEmpty(Json.asString(h.get("author"))), Json.asLong(h.get("downloads"), 0), false, Json.asString(h.get("icon_url"))));
            }
            int next = offset + Json.asArray(root.get("hits")).size();
            boolean more = next < Json.asLong(root.get("total_hits"), 0) && !projects.isEmpty();

            // A search hit's icon is a WebP thumbnail, which Java can't read. The project itself also names the
            // original upload (usually a PNG), so ask for that in one extra request.
            Future<Map<String, Project>> originals = projects.isEmpty() ? null
                    : pool.submit(() -> projectsById(projects.stream().map(Project::id).toList()));
            List<Future<Version>> versions = new ArrayList<>();
            for (Project p : projects) {
                versions.add(pool.submit(() -> newest(p.id(), loader, mcVersion, extension)));
            }
            Map<String, Project> original = Map.of();
            if (originals != null) {
                try {
                    original = originals.get();
                } catch (ExecutionException ignored) {
                    // Only the icons are lost; the mods are still listed, with a letter instead of a picture.
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException("Cancelled.");
                }
            }
            List<Candidate> items = new ArrayList<>();
            IOException failure = null;
            for (int i = 0; i < projects.size(); i++) {
                Version v;
                try {
                    v = versions.get(i).get();
                } catch (ExecutionException e) {
                    if (failure == null && e.getCause() instanceof IOException io) {
                        failure = io;
                    }
                    continue;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException("Cancelled.");
                }
                if (v != null) {
                    Project p = projects.get(i);
                    Project raw = original.get(p.id());
                    items.add(new Candidate(raw == null || raw.iconUrl() == null ? p
                            : new Project(p.id(), p.slug(), p.title(), p.description(), p.author(), p.downloads(), false, raw.iconUrl()), v));
                }
            }
            if (items.isEmpty() && failure != null) {
                throw failure;
            }
            int hiddenCount = 0;
            if (hidden != null) {
                try {
                    hiddenCount = hidden.get();
                } catch (ExecutionException ignored) {
                    // The count is only for the status line; the results are still right without it.
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException("Cancelled.");
                }
            }
            return new Page(items, next, more, hiddenCount);
        } finally {
            pool.shutdownNow();
        }
    }

    /** How many mods match but are for the game client only, which the list leaves out. */
    private static int clientOnlyCount(String query, String loader, String mcVersion) throws IOException {
        Map<String, Object> root = Json.asObject(get(searchUrl(query, modFacets(loader, mcVersion, "server_side:unsupported"), "downloads", 0, 1)));
        return (int) Math.min(Integer.MAX_VALUE, Json.asLong(root.get("total_hits"), 0));
    }

    private static String modFacets(String loader, String mcVersion, String sideFacet) {
        return "[[\"project_type:mod\"],[\"versions:" + facet(mcVersion) + "\"],[\"categories:" + loader + "\"],[\"" + sideFacet + "\"]]";
    }

    private static String searchUrl(String query, String facets, String index, int offset, int limit) {
        return base() + "/v2/search?query=" + enc(query) + "&facets=" + enc(facets) + "&index=" + index + "&offset=" + offset
                + "&limit=" + limit;
    }

    /** Keeps a value from breaking out of the quoted facet it goes into. */
    private static String facet(String value) {
        return value.replace("\\", "").replace("\"", "");
    }

    /**
     * The newest version of a project for the Minecraft version and loader: a release if there is one, else the newest
     * beta or alpha. Null if the project has none for them.
     */
    public static Version newest(String projectId, String loader, String mcVersion) throws IOException {
        return newest(projectId, loader, mcVersion, ".jar");
    }

    /** As {@link #newest(String, String, String)}, for a file that ends in {@code extension} (".zip" for a data pack). */
    public static Version newest(String projectId, String loader, String mcVersion, String extension) throws IOException {
        String url = base() + "/v2/project/" + enc(projectId) + "/version?game_versions=" + enc("[\"" + facet(mcVersion) + "\"]")
                + "&loaders=" + enc("[\"" + loader + "\"]");
        Version first = null;
        for (Object o : Json.asArray(get(url))) {
            Version v = parseVersion(Json.asObject(o), extension);
            if (v == null) {
                continue;
            }
            if (v.release()) {
                return v;
            }
            if (first == null) {
                first = v;
            }
        }
        return first;
    }

    /** One specific version, or null if Modrinth doesn't know it. */
    public static Version version(String versionId) throws IOException {
        Http.Response r = Http.get(base() + "/v2/version/" + enc(versionId), Map.of());
        if (r.status() == 404) {
            return null;
        }
        return parseVersion(Json.asObject(check(r)), null);
    }

    /**
     * The version each file is, looked up by the file's checksum ({@code algorithm} is "sha1" or "sha512"). A file Modrinth
     * doesn't have is missing from the result, so this is also how to tell whether a jar or zip came from Modrinth.
     */
    public static Map<String, Version> versionsByHash(List<String> hashes, String algorithm) throws IOException {
        return byHash("/v2/version_files", hashes, algorithm, null, null, null);
    }

    /**
     * For each file, the newest version of the same project that works with Minecraft {@code mcVersion} and one of {@code
     * loaders}, and whose file ends in {@code extension}. A file whose project has no such version is missing from the result.
     */
    public static Map<String, Version> updatesByHash(List<String> hashes, String algorithm, List<String> loaders, String mcVersion,
                                                     String extension) throws IOException {
        return byHash("/v2/version_files/update", hashes, algorithm, loaders, mcVersion, extension);
    }

    private static Map<String, Version> byHash(String path, List<String> hashes, String algorithm, List<String> loaders, String mcVersion,
                                               String extension) throws IOException {
        Map<String, Version> out = new HashMap<>();
        for (int from = 0; from < hashes.size(); from += 200) {
            StringBuilder body = new StringBuilder("{\"hashes\":[");
            List<String> part = hashes.subList(from, Math.min(hashes.size(), from + 200));
            for (int i = 0; i < part.size(); i++) {
                body.append(i > 0 ? "," : "").append(Json.quote(part.get(i)));
            }
            body.append("],\"algorithm\":").append(Json.quote(algorithm));
            if (loaders != null) {
                body.append(",\"loaders\":[");
                for (int i = 0; i < loaders.size(); i++) {
                    body.append(i > 0 ? "," : "").append(Json.quote(loaders.get(i)));
                }
                body.append("],\"game_versions\":[").append(Json.quote(mcVersion)).append(']');
            }
            body.append('}');
            Map<String, Object> answer = Json.asObject(check(Http.postJson(base() + path, Map.of(), body.toString())));
            for (Map.Entry<String, Object> e : answer.entrySet()) {
                Version v = parseVersion(Json.asObject(e.getValue()), extension);
                if (v != null) {
                    out.put(e.getKey().toLowerCase(Locale.ROOT), v);
                }
            }
        }
        return out;
    }

    /** Looks up projects by id, in one request. An id Modrinth doesn't know is missing from the result. */
    public static Map<String, Project> projectsById(List<String> ids) throws IOException {
        Map<String, Project> out = new HashMap<>();
        for (int from = 0; from < ids.size(); from += 100) {
            List<String> part = ids.subList(from, Math.min(ids.size(), from + 100));
            StringBuilder list = new StringBuilder("[");
            for (String id : part) {
                list.append(list.length() > 1 ? "," : "").append(Json.quote(id));
            }
            list.append(']');
            for (Object o : Json.asArray(get(base() + "/v2/projects?ids=" + enc(list.toString())))) {
                Map<String, Object> p = Json.asObject(o);
                String id = Json.asString(p.get("id"));
                String title = Json.asString(p.get("title"));
                if (id != null && title != null) {
                    String raw = Json.asString(p.get("raw_icon_url"));
                    out.put(id, new Project(id, orEmpty(Json.asString(p.get("slug"))), title, orEmpty(Json.asString(p.get("description"))),
                            "", Json.asLong(p.get("downloads"), 0), "unsupported".equals(Json.asString(p.get("server_side"))),
                            raw != null ? raw : Json.asString(p.get("icon_url"))));
                }
            }
        }
        return out;
    }

    // --- reading answers ------------------------------------------------------------------------------------

    static Version parseVersion(Map<String, Object> v) {
        return parseVersion(v, ".jar");
    }

    /** {@code extension} is what the file's name has to end in, or null for a jar or a zip. */
    static Version parseVersion(Map<String, Object> v, String extension) {
        String id = Json.asString(v.get("id"));
        String project = Json.asString(v.get("project_id"));
        if (id == null || project == null) {
            return null;
        }
        Map<String, Object> chosen = null;
        for (Object f : Json.asArray(v.get("files"))) {
            Map<String, Object> file = Json.asObject(f);
            String name = Json.asString(file.get("filename"));
            if (name == null || Json.asString(file.get("url")) == null) {
                continue;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            boolean fits = extension == null ? lower.endsWith(".jar") || lower.endsWith(".zip") : lower.endsWith(extension);
            if (fits && (chosen == null || Boolean.TRUE.equals(file.get("primary")))) {
                chosen = file;
            }
        }
        if (chosen == null) {
            return null;
        }
        Map<String, Object> hashes = Json.asObject(chosen.get("hashes"));
        List<Dependency> deps = new ArrayList<>();
        for (Object d : Json.asArray(v.get("dependencies"))) {
            Map<String, Object> m = Json.asObject(d);
            deps.add(new Dependency(Json.asString(m.get("project_id")), Json.asString(m.get("version_id")),
                    "required".equals(Json.asString(m.get("dependency_type")))));
        }
        String name = Json.asString(v.get("name"));
        String number = orEmpty(Json.asString(v.get("version_number")));
        String type = Json.asString(v.get("version_type"));
        return new Version(id, project, name == null ? number : name, number, type == null ? "release" : type,
                Json.asString(chosen.get("filename")), Json.asString(chosen.get("url")), Json.asString(hashes.get("sha512")),
                Json.asString(hashes.get("sha1")), Json.asLong(chosen.get("size"), -1), deps, strings(v.get("game_versions")),
                strings(v.get("loaders")));
    }

    private static List<String> strings(Object array) {
        List<String> out = new ArrayList<>();
        for (Object o : Json.asArray(array)) {
            String s = Json.asString(o);
            if (s != null) {
                out.add(s);
            }
        }
        return out;
    }

    // --- talking to the server ------------------------------------------------------------------------------

    private static Object get(String url) throws IOException {
        return check(Http.get(url, Map.of()));
    }

    private static Object check(Http.Response r) throws IOException {
        if (r.status() == 429) {
            throw new IOException("Modrinth asks to slow down. Try again in a minute.");
        }
        if (r.status() != 200) {
            throw new IOException("Modrinth answered HTTP " + r.status() + ".");
        }
        return Http.parse(r.body(), "Modrinth");
    }

    private static ExecutorService pool(int tasks) {
        return Executors.newFixedThreadPool(Math.max(2, Math.min(6, tasks)), task -> {
            Thread t = new Thread(task, "modrinth-lookup");
            t.setDaemon(true);
            return t;
        });
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
