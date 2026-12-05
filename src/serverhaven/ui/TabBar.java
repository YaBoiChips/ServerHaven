package serverhaven.ui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JPanel;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** A flat row of tabs with an underline on the selected one. */
final class TabBar extends JPanel {
    private final List<Tab> tabs = new ArrayList<>();
    private final IntConsumer onSelect;
    private int selected = -1;

    TabBar(IntConsumer onSelect, String... names) {
        super(new FlowLayout(FlowLayout.LEFT, UiScale.scale(6), 0));
        this.onSelect = onSelect;
        setOpaque(false);
        for (int i = 0; i < names.length; i++) {
            Tab tab = new Tab(names[i]);
            int index = i;
            tab.addActionListener(e -> select(index));
            tabs.add(tab);
            add(tab);
        }
    }

    int selectedIndex() {
        return selected;
    }

    void select(int index) {
        if (index == selected) {
            return;
        }
        selected = index;
        for (int i = 0; i < tabs.size(); i++) {
            tabs.get(i).setSelectedLook(i == index);
        }
        onSelect.accept(index);
    }

    private static final class Tab extends JButton {
        private static final long serialVersionUID = 1L;
        private boolean active;

        Tab(String text) {
            super(text);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(UiScale.scale(8), UiScale.scale(14), UiScale.scale(10), UiScale.scale(14)));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setSelectedLook(false);
        }

        void setSelectedLook(boolean active) {
            this.active = active;
            setForeground(active ? Theme.TEXT : Theme.MUTED);
            setFont(getFont().deriveFont(active ? Font.BOLD : Font.PLAIN, UiScale.scale(14f)));
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            int inset = UiScale.scale(8);
            int thickness = UiScale.scale(3);
            if (active) {
                g2.setColor(Theme.ACCENT);
                g2.fillRect(inset, getHeight() - thickness, getWidth() - inset * 2, thickness);
            } else if (getModel().isRollover()) {
                g2.setColor(new Color(0x4a4d54));
                g2.fillRect(inset, getHeight() - thickness, getWidth() - inset * 2, thickness);
            }
            g2.dispose();
        }
    }
}
