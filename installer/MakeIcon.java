import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns a PNG into a Windows .ico (PNG-compressed images from 16 to 256 px) for the installer's shortcuts and the program's
 * .exe. Run with: java MakeIcon.java logo.png ServerHaven.ico
 */
public class MakeIcon {
    private static final int[] SIZES = {16, 24, 32, 48, 64, 128, 256};

    public static void main(String[] args) throws Exception {
        BufferedImage source = ImageIO.read(Path.of(args[0]).toFile());
        if (source == null) {
            throw new IllegalArgumentException("not a picture: " + args[0]);
        }
        List<byte[]> pngs = new ArrayList<>();
        for (int size : SIZES) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ImageIO.write(scale(source, size), "png", bytes);
            pngs.add(bytes.toByteArray());
        }
        int header = 6 + 16 * SIZES.length;
        int total = header;
        for (byte[] png : pngs) {
            total += png.length;
        }
        ByteBuffer ico = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        ico.putShort((short) 0).putShort((short) 1).putShort((short) SIZES.length);
        int offset = header;
        for (int i = 0; i < SIZES.length; i++) {
            int size = SIZES[i];
            ico.put((byte) (size >= 256 ? 0 : size)).put((byte) (size >= 256 ? 0 : size)).put((byte) 0).put((byte) 0);
            ico.putShort((short) 1).putShort((short) 32).putInt(pngs.get(i).length).putInt(offset);
            offset += pngs.get(i).length;
        }
        for (byte[] png : pngs) {
            ico.put(png);
        }
        Files.write(Path.of(args[1]), ico.array());
    }

    /** Scales to a square of {@code size}, halving first so a big picture doesn't turn jagged. */
    private static BufferedImage scale(BufferedImage source, int size) {
        BufferedImage current = source;
        while (Math.max(current.getWidth(), current.getHeight()) / 2 >= size) {
            current = draw(current, Math.max(1, current.getWidth() / 2), Math.max(1, current.getHeight() / 2), false);
        }
        double factor = Math.min((double) size / current.getWidth(), (double) size / current.getHeight());
        int w = Math.max(1, (int) Math.round(current.getWidth() * factor));
        int h = Math.max(1, (int) Math.round(current.getHeight() * factor));
        BufferedImage fitted = draw(current, w, h, true);
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.drawImage(fitted, (size - w) / 2, (size - h) / 2, null);
        g.dispose();
        return out;
    }

    private static BufferedImage draw(BufferedImage source, int w, int h, boolean bicubic) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                bicubic ? RenderingHints.VALUE_INTERPOLATION_BICUBIC : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(source, 0, 0, w, h, null);
        g.dispose();
        return out;
    }
}
