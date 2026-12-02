package serverhaven.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** The checksum of a file, which is how Modrinth and Hangar are asked what a jar or zip in a server's folder is. */
public final class FileHash {
    private FileHash() {}

    /** The lower-case hex checksum of {@code file}; {@code algorithm} is a name like "SHA-1" or "SHA-256". */
    public static String hex(Path file, String algorithm) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance(algorithm);
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                digest.update(buffer, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("This Java can't compute " + algorithm + ".", e);
        }
    }
}
