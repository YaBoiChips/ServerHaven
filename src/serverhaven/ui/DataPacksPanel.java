package serverhaven.ui;

import serverhaven.core.DataPacks;
import serverhaven.core.InstalledIndex;
import serverhaven.core.ServerInstance;
import serverhaven.core.ServerInstance.State;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * The Data packs tab of a server: every data pack in the world's datapacks folder, a button to turn each zip on or off
 * (by adding or removing {@code .disabled} on its name), and the Find page that installs packs from Modrinth or
 * CurseForge. A server only reads its data packs when its world opens, so turning one on or off needs the server stopped.
 */
final class DataPacksPanel extends JPanel {
    private static final int ROW_HEIGHT = UiScale.scale(58);
    private static final int ICON_SIZE = UiScale.scale(40);

    private final ServerInstance server;
    private final JLabel summary = Theme.hint(" ");
    private final JLabel mode = Theme.hint(" ");
    private final JLabel status = new ClippedLabel(" ");
    private final JTextField filter = new JTextField(14);
    private final JPanel rows = new JPanel();
    private final java.awt.CardLayout views = new java.awt.CardLayout();
    private final JPanel viewPanel = new JPanel(views);
    private final BrowsePanel browse;
    private final ServerInstance.Listener listener;
    private boolean browseShowing;

    private List<DataPacks.Entry> entries = List.of();
    private InstalledIndex index;
    private int loadRequest;

    DataPacksPanel(ServerInstance server) {
        super(new BorderLayout());
        this.server = server;
        this.index = InstalledIndex.loadDataPacks(server.profile().dir());
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(UiScale.scale(14), 0, 0, 0));

        filter.setToolTipText("Show only data packs whose name contains this text");
        filter.getDocument().addDocumentListener(new SimpleDocumentListener(this::showEntries));
        ThemedButton refresh = new ThemedButton("Refresh", ThemedButton.Kind.DEFAULT);
        refresh.setToolTipText("Read the datapacks folder again");
        refresh.addActionListener(e -> reload());
        ThemedButton find = new ThemedButton("Find data packs", ThemedButton.Kind.PRIMARY);
        find.setToolTipText("Search Modrinth or CurseForge and install data packs from there");
        find.addActionListener(e -> showBrowse(null));

        JPanel tools = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        tools.setOpaque(false);
        tools.add(new JLabel("Filter:"));
        tools.add(filter);
        tools.add(refresh);
        tools.add(find);

        JPanel titleRow = new JPanel(new BorderLayout(UiScale.scale(10), 0));
        titleRow.setOpaque(false);
        titleRow.add(Theme.heading("Data packs", 17), BorderLayout.WEST);
        titleRow.add(tools, BorderLayout.EAST);
        JPanel notes = new JPanel(new java.awt.GridLayout(0, 1, 0, UiScale.scale(2)));
        notes.setOpaque(false);
        notes.add(summary);
        notes.add(mode);
        JPanel top = new JPanel(new BorderLayout(0, UiScale.scale(4)));
        top.setOpaque(false);
        top.add(titleRow, BorderLayout.NORTH);
        top.add(notes, BorderLayout.CENTER);

        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        rows.setOpaque(false);
        JPanel holder = new JPanel(new BorderLayout());
        holder.setBackground(Theme.FIELD);
        holder.add(rows, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(holder);
        scroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        scroll.getViewport().setBackground(Theme.FIELD);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(ROW_HEIGHT);

        status.setFont(status.getFont().deriveFont(UiScale.scale(12f)));
        Card card = new Card(new BorderLayout(0, UiScale.scale(12)));
        card.add(top, BorderLayout.NORTH);
        card.add(scroll, BorderLayout.CENTER);
        card.add(status, BorderLayout.SOUTH);

        browse = new BrowsePanel(server.profile(), new BrowsePanel.Host() {
            @Override
            public boolean canInstall(boolean replacing) {
                State s = server.state();
                return s == State.STOPPED || s == State.RUNNING && !replacing;
            }

            @Override
            public String blockedReason() {
                State s = server.state();
                if (s == State.RUNNING) {
                    return "Stop the server to replace a data pack. The running server has the old one open.";
                }
                return s == State.STARTING ? "Wait for the server to finish starting." : "Wait for the server to finish stopping.";
            }

            @Override
            public void installed(String message, boolean any, boolean problem) {
                reload();
                say(any && server.state() == State.RUNNING
                        ? message + " Run /minecraft:reload in the console to load it now, or restart the server." : message, problem);
            }

            @Override
            public void back() {
                showList();
            }
        }, true);
        viewPanel.setOpaque(false);
        viewPanel.add(card, "list");
        viewPanel.add(browse, "browse");
        add(viewPanel, BorderLayout.CENTER);

        listener = new ServerInstance.Listener() {
            @Override
            public void onState(State state) {
                SwingUtilities.invokeLater(() -> {
                    showEntries();
                    if (browseShowing) {
                        browse.activate();
                    }
                    if (state == State.STOPPED) {
                        reload();
                    }
                });
            }
        };
        server.attach(listener);
        showEntries();
        reload();
    }

    void dispose() {
        server.detach(listener);
    }

    private Path folder() {
        return DataPacks.folderOf(server.profile());
    }

    /** Reads the folder again, off the event thread, and shows what it finds. */
    void reload() {
        int request = ++loadRequest;
        Path folder = folder();
        Thread t = new Thread(() -> {
            List<DataPacks.Entry> found = List.of();
            String problem = null;
            try {
                found = DataPacks.scan(folder);
            } catch (IOException e) {
                problem = "Couldn't read the datapacks folder: " + e.getMessage();
            }
            List<DataPacks.Entry> result = found;
            String message = problem;
            InstalledIndex fresh = InstalledIndex.loadDataPacks(server.profile().dir());
            SwingUtilities.invokeLater(() -> {
                if (request != loadRequest) {
                    return;
                }
                entries = result;
                index = fresh;
                showEntries();
                if (message != null) {
                    say(message, true);
                }
            });
        }, "scan-datapacks");
        t.setDaemon(true);
        t.start();
    }

    void showBrowse(String query) {
        browseShowing = true;
        views.show(viewPanel, "browse");
        if (query == null) {
            browse.activate();
        } else {
            browse.search(query);
        }
    }

    private void showList() {
        browseShowing = false;
        views.show(viewPanel, "list");
        reload();
    }

    private boolean canToggle() {
        return server.state() == State.STOPPED;
    }

    private void toggle(DataPacks.Entry e) {
        if (!canToggle()) {
            return;
        }
        boolean enable = !e.enabled();
        try {
            DataPacks.setEnabled(folder(), e.fileName(), enable);
        } catch (IOException ex) {
            say("Couldn't turn " + e.title() + (enable ? " on" : " off") + ": " + ex.getMessage(), true);
            reload();
            return;
        }
        say("Turned " + e.title() + (enable ? " on" : " off") + ". It takes effect when the server starts.", false);
        reload();
    }

    // --- the list -------------------------------------------------------------------------------------------

    private void showEntries() {
        String needle = filter.getText().strip().toLowerCase(Locale.ROOT);
        rows.removeAll();
        int shown = 0;
        for (DataPacks.Entry e : entries) {
            if (!needle.isEmpty() && !(e.title() + " " + e.fileName()).toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            rows.add(new Row(e));
            shown++;
        }
        if (shown == 0) {
            JLabel none = new JLabel("<html><body style='width: " + UiScale.scale(440) + "px'>" + (entries.isEmpty()
                    ? "No data packs yet. Use \"Find data packs\" to install some, or put .zip files in the world's datapacks folder "
                    + "(\"Open data packs\", top right) and they show up here."
                    : "Nothing matches the filter.") + "</body></html>");
            none.setForeground(Theme.MUTED);
            none.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(14), UiScale.scale(14), UiScale.scale(14), UiScale.scale(14)));
            rows.add(none);
        }
        long off = entries.stream().filter(e -> !e.enabled()).count();
        summary.setText(entries.size() + " data pack" + (entries.size() == 1 ? "" : "s") + " in the world \"" + server.profile().levelName() + "\""
                + (off > 0 ? "   |   " + off + " turned off" : ""));
        mode.setText(server.state() == State.STOPPED ? "The server is stopped. Changes apply when it starts."
                : "Data packs can only be turned on or off while the server is stopped.");
        rows.revalidate();
        rows.repaint();
    }

    private void say(String text, boolean problem) {
        status.setForeground(problem ? Theme.WARN : Theme.MUTED);
        status.setText(text.isEmpty() ? " " : text);
        status.setToolTipText(text.isEmpty() ? null : text);
    }

    private static void fixSize(java.awt.Component c, int width, int height) {
        Dimension d = new Dimension(width, height);
        c.setPreferredSize(d);
        c.setMinimumSize(d);
        c.setMaximumSize(d);
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** One data pack: its name, its file, where it came from, and the button that turns it on or off. */
    private final class Row extends JPanel {
        private static final long serialVersionUID = 1L;

        Row(DataPacks.Entry e) {
            super(new BorderLayout(UiScale.scale(12), 0));
            setOpaque(false);
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER),
                    BorderFactory.createEmptyBorder(UiScale.scale(6), UiScale.scale(12), UiScale.scale(6), UiScale.scale(10))));
            setPreferredSize(new Dimension(UiScale.scale(10), ROW_HEIGHT));
            setMinimumSize(new Dimension(0, ROW_HEIGHT));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, ROW_HEIGHT));
            setAlignmentX(LEFT_ALIGNMENT);

            InstalledIndex.Item from = e.folder() ? null : index.get(e.packName());
            String nameColor = e.enabled() ? "#dfe3e8" : "#6b6f76";
            JLabel title = new ClippedLabel("<html><span style='white-space:nowrap'><b><span style='color:" + nameColor + "'>"
                    + escape(e.title()) + "</span></b></span></html>");
            title.setIcon(Icons.dot(e.enabled() ? Theme.OK : new java.awt.Color(0x6b6f76), UiScale.scale(9)));
            title.setIconTextGap(UiScale.scale(8));
            JLabel sub = new ClippedLabel(e.packName() + (e.folder() ? "  -  a folder" : ""));
            sub.setForeground(Theme.MUTED);
            sub.setFont(sub.getFont().deriveFont(UiScale.scale(11.5f)));
            JPanel text = new JPanel(new java.awt.GridLayout(0, 1, 0, UiScale.scale(3)));
            text.setOpaque(false);
            text.add(title);
            text.add(sub);
            String tip = "<html><b>" + escape(e.title()) + "</b><br>" + escape(e.fileName()) + "</html>";
            setToolTipText(tip);
            title.setToolTipText(tip);
            sub.setToolTipText(tip);

            String tagText = !e.enabled() ? "Disabled" : from == null ? "" : "From " + (from.source().equals("curseforge") ? "CurseForge" : "Modrinth");
            JLabel tag = new JLabel(tagText, JLabel.RIGHT);
            tag.setForeground(Theme.MUTED);
            tag.setFont(tag.getFont().deriveFont(UiScale.scale(11.5f)));
            fixSize(tag, UiScale.scale(150), UiScale.scale(20));

            ThemedButton button = new ThemedButton(e.enabled() ? "Disable" : "Enable",
                    e.enabled() ? ThemedButton.Kind.DEFAULT : ThemedButton.Kind.PRIMARY);
            boolean allowed = canToggle() && !e.folder();
            button.setEnabled(allowed);
            button.setToolTipText(e.folder() ? "This pack is a folder, so it can't be turned off here. Move it out of the datapacks folder instead."
                    : allowed ? (e.enabled() ? "Add .disabled to the file name so the server skips it"
                    : "Take .disabled off the file name so the server loads it")
                    : "Stop the server to turn data packs on or off.");
            button.addActionListener(ev -> toggle(e));
            fixSize(button, UiScale.scale(92), UiScale.scale(32));

            JPanel east = new JPanel();
            east.setOpaque(false);
            east.setLayout(new BoxLayout(east, BoxLayout.X_AXIS));
            east.add(tag);
            east.add(Box.createHorizontalStrut(UiScale.scale(10)));
            east.add(button);

            ModTile tile = new ModTile(e.title(), ICON_SIZE);
            tile.setDimmed(!e.enabled());
            tile.setToolTipText(tip);
            JPanel icon = new JPanel(new java.awt.GridBagLayout());
            icon.setOpaque(false);
            icon.add(tile);
            JPanel centered = new JPanel(new java.awt.GridBagLayout());
            centered.setOpaque(false);
            centered.add(east);
            add(icon, BorderLayout.WEST);
            add(text, BorderLayout.CENTER);
            add(centered, BorderLayout.EAST);
        }
    }
}
