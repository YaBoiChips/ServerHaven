package serverhaven.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Downloads a file, verifies its checksum when the publisher gives one, and only then moves it into place. */
public final class Downloader {
    public interface Progress {
        void update(long done, long total);
    }

    private Downloader() {}

    /** Downloads with a SHA-1 checksum, as Mojang publishes. */
    public static void download(String url, Path target, String expectedSha1, long expectedSize, Progress progress)
            throws IOException {
        download(url, target, "SHA-1", expectedSha1, expectedSize, progress);
    }

    public static void download(String url, Path target, String algorithm, String expectedHash, long expectedSize,
                                Progress progress) throws IOException {
        Path part = target.resolveSibling(target.getFileName() + ".part");
        HttpURLConnection connection = MojangApi.open(url);
        try {
            int status = connection.getResponseCode();
            if (status != 200) {
                throw new IOException("Download failed: HTTP " + status);
            }
            long total = connection.getContentLengthLong();
            if (total < 0) {
                total = expectedSize;
            }
            MessageDigest digest = expectedHash == null ? null : MessageDigest.getInstance(algorithm);

            try (InputStream in = connection.getInputStream(); OutputStream out = Files.newOutputStream(part)) {
                byte[] buffer = new byte[64 * 1024];
                long done = 0;
                long lastReport = 0;
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new InterruptedIOException("Download cancelled");
                    }
                    out.write(buffer, 0, n);
                    if (digest != null) {
                        digest.update(buffer, 0, n);
                    }
                    done += n;
                    long now = System.nanoTime();
                    if (now - lastReport > 80_000_000L) {
                        lastReport = now;
                        progress.update(done, total);
                    }
                }
                progress.update(done, total);
            }

            if (digest != null) {
                String actual = HexFormat.of().formatHex(digest.digest());
                if (!actual.equalsIgnoreCase(expectedHash)) {
                    throw new IOException("The download is corrupt (checksum mismatch). Please try again.");
                }
            }
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (SocketTimeoutException e) {
            throw MojangApi.friendly(e, url);
        } catch (InterruptedIOException e) {
            throw e;
        } catch (IOException e) {
            throw MojangApi.friendly(e, url);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        } finally {
            connection.disconnect();
            Files.deleteIfExists(part);
        }
    }
}
