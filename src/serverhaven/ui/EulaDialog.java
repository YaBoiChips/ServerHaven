package serverhaven.ui;

import serverhaven.core.Eula;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dialog;
import java.awt.FlowLayout;
import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.URI;

/** The pop-up that asks the user to accept the Minecraft EULA. */
public final class EulaDialog {
    private EulaDialog() {}

    /** Shows the dialog and blocks until it is answered. */
    public static boolean ask(Component parent) {
        return ask(parent, null);
    }

    /** Shows the dialog for the server called {@code serverName} (so it is clear which of several it is about). */
    public static boolean ask(Component parent, String serverName) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        JDialog dialog = new JDialog(owner, "Minecraft EULA", Dialog.ModalityType.APPLICATION_MODAL);
        boolean[] accepted = {false};

        String whose = serverName == null ? "this server's eula.txt" : "the eula.txt of <b>" + escape(serverName) + "</b>";
        JLabel title = Theme.heading("Accept the Minecraft EULA", 17);
        JLabel body = new JLabel("<html><body style='width: " + UiScale.scale(380) + "px'>Mojang requires everyone who runs a Minecraft server "
                + "to agree to the Minecraft End User License Agreement. The server won't start until you do.<br><br>"
                + "Accepting writes <b>eula=true</b> into " + whose + ".</body></html>");
        body.setForeground(Theme.TEXT);

        ThemedButton read = new ThemedButton("Read the EULA  (" + Eula.URL.replace("https://", "") + ")", ThemedButton.Kind.DEFAULT);
        read.addActionListener(e -> openInBrowser(Eula.URL, dialog));

        JCheckBox agree = new JCheckBox("I have read and agree to the Minecraft EULA");
        ThemedButton accept = new ThemedButton("Accept and continue", ThemedButton.Kind.PRIMARY);
        ThemedButton decline = new ThemedButton("Decline", ThemedButton.Kind.DEFAULT);
        accept.setEnabled(false);
        agree.addActionListener(e -> accept.setEnabled(agree.isSelected()));
        accept.addActionListener(e -> {
            accepted[0] = true;
            dialog.dispose();
        });
        decline.addActionListener(e -> dialog.dispose());

        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new javax.swing.BoxLayout(top, javax.swing.BoxLayout.Y_AXIS));
        for (JLabel l : new JLabel[] {title, body}) {
            l.setAlignmentX(Component.LEFT_ALIGNMENT);
            top.add(l);
            top.add(Box.createVerticalStrut(UiScale.scale(12)));
        }
        read.setAlignmentX(Component.LEFT_ALIGNMENT);
        agree.setAlignmentX(Component.LEFT_ALIGNMENT);
        top.add(read);
        top.add(Box.createVerticalStrut(UiScale.scale(14)));
        top.add(agree);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        buttons.setOpaque(false);
        buttons.add(decline);
        buttons.add(accept);

        JPanel root = new JPanel(new BorderLayout(0, UiScale.scale(18)));
        root.setBackground(Theme.CARD);
        root.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(22), UiScale.scale(24), UiScale.scale(18), UiScale.scale(24)));
        root.add(top, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent e) {
                agree.requestFocusInWindow();
            }
        });
        dialog.pack();
        dialog.setResizable(false);
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return accepted[0];
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static void openInBrowser(String url, Component parent) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return;
            }
        } catch (Exception ignored) { }
        javax.swing.JOptionPane.showMessageDialog(parent, "Open this address in your browser:\n" + url);
    }
}
