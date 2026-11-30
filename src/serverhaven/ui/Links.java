package serverhaven.ui;

import javax.swing.JOptionPane;
import java.awt.Component;
import java.awt.Desktop;
import java.net.URI;

/** Opens a web page in the user's browser. */
final class Links {
    /** Test hook: when set, pages are handed to this instead of the browser. */
    static volatile java.util.function.Consumer<String> opener;

    private Links() {}

    static void open(Component owner, String url) {
        java.util.function.Consumer<String> o = opener;
        if (o != null) {
            o.accept(url);
            return;
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                return;
            }
        } catch (Exception ignored) { }
        JOptionPane.showMessageDialog(owner, "Open this address in your browser:\n" + url, "Open page", JOptionPane.INFORMATION_MESSAGE);
    }
}
