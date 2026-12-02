package serverhaven.core;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Hangar (hangar.papermc.io), PaperMC's plugin site, used to find and install plugins. It needs no key. Only plugins
 * with a version for the server's Minecraft version are listed. Some authors host their file elsewhere, in which case
 * there is nothing to download from here and only a link to their page.
 */
public final class Hangar {
    public record Dependency(String name, boolean required, String externalUrl) {}

    /** One version of a plugin. {@code url} is null when the file is hosted elsewhere, at {@code externalUrl}. */
    public record Release(String name, String channel, String url, String externalUrl, String sha256, String fileName,
                          long size, List<Dependency> dependencies) {}

    public record Project(String owner, String slug, String name, String description, long downloads) {
        public String page() {
            return base() + "/" + owner + "/" + slug;
        }
    }

    public record Candidate(Project project, Release release) {}

    public record Page(List<Candidate> items, int next, boolean more) {}

    private Hangar() {}

    static String base() {
        return System.getProperty("serverhaven.hangar.url", "https://hangar.papermc.io");
    }

    /** Plugins matching {@code query} (the most downloaded first when it is blank) that have a version for {@code mcVersion}. */
    public static Page search(String query, String mcVersion, int offset, int limit) throws IOException {
        StringBuilder url = new StringBuilder(base()).append("/api/v1/projects?platform=PAPER&version=").append(enc(mcVersion))
                .append("&sort=-downloads&limit=").append(limit).append("&offset=").append(offset);
        if (query != null && !query.isBlank()) {
            url.append("&q=").append(enc(query.strip()));
        }
        Map<String, Object> root = Json.asObject(get(url.toString()));
        List<Project> projects = new ArrayList<>();
        for (Object o : Json.asArray(root.get("result"))) {
            Project project = parseProject(Json.asObject(o));
            if (project != null) {
                projects.add(project);
            }
        }
        Map<String, Object> paging = Json.asObject(root.get("pagination"));
        int next = offset + projects.size();
        boolean more = next < Json.asLong(paging.get("count"), 0) && !projects.isEmpty();

        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(6, projects.size())), task -> {
            Thread t = new Thread(task, "hangar-lookup");
            t.setDaemon(true);
            return t;
        });
        try {
            List<Future<Release>> releases = new ArrayList<>();
            for (Project p : projects) {
                releases.add(pool.submit(() -> latest(p.slug(), mcVersion)));
            }
            List<Candidate> items = new ArrayList<>();
            IOException failure = null;
            for (int i = 0; i < projects.size(); i++) {
                Release r;
                try {
                    r = releases.get(i).get();
                } catch (java.util.concurrent.ExecutionException e) {
                    if (failure == null && e.getCause() instanceof IOException io) {
                        failure = io;
                    }
                    continue;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException("Cancelled.");
                }
                if (r != null) {
                    items.add(new Candidate(projects.get(i), r));
                }
            }
            if (items.isEmpty() && failure != null) {
                throw failure;
            }
            return new Page(items, next, more);
        } finally {
            pool.shutdownNow();
        }
    }

    private static Project parseProject(Map<String, Object> p) {
        Map<String, Object> ns = Json.asObject(p.get("namespace"));
        String owner = Json.asString(ns.get("owner"));
        String slug = Json.asString(ns.get("slug"));
        if (owner == null || slug == null) {
            return null;
        }
        String name = Json.asString(p.get("name"));
        String description = Json.asString(p.get("description"));
        return new Project(owner, slug, name == null ? slug : name, description == null ? "" : description,
                Json.asLong(Json.asObject(p.get("stats")).get("downloads"), 0));
    }

    /** The plugin a file belongs to, found by the file's SHA-256 checksum, or null if Hangar doesn't have that file. */
    public static Project projectByHash(String sha256) throws IOException {
        Http.Response r = Http.get(base() + "/api/v1/versions/hash/" + enc(sha256), Map.of());
        if (r.status() == 404) {
            return null;
        }
        if (r.status() == 429) {
            throw new IOException("Hangar asks to slow down. Try again in a minute.");
        }
        if (r.status() != 200) {
            throw new IOException("Hangar answered HTTP " + r.status() + ".");
        }
        return parseProject(Json.asObject(Http.parse(r.body(), "Hangar")));
    }

    /** The newest release of a plugin that works with {@code mcVersion}, else the newest version of any channel; null if none. */
    public static Release latest(String slug, String mcVersion) throws IOException {
        String url = base() + "/api/v1/projects/" + enc(slug) + "/versions?platform=PAPER&platformVersion=" + enc(mcVersion) + "&limit=10";
        Release first = null;
        for (Object o : Json.asArray(Json.asObject(get(url)).get("result"))) {
            Release r = parseRelease(Json.asObject(o));
            if (r == null) {
                continue;
            }
            if ("Release".equalsIgnoreCase(r.channel())) {
                return r;
            }
            if (first == null) {
                first = r;
            }
        }
        return first;
    }

    static Release parseRelease(Map<String, Object> v) {
        String name = Json.asString(v.get("name"));
        if (name == null) {
            return null;
        }
        Map<String, Object> paper = Json.asObject(Json.asObject(v.get("downloads")).get("PAPER"));
        Map<String, Object> info = Json.asObject(paper.get("fileInfo"));
        List<Dependency> deps = new ArrayList<>();
        for (Object d : Json.asArray(Json.asObject(v.get("pluginDependencies")).get("PAPER"))) {
            Map<String, Object> m = Json.asObject(d);
            String depName = Json.asString(m.get("name"));
            if (depName != null) {
                deps.add(new Dependency(depName, Boolean.TRUE.equals(m.get("required")), Json.asString(m.get("externalUrl"))));
            }
        }
        String channel = Json.asString(Json.asObject(v.get("channel")).get("name"));
        return new Release(name, channel == null ? "" : channel, Json.asString(paper.get("downloadUrl")),
                Json.asString(paper.get("externalUrl")), Json.asString(info.get("sha256Hash")), Json.asString(info.get("name")),
                Json.asLong(info.get("sizeBytes"), -1), deps);
    }

    private static Object get(String url) throws IOException {
        Http.Response r = Http.get(url, Map.of());
        if (r.status() == 429) {
            throw new IOException("Hangar asks to slow down. Try again in a minute.");
        }
        if (r.status() != 200) {
            throw new IOException("Hangar answered HTTP " + r.status() + ".");
        }
        return Http.parse(r.body(), "Hangar");
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
