package serverhaven.ui;

import serverhaven.core.CrashAnalyzer;
import serverhaven.core.ModFolder;
import serverhaven.core.ServerInstance;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The window that opens when a server crashes because of a plugin or mod: which one, what is wrong with it, what to do
 * about it (the best option marked), and a button for the full log.
 */
final class CrashDialog {
    /** What the dialog can ask the server's page to do. */
    interface Actions {
        /** Opens the Find page for a plugin or mod, to look for a newer version or a missing one. */
        void find(String query);

        /** A jar was turned off. */
        void changed();
    }

    private CrashDialog() {}

    static JDialog show(Component owner, ServerInstance server, CrashAnalyzer.Analysis a, Actions actions) {
        String noun = server.profile().type().reloadsPlugins() ? "plugin" : "mod";
        CrashAnalyzer.Culprit lead = a.primary();
        String names = a.culprits().stream().map(CrashAnalyzer.Culprit::name).reduce((x, y) -> x + " and " + y).orElse(lead.name());

        JPanel body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setOpaque(false);

        JLabel title = Theme.heading("\"" + server.name() + "\" crashed", 19);
        JLabel cause = new JLabel("<html><body style='width: " + UiScale.scale(520) + "px'>The " + noun + (a.culprits().size() > 1 ? "s" : "") + " most likely to blame: <b>"
                + escape(names) + "</b></body></html>");
        cause.setForeground(Theme.TEXT);
        add(body, title, UiScale.scale(4));
        add(body, cause, UiScale.scale(12));

        for (CrashAnalyzer.Culprit c : a.culprits()) {
            JLabel l = new JLabel("<html><body style='width: " + UiScale.scale(520) + "px'><b>" + escape(c.name()) + (c.version().isEmpty() ? "" : " " + escape(c.version()))
                    + "</b><br><span style='color:#8a929e'>" + escape(c.why()) + "</span></body></html>");
            l.setForeground(Theme.TEXT);
            add(body, l, UiScale.scale(8));
        }
        add(body, Box.createVerticalStrut(UiScale.scale(4)), 0);

        JLabel what = Theme.heading("What to do", 14);
        add(body, what, UiScale.scale(6));
        JLabel advice = new JLabel("<html><body style='width: " + UiScale.scale(520) + "px'>" + escape(a.advice()) + "</body></html>");
        advice.setForeground(Theme.TEXT);
        add(body, advice, UiScale.scale(10));

        JDialog dialog = new JDialog(owner == null ? null : SwingUtilities.getWindowAncestor(owner), server.name() + " crashed");
        List<ThemedButton> optionButtons = new ArrayList<>();
        for (CrashAnalyzer.Fix fix : a.options()) {
            JPanel row = optionRow(fix, fix == a.recommended(), a, server, actions, dialog, noun, optionButtons);
            if (row != null) {
                add(body, row, UiScale.scale(6));
            }
        }

        if (!a.evidence().isEmpty()) {
            JTextArea evidence = new JTextArea(String.join("\n", a.evidence()));
            evidence.setEditable(false);
            evidence.setFont(Theme.MONO.deriveFont(UiScale.scale(11.5f)));
            evidence.setBackground(Theme.FIELD);
            evidence.setForeground(Theme.MUTED);
            evidence.setLineWrap(true);
            evidence.setWrapStyleWord(true);
            evidence.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(6), UiScale.scale(8), UiScale.scale(6), UiScale.scale(8)));
            evidence.setRows(Math.min(4, a.evidence().size() + 1));
            JScrollPane scroll = new JScrollPane(evidence);
            scroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
            scroll.setPreferredSize(UiScale.dim(540, 78));
            add(body, Box.createVerticalStrut(UiScale.scale(6)), 0);
            add(body, new JLabel("<html><span style='color:#8a929e'>What the log says</span></html>"), UiScale.scale(4));
            add(body, scroll, UiScale.scale(8));
        }

        ThemedButton log = new ThemedButton("View full log", ThemedButton.Kind.DEFAULT);
        log.setToolTipText("The server's console log from this run, and the crash report if there is one");
        log.addActionListener(e -> showLog(dialog, server, a));
        ThemedButton close = new ThemedButton("Close", ThemedButton.Kind.DEFAULT);
        close.addActionListener(e -> dialog.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        buttons.setOpaque(false);
        buttons.add(log);
        buttons.add(close);

        JPanel root = new JPanel(new BorderLayout(0, UiScale.scale(12)));
        root.setBackground(Theme.CARD);
        root.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(20), UiScale.scale(24), UiScale.scale(16), UiScale.scale(24)));
        root.add(body, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.setResizable(true);
        dialog.pack();
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
        return dialog;
    }

    /** One suggested fix: its button and a line saying what it does. Null for a fix that has nothing to press. */
    private static JPanel optionRow(CrashAnalyzer.Fix fix, boolean recommended, CrashAnalyzer.Analysis a, ServerInstance server,
                                    Actions actions, JDialog dialog, String noun, List<ThemedButton> buttons) {
        CrashAnalyzer.Culprit lead = a.primary();
        ThemedButton button;
        String what;
        switch (fix) {
            case UPDATE -> {
                button = new ThemedButton("Look for an update", recommended ? ThemedButton.Kind.PRIMARY : ThemedButton.Kind.DEFAULT);
                what = "Find a newer version of " + lead.name() + " for Minecraft " + server.profile().version() + ".";
                button.addActionListener(e -> {
                    dialog.dispose();
                    actions.find(lead.name());
                });
            }
            case INSTALL_DEPENDENCY -> {
                String need = a.missing().isEmpty() ? lead.name() : a.missing().get(0);
                button = new ThemedButton("Find " + need, recommended ? ThemedButton.Kind.PRIMARY : ThemedButton.Kind.DEFAULT);
                what = "Install " + need + ", which " + lead.name() + " needs.";
                button.addActionListener(e -> {
                    dialog.dispose();
                    actions.find(need);
                });
            }
            case REMOVE -> {
                if (lead.file() == null || !lead.enabled()) {
                    JLabel l = new JLabel("<html><body style='width: " + UiScale.scale(520) + "px'>Remove " + escape(lead.name())
                            + " from the " + server.profile().type().extrasFolder() + " folder.</body></html>");
                    l.setForeground(Theme.TEXT);
                    JPanel p = new JPanel(new BorderLayout());
                    p.setOpaque(false);
                    p.add(l, BorderLayout.CENTER);
                    return p;
                }
                button = new ThemedButton("Turn off " + lead.name(), recommended ? ThemedButton.Kind.PRIMARY : ThemedButton.Kind.DANGER);
                what = "Take " + lead.name() + " out of the server by adding .disabled to " + lead.file() + ". You can turn it back on in the "
                        + server.profile().type().extrasTitle() + " tab.";
                button.addActionListener(e -> {
                    try {
                        ModFolder.setEnabled(ModFolder.folderOf(server.profile()), lead.file(), false);
                        button.setText("Turned off");
                        button.setEnabled(false);
                        actions.changed();
                    } catch (IOException ex) {
                        button.setToolTipText(ex.getMessage());
                        button.setText("Couldn't turn it off");
                    }
                });
            }
            case NEWER_JAVA -> {
                JLabel l = new JLabel("<html><body style='width: " + UiScale.scale(520) + "px'>" + escape(lead.why()) + " Choose a newer Java in this server's Settings.</body></html>");
                l.setForeground(Theme.TEXT);
                JPanel p = new JPanel(new BorderLayout());
                p.setOpaque(false);
                p.add(l, BorderLayout.CENTER);
                return p;
            }
            default -> {
                return null;
            }
        }
        buttons.add(button);
        JLabel text = new JLabel("<html><body style='width: " + UiScale.scale(330) + "px'>" + (recommended ? "<b style='color:#3ea64a'>Recommended.</b> " : "")
                + escape(what) + "</body></html>");
        text.setForeground(Theme.TEXT);
        JPanel row = new JPanel(new BorderLayout(UiScale.scale(12), 0));
        row.setOpaque(false);
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        left.setOpaque(false);
        left.setPreferredSize(UiScale.dim(190, 34));
        left.add(button);
        row.add(left, BorderLayout.WEST);
        row.add(text, BorderLayout.CENTER);
        return row;
    }

    // --- the full log ---------------------------------------------------------------------------------------

    private static void showLog(Component owner, ServerInstance server, CrashAnalyzer.Analysis a) {
        StringBuilder text = new StringBuilder();
        List<String> lines = new ArrayList<>();
        server.withLog(lines::addAll);
        int start = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith("[Server Haven] Starting ")) {
                start = i;
            }
        }
        for (String l : lines.subList(start, lines.size())) {
            text.append(l).append('\n');
        }
        Path report = a.crashReport();
        if (report != null) {
            text.append("\n\n===== Crash report: ").append(report).append(" =====\n");
            try {
                text.append(Files.readString(report, StandardCharsets.UTF_8));
            } catch (IOException e) {
                text.append("(couldn't read it: ").append(e.getMessage()).append(")");
            }
        }

        JTextArea area = new JTextArea(text.toString());
        area.setEditable(false);
        area.setFont(Theme.MONO.deriveFont(UiScale.scale(12f)));
        area.setBackground(Theme.FIELD);
        area.setForeground(Theme.TEXT);
        area.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(8), UiScale.scale(10), UiScale.scale(8), UiScale.scale(10)));
        area.setCaretPosition(0);
        JScrollPane scroll = new JScrollPane(area);
        scroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER));

        ThemedButton copy = new ThemedButton("Copy all", ThemedButton.Kind.DEFAULT);
        copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(area.getText()), null));
        ThemedButton folder = new ThemedButton("Show the crash report", ThemedButton.Kind.DEFAULT);
        folder.setEnabled(report != null);
        folder.addActionListener(e -> Folders.open(owner, report.getParent(), false));
        ThemedButton close = new ThemedButton("Close", ThemedButton.Kind.DEFAULT);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        buttons.setOpaque(false);
        buttons.add(copy);
        buttons.add(folder);
        buttons.add(close);

        JPanel root = new JPanel(new BorderLayout(0, UiScale.scale(10)));
        root.setBackground(Theme.CARD);
        root.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(14), UiScale.scale(16), UiScale.scale(12), UiScale.scale(16)));
        root.add(scroll, BorderLayout.CENTER);
        root.add(buttons, BorderLayout.SOUTH);
        JDialog dialog = new JDialog(owner == null ? null : SwingUtilities.getWindowAncestor(owner), server.name() + " - full log");
        close.addActionListener(e -> dialog.dispose());
        dialog.setContentPane(root);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.setSize(UiScale.dim(900, 560));
        dialog.setLocationRelativeTo(owner);
        dialog.setVisible(true);
    }

    private static void add(JPanel panel, Component c, int gapAfter) {
        ((JComponent) c).setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(c);
        if (gapAfter > 0) {
            panel.add(Box.createVerticalStrut(gapAfter));
        }
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
