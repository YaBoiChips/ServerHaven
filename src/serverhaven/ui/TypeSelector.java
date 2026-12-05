package serverhaven.ui;

import serverhaven.core.ServerType;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Consumer;

/** A grid of toggle buttons, one per {@link ServerType}, of which exactly one is selected. */
final class TypeSelector extends JPanel {
    private static final long serialVersionUID = 1L;

    private final transient Map<ServerType, Choice> choices = new EnumMap<>(ServerType.class);
    private ServerType selected = ServerType.VANILLA;
    private final transient Consumer<ServerType> changed;

    TypeSelector(Consumer<ServerType> onChange) {
        super(new GridLayout(2, 3, UiScale.scale(8), UiScale.scale(8)));
        this.changed = onChange;
        setOpaque(false);
        ButtonGroup group = new ButtonGroup();
        for (ServerType type : ServerType.values()) {
            Choice choice = new Choice(type);
            group.add(choice);
            choices.put(type, choice);
            add(choice);
            choice.addActionListener(e -> {
                if (selected != type) {
                    selected = type;
                    onChange.accept(type);
                }
            });
        }
        choices.get(selected).setSelected(true);
    }

    ServerType selected() {
        return selected;
    }

    /** Chooses a type from code, with the same effect as clicking it. */
    void select(ServerType type) {
        choices.get(type).setSelected(true);
        if (selected != type) {
            selected = type;
            changed.accept(type);
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        choices.values().forEach(c -> c.setEnabled(enabled));
    }

    /** One flat rounded toggle: filled with the accent colour when it is the chosen one. */
    private static final class Choice extends JToggleButton {
        private static final long serialVersionUID = 1L;

        Choice(ServerType type) {
            super(type.displayName());
            setToolTipText(type.description());
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(UiScale.scale(7), UiScale.scale(10), UiScale.scale(7), UiScale.scale(10)));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth();
            int h = getHeight();
            boolean on = isSelected();
            boolean hover = isEnabled() && getModel().isRollover();

            Color fill;
            Color edge;
            if (on) {
                fill = isEnabled() ? Theme.ACCENT_DARK : new Color(0x1d4568);
                edge = isEnabled() ? Theme.ACCENT : new Color(0x2a6aa0);
            } else {
                fill = hover ? new Color(0x262c35) : Theme.FIELD;
                edge = hover ? new Color(0x4a525e) : Theme.BORDER;
            }
            int radius = UiScale.scale(8);
            g2.setColor(fill);
            g2.fillRoundRect(0, 0, w, h, radius, radius);
            g2.setColor(edge);
            g2.drawRoundRect(0, 0, w - 1, h - 1, radius, radius);
            if (isFocusOwner()) {
                float dash = UiScale.scale(2f);
                g2.setStroke(new BasicStroke(UiScale.scale(1f), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                        UiScale.scale(10f), new float[] {dash, dash}, 0f));
                g2.setColor(new Color(255, 255, 255, 120));
                int inset = UiScale.scale(3);
                int focusRadius = UiScale.scale(5);
                g2.drawRoundRect(inset, inset, w - inset * 2 - 1, h - inset * 2 - 1, focusRadius, focusRadius);
            }
            g2.dispose();

            setForeground(on ? Color.WHITE : isEnabled() ? Theme.TEXT : Theme.MUTED);
            super.paintComponent(g);
        }
    }
}
