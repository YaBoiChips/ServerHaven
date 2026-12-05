package serverhaven.ui;

import serverhaven.core.Modrinth;
import serverhaven.core.ServerProfile;
import serverhaven.core.ServerType;

import javax.swing.BorderFactory;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.GraphicsEnvironment;
import java.awt.Window;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

/** The mod finder in a window of its own, for choosing the mods of a server that is about to be created. */
final class ModPickerDialog {
    private ModPickerDialog() {}

    /**
     * Shows the finder for {@code type} on {@code mcVersion} until it is closed. {@code chosen} (by project id) is
     * changed as mods are added and removed.
     */
    static void show(java.awt.Component owner, ServerType type, String mcVersion, Map<String, Modrinth.Project> chosen) {
        Window window = owner == null ? null : SwingUtilities.getWindowAncestor(owner);
        JDialog dialog = new JDialog(window, "Add mods to the new server", Dialog.ModalityType.APPLICATION_MODAL);

        // The finder asks about a server's type and version; the folder is never read or written while only picking.
        ServerProfile planned = new ServerProfile(Path.of("new-server"), mcVersion, 1024, 8, "");
        planned.setType(type);

        JLabel summary = new ClippedLabel("");
        summary.setForeground(Theme.TEXT);
        Runnable describe = () -> summary.setText(chosen.isEmpty() ? "No mods added yet."
                : chosen.size() + (chosen.size() == 1 ? " mod added: " : " mods added: ")
                + chosen.values().stream().map(Modrinth.Project::title).collect(Collectors.joining(", ")));

        BrowsePanel browse = new BrowsePanel(planned, new BrowsePanel.Host() {
            @Override
            public boolean canInstall(boolean replacing) {
                return false;
            }

            @Override
            public String blockedReason() {
                return "";
            }

            @Override
            public void installed(String message, boolean any, boolean problem) {
            }

            @Override
            public void back() {
                dialog.dispose();
            }

            @Override
            public BrowsePanel.Picker picker() {
                return new BrowsePanel.Picker() {
                    @Override
                    public boolean chosen(String projectId) {
                        return chosen.containsKey(projectId);
                    }

                    @Override
                    public void toggle(Modrinth.Project mod) {
                        if (chosen.remove(mod.id()) == null) {
                            chosen.put(mod.id(), mod);
                        }
                        describe.run();
                    }
                };
            }
        });
        describe.run();

        JPanel root = new JPanel(new BorderLayout(0, UiScale.scale(10)));
        root.setBackground(Theme.BG);
        root.setBorder(BorderFactory.createEmptyBorder(0, UiScale.scale(14), UiScale.scale(12), UiScale.scale(14)));
        root.add(browse, BorderLayout.CENTER);
        root.add(summary, BorderLayout.SOUTH);
        dialog.setContentPane(root);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);

        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        dialog.setSize(new Dimension(Math.min(UiScale.scale(900), screen.width), Math.min(UiScale.scale(660), screen.height)));
        dialog.setLocationRelativeTo(window);
        browse.activate();
        dialog.setVisible(true);
    }
}
