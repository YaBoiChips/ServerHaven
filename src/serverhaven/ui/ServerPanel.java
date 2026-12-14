package serverhaven.ui;

import serverhaven.core.CrashAnalyzer;
import serverhaven.core.DataPacks;
import serverhaven.core.Eula;
import serverhaven.core.PortCheck;
import serverhaven.core.PropertiesFile;
import serverhaven.core.ServerInstance;
import serverhaven.core.ServerInstance.State;
import serverhaven.core.ServerManager;
import serverhaven.core.ServerOptions;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Everything about one server: status and controls on top, then the tabs (Console, Mods or Plugins, Data packs,
 * Whitelist and Settings) with shortcuts to the server's folders beside them.
 */
final class ServerPanel extends JPanel {
    private final ServerInstance server;
    private final ServerManager manager;
    private final JLabel subtitle = new ClippedLabel("");
    private final JLabel status = new ClippedLabel("");
    private final ThemedButton start = new ThemedButton("Start", ThemedButton.Kind.PRIMARY);
    private final ThemedButton stop = new ThemedButton("Stop", ThemedButton.Kind.DEFAULT);
    private final ThemedButton restart = new ThemedButton("Restart", ThemedButton.Kind.DEFAULT);
    private final ThemedButton kill = new ThemedButton("Kill", ThemedButton.Kind.DANGER);
    private final ThemedButton delete = new ThemedButton("Delete", ThemedButton.Kind.DANGER);
    private final ThemedButton update = new ThemedButton("Update...", ThemedButton.Kind.DEFAULT);
    private final ConsolePanel console;
    private final Runnable afterDelete;
    private final CardLayout pageLayout = new CardLayout();
    private final JPanel pages = new JPanel(pageLayout);
    private final TabBar tabBar;
    private final WhitelistPanel whitelist;
    private final SettingsPanel settings;
    /** The Plugins or Mods tab, for a server type that has one. */
    private final ExtrasPanel extras;
    private final DataPacksPanel dataPacks;
    private final List<JPanel> pageList = new ArrayList<>();
    private javax.swing.JDialog crashDialog;
    private final Timer clock = new Timer(1000, e -> refreshStatus());
    /** Goes off when a server that is still stopping can be asked again, to bring the Stop button back. */
    private final Timer stopAgain = new Timer(0, e -> refresh());
    private int maxPlayers = ServerOptions.DEFAULTS.maxPlayers();

    ServerPanel(ServerInstance server, ServerManager manager) {
        this(server, manager, () -> { });
    }

    ServerPanel(ServerInstance server, ServerManager manager, Runnable afterDelete) {
        super(new BorderLayout(0, UiScale.scale(14)));
        this.server = server;
        this.manager = manager;
        this.afterDelete = afterDelete;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(UiScale.scale(22), UiScale.scale(26), UiScale.scale(22), UiScale.scale(26)));

        console = new ConsolePanel(server);
        whitelist = new WhitelistPanel(server);
        settings = new SettingsPanel(server, this::refreshSubtitle, () -> confirmPort(false));
        String extrasTitle = server.profile().type().extrasTitle();
        extras = extrasTitle == null ? null : new ExtrasPanel(server);
        dataPacks = new DataPacksPanel(server);
        pages.setOpaque(false);
        List<String> tabNames = new ArrayList<>();
        addPage(console, "Console", tabNames);
        if (extras != null) {
            addPage(extras, extrasTitle, tabNames);
        }
        addPage(dataPacks, "Data packs", tabNames);
        // Whitelist is always the second last tab, just before Settings.
        addPage(whitelist, "Whitelist", tabNames);
        addPage(settings, "Settings", tabNames);
        tabBar = new TabBar(this::onTab, tabNames.toArray(new String[0]));

        JPanel body = new JPanel(new BorderLayout());
        body.setOpaque(false);
        JPanel tabRow = new JPanel(new BorderLayout());
        tabRow.setOpaque(false);
        tabRow.setBorder(BorderFactory.createMatteBorder(0, 0, UiScale.scale(1), 0, Theme.BORDER));
        tabRow.add(tabBar, BorderLayout.WEST);
        tabRow.add(buildFolderButtons(), BorderLayout.EAST);
        body.add(tabRow, BorderLayout.NORTH);
        body.add(pages, BorderLayout.CENTER);

        add(buildHeader(), BorderLayout.NORTH);
        add(body, BorderLayout.CENTER);
        tabBar.select(0);

        start.addActionListener(e -> onStart());
        stopAgain.setRepeats(false);
        stop.addActionListener(e -> {
            server.stop();
            // Asking again doesn't change the server's state, so the button has to be turned off from here.
            refresh();
        });
        restart.addActionListener(e -> {
            if (confirmPort(false)) {
                server.restart();
            }
        });
        kill.addActionListener(e -> onKill());
        delete.addActionListener(e -> onDelete());
        update.addActionListener(e -> onUpdate());

        server.attach(new ServerInstance.Listener() {
            @Override
            public void onState(State state) {
                SwingUtilities.invokeLater(ServerPanel.this::refresh);
            }

            @Override
            public void onPlayers(List<String> players) {
                SwingUtilities.invokeLater(ServerPanel.this::refreshStatus);
            }

            @Override
            public void onAutoRestart() {
                SwingUtilities.invokeLater(ServerPanel.this::refreshStatus);
            }

            @Override
            public void onCrash(CrashAnalyzer.Analysis analysis) {
                SwingUtilities.invokeLater(() -> showCrash(analysis));
            }
        });
        refreshSubtitle();
        refresh();
    }

    void showConsole() {
        tabBar.select(0);
    }

    /** Tells the user which plugin or mod crashed the server, in a window that stays until they close it. */
    private void showCrash(CrashAnalyzer.Analysis analysis) {
        if (crashDialog != null) {
            crashDialog.dispose();
        }
        crashDialog = CrashDialog.show(this, server, analysis, new CrashDialog.Actions() {
            @Override
            public void find(String query) {
                openExtras(query);
            }

            @Override
            public void changed() {
                if (extras != null) {
                    extras.reload();
                }
            }
        });
    }

    /** Switches to the Plugins or Mods tab and searches for {@code query} on the Find page. */
    void openExtras(String query) {
        if (extras != null) {
            tabBar.select(pageList.indexOf(extras));
            extras.showBrowse(query);
        }
    }

    /** Stops this page's timers. */
    void dispose() {
        clock.stop();
        stopAgain.stop();
        console.dispose();
        if (crashDialog != null) {
            crashDialog.dispose();
        }
        if (extras != null) {
            extras.dispose();
        }
        dataPacks.dispose();
    }

    private void addPage(JPanel page, String name, List<String> names) {
        pages.add(page, Integer.toString(names.size()));
        pageList.add(page);
        names.add(name);
    }

    private void onTab(int index) {
        pageLayout.show(pages, Integer.toString(index));
        JPanel page = pageList.get(index);
        if (page == whitelist) {
            whitelist.reload();
        } else if (page == settings) {
            settings.reload();
        } else if (page == extras) {
            extras.reload();
        } else if (page == dataPacks) {
            dataPacks.reload();
        }
    }

    private JPanel buildHeader() {
        JLabel title = Theme.heading(server.name(), 24);
        subtitle.setForeground(Theme.MUTED);
        status.setForeground(Theme.TEXT);
        status.setIconTextGap(UiScale.scale(8));

        JPanel left = new JPanel(new BorderLayout(0, UiScale.scale(4)));
        left.setOpaque(false);
        left.add(title, BorderLayout.NORTH);
        left.add(subtitle, BorderLayout.CENTER);
        left.add(status, BorderLayout.SOUTH);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        buttons.setOpaque(false);
        buttons.add(start);
        buttons.add(stop);
        buttons.add(restart);
        buttons.add(kill);
        buttons.add(Box.createHorizontalStrut(UiScale.scale(10)));
        buttons.add(update);
        buttons.add(delete);

        JPanel header = new JPanel(new BorderLayout(UiScale.scale(16), 0));
        header.setOpaque(false);
        header.add(left, BorderLayout.CENTER);
        JPanel east = new JPanel(new BorderLayout());
        east.setOpaque(false);
        east.add(buttons, BorderLayout.NORTH);
        header.add(east, BorderLayout.EAST);
        return header;
    }

    private void refreshSubtitle() {
        double gb = server.profile().ramMb() / 1024.0;
        String build = server.profile().build();
        subtitle.setText(server.profile().typeAndVersion() + (build.isBlank() ? "" : " (" + build + ")") + "   |   "
                + String.format(gb == Math.floor(gb) ? "%.0f GB RAM" : "%.2f GB RAM", gb) + "   |   "
                + server.profile().dir());
    }

    private void refresh() {
        State s = server.state();
        start.setEnabled(s == State.STOPPED);
        boolean canStop = server.canStop();
        stop.setEnabled(canStop);
        stop.setToolTipText(canStop && s == State.STOPPING ? "It hasn't stopped yet. Press to ask it again." : null);
        Duration wait = server.untilStopAgain();
        if (!wait.isZero()) {
            stopAgain.setInitialDelay((int) wait.toMillis() + 20);
            stopAgain.restart();
        }
        restart.setEnabled(s == State.RUNNING);
        kill.setEnabled(s != State.STOPPED);
        update.setEnabled(s == State.STOPPED);
        update.setToolTipText(s == State.STOPPED
                ? "Move this server to a newer Minecraft version, and update its mods, plugins and data packs"
                : "Stop the server before updating it");
        delete.setEnabled(s == State.STOPPED);
        delete.setToolTipText(s == State.STOPPED
                ? "Delete this server and, if you like, keep a zip of its world"
                : "Stop the server before deleting it");
        if (s == State.RUNNING) {
            maxPlayers = readMaxPlayers();
        }
        if (s == State.STOPPED) {
            clock.stop();
        } else {
            clock.start();
        }
        refreshStatus();
    }

    private void refreshStatus() {
        State s = server.state();
        status.setIcon(Icons.dot(Icons.colorFor(s), UiScale.scale(11)));
        status.setText(switch (s) {
            case STOPPED -> "Stopped" + autoRestartNote(s);
            case STARTING -> "Starting...  " + clockText(server.uptime());
            case STOPPING -> "Stopping...  saving the world";
            case RUNNING -> "Running   |   " + server.players().size() + " / " + maxPlayers + " players   |   up "
                    + clockText(server.uptime()) + autoRestartNote(s);
        });
    }

    private String autoRestartNote(State s) {
        if (s == State.STOPPED) {
            if (server.autoRestartPending()) {
                return "   |   restarting by itself";
            }
            return server.autoRestartGaveUp() ? "   |   crashed again after a restart. Start it yourself" : "";
        }
        Duration left = server.untilScheduledRestart();
        return left == null ? "" : "   |   restarts in " + clockText(left);
    }

    private static String clockText(Duration d) {
        long s = d.toSeconds();
        return String.format("%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    private int readMaxPlayers() {
        try {
            if (Files.isRegularFile(server.profile().propertiesPath())) {
                return ServerOptions.from(PropertiesFile.load(server.profile().propertiesPath())).maxPlayers();
            }
        } catch (IOException ignored) { }
        return ServerOptions.DEFAULTS.maxPlayers();
    }

    private void onStart() {
        try {
            if (!Eula.isAccepted(server.profile().dir())) {
                if (!EulaDialog.ask(this)) {
                    return;
                }
                Eula.accept(server.profile().dir());
            }
            if (!confirmPort(true)) {
                return;
            }
            server.start();
            showConsole();
        } catch (IOException | RuntimeException e) {
            JOptionPane.showMessageDialog(this, e.getMessage(), "Couldn't start the server", JOptionPane.ERROR_MESSAGE);
        }
    }

    /** Warns if the server's port is taken, and asks whether to go ahead. */
    private boolean confirmPort(boolean checkSystem) {
        String conflict = PortCheck.conflict(server, manager.servers(), checkSystem);
        return conflict == null || PortDialog.confirmStart(this, server.name(), conflict);
    }

    private void onKill() {
        int answer = JOptionPane.showConfirmDialog(this,
                "Kill the server process right now?\nAnything since the last save may be lost. Use Stop for a clean shutdown.",
                "Kill server", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer == JOptionPane.OK_OPTION) {
            server.kill();
        }
    }

    private void onUpdate() {
        if (UpdateServerDialog.run(this, server, manager)) {
            refreshSubtitle();
            if (extras != null) {
                extras.reload();
            }
            dataPacks.reload();
        }
    }

    private void onDelete() {
        if (DeleteServerDialog.run(this, server, manager)) {
            afterDelete.run();
        }
    }

    /** "Open folder", plus "Open plugins" / "Open mods" for servers that have one. */
    private JPanel buildFolderButtons() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), UiScale.scale(3)));
        p.setOpaque(false);

        ThemedButton folder = folderButton("Open folder", server.profile().dir());
        folder.addActionListener(e -> Folders.open(this, server.profile().dir(), false));
        p.add(folder);

        String extras = server.profile().type().extrasFolder();
        if (extras != null) {
            Path extrasDir = server.profile().dir().resolve(extras);
            ThemedButton open = folderButton("Open " + extras, extrasDir);
            open.addActionListener(e -> Folders.open(this, extrasDir, true));
            p.add(open);
        }
        ThemedButton packs = folderButton("Open data packs", DataPacks.folderOf(server.profile()));
        packs.addActionListener(e -> Folders.open(this, DataPacks.folderOf(server.profile()), true));
        p.add(packs);
        return p;
    }

    private static ThemedButton folderButton(String text, Path target) {
        ThemedButton b = new ThemedButton(text, ThemedButton.Kind.DEFAULT);
        b.setIcon(Icons.folder(UiScale.scale(15), Theme.ACCENT));
        b.setIconTextGap(UiScale.scale(8));
        b.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(5), UiScale.scale(12), UiScale.scale(5), UiScale.scale(14)));
        b.setToolTipText(target.toString());
        return b;
    }
}
