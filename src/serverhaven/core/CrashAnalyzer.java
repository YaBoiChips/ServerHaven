package serverhaven.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Works out which plugin or mod a crashed server is blaming, from its console log and its crash report, and what to
 * do about it. It looks for the messages mod loaders and Bukkit servers print for a bad mod (a missing dependency, a
 * mod for another Minecraft version, a plugin that couldn't start), then for the loader's own "suspected mod" line,
 * and last for whose code is in the stack trace. If none of that points at a mod, the crash isn't blamed on one.
 */
public final class CrashAnalyzer {
    public enum Fix { UPDATE, REMOVE, INSTALL_DEPENDENCY, NEWER_JAVA }

    /** A plugin or mod. {@code file} is its jar name in the folder, or null if it couldn't be found there. */
    public record Culprit(String name, String version, String file, boolean enabled, String why) {}

    /**
     * {@code recommended} is the best first thing to try, and {@code options} everything worth trying, in order.
     * {@code missing} names the plugins or mods that are needed but not installed.
     */
    public record Analysis(List<Culprit> culprits, List<String> missing, Fix recommended, List<Fix> options, String advice,
                           List<String> evidence, Path crashReport, String kind) {
        public Culprit primary() {
            return culprits.get(0);
        }
    }

    private record Hit(int weight, String key, String version, String why, Fix fix, String missing, String evidence, String javaNote) {}

    private static final Set<String> NOT_MODS = Set.of("minecraft", "java", "forge", "neoforge", "fml", "fabricloader",
            "fabric-loader", "fabricapi", "mixin", "javafml", "lowcodefml", "mclanguage", "quilt_loader");
    private static final List<String> PLATFORM_PREFIXES = List.of("java.", "javax.", "jdk.", "sun.", "com.sun.", "net.minecraft.",
            "net.minecraftforge.", "net.neoforged.", "net.fabricmc.", "org.spongepowered.", "cpw.mods.", "org.bukkit.",
            "org.spigotmc.", "io.papermc.", "com.destroystokyo.", "org.apache.", "com.mojang.", "io.netty.", "com.google.",
            "it.unimi.", "org.objectweb.", "joptsimple.", "org.slf4j.", "org.lwjgl.", "oshi.", "com.electronwill.", "org.jline.",
            "net.md_5.", "org.yaml.", "org.sqlite.", "org.xml.", "org.w3c.", "kotlin.", "scala.", "org.openjdk.", "cpw.", "net.neoforge");

    private static final Pattern SUSPECT = Pattern.compile("^\\s+(.+?) \\(([^)\\s]+)\\), Version: (\\S+)");
    private static final Pattern FORGE_FILE = Pattern.compile("Mod File: (.+\\.jar)");
    private static final Pattern FORGE_FAIL = Pattern.compile("Failure message: (.+)");
    private static final Pattern FORGE_DEP = Pattern.compile("Mod ID: '([^']+)', Requested by: '([^']+)', Expected range: '([^']*)', Actual version: '([^']*)'");
    private static final Pattern FABRIC_REQUIRES = Pattern.compile("Mod '([^']+)' \\(([^)]+)\\) (\\S+) requires (.+?), which is missing");
    private static final Pattern FABRIC_MC = Pattern.compile("Mod '([^']+)' \\(([^)]+)\\) (\\S+) requires .*minecraft.*but only");
    private static final Pattern FABRIC_CONFLICT = Pattern.compile("Mod '([^']+)' \\(([^)]+)\\) (\\S+) is incompatible with .*?\\(([^)]+)\\)");
    private static final Pattern BUKKIT_LOAD = Pattern.compile("Could not load '([^']+\\.jar)' in folder");
    private static final Pattern BUKKIT_ENABLE = Pattern.compile("Error occurred while enabling (\\S+?) v?(\\S*) \\(Is it up to date\\?\\)");
    private static final Pattern UNKNOWN_DEP = Pattern.compile("UnknownDependencyException: (.+)");
    private static final Pattern CLASS_VERSION = Pattern.compile("class file version (\\d+)\\.\\d+.*?up to (\\d+)\\.\\d+");
    private static final Pattern MIXIN_MOD = Pattern.compile("Mixin.*?(?:from mod|for mod) ([\\w.\\-]+)");
    private static final Pattern FRAME = Pattern.compile("^\\s*at ([\\w.$]+?)\\.[\\w$<>]+\\(");

    private CrashAnalyzer() {}

    /**
     * Analyses a server that stopped by itself. {@code log} is its console log and {@code startedAt} when this run began,
     * to pick the crash report from this run. Returns null when the crash can't be blamed on a plugin or mod.
     */
    public static Analysis analyze(ServerProfile profile, List<String> log, Instant startedAt) {
        Path folder = ModFolder.folderOf(profile);
        if (folder == null) {
            return null;
        }
        Path report = newestCrashReport(profile.dir(), startedAt);
        List<String> lines = new ArrayList<>(thisRun(log));
        if (report != null) {
            try {
                lines.addAll(Files.readAllLines(report, StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException ignored) { }
        }
        List<ModFolder.Entry> installed;
        try {
            installed = ModFolder.scan(folder).stream().filter(ModFolder.Entry::enabled).toList();
        } catch (IOException e) {
            installed = List.of();
        }
        List<Hit> hits = new ArrayList<>();
        scanForge(lines, hits);
        scanFabric(lines, hits);
        scanBukkit(lines, hits);
        scanMixin(lines, hits);
        scanSuspects(lines, hits);
        if (hits.stream().noneMatch(h -> h.weight() >= 80)) {
            scanStack(lines, folder, installed, hits);
        }
        return conclude(hits, installed, report, profile);
    }

    // --- finding the evidence -------------------------------------------------------------------------------

    private static List<String> thisRun(List<String> log) {
        int start = 0;
        for (int i = 0; i < log.size(); i++) {
            if (log.get(i).startsWith("[Server Haven] Starting ")) {
                start = i;
            }
        }
        return log.subList(start, log.size());
    }

    private static Path newestCrashReport(Path serverDir, Instant startedAt) {
        Path dir = serverDir.resolve("crash-reports");
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().startsWith("crash-") && p.getFileName().toString().endsWith(".txt"))
                    .filter(p -> {
                        try {
                            return startedAt == null || Files.getLastModifiedTime(p).toInstant().isAfter(startedAt.minusSeconds(2));
                        } catch (IOException e) {
                            return false;
                        }
                    })
                    .max(Comparator.comparing(p -> {
                        try {
                            return Files.getLastModifiedTime(p).toMillis();
                        } catch (IOException e) {
                            return 0L;
                        }
                    })).orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /** Forge and NeoForge: a mod that failed to load, a missing dependency, or the crash report's suspected mods. */
    private static void scanForge(List<String> lines, List<Hit> hits) {
        for (int i = 0; i < lines.size(); i++) {
            Matcher dep = FORGE_DEP.matcher(lines.get(i));
            if (dep.find() && !NOT_MODS.contains(dep.group(1).toLowerCase(Locale.ROOT))) {
                boolean absent = "[MISSING]".equals(dep.group(4)) || dep.group(4).isEmpty();
                String why = absent
                        ? "It needs " + dep.group(1) + ", which isn't installed."
                        : "It needs " + dep.group(1) + " " + dep.group(3) + ", but " + dep.group(4) + " is installed.";
                hits.add(new Hit(100, dep.group(2), "", why, absent ? Fix.INSTALL_DEPENDENCY : Fix.UPDATE,
                        absent ? dep.group(1) : null, lines.get(i).strip(), null));
            }
            Matcher file = FORGE_FILE.matcher(lines.get(i));
            if (file.find()) {
                for (int j = i; j < Math.min(lines.size(), i + 8); j++) {
                    Matcher fail = FORGE_FAIL.matcher(lines.get(j));
                    if (fail.find()) {
                        hits.add(new Hit(95, baseName(file.group(1)), "", "The mod loader couldn't load it: " + fail.group(1).strip(),
                                Fix.UPDATE, null, lines.get(j).strip(), null));
                        break;
                    }
                }
            }
        }
    }

    /** Fabric: the "incompatible mods" report that Fabric Loader prints. */
    private static void scanFabric(List<String> lines, List<Hit> hits) {
        for (String line : lines) {
            Matcher mc = FABRIC_MC.matcher(line);
            if (mc.find()) {
                hits.add(new Hit(100, mc.group(2), mc.group(3), "It is built for a different Minecraft version than this server runs.",
                        Fix.UPDATE, null, line.strip(), null));
                continue;
            }
            Matcher req = FABRIC_REQUIRES.matcher(line);
            if (req.find()) {
                String needed = req.group(4);
                Matcher last = Pattern.compile("\\(([^)]+)\\)").matcher(needed);
                String id = null;
                while (last.find()) {
                    id = last.group(1);
                }
                if (id == null) {
                    Matcher quoted = Pattern.compile("'([^']+)'").matcher(needed);
                    while (quoted.find()) {
                        id = quoted.group(1);
                    }
                }
                if (id != null && NOT_MODS.contains(id.toLowerCase(Locale.ROOT)) && !id.equalsIgnoreCase("fabric-api")) {
                    continue;
                }
                hits.add(new Hit(100, req.group(2), req.group(3), "It needs " + (id == null ? "another mod" : id) + ", which isn't installed.",
                        Fix.INSTALL_DEPENDENCY, id == null ? "another mod" : id, line.strip(), null));
                continue;
            }
            Matcher conflict = FABRIC_CONFLICT.matcher(line);
            if (conflict.find()) {
                hits.add(new Hit(90, conflict.group(2), conflict.group(3), "It doesn't work together with " + conflict.group(4) + ".",
                        Fix.REMOVE, null, line.strip(), null));
            }
        }
    }

    /** Spigot and Paper: a plugin that failed to load or to enable. */
    private static void scanBukkit(List<String> lines, List<Hit> hits) {
        for (int i = 0; i < lines.size(); i++) {
            Matcher load = BUKKIT_LOAD.matcher(lines.get(i));
            if (load.find()) {
                String jar = baseName(load.group(1));
                Hit hit = new Hit(90, jar, "", "The server couldn't load it.", Fix.UPDATE, null, lines.get(i).strip(), null);
                for (int j = i + 1; j < Math.min(lines.size(), i + 14); j++) {
                    String l = lines.get(j);
                    Matcher dep = UNKNOWN_DEP.matcher(l);
                    Matcher ver = CLASS_VERSION.matcher(l);
                    if (dep.find()) {
                        hit = new Hit(100, jar, "", "It needs the plugin " + dep.group(1).strip() + ", which isn't installed.",
                                Fix.INSTALL_DEPENDENCY, dep.group(1).strip(), l.strip(), null);
                        break;
                    }
                    if (ver.find()) {
                        int needs = Integer.parseInt(ver.group(1)) - 44;
                        int has = Integer.parseInt(ver.group(2)) - 44;
                        hit = new Hit(100, jar, "", "It needs Java " + needs + " and this server runs on Java " + has + ".",
                                Fix.NEWER_JAVA, null, l.strip(), "Java " + needs);
                        break;
                    }
                    if (l.contains("Unsupported API version") || l.contains("InvalidDescriptionException")) {
                        hit = new Hit(95, jar, "", "It is built for a different Minecraft version than this server runs.",
                                Fix.UPDATE, null, l.strip(), null);
                        break;
                    }
                }
                hits.add(hit);
            }
            Matcher enable = BUKKIT_ENABLE.matcher(lines.get(i));
            if (enable.find()) {
                String why = "It failed to start.";
                for (int j = i + 1; j < Math.min(lines.size(), i + 6); j++) {
                    String l = lines.get(j);
                    if (l.contains("NoSuchMethodError") || l.contains("NoClassDefFoundError") || l.contains("NoSuchFieldError")
                            || l.contains("AbstractMethodError") || l.contains("IncompatibleClassChangeError")) {
                        why = "It failed to start, most likely because it is out of date for this server version.";
                        break;
                    }
                }
                hits.add(new Hit(95, enable.group(1), enable.group(2), why, Fix.UPDATE, null, lines.get(i).strip(), null));
            }
        }
    }

    private static void scanMixin(List<String> lines, List<Hit> hits) {
        for (String line : lines) {
            if (!line.contains("Mixin")) {
                continue;
            }
            Matcher m = MIXIN_MOD.matcher(line);
            if (m.find() && !NOT_MODS.contains(m.group(1).toLowerCase(Locale.ROOT))
                    && (line.contains("fail") || line.contains("Exception") || line.contains("Error") || line.contains("apply"))) {
                hits.add(new Hit(85, m.group(1), "", "One of its patches to Minecraft failed to apply, which usually means it is for another version.",
                        Fix.UPDATE, null, line.strip(), null));
            }
        }
    }

    private static void scanSuspects(List<String> lines, List<Hit> hits) {
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).contains("Suspected Mod")) {
                continue;
            }
            String same = lines.get(i);
            int colon = same.indexOf(':');
            if (colon >= 0 && same.substring(colon + 1).strip().equalsIgnoreCase("NONE")) {
                continue;
            }
            for (int j = i + 1; j < Math.min(lines.size(), i + 12); j++) {
                Matcher m = SUSPECT.matcher(lines.get(j));
                if (m.find() && !m.group(1).strip().toLowerCase(Locale.ROOT).startsWith("issue tracker")) {
                    hits.add(new Hit(80, m.group(2), m.group(3), "The crash report names it as the suspect.", Fix.UPDATE, null,
                            lines.get(j).strip(), null));
                } else if (!lines.get(j).startsWith("\t") && !lines.get(j).startsWith(" ")) {
                    break;
                }
            }
        }
    }

    /** Last resort: whose code is in the stack trace. */
    private static void scanStack(List<String> lines, Path folder, List<ModFolder.Entry> installed, List<Hit> hits) {
        Map<String, Set<String>> packages = new HashMap<>();
        for (ModFolder.Entry e : installed) {
            Set<String> dirs = new HashSet<>();
            try (ZipFile zip = new ZipFile(folder.resolve(e.fileName()).toFile())) {
                Enumeration<? extends ZipEntry> all = zip.entries();
                int n = 0;
                while (all.hasMoreElements() && n++ < 40_000) {
                    String name = all.nextElement().getName();
                    int slash = name.lastIndexOf('/');
                    if (name.endsWith(".class") && slash > 0) {
                        dirs.add(name.substring(0, slash));
                    }
                }
            } catch (IOException | RuntimeException ignored) { }
            packages.put(e.fileName(), dirs);
        }
        Map<String, Integer> score = new LinkedHashMap<>();
        Map<String, String> sample = new HashMap<>();
        boolean inTrace = false;
        int framesSeen = 0;
        for (String line : lines) {
            Matcher f = FRAME.matcher(line);
            if (!f.find()) {
                if (line.contains("Exception") || line.contains("Error")) {
                    inTrace = true;
                    framesSeen = 0;
                }
                continue;
            }
            if (!inTrace || framesSeen++ > 30) {
                continue;
            }
            String cls = f.group(1);
            if (PLATFORM_PREFIXES.stream().anyMatch(cls::startsWith)) {
                continue;
            }
            String pkg = cls.contains(".") ? cls.substring(0, cls.lastIndexOf('.')).replace('.', '/') : "";
            for (Map.Entry<String, Set<String>> p : packages.entrySet()) {
                if (p.getValue().contains(pkg)) {
                    score.merge(p.getKey(), 1, Integer::sum);
                    sample.putIfAbsent(p.getKey(), line.strip());
                    break;
                }
            }
        }
        score.entrySet().stream().max(Map.Entry.comparingByValue()).ifPresent(best -> {
            ModFolder.Entry e = installed.stream().filter(x -> x.fileName().equals(best.getKey())).findFirst().orElseThrow();
            hits.add(new Hit(50 + Math.min(best.getValue(), 20), e.fileName(), "", "Its code is in the error's stack trace.",
                    Fix.UPDATE, null, sample.get(best.getKey()), null));
        });
    }

    // --- putting it together --------------------------------------------------------------------------------

    private static Analysis conclude(List<Hit> hits, List<ModFolder.Entry> installed, Path report, ServerProfile profile) {
        List<Hit> good = hits.stream().filter(h -> !NOT_MODS.contains(h.key().toLowerCase(Locale.ROOT))).toList();
        if (good.isEmpty()) {
            return null;
        }
        int top = good.stream().mapToInt(Hit::weight).max().orElse(0);
        List<Culprit> culprits = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<String> missing = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        Set<Fix> options = new LinkedHashSet<>();
        Hit lead = null;
        for (Hit h : good) {
            if (h.weight() < top - 5) {
                continue;
            }
            ModFolder.Entry e = find(installed, h.key());
            String title = e == null ? h.key() : e.title();
            if (!seen.add(title.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (lead == null) {
                lead = h;
            }
            String version = !h.version().isEmpty() ? h.version() : e == null ? "" : e.info().version();
            culprits.add(new Culprit(title, version, e == null ? null : e.fileName(), e != null, h.why()));
            if (h.missing() != null && !missing.contains(h.missing())) {
                missing.add(h.missing());
            }
            if (!evidence.contains(h.evidence())) {
                evidence.add(h.evidence());
            }
            options.add(h.fix());
            if (culprits.size() == 3) {
                break;
            }
        }
        Fix recommended = lead.fix();
        List<Fix> ordered = new ArrayList<>();
        ordered.add(recommended);
        if (recommended != Fix.UPDATE && recommended != Fix.NEWER_JAVA) {
            ordered.add(Fix.UPDATE);
        } else if (recommended == Fix.NEWER_JAVA) {
            ordered.add(Fix.UPDATE);
        }
        ordered.add(Fix.REMOVE);
        List<Fix> distinct = new ArrayList<>(new LinkedHashSet<>(ordered));
        String noun = profile.type().reloadsPlugins() ? "plugin" : "mod";
        Culprit first = culprits.get(0);
        String advice = switch (recommended) {
            case INSTALL_DEPENDENCY -> "Install " + String.join(", ", missing) + " so " + first.name() + " can start. If you don't need "
                    + first.name() + ", turn it off instead.";
            case NEWER_JAVA -> first.name() + " needs " + (lead.javaNote() == null ? "a newer Java" : lead.javaNote())
                    + ". Run the server on that Java, or use an older version of the " + noun + ".";
            case UPDATE -> "Update " + first.name() + " to a version that matches this server. If there is no newer version, turn it off.";
            case REMOVE -> "Turn off " + first.name() + ". It doesn't work with this setup.";
        };
        String kind = recommended == Fix.INSTALL_DEPENDENCY ? "missing" : recommended == Fix.NEWER_JAVA ? "java" : "broken";
        return new Analysis(culprits, missing, recommended, distinct, advice, evidence.stream().limit(6).toList(), report, kind);
    }

    /** Finds an installed jar by plugin or mod id, name or file name. */
    private static ModFolder.Entry find(List<ModFolder.Entry> installed, String key) {
        String k = key.toLowerCase(Locale.ROOT);
        for (ModFolder.Entry e : installed) {
            if (e.info().id().equalsIgnoreCase(key) || e.info().name().equalsIgnoreCase(key) || e.jarName().equalsIgnoreCase(key)
                    || e.jarName().equalsIgnoreCase(key + ".jar") || stem(e.jarName()).equalsIgnoreCase(key)) {
                return e;
            }
        }
        for (ModFolder.Entry e : installed) {
            if (k.length() >= 4 && stem(e.jarName()).toLowerCase(Locale.ROOT).startsWith(k)) {
                return e;
            }
        }
        return null;
    }

    private static String stem(String jar) {
        return jar.toLowerCase(Locale.ROOT).endsWith(".jar") ? jar.substring(0, jar.length() - 4) : jar;
    }

    private static String baseName(String path) {
        String p = path.replace('\\', '/');
        return p.substring(p.lastIndexOf('/') + 1);
    }
}
