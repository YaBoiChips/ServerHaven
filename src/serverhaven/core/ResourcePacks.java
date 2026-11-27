package serverhaven.core;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Makes a folder or zip file on this PC the resource pack players are offered when they join a server. */
public final class ResourcePacks {
    /** The file every resource pack has at its top level. */
    public static final String META = "pack.mcmeta";
    /** Where a folder gets zipped to, inside the server's folder. */
    public static final String ZIP_NAME = "serverhaven-resource-pack.zip";
    /** Minecraft clients refuse resource packs bigger than this. */
    public static final long MAX_BYTES = 250L * 1024 * 1024;

    private static final Pattern VIRTUAL_ADAPTER = Pattern.compile(
            "(?i)virtual|vmware|vbox|vethernet|hyper-v|docker|wsl|tap-|tunnel|bluetooth|loopback|vpn");

    private ResourcePacks() {}

    /** A pack ready to be served: a zip file, and its SHA-1 checksum as lowercase hex. */
    public record Prepared(Path zip, String sha1, long size) {}

    /** Why {@code path} can't be used as a resource pack, or null if it can (or is blank, meaning no pack). */
    public static String problem(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        Path p;
        try {
            p = Path.of(path.strip());
        } catch (RuntimeException e) {
            return "\"" + path + "\" isn't a valid path.";
        }
        if (Files.isDirectory(p)) {
            if (Files.isRegularFile(p.resolve(META))) {
                return null;
            }
            try (DirectoryStream<Path> inner = Files.newDirectoryStream(p, Files::isDirectory)) {
                for (Path sub : inner) {
                    if (Files.isRegularFile(sub.resolve(META))) {
                        return "This folder has no " + META + ", but the folder \"" + sub.getFileName()
                                + "\" inside it does. Choose that one.";
                    }
                }
            } catch (IOException ignored) { }
            return "That folder isn't a resource pack: it has no " + META + " file directly inside it.";
        }
        if (!Files.isRegularFile(p)) {
            return p + " doesn't exist.";
        }
        if (!p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            return "Choose a .zip file or a folder.";
        }
        try (ZipFile zip = new ZipFile(p.toFile())) {
            if (zip.getEntry(META) != null) {
                return null;
            }
            for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                if (e.nextElement().getName().endsWith("/" + META)) {
                    return "In that zip, " + META + " is inside a folder, and Minecraft needs it at the top. "
                            + "Zip the contents of the pack folder, not the folder itself.";
                }
            }
            return "That zip isn't a resource pack: it has no " + META + " file.";
        } catch (IOException e) {
            return "That file can't be read as a zip: " + e.getMessage();
        }
    }

    /** Gets {@code source} ready to be served: a folder is zipped into {@code workDir}, a zip is used where it is. */
    public static Prepared prepare(Path source, Path workDir) throws IOException {
        Path zip = source;
        if (Files.isDirectory(source)) {
            zip = workDir.resolve(ZIP_NAME);
            zipFolder(source, zip);
        }
        return new Prepared(zip, sha1(zip), Files.size(zip));
    }

    /**
     * Sets {@code resource-pack} and {@code resource-pack-sha1} in the server's server.properties for the pack in its
     * profile, and publishes the pack.
     */
    public static ResourcePackHost.Handle apply(ServerProfile profile, Consumer<String> log) {
        Path file = profile.propertiesPath();
        String pack = profile.resourcePack();
        try {
            if (!Files.isRegularFile(file)) {
                if (!pack.isBlank()) {
                    log.accept("The resource pack waits until server.properties exists.");
                }
                return null;
            }
            PropertiesFile props = PropertiesFile.load(file);
            String problem = pack.isBlank() ? null : problem(pack);
            if (pack.isBlank() || problem != null) {
                if (clearOurs(props)) {
                    props.save(file);
                }
                if (problem != null) {
                    log.accept("Resource pack not used: " + problem);
                }
                return null;
            }
            Prepared prepared = prepare(Path.of(pack), profile.dir());
            if (prepared.size() > MAX_BYTES) {
                log.accept("Warning: the resource pack is " + prepared.size() / 1048576 + " MB. Minecraft refuses packs "
                        + "bigger than " + MAX_BYTES / 1048576 + " MB, so players won't get it.");
            }
            ResourcePackHost.Handle handle = ResourcePackHost.publish(prepared.zip());
            String url = "http://" + hostFor(profile.packAddress(), handle.port()) + handle.path();
            props.set("resource-pack", url);
            props.set("resource-pack-sha1", prepared.sha1());
            props.save(file);
            log.accept("Resource pack: players download it from " + url);
            return handle;
        } catch (IOException | RuntimeException e) {
            log.accept("Resource pack not used: " + e.getMessage());
            return null;
        }
    }

    /** Blanks the pack settings if they hold an address ServerHaven made. */
    private static boolean clearOurs(PropertiesFile props) {
        String url = props.get("resource-pack");
        if (url != null && url.contains(ResourcePackHost.PATH)) {
            props.set("resource-pack", "");
            props.set("resource-pack-sha1", "");
            return true;
        }
        return false;
    }

    /** The host:port players download the pack from. */
    static String hostFor(String typed, int hostPort) {
        String a = typed == null ? "" : typed.strip().replaceFirst("(?i)^https?://", "");
        int slash = a.indexOf('/');
        if (slash >= 0) {
            a = a.substring(0, slash);
        }
        if (a.isEmpty()) {
            return lanAddress() + ":" + hostPort;
        }
        if (a.matches("[^:\\[\\]]+:\\d{1,5}") || a.matches("\\[[0-9a-fA-F:.]+]:\\d{1,5}")) {
            return a;
        }
        return (a.contains(":") && !a.startsWith("[") ? "[" + a + "]" : a) + ":" + hostPort;
    }

    /** This PC's address on the local network (e.g. 192.168.1.20), or "localhost" if none is found. */
    public static String lanAddress() {
        List<String> preferred = new ArrayList<>();
        List<String> other = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface nic : nics == null ? List.<NetworkInterface>of() : Collections.list(nics)) {
                if (!nic.isUp() || nic.isLoopback()) {
                    continue;
                }
                boolean virtual = nic.isVirtual() || VIRTUAL_ADAPTER.matcher(nic.getDisplayName()).find();
                for (InetAddress address : Collections.list(nic.getInetAddresses())) {
                    if (address instanceof java.net.Inet4Address && !address.isLinkLocalAddress()) {
                        (address.isSiteLocalAddress() && !virtual ? preferred : other).add(address.getHostAddress());
                    }
                }
            }
        } catch (IOException ignored) { }
        if (!preferred.isEmpty()) {
            return preferred.get(0);
        }
        return other.isEmpty() ? "localhost" : other.get(0);
    }

    private static void zipFolder(Path folder, Path zip) throws IOException {
        Path partial = zip.resolveSibling(zip.getFileName() + ".partial");
        List<Path> files;
        try (Stream<Path> walk = Files.walk(folder)) {
            files = walk.filter(Files::isRegularFile).sorted().toList();
        }
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(partial))) {
            for (Path f : files) {
                String name = f.getFileName().toString();
                if (name.equals(".DS_Store") || name.equalsIgnoreCase("Thumbs.db") || f.equals(zip)) {
                    continue;
                }
                out.putNextEntry(new ZipEntry(folder.relativize(f).toString().replace('\\', '/')));
                Files.copy(f, out);
                out.closeEntry();
            }
        }
        Files.move(partial, zip, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String sha1(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) > 0; ) {
                digest.update(buffer, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("This Java can't compute SHA-1 checksums.", e);
        }
    }
}
