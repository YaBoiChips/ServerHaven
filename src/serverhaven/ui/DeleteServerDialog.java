package serverhaven.ui;

import serverhaven.core.ServerInstance;
import serverhaven.core.ServerManager;
import serverhaven.core.Worlds;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Deleting a server for good. */
final class DeleteServerDialog {
    private static final int WIDTH = UiScale.scale(410);

    private DeleteServerDialog() {}

    /** Asks, then deletes. */
    static boolean run(Component parent, ServerInstance server, ServerManager manager) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        String problem = manager.deleteProblem(server);
        if (problem != null) {
            JOptionPane.showMessageDialog(owner, problem, "Can't delete the server", JOptionPane.WARNING_MESSAGE);
            return false;
        }
        Choice choice = ask(owner, server, manager);
        if (choice == null) {
            return false;
        }
        return delete(owner, server, manager, choice.archiveDir());
    }

    /** What the user agreed to: delete, and keep the world in {@code archiveDir} (null: don't keep it). */
    private record Choice(Path archiveDir) {}

    private static Choice ask(Window owner, ServerInstance server, ServerManager manager) {
        String name = server.name();
        Path serverDir = server.profile().dir().toAbsolutePath().normalize();
        List<String> worlds = manager.worldsOf(server);
        Path[] saveIn = {manager.defaultArchiveDir()};
        Choice[] result = {null};

        JDialog dialog = new JDialog(owner, "Delete server", Dialog.ModalityType.APPLICATION_MODAL);

        JLabel title = Theme.heading("Delete \"" + name + "\"?", 17);
        JLabel body = text("This permanently deletes the server's folder and everything in it: the server itself, its "
                + "settings, plugins or mods, and <b>every world</b>. It can't be undone.", Theme.TEXT, 13f);
        JLabel where = text(breakable(serverDir.toString()), Theme.MUTED, 12f);

        JCheckBox keep = new JCheckBox("Zip the world first and keep the zip");
        keep.setOpaque(false);
        JLabel keepNote = text(worlds.isEmpty()
                ? "This server has no world yet, so there is nothing to keep."
                : escape(String.join(", ", worlds)) + "  -  measuring...", Theme.MUTED, 12f);
        JTextField saveTo = new JTextField(saveIn[0].toString(), 28);
        saveTo.setEditable(false);
        saveTo.setCaretPosition(0);
        saveTo.setToolTipText(saveIn[0].toString());
        ThemedButton change = new ThemedButton("Change...", ThemedButton.Kind.DEFAULT);
        change.setToolTipText("Choose where the zip is saved");
        JPanel saveRow = new JPanel(new BorderLayout(UiScale.scale(8), 0));
        saveRow.setOpaque(false);
        saveRow.add(new JLabel("Save it in:"), BorderLayout.WEST);
        saveRow.add(saveTo, BorderLayout.CENTER);
        saveRow.add(change, BorderLayout.EAST);

        Runnable syncKeep = () -> {
            boolean on = keep.isSelected();
            saveTo.setEnabled(on);
            change.setEnabled(on);
        };
        keep.setEnabled(!worlds.isEmpty());
        keep.setSelected(!worlds.isEmpty());
        keep.addActionListener(e -> syncKeep.run());
        syncKeep.run();
        change.addActionListener(e -> {
            Path picked = chooseFolder(dialog, saveIn[0], serverDir);
            if (picked != null) {
                saveIn[0] = picked;
                saveTo.setText(picked.toString());
                saveTo.setToolTipText(picked.toString());
                saveTo.setCaretPosition(0);
            }
        });
        if (!worlds.isEmpty()) {
            Thread measure = new Thread(() -> {
                long bytes = Worlds.size(serverDir, worlds);
                SwingUtilities.invokeLater(() -> keepNote.setText("<html><body style='width: " + WIDTH + "px'>"
                        + escape(String.join(", ", worlds)) + "  -  about " + formatSize(bytes)
                        + (bytes > 200L * 1024 * 1024 ? ". A world this big takes a while to zip." : "") + "</body></html>"));
            }, "measure-world");
            measure.setDaemon(true);
            measure.start();
        }

        JLabel prompt = new JLabel("<html>Type <b>" + escape(name) + "</b> to confirm:</html>");
        prompt.setForeground(Theme.TEXT);
        JTextField typed = new JTextField();
        ThemedButton delete = new ThemedButton("Delete server", ThemedButton.Kind.DANGER);
        ThemedButton cancel = new ThemedButton("Cancel", ThemedButton.Kind.DEFAULT);
        delete.setEnabled(false);
        typed.getDocument().addDocumentListener(new SimpleDocumentListener(
                () -> delete.setEnabled(typed.getText().strip().equals(name))));
        Runnable confirm = () -> {
            if (delete.isEnabled()) {
                result[0] = new Choice(keep.isSelected() && !worlds.isEmpty() ? saveIn[0] : null);
                dialog.dispose();
            }
        };
        delete.addActionListener(e -> confirm.run());
        typed.addActionListener(e -> confirm.run());
        cancel.addActionListener(e -> dialog.dispose());

        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        addRow(top, title, UiScale.scale(10));
        addRow(top, body, UiScale.scale(4));
        addRow(top, where, UiScale.scale(16));
        addRow(top, keep, UiScale.scale(2));
        addRow(top, keepNote, UiScale.scale(8));
        addRow(top, saveRow, UiScale.scale(18));
        addRow(top, prompt, UiScale.scale(6));
        addRow(top, typed, 0);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        buttons.setOpaque(false);
        buttons.add(cancel);
        buttons.add(delete);

        JPanel root = new JPanel(new BorderLayout(0, UiScale.scale(18)));
        root.setBackground(Theme.CARD);
        root.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(22), UiScale.scale(24), UiScale.scale(18), UiScale.scale(24)));
        root.add(top, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent e) {
                typed.requestFocusInWindow();
            }
        });
        dialog.pack();
        dialog.setResizable(false);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return result[0];
    }

    /** A folder to save the zip in. */
    private static Path chooseFolder(Component parent, Path current, Path serverDir) {
        Path start = current;
        while (start != null && !Files.isDirectory(start)) {
            start = start.getParent();
        }
        JFileChooser chooser = new JFileChooser(start == null ? null : start.toFile());
        chooser.setDialogTitle("Choose where to save the zipped world");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(parent) != JFileChooser.APPROVE_OPTION) {
            return null;
        }
        Path picked = chooser.getSelectedFile().toPath().toAbsolutePath().normalize();
        if (picked.startsWith(serverDir)) {
            JOptionPane.showMessageDialog(parent, "That folder is inside the server's own folder, which is being deleted.\n"
                    + "Choose a folder somewhere else.", "Pick another folder", JOptionPane.WARNING_MESSAGE);
            return null;
        }
        return picked;
    }

    private static boolean delete(Window owner, ServerInstance server, ServerManager manager, Path archiveDir) {
        boolean zipping = archiveDir != null;
        JLabel message = new JLabel(zipping ? "Zipping the world..." : "Deleting the server's files...");
        message.setForeground(Theme.TEXT);
        JProgressBar bar = new JProgressBar(0, 1000);
        bar.setIndeterminate(true);
        ThemedButton cancel = new ThemedButton("Cancel", ThemedButton.Kind.DEFAULT);
        cancel.setEnabled(zipping);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        buttons.setOpaque(false);
        buttons.add(cancel);

        JPanel root = new JPanel(new BorderLayout(0, UiScale.scale(12)));
        root.setBackground(Theme.CARD);
        root.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(20), UiScale.scale(24), UiScale.scale(16), UiScale.scale(24)));
        root.add(message, BorderLayout.NORTH);
        root.add(bar, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);

        JDialog busy = new JDialog(owner, "Deleting \"" + server.name() + "\"", Dialog.ModalityType.APPLICATION_MODAL);
        busy.setContentPane(root);
        busy.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        busy.setResizable(false);
        root.setPreferredSize(new java.awt.Dimension(UiScale.scale(380), root.getPreferredSize().height));
        busy.pack();
        busy.setLocationRelativeTo(owner);

        Path[] zip = {null};
        Exception[] failure = {null};
        Thread worker = new Thread(() -> {
            try {
                zip[0] = manager.delete(server, archiveDir, (text, fraction) -> SwingUtilities.invokeLater(() -> {
                    message.setText(text);
                    bar.setIndeterminate(fraction < 0);
                    if (fraction >= 0) {
                        bar.setValue((int) (fraction * 1000));
                    }
                    cancel.setEnabled(text.startsWith("Zipping"));
                }));
            } catch (Exception e) {
                failure[0] = e;
            }
            SwingUtilities.invokeLater(busy::dispose);
        }, "delete-server");
        worker.setDaemon(true);
        cancel.addActionListener(e -> {
            cancel.setEnabled(false);
            message.setText("Cancelling...");
            worker.interrupt();
        });
        busy.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (cancel.isEnabled()) {
                    cancel.doClick();
                }
            }
        });
        worker.start();
        busy.setVisible(true);

        if (failure[0] instanceof InterruptedIOException) {
            JOptionPane.showMessageDialog(owner, "Cancelled. \"" + server.name() + "\" has not been deleted.",
                    "Delete cancelled", JOptionPane.INFORMATION_MESSAGE);
            return false;
        }
        if (failure[0] != null) {
            JOptionPane.showMessageDialog(owner, failure[0].getMessage(), "Couldn't delete the server", JOptionPane.ERROR_MESSAGE);
            return false;
        }
        if (zip[0] != null) {
            Object[] options = {"OK", "Show the zip"};
            int answer = JOptionPane.showOptionDialog(owner,
                    "\"" + server.name() + "\" has been deleted.\n\nIts world is saved in:\n" + zip[0],
                    "Server deleted", JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE, null, options, options[0]);
            if (answer == 1) {
                Folders.open(owner, zip[0].getParent(), false);
            }
        }
        return true;
    }

    private static void addRow(JPanel panel, Component c, int gapAfter) {
        ((JComponent) c).setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(c);
        if (gapAfter > 0) {
            panel.add(Box.createVerticalStrut(gapAfter));
        }
    }

    /** {@code size} is the point size at the design baseline - it is scaled here. */
    private static JLabel text(String html, java.awt.Color color, float size) {
        JLabel l = new JLabel("<html><body style='width: " + WIDTH + "px'>" + html + "</body></html>");
        l.setForeground(color);
        l.setFont(l.getFont().deriveFont(UiScale.scale(size)));
        return l;
    }

    /** A path as HTML that may wrap after each separator. */
    private static String breakable(String path) {
        return escape(path).replace("\\", "\\​").replace("/", "/​");
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static String formatSize(long bytes) {
        double mb = bytes / (1024.0 * 1024.0);
        return mb >= 1024 ? String.format("%.1f GB", mb / 1024.0) : String.format("%.0f MB", Math.max(mb, 1));
    }
}
