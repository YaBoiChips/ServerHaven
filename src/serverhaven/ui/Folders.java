package serverhaven.ui;

import javax.swing.JOptionPane;
import java.awt.Component;
import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Opens folders in the system's file manager. */
final class Folders {
    private Folders() {}

    /** Shows {@code dir} in Explorer / Finder / the desktop's file manager. */
    static void open(Component parent, Path dir, boolean create) {
        try {
            if (create) {
                Files.createDirectories(dir);
            }
            if (!Files.isDirectory(dir)) {
                JOptionPane.showMessageDialog(parent, "This folder doesn't exist (yet):\n" + dir,
                        "Open folder", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(dir.toFile());
                return;
            }
        } catch (IOException | RuntimeException ignored) { }
        JOptionPane.showMessageDialog(parent, "The folder is here:\n" + dir, "Open folder",
                JOptionPane.INFORMATION_MESSAGE);
    }
}
