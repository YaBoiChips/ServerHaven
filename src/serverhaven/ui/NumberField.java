package serverhaven.ui;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import javax.swing.text.PlainDocument;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;

/** A whole-number input with minus and plus buttons, clamped to a range. */
final class NumberField extends JPanel {
    private final JTextField field = new JTextField(5);
    private final int min;
    private final int max;
    private int value;

    NumberField(int min, int max, int initial) {
        super(new BorderLayout(UiScale.scale(6), 0));
        this.min = min;
        this.max = max;
        setOpaque(false);

        field.setHorizontalAlignment(SwingConstants.CENTER);
        field.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BORDER),
                BorderFactory.createEmptyBorder(UiScale.scale(4), UiScale.scale(6), UiScale.scale(4), UiScale.scale(6))));
        ((PlainDocument) field.getDocument()).setDocumentFilter(new DigitsOnly());
        field.addActionListener(e -> commit());
        field.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                commit();
            }
        });

        ThemedButton minus = step("-", -1);
        ThemedButton plus = step("+", 1);
        add(minus, BorderLayout.WEST);
        add(field, BorderLayout.CENTER);
        add(plus, BorderLayout.EAST);
        setValue(initial);
    }

    int getValue() {
        commit();
        return value;
    }

    void setValue(int v) {
        value = Math.max(min, Math.min(max, v));
        field.setText(Integer.toString(value));
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        for (java.awt.Component c : getComponents()) {
            c.setEnabled(enabled);
        }
    }

    @Override
    public Dimension getMaximumSize() {
        return new Dimension(UiScale.scale(150), super.getMaximumSize().height);
    }

    private ThemedButton step(String label, int delta) {
        ThemedButton b = new ThemedButton(label, ThemedButton.Kind.DEFAULT);
        b.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(4), UiScale.scale(12), UiScale.scale(4), UiScale.scale(12)));
        b.addActionListener(e -> {
            commit();
            setValue(value + delta);
        });
        return b;
    }

    private void commit() {
        String text = field.getText().strip();
        setValue(text.isEmpty() ? value : parse(text));
    }

    private int parse(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return value;
        }
    }

    /** Lets only digits (and at most nine of them) into the box. */
    private static final class DigitsOnly extends DocumentFilter {
        @Override
        public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs) throws BadLocationException {
            String insert = text == null ? "" : text.replaceAll("\\D", "");
            int resulting = fb.getDocument().getLength() - length + insert.length();
            if (resulting <= 9 && (insert.length() == (text == null ? 0 : text.length()))) {
                super.replace(fb, offset, length, insert, attrs);
            }
        }

        @Override
        public void insertString(FilterBypass fb, int offset, String text, AttributeSet attr) throws BadLocationException {
            replace(fb, offset, 0, text, attr);
        }
    }
}
