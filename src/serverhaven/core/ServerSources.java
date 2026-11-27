package serverhaven.core;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Knows where each {@link ServerType} comes from: which Minecraft versions it supports and what to download for one of
 * them.
 */
public final class ServerSources {
    /** What the downloaded file is, and so what has to happen before the server can run. */
    public enum Kind {
        /** A ready-to-run server jar. */
        JAR,
        FORGE_INSTALLER,
        NEOFORGE_INSTALLER,
        /** Spigot's BuildTools, which compiles the server on this machine. */
        BUILD_TOOLS
    }

    public record Source(Kind kind, String url, String hashAlgorithm, String hash, long size, String build,
                         int javaMajor) {}

    /**
     * One installable version of a server type's own software (a Paper build, a Fabric loader, a Forge version...) for
     * a given Minecraft version.
     */
    public record Build(String id, String label, boolean preferred, boolean experimental) {
        @Override
        public String toString() {
            return label;
        }
    }

    /** The characters a build id may contain. */
    private static final Pattern BUILD_ID = Pattern.compile("[0-9A-Za-z][0-9A-Za-z.+_-]{0,63}");

    private static final String PAPER_API = "https://fill.papermc.io/v3/projects/paper";
    private static final String FABRIC_META = "https://meta.fabricmc.net/v2/versions";
    private static final String FORGE_PROMOTIONS =
            "https://files.minecraftforge.net/net/minecraftforge/forge/promotions_slim.json";
    private static final String FORGE_MAVEN = "https://maven.minecraftforge.net/net/minecraftforge/forge/";
    private static final String NEOFORGE_MAVEN = "https://maven.neoforged.net/releases/net/neoforged/neoforge/";
    private static final String SPIGOT_VERSIONS = "https://hub.spigotmc.org/versions/";
    private static final String BUILD_TOOLS_URL =
            "https://hub.spigotmc.org/jenkins/job/BuildTools/lastSuccessfulBuild/artifact/target/BuildTools.jar";

    /** The release date of the first Minecraft version Forge is offered for. */
    private static final String FORGE_FIRST_RELEASE_DATE = "2017-09-18";

    private static final Pattern NEOFORGE_VERSION = Pattern.compile("^(\\d+)\\.(\\d+)\\.(\\d+)(?:\\.(\\d+))?(-beta)?$");
    private static final Pattern XML_VERSION = Pattern.compile("<version>([^<]+)</version>");
    /** The part of a Forge version after the Minecraft version: dotted numbers, e.g. 54.1.6 or 14.23.5.2860. */
    private static final Pattern FORGE_PART = Pattern.compile("\\d+(\\.\\d+)+");
    private static final Pattern SPIGOT_ENTRY = Pattern.compile("href=\"([0-9][^\"/]*)\\.json\"");
    private static final Pattern HEX_SHA1 = Pattern.compile("[0-9a-fA-F]{40}");

    private ServerSources() {}

    /** The Minecraft versions {@code type} can run, newest first. */
    public static List<McVersion> versions(ServerType type, List<McVersion> mojang) throws IOException {
        if (type == ServerType.VANILLA) {
            return mojang;
        }
        Set<String> supported = switch (type) {
            case PAPER -> paperVersions();
            case FABRIC -> fabricVersions();
            case SPIGOT -> spigotVersions();
            case FORGE -> forgeBuilds().keySet();
            case NEOFORGE -> neoForgeBuilds().keySet();
            case VANILLA -> Set.of();
        };
        List<McVersion> out = new ArrayList<>();
        for (McVersion v : mojang) {
            if (supported.contains(v.id()) && !tooOld(type, v)) {
                out.add(v);
            }
        }
        if (out.isEmpty()) {
            throw new IOException(type.displayName() + "'s version list didn't match any Minecraft version.");
        }
        return out;
    }

    /** The versions of {@code type}'s own software that can run Minecraft {@code version}, newest first. */
    public static List<Build> builds(ServerType type, McVersion version) throws IOException {
        String id = version.id();
        List<Build> out = switch (type) {
            case VANILLA -> List.of();
            case SPIGOT -> List.of(new Build("", "Newest (compiled on this PC)", true, false));
            case PAPER -> paperBuildList(id);
            case FABRIC -> fabricLoaderList(id);
            case FORGE -> forgeBuildList(id);
            case NEOFORGE -> neoForgeBuildList(id);
        };
        if (type.hasBuildList() && out.isEmpty()) {
            throw new IOException(type.displayName() + " has no version for Minecraft " + id + ".");
        }
        return out;
    }

    /** Looks up the newest download for {@code type} on Minecraft {@code version}. */
    public static Source resolve(ServerType type, McVersion version) throws IOException {
        return resolve(type, version, null);
    }

    /** Looks up the download for {@code type} on Minecraft {@code version}. */
    public static Source resolve(ServerType type, McVersion version, String buildId) throws IOException {
        if (tooOld(type, version)) {
            throw new IOException(type.displayName() + " is only offered for Minecraft 1.12.2 and newer.");
        }
        String wanted = buildId == null || buildId.isBlank() ? null : buildId.strip();
        if (wanted != null && !BUILD_ID.matcher(wanted).matches()) {
            throw new IOException("\"" + wanted + "\" isn't a valid " + type.displayName() + " version.");
        }
        MojangApi.ServerJar mojang = MojangApi.fetchServerJar(version);
        int java = mojang.javaMajor();
        String id = version.id();
        return switch (type) {
            case VANILLA -> new Source(Kind.JAR, mojang.url(), "SHA-1", mojang.sha1(), mojang.size(), "", java);
            case PAPER -> resolvePaper(id, wanted, java);
            case FABRIC -> resolveFabric(id, wanted, java);
            case FORGE -> {
                String forge = wanted != null ? wanted : forgeBuilds().get(id);
                if (forge == null) {
                    throw new IOException("Forge has no build for Minecraft " + id + ".");
                }
                String full = id + "-" + forge;
                String url = FORGE_MAVEN + full + "/forge-" + full + "-installer.jar";
                yield new Source(Kind.FORGE_INSTALLER, url, "SHA-1", publishedSha1(url), -1, "version " + forge, java);
            }
            case NEOFORGE -> {
                String neo = wanted != null ? wanted : neoForgeBuilds().get(id);
                if (neo == null) {
                    throw new IOException("NeoForge has no build for Minecraft " + id + ".");
                }
                String url = NEOFORGE_MAVEN + neo + "/neoforge-" + neo + "-installer.jar";
                yield new Source(Kind.NEOFORGE_INSTALLER, url, "SHA-1", publishedSha1(url), -1, "version " + neo, java);
            }
            case SPIGOT -> new Source(Kind.BUILD_TOOLS, BUILD_TOOLS_URL, null, null, -1, "", java);
        };
    }

    private static Set<String> paperVersions() throws IOException {
        Map<String, Object> root = Json.asObject(json(MojangApi.getOk(PAPER_API), "Paper"));
        Set<String> out = new HashSet<>();
        for (Object group : Json.asObject(root.get("versions")).values()) {
            for (Object v : Json.asArray(group)) {
                String s = Json.asString(v);
                if (s != null) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    /** Paper's builds for one Minecraft version. */
    private static List<Build> paperBuildList(String id) throws IOException {
        String body = MojangApi.getOrNull(PAPER_API + "/versions/" + enc(id) + "/builds");
        if (body == null) {
            throw new IOException("Paper has no build for Minecraft " + id + " yet.");
        }
        record Found(long number, boolean stable, String channel, String date) {}
        List<Found> found = new ArrayList<>();
        for (Object o : Json.asArray(json(body, "Paper"))) {
            Map<String, Object> b = Json.asObject(o);
            long number = Json.asLong(b.get("id"), -1);
            if (number < 0) {
                continue;
            }
            String channel = Json.asString(b.get("channel"));
            boolean stable = channel == null || channel.equalsIgnoreCase("STABLE") || channel.equalsIgnoreCase("RECOMMENDED");
            String time = Json.asString(b.get("time"));
            found.add(new Found(number, stable, channel == null ? "" : channel.toLowerCase(Locale.ROOT),
                    time != null && time.length() >= 10 ? time.substring(0, 10) : ""));
        }
        found.sort((a, b) -> Long.compare(b.number(), a.number()));
        Found preferred = found.stream().filter(Found::stable).findFirst().orElse(found.isEmpty() ? null : found.get(0));
        List<Build> out = new ArrayList<>();
        for (Found f : found) {
            StringBuilder label = new StringBuilder("Build ").append(f.number());
            if (!f.date().isEmpty()) {
                label.append("  -  ").append(f.date());
            }
            if (!f.stable()) {
                label.append("  (").append(f.channel()).append(')');
            } else if (f == found.get(0)) {
                label.append("  (latest)");
            }
            out.add(new Build(Long.toString(f.number()), label.toString(), f == preferred, !f.stable()));
        }
        return out;
    }

    private static Source resolvePaper(String id, String buildId, int java) throws IOException {
        String body = MojangApi.getOrNull(PAPER_API + "/versions/" + enc(id) + "/builds/"
                + (buildId == null ? "latest" : enc(buildId)));
        if (body == null) {
            throw new IOException(buildId == null ? "Paper has no build for Minecraft " + id + " yet."
                    : "Paper has no build " + buildId + " for Minecraft " + id + ".");
        }
        Map<String, Object> build = Json.asObject(json(body, "Paper"));
        Map<String, Object> file = Json.asObject(Json.asObject(build.get("downloads")).get("server:default"));
        String url = Json.asString(file.get("url"));
        if (url == null) {
            throw new IOException("Paper's build for Minecraft " + id + " has no server download.");
        }
        String sha256 = Json.asString(Json.asObject(file.get("checksums")).get("sha256"));
        return new Source(Kind.JAR, url, sha256 == null ? null : "SHA-256", sha256, Json.asLong(file.get("size"), -1),
                "build " + Json.asLong(build.get("id"), 0), java);
    }

    private static Set<String> fabricVersions() throws IOException {
        Set<String> out = new HashSet<>();
        for (Object o : Json.asArray(json(MojangApi.getOk(FABRIC_META + "/game"), "Fabric"))) {
            String v = Json.asString(Json.asObject(o).get("version"));
            if (v != null) {
                out.add(v);
            }
        }
        return out;
    }

    /** The loader versions Fabric offers for one Minecraft version; the default is the newest stable one. */
    private static List<Build> fabricLoaderList(String id) throws IOException {
        List<Object> all = Json.asArray(json(MojangApi.getOk(FABRIC_META + "/loader/" + enc(id)), "Fabric"));
        List<String> versions = new ArrayList<>();
        Set<String> stable = new HashSet<>();
        for (Object o : all) {
            Map<String, Object> loader = Json.asObject(Json.asObject(o).get("loader"));
            String v = Json.asString(loader.get("version"));
            if (v == null) {
                continue;
            }
            versions.add(v);
            if (Boolean.TRUE.equals(loader.get("stable"))) {
                stable.add(v);
            }
        }
        String preferred = versions.stream().filter(stable::contains).findFirst().orElse(versions.isEmpty() ? null : versions.get(0));
        List<Build> out = new ArrayList<>();
        for (String v : versions) {
            String note = !stable.contains(v) ? "  (unstable)" : v.equals(preferred) ? "  (latest stable)" : "";
            out.add(new Build(v, v + note, v.equals(preferred), !stable.contains(v)));
        }
        return out;
    }

    private static Source resolveFabric(String id, String loaderVersion, int java) throws IOException {
        String loader = loaderVersion != null ? loaderVersion : newestStable(FABRIC_META + "/loader");
        String installer = newestStable(FABRIC_META + "/installer");
        String url = FABRIC_META + "/loader/" + enc(id) + "/" + enc(loader) + "/" + enc(installer) + "/server/jar";
        return new Source(Kind.JAR, url, null, null, -1, "loader " + loader, java);
    }

    /** Fabric lists its loader and installer versions newest first, each flagged stable or not. */
    private static String newestStable(String url) throws IOException {
        List<Object> all = Json.asArray(json(MojangApi.getOk(url), "Fabric"));
        String first = null;
        for (Object o : all) {
            Map<String, Object> entry = Json.asObject(o);
            String v = Json.asString(entry.get("version"));
            if (v == null) {
                continue;
            }
            if (first == null) {
                first = v;
            }
            if (Boolean.TRUE.equals(entry.get("stable"))) {
                return v;
            }
        }
        if (first == null) {
            throw new IOException("Fabric's version list was empty.");
        }
        return first;
    }

    /** Forge's own picks per Minecraft version: its newest build and the one it calls recommended. */
    private record ForgePromos(Map<String, String> latest, Map<String, String> recommended) {}

    private static ForgePromos forgePromos() throws IOException {
        Map<String, Object> promos = Json.asObject(Json.asObject(json(MojangApi.getOk(FORGE_PROMOTIONS), "Forge")).get("promos"));
        Map<String, String> latest = new HashMap<>();
        Map<String, String> recommended = new HashMap<>();
        for (Map.Entry<String, Object> e : promos.entrySet()) {
            String forge = Json.asString(e.getValue());
            String key = e.getKey();
            if (forge == null) {
                continue;
            }
            if (key.endsWith("-latest")) {
                latest.put(key.substring(0, key.length() - "-latest".length()), forge);
            } else if (key.endsWith("-recommended")) {
                recommended.put(key.substring(0, key.length() - "-recommended".length()), forge);
            }
        }
        return new ForgePromos(latest, recommended);
    }

    /** Minecraft version -> the Forge version to use (the recommended one, or else the latest). */
    private static Map<String, String> forgeBuilds() throws IOException {
        ForgePromos promos = forgePromos();
        Map<String, String> out = new HashMap<>(promos.latest());
        out.putAll(promos.recommended());
        return out;
    }

    /** Every Forge version for one Minecraft version, newest first. */
    private static List<Build> forgeBuildList(String id) throws IOException {
        ForgePromos promos = forgePromos();
        String recommended = promos.recommended().get(id);
        String latest = promos.latest().get(id);
        String preferred = recommended != null ? recommended : latest;

        String prefix = id + "-";
        List<String> versions = new ArrayList<>();
        Matcher m = XML_VERSION.matcher(MojangApi.getOk(FORGE_MAVEN + "maven-metadata.xml"));
        while (m.find()) {
            String full = m.group(1).strip();
            if (full.startsWith(prefix) && FORGE_PART.matcher(full.substring(prefix.length())).matches()) {
                versions.add(full.substring(prefix.length()));
            }
        }
        if (preferred != null && !versions.contains(preferred)) {
            versions.add(preferred);
        }
        versions.sort((a, b) -> compareNumbers(b, a));

        List<Build> out = new ArrayList<>();
        for (String v : versions) {
            String note = v.equals(recommended) ? "  (recommended)" : v.equals(latest) ? "  (latest)" : "";
            out.add(new Build(v, v + note, v.equals(preferred), false));
        }
        return out;
    }

    /** Minecraft version -> the NeoForge version to use (the newest, preferring ones that aren't betas). */
    private static Map<String, String> neoForgeBuilds() throws IOException {
        String xml = MojangApi.getOk(NEOFORGE_MAVEN + "maven-metadata.xml");
        Map<String, String> best = new HashMap<>();
        Matcher m = XML_VERSION.matcher(xml);
        while (m.find()) {
            String version = m.group(1).strip();
            String minecraft = neoForgeMinecraft(version);
            if (minecraft == null) {
                continue;
            }
            String current = best.get(minecraft);
            if (current == null || neoForgeNewer(version, current)) {
                best.put(minecraft, version);
            }
        }
        return best;
    }

    /** Which Minecraft version a NeoForge version belongs to, or null if it isn't a normal release. */
    static String neoForgeMinecraft(String version) {
        Matcher m = NEOFORGE_VERSION.matcher(version);
        if (!m.matches()) {
            return null;
        }
        int a = Integer.parseInt(m.group(1));
        int b = Integer.parseInt(m.group(2));
        int c = Integer.parseInt(m.group(3));
        if (m.group(4) != null) {
            return a + "." + b + (c != 0 ? "." + c : "");
        }
        return "1." + a + (b != 0 ? "." + b : "");
    }

    /** Every NeoForge version for one Minecraft version, newest first; the default is the newest non-beta. */
    private static List<Build> neoForgeBuildList(String id) throws IOException {
        List<String> versions = new ArrayList<>();
        Matcher m = XML_VERSION.matcher(MojangApi.getOk(NEOFORGE_MAVEN + "maven-metadata.xml"));
        while (m.find()) {
            String version = m.group(1).strip();
            if (id.equals(neoForgeMinecraft(version))) {
                versions.add(version);
            }
        }
        versions.sort((a, b) -> neoForgeNewer(a, b) ? -1 : neoForgeNewer(b, a) ? 1 : 0);
        String preferred = versions.isEmpty() ? null : versions.get(0);
        List<Build> out = new ArrayList<>();
        for (String v : versions) {
            String note = v.equals(preferred) ? "  (latest)" : v.endsWith("-beta") ? "  (beta)" : "";
            out.add(new Build(v, v + note, v.equals(preferred), v.endsWith("-beta")));
        }
        return out;
    }

    /** True if {@code a} should be preferred over {@code b}: a final release beats a beta, then higher wins. */
    static boolean neoForgeNewer(String a, String b) {
        boolean aBeta = a.endsWith("-beta");
        boolean bBeta = b.endsWith("-beta");
        if (aBeta != bBeta) {
            return !aBeta;
        }
        return compareNumbers(a, b) > 0;
    }

    private static int compareNumbers(String a, String b) {
        String[] x = a.replace("-beta", "").split("\\.");
        String[] y = b.replace("-beta", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length ? parseLong(x[i]) : 0;
            long q = i < y.length ? parseLong(y[i]) : 0;
            if (p != q) {
                return Long.compare(p, q);
            }
        }
        return 0;
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** The Minecraft versions Spigot can build. */
    private static Set<String> spigotVersions() throws IOException {
        Set<String> out = new HashSet<>();
        Matcher m = SPIGOT_ENTRY.matcher(MojangApi.getOk(SPIGOT_VERSIONS));
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    /** The SHA-1 checksum published beside a file, or null if there is none. */
    private static String publishedSha1(String fileUrl) {
        try {
            String body = MojangApi.getOrNull(fileUrl + ".sha1");
            if (body == null) {
                return null;
            }
            String first = body.strip().split("\\s+")[0];
            return HEX_SHA1.matcher(first).matches() ? first : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean tooOld(ServerType type, McVersion version) {
        return type == ServerType.FORGE && version.releaseTime().compareTo(FORGE_FIRST_RELEASE_DATE) < 0;
    }

    private static Object json(String body, String source) throws IOException {
        try {
            return Json.parse(body);
        } catch (IllegalArgumentException e) {
            throw new IOException(source + " sent a response we couldn't read. " + e.getMessage(), e);
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
