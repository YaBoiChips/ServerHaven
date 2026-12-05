package serverhaven.ui;

import serverhaven.core.ServerManager;

import javax.swing.BorderFactory;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.InterruptedIOException;

/** A small window with a progress bar and a Cancel button that stays up while a job runs on another thread. */
final class BusyDialog {
    interface Job<T> {
        T run(ServerManager.Progress progress) throws Exception;
    }

    /** What a job gave back: a value, or why it didn't. */
    record Outcome<T>(T value, Exception failure) {
        boolean cancelled() {
            return failure instanceof InterruptedIOException || failure instanceof InterruptedException;
        }

        boolean ok() {
            return failure == null;
        }
    }

    private BusyDialog() {}

    /** Runs {@code job} on a background thread behind a modal dialog, and returns once it has finished or been cancelled. */
    static <T> Outcome<T> run(Component owner, String title, String first, boolean cancellable, Job<T> job) {
        JLabel message = new JLabel(first);
        message.setForeground(Theme.TEXT);
        JProgressBar bar = new JProgressBar(0, 1000);
        bar.setIndeterminate(true);
        ThemedButton cancel = new ThemedButton("Cancel", ThemedButton.Kind.DEFAULT);
        cancel.setEnabled(cancellable);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        buttons.setOpaque(false);
        buttons.add(cancel);

        JPanel root = new JPanel(new BorderLayout(0, UiScale.scale(12)));
        root.setBackground(Theme.CARD);
        root.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(20), UiScale.scale(24), UiScale.scale(16), UiScale.scale(24)));
        root.add(message, BorderLayout.NORTH);
        root.add(bar, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);

        java.awt.Window window = owner == null ? null : SwingUtilities.getWindowAncestor(owner);
        JDialog dialog = new JDialog(window, title, Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setContentPane(root);
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        dialog.setResizable(false);
        root.setPreferredSize(new Dimension(UiScale.scale(440), root.getPreferredSize().height));
        dialog.pack();
        dialog.setLocationRelativeTo(owner);

        Object[] value = {null};
        Exception[] failure = {null};
        Thread worker = new Thread(() -> {
            try {
                @SuppressWarnings("unchecked") T v = (T) job.run((text, fraction) -> SwingUtilities.invokeLater(() -> {
                    message.setText(text);
                    bar.setIndeterminate(fraction < 0);
                    if (fraction >= 0) {
                        bar.setValue((int) (fraction * 1000));
                    }
                }));
                value[0] = v;
            } catch (Exception e) {
                failure[0] = e;
            }
            SwingUtilities.invokeLater(dialog::dispose);
        }, "busy-" + title);
        worker.setDaemon(true);
        cancel.addActionListener(e -> {
            cancel.setEnabled(false);
            message.setText("Cancelling...");
            worker.interrupt();
        });
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (cancel.isEnabled()) {
                    cancel.doClick();
                }
            }
        });
        worker.start();
        dialog.setVisible(true);
        @SuppressWarnings("unchecked") T result = (T) value[0];
        return new Outcome<>(result, failure[0]);
    }
}
