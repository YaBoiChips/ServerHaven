package serverhaven.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Finds out whether a newer Server Haven has been published on GitHub, and downloads its installer. A release counts when its
 * tag is a version number (v1.2.0 or 1.2.0) and it has an .msi file attached, which is what build-installer.ps1 makes.
 * Only the newest full release is looked at (GitHub leaves drafts and pre-releases out of "latest"). Nothing is sent to
 * GitHub except an ordinary read of the public release list; there is no login.
 */
public final class Updates {
    /** Everything about a published release that the program needs. {@code fileUrl} is null when it has no installer. */
    public record Release(String version, String tag, String title, String notes, String pageUrl, String fileName, String fileUrl,
                          long size, String sha256) {
        public boolean hasInstaller() {
            return fileUrl != null;
        }
    }

    private static final long MAX_INSTALLER = 600L * 1024 * 1024;
    private static final int MAX_NOTES = 6000;
    private static final Pattern DIGEST = Pattern.compile("(?i)^sha256:([0-9a-f]{64})$");
    private static final byte[] MSI_MAGIC = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1};

    private Updates() {}

    static String base() {
        return System.getProperty("serverhaven.github.url", "https://api.github.com");
    }

    /** The GitHub repository the releases come from, as owner/name. */
    static String repo() {
        return System.getProperty("serverhaven.github.repo", "YaBoiChips/ServerHaven");
    }

    /** The page that lists the releases, for people who would rather download the installer themselves. */
    public static String releasesPage() {
        return "https://github.com/" + repo() + "/releases";
    }

    /** Where downloaded installers and the helper script are kept until they are used. */
    static Path updateDir() {
        return Path.of(System.getProperty("java.io.tmpdir"), "ServerHaven-update");
    }

    /**
     * The newest published release, or empty when there is none that a copy of Server Haven could use (the repository has no
     * releases yet, it isn't public, or the newest one isn't tagged with a version number).
     */
    public static Optional<Release> latest() throws IOException {
        Http.Response r = Http.get(base() + "/repos/" + repo() + "/releases/latest",
                Map.of("Accept", "application/vnd.github+json", "X-GitHub-Api-Version", "2022-11-28"));
        if (r.status() == 404) {
            return Optional.empty();
        }
        if (r.status() == 403 || r.status() == 429) {
            throw new IOException("GitHub is limiting how often Server Haven can look for updates. Try again in a few minutes.");
        }
        if (r.status() != 200) {
            throw new IOException("GitHub answered HTTP " + r.status() + " when asked for the latest version.");
        }
        Map<String, Object> root = Json.asObject(Http.parse(r.body(), "GitHub"));
        if (root.isEmpty()) {
            throw new IOException("GitHub sent an answer that wasn't a release.");
        }
        if (Boolean.TRUE.equals(root.get("draft")) || Boolean.TRUE.equals(root.get("prerelease"))) {
            return Optional.empty();
        }
        String tag = Json.asString(root.get("tag_name"));
        String version = AppVersion.clean(tag);
        if (version == null) {
            return Optional.empty();
        }
        String title = Json.asString(root.get("name"));
        String notes = Json.asString(root.get("body"));
        if (notes != null && notes.length() > MAX_NOTES) {
            notes = notes.substring(0, MAX_NOTES) + "\n...";
        }
        String page = Json.asString(root.get("html_url"));
        if (page == null || !Http.downloadAllowed(page)) {
            page = releasesPage();
        }

        Map<String, Object> best = null;
        for (Object o : Json.asArray(root.get("assets"))) {
            Map<String, Object> asset = Json.asObject(o);
            String name = Json.asString(asset.get("name"));
            String url = Json.asString(asset.get("browser_download_url"));
            String state = Json.asString(asset.get("state"));
            if (name == null || url == null || !name.toLowerCase(Locale.ROOT).endsWith(".msi") || (state != null && !state.equals("uploaded"))
                    || !Http.downloadAllowed(url)) {
                continue;
            }
            if (best == null || (name.toLowerCase(Locale.ROOT).contains("serverhaven") && !Json.asString(best.get("name")).toLowerCase(Locale.ROOT).contains("serverhaven"))) {
                best = asset;
            }
        }
        String fileName = null;
        String fileUrl = null;
        long size = -1;
        String sha256 = null;
        if (best != null) {
            fileName = Json.asString(best.get("name"));
            fileUrl = Json.asString(best.get("browser_download_url"));
            size = Json.asLong(best.get("size"), -1);
            String digest = Json.asString(best.get("digest"));
            if (digest != null) {
                var m = DIGEST.matcher(digest.strip());
                sha256 = m.matches() ? m.group(1).toLowerCase(Locale.ROOT) : null;
            }
        }
        return Optional.of(new Release(version, tag, title == null ? "" : title, notes == null ? "" : notes.strip(), page, fileName, fileUrl,
                size, sha256));
    }

    /** The newest release if it is a later version than the one that is running, otherwise empty. */
    public static Optional<Release> available() throws IOException {
        return latest().filter(r -> AppVersion.isNewer(r.version()));
    }

    /**
     * Downloads the release's installer into a temporary folder and returns it. The download is checked against the size
     * GitHub lists and, when GitHub gives one, its SHA-256 checksum, and has to be a Windows Installer file.
     */
    public static Path download(Release release, ServerManager.Progress progress) throws IOException {
        if (!release.hasInstaller()) {
            throw new IOException("Version " + release.version() + " has no installer attached to it.");
        }
        if (!Http.downloadAllowed(release.fileUrl())) {
            throw new IOException("Server Haven won't download an update from " + URI.create(release.fileUrl()).getHost() + ".");
        }
        if (release.size() > MAX_INSTALLER) {
            throw new IOException("The installer is bigger than Server Haven expects, so it won't be downloaded.");
        }
        Path dir = updateDir();
        Files.createDirectories(dir);
        Path target = dir.resolve("ServerHaven-" + release.version() + ".msi");
        clean(dir, target);

        long limit = release.size() > 0 ? release.size() + 1024 * 1024 : MAX_INSTALLER;
        try {
            Downloader.download(release.fileUrl(), target, "SHA-256", release.sha256(), Math.max(release.size(), 0), (done, total) -> {
                if (done > limit) {
                    throw new UncheckedIOException(new IOException("The download is bigger than it should be, so it was stopped."));
                }
                double fraction = total > 0 ? Math.min(1.0, (double) done / total) : -1;
                String text = String.format(Locale.ROOT, "Downloading Server Haven %s...", release.version());
                if (total > 0) {
                    text += String.format(Locale.ROOT, "  %.1f of %.1f MB", done / 1048576.0, total / 1048576.0);
                }
                progress.update(text, fraction);
            });
            if (release.size() > 0 && Files.size(target) != release.size()) {
                throw new IOException("The download is the wrong size (" + Files.size(target) + " bytes, not " + release.size() + "). Please try again.");
            }
            try (InputStream in = Files.newInputStream(target)) {
                if (!java.util.Arrays.equals(in.readNBytes(MSI_MAGIC.length), MSI_MAGIC)) {
                    throw new IOException("What was downloaded isn't a Windows installer.");
                }
            }
            return target;
        } catch (UncheckedIOException e) {
            Files.deleteIfExists(target);
            throw e.getCause();
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(target);
            throw e;
        }
    }

    /** Removes installers and half-finished downloads left by earlier updates. */
    private static void clean(Path dir, Path keep) {
        try (DirectoryStream<Path> old = Files.newDirectoryStream(dir)) {
            for (Path p : old) {
                String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!p.equals(keep) && (name.endsWith(".msi") || name.endsWith(".part"))) {
                    Files.deleteIfExists(p);
                }
            }
        } catch (IOException ignored) { }
    }
}
