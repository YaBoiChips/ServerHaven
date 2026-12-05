package serverhaven.ui;

import javax.swing.Icon;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/** A server's icon for the server list, with its status dot in the corner: the first letter of its name if it has no icon. */
final class ServerTile implements Icon {
    private static final Color PLACEHOLDER = new Color(0x2c3139);
    private static final int RADIUS = UiScale.scale(9);
    private static final Map<BufferedImage, BufferedImage> ROUNDED = new WeakHashMap<>();

    private final BufferedImage image;
    private final String name;
    private final Color status;
    private final Color ring;
    private final int size;

    ServerTile(BufferedImage image, String name, Color status, Color ring, int size) {
        this.image = image;
        this.name = name;
        this.status = status;
        this.ring = ring;
        this.size = size;
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        if (image != null) {
            g2.drawImage(rounded(image), x, y, null);
        } else {
            g2.setColor(PLACEHOLDER);
            g2.fillRoundRect(x, y, size, size, RADIUS, RADIUS);
            g2.setColor(Theme.MUTED);
            g2.setFont(g2.getFont().deriveFont(Font.BOLD, size * 0.45f));
            FontMetrics metrics = g2.getFontMetrics();
            String letter = name.isBlank() ? "?" : name.strip().substring(0, 1).toUpperCase(Locale.ROOT);
            g2.drawString(letter, x + (size - metrics.stringWidth(letter)) / 2,
                    y + (size - metrics.getHeight()) / 2 + metrics.getAscent());
        }
        int dot = UiScale.scale(11);
        int nudge = UiScale.scale(3);
        int ringGap = UiScale.scale(2);
        int dotX = x + size - dot + nudge;
        int dotY = y + size - dot + nudge;
        g2.setColor(ring);
        g2.fillOval(dotX - ringGap, dotY - ringGap, dot + ringGap * 2, dot + ringGap * 2);
        g2.setColor(status);
        g2.fillOval(dotX, dotY, dot, dot);
        g2.dispose();
    }

    private BufferedImage rounded(BufferedImage source) {
        BufferedImage cached = ROUNDED.get(source);
        if (cached != null && cached.getWidth() == size) {
            return cached;
        }
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRoundRect(0, 0, size, size, RADIUS, RADIUS);
        g.setComposite(AlphaComposite.SrcIn);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(source, 0, 0, size, size, null);
        g.dispose();
        ROUNDED.put(source, out);
        return out;
    }

    @Override
    public int getIconWidth() {
        return size;
    }

    @Override
    public int getIconHeight() {
        return size;
    }
}
