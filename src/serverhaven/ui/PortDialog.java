package serverhaven.ui;

import javax.swing.JOptionPane;
import java.awt.Component;

/** The warning shown before starting a server whose port is already taken. */
final class PortDialog {
    private PortDialog() {}

    /** Explains the clash and asks whether to start the server anyway. */
    static boolean confirmStart(Component parent, String serverName, String problem) {
        Object[] options = {"Start anyway", "Cancel"};
        int answer = JOptionPane.showOptionDialog(parent,
                problem + "\n\nOnly one program can use a port at a time, so \"" + serverName
                        + "\" will most likely fail to start.\nGive it a different port in its Settings, or stop the other one first.",
                "Port already in use", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[1]);
        return answer == 0;
    }
}
