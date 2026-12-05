package serverhaven.ui;

import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JViewport;
import javax.swing.Scrollable;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Rectangle;

/** A two-column "label : field" layout with an optional hint line under each field. */
public final class Form extends JPanel implements Scrollable {
    private static final long serialVersionUID = 1L;
    private static final int LABEL_WIDTH = UiScale.scale(130);
    private static final int ROW_GAP = UiScale.scale(16);
    private static final int CHECK_GAP = UiScale.scale(10);

    private final GridBagConstraints gc = new GridBagConstraints();
    private int row;
    private boolean previousWasCheck;

    public Form() {
        super(new GridBagLayout());
        setOpaque(false);
    }

    /** A row that was added, for changing its label or hint later or hiding it. */
    public static final class Row {
        private final JLabel label;
        private final JComponent box;
        private final JLabel hint;

        private Row(JLabel label, JComponent box, JLabel hint) {
            this.label = label;
            this.box = box;
            this.hint = hint;
        }

        public void setLabel(String text) {
            label.setText(text);
        }

        /** Replaces the hint under the field. */
        public void setHint(String text) {
            setHint(text, false);
        }

        /** Same, shown in the warning colour when {@code warning} is true. */
        public void setHint(String text, boolean warning) {
            if (hint != null) {
                hint.setForeground(warning ? Theme.WARN : Theme.MUTED);
                hint.setText(text);
            }
        }

        /** Shows or hides the row. */
        public void setVisible(boolean visible) {
            label.setVisible(visible);
            box.setVisible(visible);
            box.getParent().revalidate();
            box.getParent().repaint();
        }
    }

    public Row row(String label, JComponent field, String hint) {
        int top = row == 0 ? 0 : ROW_GAP;
        previousWasCheck = false;

        JLabel l = new JLabel(label);
        l.setForeground(Theme.TEXT);
        Dimension d = new Dimension(LABEL_WIDTH, l.getPreferredSize().height);
        l.setPreferredSize(d);
        l.setMinimumSize(d);
        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        gc.weighty = 0;
        gc.fill = GridBagConstraints.NONE;
        gc.anchor = GridBagConstraints.FIRST_LINE_START;
        gc.insets = new Insets(top + UiScale.scale(6), 0, 0, UiScale.scale(16));
        add(l, gc);

        JPanel box = new JPanel(new BorderLayout(0, UiScale.scale(4))) {
            private static final long serialVersionUID = 1L;

            @Override
            public Dimension getMinimumSize() {
                return new Dimension(0, getPreferredSize().height);
            }
        };
        box.setOpaque(false);
        box.add(field, BorderLayout.CENTER);
        JLabel hintLabel = null;
        if (hint != null) {
            hintLabel = Theme.hint(hint);
            box.add(hintLabel, BorderLayout.SOUTH);
        }
        gc.gridx = 1;
        gc.weightx = 1;
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.insets = new Insets(top, 0, 0, 0);
        add(box, gc);
        row++;
        return new Row(l, box, hintLabel);
    }

    /** A row that is just a check box beside its label. */
    public Row check(String label, JCheckBox box) {
        int top = row == 0 ? 0 : previousWasCheck ? CHECK_GAP : ROW_GAP;

        JLabel l = new JLabel(label);
        l.setForeground(Theme.TEXT);
        l.setToolTipText(box.getToolTipText());
        Dimension d = new Dimension(LABEL_WIDTH, l.getPreferredSize().height);
        l.setPreferredSize(d);
        l.setMinimumSize(d);
        box.setText("");
        box.setOpaque(false);
        box.getAccessibleContext().setAccessibleName(label);

        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 0;
        gc.weighty = 0;
        gc.fill = GridBagConstraints.NONE;
        gc.anchor = GridBagConstraints.LINE_START;
        gc.insets = new Insets(top, 0, 0, UiScale.scale(16));
        add(l, gc);
        gc.gridx = 1;
        gc.weightx = 1;
        gc.insets = new Insets(top, 0, 0, 0);
        add(box, gc);
        row++;
        previousWasCheck = true;
        return new Row(l, box, null);
    }

    /** Pushes everything to the top when the form is shorter than the space it has. */
    public void finish() {
        JPanel filler = new JPanel();
        filler.setOpaque(false);
        gc.gridx = 0;
        gc.gridy = row;
        gc.gridwidth = 2;
        gc.weighty = 1;
        gc.fill = GridBagConstraints.BOTH;
        add(filler, gc);
        gc.gridwidth = 1;
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
        return UiScale.scale(16);
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
        return Math.max(UiScale.scale(16), visible.height - UiScale.scale(32));
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
        return getParent() instanceof JViewport vp && vp.getHeight() > getPreferredSize().height;
    }
}
