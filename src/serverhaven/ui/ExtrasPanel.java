package serverhaven.ui;

import serverhaven.core.ModFolder;
import serverhaven.core.ModIcon;
import serverhaven.core.ModInfo;
import serverhaven.core.ServerInstance;
import serverhaven.core.ServerInstance.State;
import serverhaven.core.ServerType;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The Plugins or Mods tab of a server that takes them: every jar in the folder with its name and version, and a button
 * to turn each one on or off (by adding or removing {@code .disabled} on its file name).
 *
 * <p>Mods can only be switched while the server is stopped, because a mod loader reads them when it starts. Plugins can
 * also be switched while it runs, and the server is reloaded afterwards. Windows won't rename a jar that a running
 * server has open, so a plugin that can't be turned off straight away is turned off during the reload (the server lets
 * go of every plugin for a moment then), and failing that when the server stops.
 */
final class ExtrasPanel extends JPanel {
    /** How long after the last change the server is reloaded, so several changes cause one reload. */
    static volatile int reloadDelayMs = 2500;
    /** How long to wait for a running server to let go of a plugin during a reload. */
    static volatile long releaseWaitMs = 20_000;

    private static final int ROW_HEIGHT = UiScale.scale(60);
    private static final int ICON_SIZE = UiScale.scale(40);
    private static final String KEPT_OPEN = "The server kept the file open.";

    private final ServerInstance server;
    private final ServerType type;
    private final Path folder;
    private final String noun;
    private final JLabel summary = Theme.hint(" ");
    private final JLabel mode = Theme.hint(" ");
    private final JLabel status = new ClippedLabel(" ");
    private final JTextField filter = new JTextField(14);
    private final JPanel rows = new JPanel();
    private final Timer reloadTimer;
    private final ServerInstance.Listener listener;
    private final java.awt.CardLayout views = new java.awt.CardLayout();
    private final JPanel viewPanel = new JPanel(views);
    private final BrowsePanel browse;
    private boolean browseShowing;

    private List<ModFolder.Entry> entries = List.of();
    private int loadRequest;
    /** Plugins the running server holds open, to be turned off while it reloads. */
    private final Set<String> turningOffAtReload = new LinkedHashSet<>();
    /** Plugins that are turned off when the server stops. Also used from the thread that sees it exit. */
    private final Set<String> turningOffAtStop = new LinkedHashSet<>();
    private final Object stopLock = new Object();
    private boolean stopJobQueued;
    private boolean reloading;
    private boolean reloadSent;
    /** A plugin was turned on or off in a way that needs the server to reload (as opposed to one waiting for a reload). */
    private boolean reloadWanted;
    /** What to say about the plugins turned off during a reload, once the server says it has finished. */
    private String reloadNote = "";
    private boolean statusIsProblem;

    ExtrasPanel(ServerInstance server) {
        super(new BorderLayout());
        this.server = server;
        this.type = server.profile().type();
        this.folder = ModFolder.folderOf(server.profile());
        this.noun = type.extrasFolder().substring(0, type.extrasFolder().length() - 1);
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(UiScale.scale(14), 0, 0, 0));

        reloadTimer = new Timer(reloadDelayMs, e -> reloadNow());
        reloadTimer.setRepeats(false);

        filter.setToolTipText("Show only " + type.extrasFolder() + " whose name or file contains this text");
        filter.getDocument().addDocumentListener(new SimpleDocumentListener(this::showEntries));
        ThemedButton refresh = new ThemedButton("Refresh", ThemedButton.Kind.DEFAULT);
        refresh.setToolTipText("Read the " + type.extrasFolder() + " folder again");
        refresh.addActionListener(e -> reload());

        ThemedButton find = new ThemedButton("Find " + type.extrasFolder(), ThemedButton.Kind.PRIMARY);
        find.setToolTipText("Search " + (type.reloadsPlugins() ? "Hangar" : "Modrinth") + " and install " + type.extrasFolder() + " from it");
        find.addActionListener(e -> showBrowse(null));

        JPanel tools = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        tools.setOpaque(false);
        tools.add(new JLabel("Filter:"));
        tools.add(filter);
        tools.add(refresh);
        tools.add(find);
        if (!type.reloadsPlugins()) {
            ThemedButton pack = new ThemedButton("Import modpack", ThemedButton.Kind.DEFAULT);
            pack.setToolTipText("Add the mods of a Modrinth (.mrpack) or CurseForge modpack to this server");
            pack.addActionListener(e -> importModpack());
            tools.add(pack);
        }

        JPanel titleRow = new JPanel(new BorderLayout(UiScale.scale(10), 0));
        titleRow.setOpaque(false);
        titleRow.add(Theme.heading(type.extrasTitle(), 17), BorderLayout.WEST);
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
                return canInstallNow(replacing);
            }

            @Override
            public String blockedReason() {
                return installBlockedReason();
            }

            @Override
            public void installed(String message, boolean any, boolean problem) {
                afterInstall(message, any, problem);
            }

            @Override
            public void back() {
                showList();
            }
        });
        viewPanel.setOpaque(false);
        viewPanel.add(card, "list");
        viewPanel.add(browse, "browse");
        add(viewPanel, BorderLayout.CENTER);

        listener = new ServerInstance.Listener() {
            @Override
            public void onState(State state) {
                SwingUtilities.invokeLater(() -> stateChanged(state));
            }

            @Override
            public void onLine(String line) {
                if (reloadSent && line.contains("Reload complete")) {
                    SwingUtilities.invokeLater(() -> {
                        if (reloadSent) {
                            reloadSent = false;
                            if (!statusIsProblem) {
                                say((reloadNote.isEmpty() ? "" : reloadNote + " ") + "The server finished reloading.", false);
                            }
                            reloadNote = "";
                        }
                    });
                }
            }
        };
        server.attach(listener);
        showEntries();
        reload();
    }

    /** Stops the timer and stops listening to the server. */
    void dispose() {
        reloadTimer.stop();
        server.detach(listener);
    }

    /** Reads the folder again, off the event thread, and shows what it finds. */
    void reload() {
        int request = ++loadRequest;
        Thread t = new Thread(() -> {
            List<ModFolder.Entry> found = List.of();
            String problem = null;
            try {
                found = ModFolder.scan(folder);
            } catch (IOException e) {
                problem = "Couldn't read the " + type.extrasFolder() + " folder: " + e.getMessage();
            }
            List<ModFolder.Entry> result = found;
            String message = problem;
            SwingUtilities.invokeLater(() -> {
                if (request != loadRequest) {
                    return;
                }
                entries = result;
                showEntries();
                if (message != null) {
                    say(message, true);
                }
            });
        }, "scan-" + type.extrasFolder());
        t.setDaemon(true);
        t.start();
    }

    // --- what the server's state allows ---------------------------------------------------------------------

    /** Mods only while the server is stopped; plugins also while it runs. */
    private boolean canToggle() {
        State s = server.state();
        return s == State.STOPPED || (type.reloadsPlugins() && s == State.RUNNING);
    }

    private String modeText() {
        State s = server.state();
        if (type.reloadsPlugins()) {
            return switch (s) {
                case STOPPED -> "The server is stopped. Changes apply when it starts.";
                case RUNNING -> "The server is running. It reloads by itself after you turn a plugin on or off.";
                case STARTING -> "Wait for the server to finish starting to turn plugins on or off.";
                case STOPPING -> "Wait for the server to finish stopping to turn plugins on or off.";
            };
        }
        return s == State.STOPPED ? "The server is stopped. Changes apply when it starts."
                : "Mods can only be turned on or off while the server is stopped.";
    }

    private String blockedTip() {
        State s = server.state();
        if (!type.reloadsPlugins()) {
            return "Stop the server to turn mods on or off. A mod loader only reads its mods when it starts.";
        }
        return s == State.STARTING ? "Wait for the server to finish starting." : "Wait for the server to finish stopping.";
    }

    private void stateChanged(State state) {
        if (state == State.STARTING) {
            say("", false);
        }
        if (state == State.STOPPING || state == State.STOPPED) {
            reloadTimer.stop();
            reloadWanted = false;
            if (!turningOffAtReload.isEmpty()) {
                List<String> waiting = new ArrayList<>(turningOffAtReload);
                turningOffAtReload.clear();
                waiting.forEach(this::queueForStop);
            }
        }
        showEntries();
        if (browseShowing) {
            browse.activate();
        }
        if (state == State.STOPPED) {
            reload();
        }
    }

    // --- turning things on and off --------------------------------------------------------------------------

    private void toggle(ModFolder.Entry e) {
        if (!canToggle()) {
            return;
        }
        boolean enable = !e.enabled();
        boolean live = type.reloadsPlugins() && server.state() == State.RUNNING;
        try {
            ModFolder.setEnabled(folder, e.fileName(), enable);
        } catch (ModFolder.NameTakenException taken) {
            say(taken.getMessage(), true);
            return;
        } catch (IOException busy) {
            if (live && !enable) {
                turningOffAtReload.add(e.fileName());
                say("\"" + e.title() + "\" is open in the running server, so it will be turned off while the server "
                        + "reloads, in a moment.", false);
                reloadTimer.restart();
                showEntries();
                return;
            }
            say("Couldn't turn " + e.title() + (enable ? " on" : " off") + ": " + busy.getMessage(), true);
            reload();
            return;
        }
        if (live) {
            say("Turned " + e.title() + (enable ? " on" : " off") + ". Reloading the server in a moment...", false);
            reloadWanted = true;
            reloadTimer.restart();
        } else {
            say("Turned " + e.title() + (enable ? " on" : " off") + ". It takes effect when the server starts.", false);
        }
        reload();
    }

    /** Takes a plugin off the list of ones waiting to be turned off. */
    private void keepOn(ModFolder.Entry e) {
        turningOffAtReload.remove(e.fileName());
        synchronized (stopLock) {
            turningOffAtStop.remove(e.fileName());
        }
        say("\"" + e.title() + "\" stays on.", false);
        if (turningOffAtReload.isEmpty() && !reloadWanted) {
            reloadTimer.stop();
        }
        showEntries();
    }

    /** Reloads the server, and meanwhile keeps trying to rename the plugins that are waiting to be turned off. */
    private void reloadNow() {
        if (server.state() != State.RUNNING) {
            stateChanged(server.state());
            return;
        }
        if (reloading) {
            reloadTimer.restart();
            return;
        }
        List<String> toDisable = new ArrayList<>(turningOffAtReload);
        turningOffAtReload.clear();
        reloadWanted = false;
        reloadNote = "";
        reloadSent = true;
        if (!server.reload()) {
            reloadSent = false;
            toDisable.forEach(this::queueForStop);
            say("The server didn't take the reload command.", true);
            showEntries();
            return;
        }
        if (toDisable.isEmpty()) {
            say("Asked the server to reload. The console shows how it goes.", false);
            reload();
            return;
        }
        reloading = true;
        say("Reloading, and turning off " + toDisable.size() + " plugin" + (toDisable.size() == 1 ? "" : "s") + "...", false);
        showEntries();
        Thread t = new Thread(() -> {
            Map<String, String> failed;
            try {
                failed = ModFolder.disableWhenReleased(folder, toDisable, releaseWaitMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failed = new java.util.LinkedHashMap<>();
                for (String name : toDisable) {
                    failed.put(name, KEPT_OPEN);
                }
            }
            Map<String, String> result = failed;
            SwingUtilities.invokeLater(() -> reloadFinished(toDisable, result));
        }, "disable-plugins");
        t.setDaemon(true);
        t.start();
    }

    private void reloadFinished(List<String> asked, Map<String, String> failed) {
        reloading = false;
        List<String> later = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        failed.forEach((file, why) -> {
            if (KEPT_OPEN.equals(why)) {
                later.add(file);
            } else {
                errors.add(file + ": " + why);
            }
        });
        later.forEach(this::queueForStop);
        int done = asked.size() - failed.size();
        StringBuilder text = new StringBuilder();
        if (done > 0) {
            text.append("Turned off ").append(done).append(done == 1 ? " plugin." : " plugins.");
        }
        if (!later.isEmpty()) {
            text.append(text.length() > 0 ? " " : "").append(later.size() == 1 ? "One plugin stayed" : later.size() + " plugins stayed")
                    .append(" open in the server, so ").append(later.size() == 1 ? "it turns" : "they turn").append(" off when the server stops.");
        }
        if (!errors.isEmpty()) {
            text.append(text.length() > 0 ? " " : "").append(String.join(" ", errors));
        }
        boolean problem = !later.isEmpty() || !errors.isEmpty();
        if (problem) {
            say(text.toString(), true);
        } else if (reloadSent) {
            reloadNote = text.toString();
            say(reloadNote, false);
        } else {
            say(text + " The server finished reloading.", false);
        }
        reload();
    }

    /** Arranges for a plugin to be turned off when the server stops, or right now if it isn't running. */
    private void queueForStop(String fileName) {
        synchronized (stopLock) {
            turningOffAtStop.add(fileName);
            if (stopJobQueued) {
                return;
            }
            stopJobQueued = true;
        }
        server.afterExit(this::turnOffAfterStop);
    }

    /** Runs when the server process has exited, so nothing has the jars open any more. */
    private void turnOffAfterStop() {
        List<String> files;
        synchronized (stopLock) {
            files = new ArrayList<>(turningOffAtStop);
            turningOffAtStop.clear();
            stopJobQueued = false;
        }
        int done = 0;
        List<String> problems = new ArrayList<>();
        for (String file : files) {
            try {
                ModFolder.setEnabled(folder, file, false);
                done++;
            } catch (IOException e) {
                problems.add(file + ": " + e.getMessage());
            }
        }
        int turnedOff = done;
        SwingUtilities.invokeLater(() -> {
            if (turnedOff > 0 || !problems.isEmpty()) {
                say(problems.isEmpty() ? "The server stopped, so " + turnedOff + (turnedOff == 1 ? " plugin was" : " plugins were") + " turned off."
                        : "Couldn't turn off: " + String.join(" ", problems), !problems.isEmpty());
            }
            reload();
        });
    }

    // --- finding and installing -----------------------------------------------------------------------------

    /** Shows the Find page, and searches for {@code query} if there is one. */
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

    /** New files can be put in the folder when the server is stopped, or for a new plugin while it runs. */
    private boolean canInstallNow(boolean replacing) {
        State s = server.state();
        return s == State.STOPPED || (type.reloadsPlugins() && s == State.RUNNING && !replacing);
    }

    private String installBlockedReason() {
        State s = server.state();
        if (!type.reloadsPlugins()) {
            return "Stop the server to install mods. A mod loader only reads its mods when it starts.";
        }
        if (s == State.RUNNING) {
            return "Stop the server to replace a plugin. The running server has the old one open.";
        }
        return s == State.STARTING ? "Wait for the server to finish starting." : "Wait for the server to finish stopping.";
    }

    private void afterInstall(String message, boolean any, boolean problem) {
        reload();
        boolean live = any && type.reloadsPlugins() && server.state() == State.RUNNING;
        say(live ? message + " Reloading the server in a moment..." : any && !type.reloadsPlugins() ? message + " It loads when the server starts." : message, problem);
        if (live) {
            reloadWanted = true;
            reloadTimer.restart();
        }
    }

    private void importModpack() {
        if (server.state() != State.STOPPED) {
            say("Stop the server to import a modpack.", true);
            javax.swing.JOptionPane.showMessageDialog(this, "Stop the server first. Mods are only read when it starts, so a modpack "
                    + "can only be imported while it is stopped.", "Import modpack", javax.swing.JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        ModpackDialog.run(this, server, (message, problem) -> {
            reload();
            say(message, problem);
        });
    }

    // --- the list -------------------------------------------------------------------------------------------

    private void showEntries() {
        String needle = filter.getText().strip().toLowerCase(Locale.ROOT);
        rows.removeAll();
        int shown = 0;
        for (ModFolder.Entry e : entries) {
            if (!needle.isEmpty() && !(e.title() + " " + e.fileName()).toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            rows.add(new Row(e));
            shown++;
        }
        if (shown == 0) {
            JLabel none = new JLabel("<html><body style='width: " + UiScale.scale(420) + "px'>" + (entries.isEmpty()
                    ? "No " + type.extrasFolder() + " yet. Put .jar files in the " + type.extrasFolder()
                    + " folder (\"Open " + type.extrasFolder() + "\", top right) and they show up here."
                    : "Nothing matches the filter.") + "</body></html>");
            none.setForeground(Theme.MUTED);
            none.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(14), UiScale.scale(14), UiScale.scale(14), UiScale.scale(14)));
            rows.add(none);
        }
        long off = entries.stream().filter(e -> !e.enabled()).count();
        summary.setText(entries.size() + " " + noun + (entries.size() == 1 ? "" : "s") + " installed"
                + (off > 0 ? "   |   " + off + " turned off" : ""));
        mode.setText(modeText());
        rows.revalidate();
        rows.repaint();
    }

    private void say(String text, boolean problem) {
        statusIsProblem = problem;
        status.setForeground(problem ? Theme.WARN : Theme.MUTED);
        status.setText(text.isEmpty() ? " " : text);
        status.setToolTipText(text.isEmpty() ? null : text);
    }

    /** A box layout stretches a component up to its maximum size, so a fixed size has to be set on all three. */
    private static void fixSize(java.awt.Component c, int width, int height) {
        Dimension d = new Dimension(width, height);
        c.setPreferredSize(d);
        c.setMinimumSize(d);
        c.setMaximumSize(d);
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String formatSize(long bytes) {
        return bytes >= 1024 * 1024 ? String.format("%.1f MB", bytes / 1048576.0) : Math.max(1, bytes / 1024) + " KB";
    }

    /** One jar: its name and version, its file, and the button that turns it on or off. */
    private final class Row extends JPanel {
        private static final long serialVersionUID = 1L;

        Row(ModFolder.Entry e) {
            super(new BorderLayout(UiScale.scale(12), 0));
            setOpaque(false);
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, UiScale.scale(1), 0, Theme.BORDER),
                    BorderFactory.createEmptyBorder(UiScale.scale(6), UiScale.scale(12), UiScale.scale(6), UiScale.scale(10))));
            setPreferredSize(new Dimension(UiScale.scale(10), ROW_HEIGHT));
            setMinimumSize(new Dimension(0, ROW_HEIGHT));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, ROW_HEIGHT));
            setAlignmentX(LEFT_ALIGNMENT);

            boolean atReload = turningOffAtReload.contains(e.fileName());
            boolean atStop;
            synchronized (stopLock) {
                atStop = turningOffAtStop.contains(e.fileName());
            }
            boolean waiting = atReload || atStop;
            ModInfo info = e.info();

            String nameColor = e.enabled() ? "#dfe3e8" : "#6b6f76";
            JLabel title = new ClippedLabel("<html><span style='white-space:nowrap'><b><span style='color:" + nameColor + "'>"
                    + escape(e.title()) + "</span></b>"
                    + (info.version().isEmpty() ? "" : "  <span style='color:#8a929e'>" + escape(info.version()) + "</span>")
                    + "</span></html>");
            title.setIcon(Icons.dot(waiting ? Theme.WARN : e.enabled() ? Theme.OK : new java.awt.Color(0x6b6f76), UiScale.scale(9)));
            title.setIconTextGap(UiScale.scale(8));
            String detail = e.jarName() + (info.description().isEmpty() ? "" : "  -  " + info.description());
            JLabel sub = new ClippedLabel(detail);
            sub.setForeground(Theme.MUTED);
            sub.setFont(sub.getFont().deriveFont(UiScale.scale(11.5f)));

            JPanel text = new JPanel(new java.awt.GridLayout(0, 1, 0, UiScale.scale(3)));
            text.setOpaque(false);
            text.add(title);
            text.add(sub);
            String tip = "<html><b>" + escape(e.title()) + "</b>" + (info.version().isEmpty() ? "" : "  " + escape(info.version()))
                    + "<br>" + escape(e.fileName()) + "  (" + formatSize(e.size()) + ")"
                    + (info.description().isEmpty() ? "" : "<br>" + escape(info.description())) + "</html>";
            setToolTipText(tip);
            title.setToolTipText(tip);
            sub.setToolTipText(tip);

            String tagText = atReload ? "turns off at the reload" : atStop ? "turns off when the server stops" : e.enabled() ? "" : "Disabled";
            JLabel tag = new JLabel(tagText, JLabel.RIGHT);
            tag.setForeground(waiting ? Theme.WARN : Theme.MUTED);
            tag.setFont(tag.getFont().deriveFont(UiScale.scale(11.5f)));
            fixSize(tag, UiScale.scale(190), UiScale.scale(20));

            ThemedButton button;
            if (waiting) {
                button = new ThemedButton("Keep on", ThemedButton.Kind.DEFAULT);
                button.setToolTipText("Don't turn " + e.title() + " off after all");
                button.addActionListener(ev -> keepOn(e));
            } else {
                button = new ThemedButton(e.enabled() ? "Disable" : "Enable",
                        e.enabled() ? ThemedButton.Kind.DEFAULT : ThemedButton.Kind.PRIMARY);
                boolean allowed = canToggle();
                button.setEnabled(allowed);
                button.setToolTipText(allowed
                        ? (e.enabled() ? "Add .disabled to the file name so the server skips it"
                        : "Take .disabled off the file name so the server loads it")
                        : blockedTip());
                button.addActionListener(ev -> toggle(e));
            }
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
            if (!type.reloadsPlugins()) {
                // A plugin has no icon. A mod carries its own in the jar, which is read once and remembered.
                Path jar = folder.resolve(e.fileName());
                Path other = folder.resolve(e.enabled() ? e.fileName() + ModFolder.DISABLED : e.jarName());
                String key = "jar:" + folder.resolve(e.jarName()) + "|" + e.size() + "|" + e.modified().toEpochMilli();
                ModIcons.load(key, () -> {
                    BufferedImage image = ModIcon.read(jar);
                    return image != null ? image : ModIcon.read(other); // it may have been turned on or off since the scan
                }, tile);
            }
            JPanel icon = new JPanel(new java.awt.GridBagLayout());
            icon.setOpaque(false);
            icon.add(tile);
            add(icon, BorderLayout.WEST);
            add(text, BorderLayout.CENTER);
            JPanel centered = new JPanel(new java.awt.GridBagLayout());
            centered.setOpaque(false);
            centered.add(east);
            add(centered, BorderLayout.EAST);
        }
    }
}
