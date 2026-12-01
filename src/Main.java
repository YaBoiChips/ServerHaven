import serverhaven.core.ServerManager;
import serverhaven.ui.MainFrame;
import serverhaven.ui.Theme;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/** ServerHaven: build, run and manage Minecraft servers from one window. */
public class Main {
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                Theme.install();
                ServerManager manager = new ServerManager();

                Runtime.getRuntime().addShutdownHook(new Thread(() -> manager.stopAll(20_000), "stop-servers"));

                MainFrame frame = new MainFrame(manager);
                frame.setVisible(true);
                frame.startUpdateCheck();
            } catch (RuntimeException e) {
                e.printStackTrace();
                JOptionPane.showMessageDialog(null, "Server Haven couldn't start:\n" + e, "Startup error", JOptionPane.ERROR_MESSAGE);
                System.exit(1);
            }
        });
    }
}
