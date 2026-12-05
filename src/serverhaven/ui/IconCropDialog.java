package serverhaven.ui;

import serverhaven.core.ServerIcon;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;

/** Lets the user pick which square part of a picture becomes the icon. */
final class IconCropDialog {
    private static final int VIEW_WIDTH = UiScale.scale(440);
    private static final int VIEW_HEIGHT = UiScale.scale(340);
    // A source-image budget, not a screen size - stays as it is regardless of UiScale.
    private static final int PREVIEW_SOURCE_SIDE = 768;
    // The smallest crop square, in the source image's own pixels - not a screen size either.
    private static final int MIN_SIDE = 16;

    private IconCropDialog() {}

    /** What the user chose: {@code area} is the square to keep, or null to keep the whole picture. */
    record Result(Rectangle area) {}

    /** Shows the dialog and returns the choice, or null if it was cancelled. */
    static Result show(Component parent, BufferedImage source, Rectangle current) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Crop the icon", Dialog.ModalityType.APPLICATION_MODAL);
        Result[] result = {null};

        int width = source.getWidth();
        int height = source.getHeight();
        int shortSide = Math.min(width, height);
        int minSide = Math.min(shortSide, MIN_SIDE);
        Rectangle start = current == null ? ServerIcon.centeredSquare(width, height)
                : ServerIcon.clampSquare(width, height, current);

        double factor = Math.max(width, height) > PREVIEW_SOURCE_SIDE
                ? (double) PREVIEW_SOURCE_SIDE / Math.max(width, height) : 1;
        BufferedImage proxy = factor == 1 ? source : ServerIcon.scale(source,
                Math.max(1, (int) Math.round(width * factor)), Math.max(1, (int) Math.round(height * factor)));

        CropView view = new CropView(source, start);
        JSlider size = new JSlider(minSide, shortSide, start.width);
        size.setEnabled(shortSide > minSide);
        size.setOpaque(false);
        IconPreview big = new IconPreview(UiScale.scale(ServerIcon.SIZE * 3));
        IconPreview actual = new IconPreview(UiScale.scale(ServerIcon.SIZE));

        boolean[] syncing = {false};
        Runnable update = () -> {
            Rectangle area = view.crop();
            Rectangle scaled = new Rectangle((int) Math.round(area.x * factor), (int) Math.round(area.y * factor),
                    (int) Math.round(area.width * factor), (int) Math.round(area.height * factor));
            BufferedImage icon = ServerIcon.crop(proxy, scaled);
            big.setImage(icon);
            actual.setImage(icon);
            if (size.getValue() != area.width) {
                syncing[0] = true;
                size.setValue(area.width);
                syncing[0] = false;
            }
        };
        view.onChange(update);
        size.addChangeListener(e -> {
            if (!syncing[0]) {
                view.setSide(size.getValue());
            }
        });
        update.run();

        JLabel title = Theme.heading("Crop the icon", 17);
        JLabel help = Theme.hint("Drag the square over the part to keep. Use the slider or mouse wheel to resize it.");

        JPanel sizeRow = new JPanel(new BorderLayout(UiScale.scale(12), 0));
        sizeRow.setOpaque(false);
        JLabel sizeLabel = new JLabel("Size");
        sizeLabel.setForeground(Theme.TEXT);
        sizeRow.add(sizeLabel, BorderLayout.WEST);
        sizeRow.add(size, BorderLayout.CENTER);
        JPanel left = new JPanel(new BorderLayout(0, UiScale.scale(10)));
        left.setOpaque(false);
        left.add(view, BorderLayout.CENTER);
        left.add(sizeRow, BorderLayout.SOUTH);

        JPanel right = new JPanel();
        right.setOpaque(false);
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        addLeft(right, Theme.hint("Preview"), 6);
        addLeft(right, big, 14);
        addLeft(right, Theme.hint("Actual size"), 6);
        addLeft(right, actual, 0);

        JPanel middle = new JPanel(new BorderLayout(UiScale.scale(20), 0));
        middle.setOpaque(false);
        middle.add(left, BorderLayout.CENTER);
        middle.add(right, BorderLayout.EAST);

        JPanel top = new JPanel(new BorderLayout(0, UiScale.scale(4)));
        top.setOpaque(false);
        top.add(title, BorderLayout.NORTH);
        top.add(help, BorderLayout.CENTER);

        ThemedButton whole = new ThemedButton("Don't crop", ThemedButton.Kind.DEFAULT);
        whole.setToolTipText("Keep the whole image, scaled to fit inside the icon");
        ThemedButton cancel = new ThemedButton("Cancel", ThemedButton.Kind.DEFAULT);
        ThemedButton crop = new ThemedButton("Crop", ThemedButton.Kind.PRIMARY);
        whole.addActionListener(e -> {
            result[0] = new Result(null);
            dialog.dispose();
        });
        cancel.addActionListener(e -> dialog.dispose());
        crop.addActionListener(e -> {
            result[0] = new Result(view.crop());
            dialog.dispose();
        });
        JPanel right2 = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        right2.setOpaque(false);
        right2.add(cancel);
        right2.add(crop);
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.setOpaque(false);
        buttons.add(whole, BorderLayout.WEST);
        buttons.add(right2, BorderLayout.EAST);

        JPanel root = new JPanel(new BorderLayout(0, UiScale.scale(16)));
        root.setBackground(Theme.CARD);
        root.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(22), UiScale.scale(24), UiScale.scale(18), UiScale.scale(24)));
        root.add(top, BorderLayout.NORTH);
        root.add(middle, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.getRootPane().setDefaultButton(crop);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.pack();
        dialog.setResizable(false);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return result[0];
    }

    private static void addLeft(JPanel panel, JComponent c, int gapAfter) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(c);
        if (gapAfter > 0) {
            panel.add(Box.createVerticalStrut(UiScale.scale(gapAfter)));
        }
    }

    /** The picture with a movable square over it. */
    static final class CropView extends JComponent {
        private static final int MARGIN = UiScale.scale(10);
        private static final int RADIUS = UiScale.scale(10);

        private final BufferedImage image;
        private Rectangle crop;
        private Runnable onChange = () -> { };
        private BufferedImage shrunk;
        private int dragX;
        private int dragY;

        CropView(BufferedImage image, Rectangle crop) {
            this.image = image;
            this.crop = new Rectangle(crop);
            setPreferredSize(new Dimension(VIEW_WIDTH, VIEW_HEIGHT));
            setFocusable(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR));
            MouseAdapter mouse = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    requestFocusInWindow();
                    int x = toImageX(e.getX());
                    int y = toImageY(e.getY());
                    if (!CropView.this.crop.contains(x, y)) {
                        dragX = CropView.this.crop.width / 2;
                        dragY = CropView.this.crop.height / 2;
                    } else {
                        dragX = x - CropView.this.crop.x;
                        dragY = y - CropView.this.crop.y;
                    }
                    moveTo(x - dragX, y - dragY);
                }

                @Override
                public void mouseDragged(MouseEvent e) {
                    moveTo(toImageX(e.getX()) - dragX, toImageY(e.getY()) - dragY);
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            addMouseWheelListener(e -> setSide(CropView.this.crop.width
                    + e.getWheelRotation() * Math.max(1, Math.min(image.getWidth(), image.getHeight()) / 40)));
            bindArrow(KeyEvent.VK_LEFT, -1, 0);
            bindArrow(KeyEvent.VK_RIGHT, 1, 0);
            bindArrow(KeyEvent.VK_UP, 0, -1);
            bindArrow(KeyEvent.VK_DOWN, 0, 1);
        }

        private void bindArrow(int key, int dx, int dy) {
            String name = "nudge" + key;
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key, 0), name);
            getActionMap().put(name, new javax.swing.AbstractAction() {
                @Override
                public void actionPerformed(java.awt.event.ActionEvent e) {
                    int step = Math.max(1, crop.width / 50);
                    moveTo(crop.x + dx * step, crop.y + dy * step);
                }
            });
        }

        /** Called whenever the square moves or changes size. */
        void onChange(Runnable listener) {
            onChange = listener;
        }

        /** The square, in the picture's own pixels. */
        Rectangle crop() {
            return new Rectangle(crop);
        }

        /** Sets the square, moved and shrunk as needed to stay inside the picture. */
        void setCrop(Rectangle area) {
            Rectangle clamped = ServerIcon.clampSquare(image.getWidth(), image.getHeight(), area);
            if (clamped.equals(crop)) {
                return;
            }
            crop = clamped;
            repaint();
            onChange.run();
        }

        /** Changes the square's size around its centre. */
        void setSide(int side) {
            int centerX = crop.x + crop.width / 2;
            int centerY = crop.y + crop.height / 2;
            int min = Math.min(Math.min(image.getWidth(), image.getHeight()), MIN_SIDE);
            int clamped = Math.max(min, side);
            setCrop(new Rectangle(centerX - clamped / 2, centerY - clamped / 2, clamped, clamped));
        }

        private void moveTo(int x, int y) {
            setCrop(new Rectangle(x, y, crop.width, crop.height));
        }

        private double scale() {
            return Math.min((getWidth() - 2.0 * MARGIN) / image.getWidth(), (getHeight() - 2.0 * MARGIN) / image.getHeight());
        }

        private int originX() {
            return (int) Math.round((getWidth() - image.getWidth() * scale()) / 2);
        }

        private int originY() {
            return (int) Math.round((getHeight() - image.getHeight() * scale()) / 2);
        }

        private int toImageX(int viewX) {
            return (int) Math.floor((viewX - originX()) / scale());
        }

        private int toImageY(int viewY) {
            return (int) Math.floor((viewY - originY()) / scale());
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(Theme.FIELD);
            g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, RADIUS, RADIUS);

            double scale = scale();
            int x = originX();
            int y = originY();
            int shownWidth = (int) Math.round(image.getWidth() * scale);
            int shownHeight = (int) Math.round(image.getHeight() * scale);
            paintBackdrop(g2, x, y, shownWidth, shownHeight);
            if (scale >= 1) {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                g2.drawImage(image, x, y, shownWidth, shownHeight, null);
            } else {
                if (shrunk == null || shrunk.getWidth() != shownWidth || shrunk.getHeight() != shownHeight) {
                    shrunk = ServerIcon.scale(image, Math.max(1, shownWidth), Math.max(1, shownHeight));
                }
                g2.drawImage(shrunk, x, y, null);
            }

            int cx = x + (int) Math.round(crop.x * scale);
            int cy = y + (int) Math.round(crop.y * scale);
            int side = (int) Math.round(crop.width * scale);
            g2.setComposite(AlphaComposite.SrcOver.derive(0.62f));
            g2.setColor(Color.BLACK);
            g2.fillRect(x, y, shownWidth, cy - y);
            g2.fillRect(x, cy + side, shownWidth, y + shownHeight - cy - side);
            g2.fillRect(x, cy, cx - x, side);
            g2.fillRect(cx + side, cy, x + shownWidth - cx - side, side);
            g2.setComposite(AlphaComposite.SrcOver);

            g2.setColor(new Color(255, 255, 255, 70));
            g2.setStroke(new BasicStroke(UiScale.scale(1f)));
            for (int i = 1; i <= 2; i++) {
                g2.drawLine(cx + side * i / 3, cy, cx + side * i / 3, cy + side);
                g2.drawLine(cx, cy + side * i / 3, cx + side, cy + side * i / 3);
            }
            g2.setColor(Theme.ACCENT);
            g2.setStroke(new BasicStroke(UiScale.scale(2f)));
            g2.drawRect(cx, cy, side, side);
            g2.setColor(Theme.BORDER);
            g2.setStroke(new BasicStroke(UiScale.scale(1f)));
            g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, RADIUS, RADIUS);
            g2.dispose();
        }

        private static void paintBackdrop(Graphics2D g2, int x, int y, int width, int height) {
            int tile = UiScale.scale(10);
            for (int ty = 0; ty * tile < height; ty++) {
                for (int tx = 0; tx * tile < width; tx++) {
                    g2.setColor((tx + ty) % 2 == 0 ? new Color(0x2f343c) : new Color(0x242830));
                    g2.fillRect(x + tx * tile, y + ty * tile, Math.min(tile, width - tx * tile), Math.min(tile, height - ty * tile));
                }
            }
        }
    }
}
