package serverhaven.core;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.Iterator;

/** The server-icon.png Minecraft shows beside a server in its multiplayer list, which has to be exactly 64 x 64. */
public final class ServerIcon {
    public static final int SIZE = 64;
    public static final String FILE_NAME = "server-icon.png";
    public static final long MAX_PIXELS = 40_000_000L;
    private static final long MAX_FILE_BYTES = 100L * 1024 * 1024;
    private static final String NOT_A_PICTURE = "Server Haven can't open that file as an image. Use a PNG, JPG, GIF or BMP.";

    private ServerIcon() {}

    /** The icon file of the server in {@code serverDir}. */
    public static Path fileIn(Path serverDir) {
        return serverDir.resolve(FILE_NAME);
    }

    /** Reads an image the user chose, at its own size. */
    public static BufferedImage read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("That file doesn't exist.");
        }
        if (Files.size(file) > MAX_FILE_BYTES) {
            throw new IOException("That file is too big to use as an icon.");
        }
        BufferedImage image = null;
        String tooBig = null;
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            Iterator<ImageReader> readers = in == null ? Collections.emptyIterator() : ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new IOException(NOT_A_PICTURE);
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                long width = reader.getWidth(0);
                long height = reader.getHeight(0);
                if (width * height > MAX_PIXELS) {
                    tooBig = "That image is too big (" + width + " x " + height + "). Use one under "
                            + MAX_PIXELS / 1_000_000 + " megapixels.";
                } else {
                    image = reader.read(0);
                }
            } catch (IOException | RuntimeException e) {
                throw new IOException(NOT_A_PICTURE, e);
            } finally {
                reader.dispose();
            }
        }
        if (tooBig != null) {
            throw new IOException(tooBig);
        }
        if (image == null || image.getWidth() < 1 || image.getHeight() < 1) {
            throw new IOException(NOT_A_PICTURE);
        }
        return argb(image);
    }

    /** The icon the server has now, or null if it has none or the file can't be read. */
    public static BufferedImage load(Path serverDir) {
        try {
            return read(fileIn(serverDir));
        } catch (IOException e) {
            return null;
        }
    }

    /** The whole image scaled to fit inside 64 x 64 and centred on a clear square. */
    public static BufferedImage fit(BufferedImage source) {
        double scale = (double) SIZE / Math.max(source.getWidth(), source.getHeight());
        int width = Math.max(1, (int) Math.round(source.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(source.getHeight() * scale));
        BufferedImage scaled = scale(source, width, height);
        BufferedImage icon = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = icon.createGraphics();
        g.drawImage(scaled, (SIZE - width) / 2, (SIZE - height) / 2, null);
        g.dispose();
        return icon;
    }

    /** The part of the image inside {@code square}, scaled to 64 x 64. */
    public static BufferedImage crop(BufferedImage source, Rectangle square) {
        Rectangle area = clampSquare(source.getWidth(), source.getHeight(), square);
        return scale(source.getSubimage(area.x, area.y, area.width, area.height), SIZE, SIZE);
    }

    /** The biggest square that fits in an image of this size, in the middle of it. */
    public static Rectangle centeredSquare(int width, int height) {
        int side = Math.min(width, height);
        return new Rectangle((width - side) / 2, (height - side) / 2, side, side);
    }

    /** {@code square} made square, no bigger than the image, and moved inside it. */
    public static Rectangle clampSquare(int width, int height, Rectangle square) {
        int side = Math.max(1, Math.min(Math.min(width, height), Math.max(square.width, 1)));
        int x = Math.max(0, Math.min(width - side, square.x));
        int y = Math.max(0, Math.min(height - side, square.y));
        return new Rectangle(x, y, side, side);
    }

    /** Resizes an image. */
    public static BufferedImage scale(BufferedImage source, int width, int height) {
        BufferedImage current = copy(source, BufferedImage.TYPE_INT_ARGB_PRE);
        if (width > current.getWidth() || height > current.getHeight()) {
            boolean wholeNumber = width % current.getWidth() == 0 && height % current.getHeight() == 0;
            current = resample(current, width, height, wholeNumber
                    ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR : RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        } else {
            while (current.getWidth() / 2 >= width && current.getHeight() / 2 >= height) {
                current = resample(current, current.getWidth() / 2, current.getHeight() / 2,
                        RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            }
            if (current.getWidth() != width || current.getHeight() != height) {
                current = resample(current, width, height, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            }
        }
        return copy(current, BufferedImage.TYPE_INT_ARGB);
    }

    /** Saves {@code icon}, which must be 64 x 64, as the server's server-icon.png. */
    public static void write(Path serverDir, BufferedImage icon) throws IOException {
        if (icon.getWidth() != SIZE || icon.getHeight() != SIZE) {
            throw new IllegalArgumentException("A server icon is " + SIZE + " x " + SIZE + ", not "
                    + icon.getWidth() + " x " + icon.getHeight() + ".");
        }
        Path target = fileIn(serverDir);
        Path temp = serverDir.resolve(FILE_NAME + ".tmp");
        try {
            if (!ImageIO.write(argb(icon), "png", temp.toFile())) {
                throw new IOException("This Java can't write PNG files.");
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** Deletes the server's icon, if it has one. */
    public static void remove(Path serverDir) throws IOException {
        Files.deleteIfExists(fileIn(serverDir));
    }

    private static BufferedImage resample(BufferedImage source, int width, int height, Object interpolation) {
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interpolation);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(source, 0, 0, width, height, null);
        g.dispose();
        return out;
    }

    private static BufferedImage argb(BufferedImage source) {
        return source.getType() == BufferedImage.TYPE_INT_ARGB ? source : copy(source, BufferedImage.TYPE_INT_ARGB);
    }

    private static BufferedImage copy(BufferedImage source, int type) {
        BufferedImage out = new BufferedImage(source.getWidth(), source.getHeight(), type);
        Graphics2D g = out.createGraphics();
        g.drawImage(source, 0, 0, null);
        g.dispose();
        return out;
    }
}
