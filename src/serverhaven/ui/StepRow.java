package serverhaven.ui;

import serverhaven.core.ServerSetup.Status;
import serverhaven.core.ServerSetup.Step;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Component;

/** One line in a setup's step list: icon, title and a short detail line. */
final class StepRow extends JPanel {
    private static final long serialVersionUID = 1L;

    private final Icons.StepIcon icon = new Icons.StepIcon();
    private final JLabel iconLabel = new JLabel(icon);
    private final JLabel title;
    private final JLabel detail = Theme.hint(" ");

    StepRow(Step step) {
        super(new BorderLayout(UiScale.scale(10), 0));
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(0, 0, UiScale.scale(8), 0));
        title = new JLabel(step.label());
        title.setForeground(Theme.MUTED);
        iconLabel.setVerticalAlignment(JLabel.TOP);

        JPanel text = new JPanel(new BorderLayout(0, UiScale.scale(1)));
        text.setOpaque(false);
        text.add(title, BorderLayout.NORTH);
        text.add(detail, BorderLayout.CENTER);
        add(iconLabel, BorderLayout.WEST);
        add(text, BorderLayout.CENTER);
        setAlignmentX(Component.LEFT_ALIGNMENT);
    }

    void setTitle(String text) {
        title.setText(text);
    }

    void set(Status status, String text) {
        icon.setStatus(status);
        title.setForeground(status == Status.PENDING || status == Status.SKIPPED ? Theme.MUTED : Theme.TEXT);
        detail.setForeground(status == Status.FAILED ? Theme.DANGER : Theme.MUTED);
        detail.setText(text.isBlank() ? " " : abbreviate(text));
        iconLabel.repaint();
    }

    void repaintIcon() {
        iconLabel.repaint();
    }

    private static String abbreviate(String s) {
        String oneLine = s.replace('\n', ' ');
        return oneLine.length() > 90 ? oneLine.substring(0, 87) + "..." : oneLine;
    }
}
