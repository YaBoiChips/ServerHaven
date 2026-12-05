package serverhaven.ui;

import serverhaven.core.ModInstaller;
import serverhaven.core.StartingMods;

import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.Map;

/**
 * Asked just before a new server's first start when some of its mods aren't there: start it as it is, or wait. Waiting
 * is the default, because the world is made on that first start and a missing mod can't add to it afterwards.
 */
final class MissingModsDialog {
    private static final int SHOWN = 8;

    private MissingModsDialog() {}

    static boolean startAnyway(Component owner, String serverName, StartingMods.Report report) {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.add(line("<b>" + escape(serverName) + "</b> is built, but "
                + (report.missing() == 1 ? "something you asked for isn't in it." : report.missing() + " things you asked for aren't in it.")));

        int shown = 0;
        for (Map.Entry<String, String> e : report.failed().entrySet()) {
            if (shown++ == SHOWN) {
                box.add(line("...and " + (report.failed().size() - SHOWN) + " more. The console lists them all."));
                break;
            }
            box.add(line(escape(e.getKey()) + ": " + escape(e.getValue())));
        }
        if (!report.manual().isEmpty()) {
            box.add(line("<br>These have to be downloaded from their pages, because their authors don't let other apps do it. "
                    + "Put them in the server's mods folder:"));
            shown = 0;
            for (ModInstaller.Manual m : report.manual()) {
                if (shown++ == SHOWN) {
                    box.add(line("...and " + (report.manual().size() - SHOWN) + " more. The console lists them all."));
                    break;
                }
                JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 2));
                row.setAlignmentX(Component.LEFT_ALIGNMENT);
                JLabel title = new JLabel(m.title() + "   ");
                row.add(title);
                if (m.page() != null && !m.page().isBlank()) {
                    ThemedButton open = new ThemedButton("Open page", ThemedButton.Kind.DEFAULT);
                    open.addActionListener(e -> Links.open(owner, m.page()));
                    row.add(open);
                }
                box.add(row);
            }
        }
        box.add(line("<br>The world is made on the first start. If a missing mod adds things to the world, add it before starting."));

        Object[] answers = {"Don't start yet", "Start anyway"};
        int answer = JOptionPane.showOptionDialog(owner, box, "Some mods are missing", JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE, null, answers, answers[0]);
        return answer == 1;
    }

    private static JLabel line(String html) {
        // A table's width is taken as it is; a width on the body comes out wider on a scaled screen. So it has to be
        // scaled here by hand to stay a sensible size on a high-resolution screen.
        JLabel l = new JLabel("<html><table width='" + UiScale.scale(400) + "' cellpadding='0' cellspacing='0' border='0'><tr><td>" + html
                + "</td></tr></table></html>");
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
