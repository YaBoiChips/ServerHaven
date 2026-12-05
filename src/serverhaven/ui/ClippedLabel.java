package serverhaven.ui;

import javax.swing.JLabel;
import java.awt.Dimension;

/** A label whose text never pushes its container wider. */
final class ClippedLabel extends JLabel {
    private static final long serialVersionUID = 1L;
    private static final int MAX_PREFERRED_WIDTH = UiScale.scale(160);

    ClippedLabel(String text) {
        super(text);
    }

    @Override
    public void setText(String text) {
        super.setText(text);
        setToolTipText(text == null || text.isBlank() ? null : text);
    }

    @Override
    public Dimension getPreferredSize() {
        Dimension d = super.getPreferredSize();
        return new Dimension(Math.min(d.width, MAX_PREFERRED_WIDTH), d.height);
    }

    @Override
    public Dimension getMinimumSize() {
        return new Dimension(0, super.getPreferredSize().height);
    }
}
