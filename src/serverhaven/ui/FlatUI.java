package serverhaven.ui;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JProgressBar;
import javax.swing.JSlider;
import javax.swing.UIManager;
import javax.swing.plaf.ComponentUI;
import javax.swing.plaf.basic.BasicComboBoxUI;
import javax.swing.plaf.basic.BasicComboPopup;
import javax.swing.plaf.basic.BasicProgressBarUI;
import javax.swing.plaf.basic.BasicScrollBarUI;
import javax.swing.plaf.basic.BasicSliderUI;
import javax.swing.plaf.basic.ComboPopup;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.RenderingHints;

/**
 * Flat dark replacements for the Nimbus widgets that look wrong on a dark background (scrollbars, combo boxes, sliders,
 * progress bars).
 */
public final class FlatUI {
    private FlatUI() {}

    public static void install() {
        UIManager.put("ScrollBarUI", ScrollBar.class.getName());
        UIManager.put("ComboBoxUI", Combo.class.getName());
        UIManager.put("SliderUI", Slider.class.getName());
        UIManager.put("ProgressBarUI", Progress.class.getName());
    }

    private static Graphics2D smooth(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        return g2;
    }

    public static final class ScrollBar extends BasicScrollBarUI {
        public static ComponentUI createUI(JComponent c) {
            return new ScrollBar();
        }

        @Override
        public void installUI(JComponent c) {
            super.installUI(c);
            c.setOpaque(false);
        }

        @Override
        protected void configureScrollBarColors() {
            super.configureScrollBarColors();
            trackColor = Theme.FIELD;
            thumbColor = Theme.BORDER;
            trackHighlightColor = Theme.FIELD;
            thumbHighlightColor = Theme.BORDER;
            thumbLightShadowColor = Theme.BORDER;
            thumbDarkShadowColor = Theme.BORDER;
        }

        @Override
        protected JButton createDecreaseButton(int orientation) {
            return invisibleButton();
        }

        @Override
        protected JButton createIncreaseButton(int orientation) {
            return invisibleButton();
        }

        private static JButton invisibleButton() {
            JButton b = new JButton();
            Dimension zero = new Dimension(0, 0);
            b.setPreferredSize(zero);
            b.setMinimumSize(zero);
            b.setMaximumSize(zero);
            return b;
        }

        @Override
        public Dimension getPreferredSize(JComponent c) {
            return UiScale.dim(12, 12);
        }

        @Override
        protected Dimension getMinimumThumbSize() {
            return UiScale.dim(24, 24);
        }

        @Override
        protected void paintTrack(Graphics g, JComponent c, Rectangle bounds) {
        }

        @Override
        protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            if (r.isEmpty() || !scrollbar.isEnabled()) {
                return;
            }
            Graphics2D g2 = smooth(g);
            g2.setColor(isDragging ? new Color(0x6d727b) : isThumbRollover() ? new Color(0x595d65) : new Color(0x464950));
            int inset = UiScale.scale(2);
            int radius = UiScale.scale(8);
            g2.fillRoundRect(r.x + inset, r.y + inset, r.width - inset * 2, r.height - inset * 2, radius, radius);
            g2.dispose();
        }
    }

    public static final class Combo extends BasicComboBoxUI {
        public static ComponentUI createUI(JComponent c) {
            return new Combo();
        }

        @Override
        public void installUI(JComponent c) {
            super.installUI(c);
            JComboBox<?> box = (JComboBox<?>) c;
            box.setOpaque(true);
            box.setBackground(Theme.FIELD);
            box.setForeground(Theme.TEXT);
            box.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
            box.setRenderer(new Renderer());
        }

        @Override
        protected JButton createArrowButton() {
            JButton b = new JButton() {
                @Override
                public void paint(Graphics g) {
                    Graphics2D g2 = smooth(g);
                    g2.setColor(isEnabled() ? Theme.MUTED : new Color(0x55595f));
                    g2.setStroke(new BasicStroke(UiScale.scale(1.8f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    int cx = getWidth() / 2;
                    int cy = getHeight() / 2;
                    int arm = UiScale.scale(4);
                    int drop = UiScale.scale(2);
                    g2.drawLine(cx - arm, cy - drop, cx, cy + drop);
                    g2.drawLine(cx, cy + drop, cx + arm, cy - drop);
                    g2.dispose();
                }
            };
            b.setBorder(BorderFactory.createEmptyBorder());
            b.setContentAreaFilled(false);
            b.setFocusable(false);
            b.setPreferredSize(UiScale.dim(26, 26));
            return b;
        }

        @Override
        public void paintCurrentValueBackground(Graphics g, Rectangle bounds, boolean hasFocus) {
            g.setColor(Theme.FIELD);
            g.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
        }

        @Override
        protected ComboPopup createPopup() {
            BasicComboPopup popup = new BasicComboPopup(comboBox);
            popup.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
            popup.getList().setBackground(Theme.FIELD);
            popup.getList().setForeground(Theme.TEXT);
            popup.getList().setSelectionBackground(Theme.ACCENT_DARK);
            popup.getList().setSelectionForeground(Color.WHITE);
            return popup;
        }

        @Override
        protected Insets getInsets() {
            return UiScale.insets(2, 4, 2, 2);
        }
    }

    private static final class Renderer extends DefaultListCellRenderer {
        private static final long serialVersionUID = 1L;

        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
            super.getListCellRendererComponent(list, value, index, selected, false);
            setBorder(BorderFactory.createEmptyBorder(UiScale.scale(4), UiScale.scale(8), UiScale.scale(4), UiScale.scale(8)));
            setOpaque(true);
            setBackground(selected ? Theme.ACCENT_DARK : Theme.FIELD);
            setForeground(selected ? Color.WHITE : Theme.TEXT);
            return this;
        }
    }

    public static final class Slider extends BasicSliderUI {
        private static final int THUMB = UiScale.scale(16);
        private static final int TRACK_THICKNESS = UiScale.scale(4);

        public Slider(JSlider slider) {
            super(slider);
        }

        public static ComponentUI createUI(JComponent c) {
            return new Slider((JSlider) c);
        }

        @Override
        protected Dimension getThumbSize() {
            return new Dimension(THUMB, THUMB);
        }

        @Override
        public Dimension getPreferredHorizontalSize() {
            return UiScale.dim(100, 24);
        }

        @Override
        public Dimension getMinimumHorizontalSize() {
            return UiScale.dim(40, 24);
        }

        @Override
        public void paintTrack(Graphics g) {
            Graphics2D g2 = smooth(g);
            int y = trackRect.y + trackRect.height / 2 - TRACK_THICKNESS / 2;
            g2.setColor(new Color(0x3a3d43));
            g2.fillRoundRect(trackRect.x, y, trackRect.width, TRACK_THICKNESS, TRACK_THICKNESS, TRACK_THICKNESS);
            if (slider.isEnabled()) {
                g2.setColor(Theme.ACCENT);
                g2.fillRoundRect(trackRect.x, y, thumbRect.x + THUMB / 2 - trackRect.x, TRACK_THICKNESS, TRACK_THICKNESS, TRACK_THICKNESS);
            }
            g2.dispose();
        }

        @Override
        public void paintThumb(Graphics g) {
            Graphics2D g2 = smooth(g);
            g2.setColor(slider.isEnabled() ? new Color(0xe8eaed) : new Color(0x70747b));
            g2.fillOval(thumbRect.x, thumbRect.y + (thumbRect.height - THUMB) / 2, THUMB, THUMB);
            g2.dispose();
        }

        @Override
        public void paintFocus(Graphics g) {
        }
    }

    public static final class Progress extends BasicProgressBarUI {
        public static ComponentUI createUI(JComponent c) {
            return new Progress();
        }

        @Override
        public Dimension getPreferredSize(JComponent c) {
            return UiScale.dim(200, 14);
        }

        @Override
        protected void paintDeterminate(Graphics g, JComponent c) {
            JProgressBar bar = (JProgressBar) c;
            Graphics2D g2 = smooth(g);
            paintTrack(g2, c);
            int w = (int) (c.getWidth() * bar.getPercentComplete());
            if (w > 0) {
                g2.setColor(Theme.ACCENT);
                g2.fillRoundRect(0, 0, Math.max(w, c.getHeight()), c.getHeight(), c.getHeight(), c.getHeight());
            }
            g2.dispose();
            if (bar.isStringPainted()) {
                paintLabel(g, c, bar.getString());
            }
        }

        @Override
        protected void paintIndeterminate(Graphics g, JComponent c) {
            Graphics2D g2 = smooth(g);
            paintTrack(g2, c);
            Rectangle box = getBox(null);
            if (box != null) {
                g2.setColor(Theme.ACCENT);
                g2.fillRoundRect(box.x, 0, box.width, c.getHeight(), c.getHeight(), c.getHeight());
            }
            g2.dispose();
        }

        private static void paintTrack(Graphics2D g2, JComponent c) {
            g2.setColor(new Color(0x3a3d43));
            g2.fillRoundRect(0, 0, c.getWidth(), c.getHeight(), c.getHeight(), c.getHeight());
        }

        private static void paintLabel(Graphics g, JComponent c, String text) {
            if (text == null || text.isEmpty()) {
                return;
            }
            Graphics2D g2 = smooth(g);
            g2.setFont(c.getFont().deriveFont(UiScale.scale(10.5f)));
            int tw = g2.getFontMetrics().stringWidth(text);
            g2.setColor(Color.WHITE);
            g2.drawString(text, (c.getWidth() - tw) / 2, (c.getHeight() + g2.getFontMetrics().getAscent() - 2) / 2);
            g2.dispose();
        }
    }
}
