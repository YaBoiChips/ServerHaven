package serverhaven.ui;

import javax.swing.JComponent;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Locale;

/**
 * A mod's or plugin's icon in a list: its picture with rounded corners, or the first letter of its name on a dark tile
 * while it has none (plugins never have one, and a mod's loads a moment after the list is shown). Turned-off mods are
 * drawn faded.
 */
final class ModTile extends JComponent {
    private static final long serialVersionUID = 1L;
    private static final Color PLACEHOLDER = new Color(0x2c3139);

    private final String name;
    private final int size;
    private BufferedImage image;
    private BufferedImage rounded;
    private boolean dimmed;

    ModTile(String name, int size) {
        this.name = name == null ? "" : name;
        this.size = size;
        setOpaque(false);
        Dimension d = new Dimension(size, size);
        setPreferredSize(d);
        setMinimumSize(d);
        setMaximumSize(d);
    }

    void setImage(BufferedImage image) {
        this.image = image;
        this.rounded = null;
        repaint();
    }

    /** Whether a picture is showing, as opposed to the letter. */
    boolean hasImage() {
        return image != null;
    }

    void setDimmed(boolean dimmed) {
        this.dimmed = dimmed;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        if (dimmed) {
            g2.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.4f));
        }
        if (image != null) {
            g2.drawImage(rounded(), 0, 0, null);
        } else {
            g2.setColor(PLACEHOLDER);
            g2.fillRoundRect(0, 0, size, size, corner(), corner());
            g2.setColor(Theme.MUTED);
            g2.setFont(g2.getFont().deriveFont(Font.BOLD, size * 0.45f));
            FontMetrics metrics = g2.getFontMetrics();
            String letter = name.isBlank() ? "?" : name.strip().substring(0, 1).toUpperCase(Locale.ROOT);
            g2.drawString(letter, (size - metrics.stringWidth(letter)) / 2, (size - metrics.getHeight()) / 2 + metrics.getAscent());
        }
        g2.dispose();
    }

    private int corner() {
        return Math.max(UiScale.scale(6), size / 5);
    }

    /** The picture fitted into the square and clipped to rounded corners, made once per picture. */
    private BufferedImage rounded() {
        if (rounded != null) {
            return rounded;
        }
        // The picture, fitted into the square and centred, on a transparent layer the size of the whole tile...
        BufferedImage fitted = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D f = fitted.createGraphics();
        f.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        f.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        int w = image.getWidth();
        int h = image.getHeight();
        double scale = Math.min((double) size / w, (double) size / h);
        int tw = Math.max(1, (int) Math.round(w * scale));
        int th = Math.max(1, (int) Math.round(h * scale));
        f.drawImage(image, (size - tw) / 2, (size - th) / 2, tw, th, null);
        f.dispose();
        // ...then cut to rounded corners. SrcIn keeps only what lies inside the white rounded square, and since the layer
        // covers the whole tile, the empty bars of a wide or tall picture stay empty instead of turning white.
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fillRoundRect(0, 0, size, size, corner(), corner());
        g.setComposite(AlphaComposite.SrcIn);
        g.drawImage(fitted, 0, 0, null);
        g.dispose();
        rounded = out;
        return out;
    }
}
