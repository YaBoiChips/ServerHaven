package serverhaven.ui;

import serverhaven.core.ServerInstance;
import serverhaven.core.ServerSetup;

import javax.imageio.ImageIO;
import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** The castle logo plus the small painted icons (status dots, setup step markers). */
public final class Icons {
    private Icons() {}

    public static Color colorFor(ServerInstance.State state) {
        return switch (state) {
            case RUNNING -> Theme.OK;
            case STARTING, STOPPING -> Theme.WARN;
            case STOPPED -> new Color(0x6b6f76);
        };
    }

    /** A filled status dot. */
    public static Icon dot(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.fillOval(x, y, size, size);
                g2.dispose();
            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }
        };
    }

    /** A small solid folder, for the "open folder" buttons. */
    public static Icon folder(int size, Color color) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                int h = Math.round(size * 0.78f);
                int top = y + (size - h) / 2;
                int tabW = Math.round(size * 0.44f);
                int tabH = Math.max(3, Math.round(h * 0.24f));
                g2.fillRoundRect(x, top, tabW, tabH + 3, 3, 3);
                g2.fillRoundRect(x, top + tabH, size, h - tabH, 4, 4);
                g2.dispose();
            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }
        };
    }

    /** The pending / running / done / failed marker beside each setup step. */
    public static final class StepIcon implements Icon {
        private static final int SIZE = UiScale.scale(18);
        private ServerSetup.Status status = ServerSetup.Status.PENDING;

        public void setStatus(ServerSetup.Status status) {
            this.status = status;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setStroke(new BasicStroke(UiScale.scale(2f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            int d = SIZE - UiScale.scale(2);
            g2.translate(x + UiScale.scale(1), y + UiScale.scale(1));
            // The mark coordinates below are drawn to the same 16x16 grid regardless of d, then scaled to fit it.
            double s = d / 16.0;
            switch (status) {
                case PENDING -> {
                    g2.setColor(new Color(0x5a5e66));
                    g2.drawOval(0, 0, d, d);
                }
                case RUNNING -> {
                    g2.setColor(new Color(0x45484e));
                    g2.drawOval(0, 0, d, d);
                    g2.setColor(Theme.ACCENT);
                    int start = (int) (-(System.currentTimeMillis() / 4) % 360);
                    g2.drawArc(0, 0, d, d, start, 100);
                }
                case DONE -> {
                    g2.setColor(Theme.ACCENT);
                    g2.fillOval(0, 0, d, d);
                    g2.setColor(Color.WHITE);
                    g2.drawLine(mark(5, s), mark(9, s), mark(8, s), mark(12, s));
                    g2.drawLine(mark(8, s), mark(12, s), mark(13, s), mark(6, s));
                }
                case FAILED -> {
                    g2.setColor(Theme.DANGER);
                    g2.fillOval(0, 0, d, d);
                    g2.setColor(Color.WHITE);
                    g2.drawLine(mark(6, s), mark(6, s), mark(12, s), mark(12, s));
                    g2.drawLine(mark(12, s), mark(6, s), mark(6, s), mark(12, s));
                }
                case SKIPPED -> {
                    g2.setColor(new Color(0x5a5e66));
                    g2.drawOval(0, 0, d, d);
                    g2.drawLine(mark(5, s), mark(9, s), mark(13, s), mark(9, s));
                }
            }
            g2.dispose();
        }

        private static int mark(int coord, double s) {
            return Math.round((float) (coord * s));
        }

        @Override
        public int getIconWidth() {
            return SIZE;
        }

        @Override
        public int getIconHeight() {
            return SIZE;
        }
    }

    private static BufferedImage master;

    /** The full-size logo. */
    private static synchronized BufferedImage master() {
        if (master == null) {
            try (InputStream in = Icons.class.getResourceAsStream("logo.png")) {
                master = in == null ? null : ImageIO.read(in);
            } catch (IOException e) {
                master = null;
            }
            if (master == null) {
                master = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g2 = master.createGraphics();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(Theme.ACCENT);
                g2.fillRoundRect(6, 6, 52, 52, 12, 12);
                g2.dispose();
            }
        }
        return master;
    }

    /** The logo as a size x size image. */
    public static BufferedImage logo(int size) {
        BufferedImage cur = master();
        while (cur.getWidth() != size) {
            int target = cur.getWidth() > size ? Math.max(size, cur.getWidth() / 2) : size;
            BufferedImage next = new BufferedImage(target, target, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g2 = next.createGraphics();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g2.drawImage(cur, 0, 0, target, target, null);
            g2.dispose();
            cur = next;
        }
        return cur;
    }

    /** The logo at several sizes, for the window / taskbar icon. */
    public static List<Image> logoImages() {
        List<Image> images = new ArrayList<>();
        for (int size : new int[] {16, 24, 32, 48, 64, 128, 256}) {
            images.add(logo(size));
        }
        return images;
    }

    /** The logo as a Swing icon that re-scales itself to the screen's pixel density. */
    public static Icon logoIcon(int size) {
        return new Icon() {
            private BufferedImage cache;
            private int cachedPixels;

            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                double scale = ((Graphics2D) g).getTransform().getScaleX();
                int pixels = (int) Math.round(size * (scale > 0 ? scale : 1));
                if (cache == null || cachedPixels != pixels) {
                    cache = logo(pixels);
                    cachedPixels = pixels;
                }
                g.drawImage(cache, x, y, size, size, null);
            }

            @Override
            public int getIconWidth() {
                return size;
            }

            @Override
            public int getIconHeight() {
                return size;
            }
        };
    }
}
