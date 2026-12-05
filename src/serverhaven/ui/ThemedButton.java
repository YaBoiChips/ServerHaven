package serverhaven.ui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** A flat rounded button. */
public final class ThemedButton extends JButton {
    public enum Kind { PRIMARY, DEFAULT, DANGER }

    private final Kind kind;

    public ThemedButton(String text, Kind kind) {
        super(text);
        this.kind = kind;
        setContentAreaFilled(false);
        setBorderPainted(false);
        setFocusPainted(false);
        setOpaque(false);
        setForeground(Color.WHITE);
        setBorder(BorderFactory.createEmptyBorder(UiScale.scale(7), UiScale.scale(16), UiScale.scale(7), UiScale.scale(16)));
        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setForeground(enabled ? Color.WHITE : new Color(0x7d8189));
        setCursor(Cursor.getPredefinedCursor(enabled ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Color base = switch (kind) {
            case PRIMARY -> Theme.ACCENT_DARK;
            case DANGER -> new Color(0x8f3a3a);
            case DEFAULT -> new Color(0x383d46);
        };
        Color fill;
        if (!isEnabled()) {
            fill = new Color(0x2b2f36);
        } else if (getModel().isPressed()) {
            fill = base.darker();
        } else if (getModel().isRollover()) {
            fill = kind == Kind.PRIMARY ? new Color(0x1488d8) : base.brighter();
        } else {
            fill = base;
        }
        g2.setColor(fill);
        int radius = UiScale.scale(8);
        g2.fillRoundRect(0, 0, getWidth(), getHeight(), radius, radius);
        g2.dispose();
        super.paintComponent(g);
    }
}
