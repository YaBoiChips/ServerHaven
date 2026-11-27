package serverhaven.ui;

import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.JComponent;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

/** A square box showing a picture on a chequered backdrop, so clear areas can be seen. */
final class IconPreview extends JComponent {
    private static final int PAD = 4;
    private static final Color LIGHT = new Color(0x2f343c);
    private static final Color DARK = new Color(0x242830);

    private final int side;
    private BufferedImage image;

    IconPreview(int side) {
        this.side = side;
        Dimension size = new Dimension(side + 2 * PAD, side + 2 * PAD);
        setPreferredSize(size);
        setMinimumSize(size);
        setMaximumSize(size);
        setOpaque(false);
    }

    @Override
    public AccessibleContext getAccessibleContext() {
        if (accessibleContext == null) {
            accessibleContext = new AccessibleJComponent() {
                @Override
                public AccessibleRole getAccessibleRole() {
                    return AccessibleRole.ICON;
                }
            };
        }
        return accessibleContext;
    }

    /** Shows {@code picture}, or an empty box when it is null. */
    void setImage(BufferedImage picture) {
        image = picture;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setColor(Theme.FIELD);
        g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
        if (image != null) {
            paintPicture(g2);
        } else {
            paintEmpty(g2);
        }
        g2.setColor(Theme.BORDER);
        g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
        g2.dispose();
    }

    private void paintPicture(Graphics2D g2) {
        Graphics2D inner = (Graphics2D) g2.create(PAD, PAD, side, side);
        int tile = Math.max(4, side / 8);
        for (int y = 0; y * tile < side; y++) {
            for (int x = 0; x * tile < side; x++) {
                inner.setColor((x + y) % 2 == 0 ? LIGHT : DARK);
                inner.fillRect(x * tile, y * tile, tile, tile);
            }
        }
        double scale = Math.min((double) side / image.getWidth(), (double) side / image.getHeight());
        int width = Math.max(1, (int) Math.round(image.getWidth() * scale));
        int height = Math.max(1, (int) Math.round(image.getHeight() * scale));
        boolean wholeZoom = scale >= 1 && scale == Math.rint(scale);
        inner.setRenderingHint(RenderingHints.KEY_INTERPOLATION, wholeZoom
                ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        inner.drawImage(image, (side - width) / 2, (side - height) / 2, width, height, null);
        inner.dispose();
    }

    private void paintEmpty(Graphics2D g2) {
        g2.setColor(Theme.BORDER);
        g2.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {3f, 3f}, 0f));
        g2.drawRoundRect(PAD + 2, PAD + 2, side - 5, side - 5, 8, 8);
        g2.setColor(Theme.MUTED);
        g2.setFont(getFont().deriveFont(Math.max(11f, side / 6f)));
        FontMetrics metrics = g2.getFontMetrics();
        String text = "No icon";
        g2.drawString(text, (getWidth() - metrics.stringWidth(text)) / 2,
                (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
    }
}
