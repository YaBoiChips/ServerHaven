package serverhaven.ui;

import serverhaven.core.AppVersion;
import serverhaven.core.ServerInstance;
import serverhaven.core.ServerManager;
import serverhaven.core.ServerSetup;
import serverhaven.core.UpdateInstaller;
import serverhaven.core.Updates;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The application window: the Servers list on the left, and on the right the new-server form, the page of a server
 * that is being set up, or the page of a finished server. Several servers can be set up at once; each has its own tab
 * in the list until it is ready.
 */
public final class MainFrame extends JFrame {
    private static final String SETUP_CARD = "setup";
    private static final String TITLE = "Server Haven  -  Minecraft Server Builder";

    /** What ends the program. Tests replace it so a closed window doesn't end the test too. */
    static volatile java.util.function.IntConsumer exiter = System::exit;

    /** Something that has to happen after the servers are stopped and before the program ends. */
    private interface AfterStop {
        void run() throws IOException;
    }

    private final ServerManager manager;
    /** Each entry is a {@link ServerInstance} or a {@link SetupJob}. */
    private final DefaultListModel<Object> listModel = new DefaultListModel<>();
    private final JList<Object> serverList = new ReorderList<>(listModel, this::reorder);
    private final CardLayout cards = new CardLayout();
    private final JPanel content = new JPanel(cards);
    private final SetupPanel setup;
    private final Map<ServerInstance, ServerPanel> panels = new HashMap<>();
    private final Set<ServerInstance> watched = new HashSet<>();
    /** The servers being set up, which have a tab in the list but aren't servers yet. */
    private final List<SetupJob> jobs = new ArrayList<>();
    private int jobCounter;
    private final SetupJob.Host jobHost = new SetupJob.Host() {
        @Override
        public void changed(SetupJob job) {
            serverList.repaint();
        }

        @Override
        public Collection<ServerInstance> servers() {
            List<ServerInstance> all = new ArrayList<>(manager.servers());
            for (SetupJob j : jobs) {
                ServerInstance building = j.instance();
                if (building != null && !all.contains(building)) {
                    all.add(building);
                }
            }
            return all;
        }

        @Override
        public void finished(SetupJob job, ServerSetup.Result result) {
            onSetupFinished(job, result);
        }

        @Override
        public void dismiss(SetupJob job) {
            removeJob(job);
        }
    };
    /** Holds the "a new version is available" note, when there is one. */
    private final JPanel updateSlot = new JPanel();
    private final UpdateFlow.Host updateHost = new UpdateFlow.Host() {
        @Override
        public void updateFound(Updates.Release release) {
            showUpdateNote(release);
        }

        @Override
        public void updateDismissed() {
            updateSlot.removeAll();
            updateSlot.revalidate();
            updateSlot.repaint();
        }

        @Override
        public void installUpdate(Updates.Release release, Path msi) {
            MainFrame.this.installUpdate(release, msi);
        }
    };
    private final JLabel folderLabel = new JLabel();
    private final JLabel emptyHint = new JLabel("<html><div style='text-align:center'>No servers yet.<br>Create your first one.</div></html>", JLabel.CENTER);
    private final JPanel listCards = new JPanel(new CardLayout());
    /** Where in the list the last selected server was. */
    private int lastIndex;

    public MainFrame(ServerManager manager) {
        super(TITLE);
        this.manager = manager;
        setIconImages(Icons.logoImages());
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(UiScale.dim(1100, 700));
        setSize(UiScale.dim(1240, 780));
        setLocationRelativeTo(null);

        setup = new SetupPanel(manager, this::startSetup);
        content.setBackground(Theme.BG);
        content.add(setup, SETUP_CARD);

        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.BG);
        root.add(buildSidebar(), BorderLayout.WEST);
        root.add(content, BorderLayout.CENTER);
        setContentPane(root);

        serverList.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                if (serverList.getSelectedIndex() >= 0) {
                    lastIndex = serverList.getSelectedIndex();
                }
                showSelection();
            }
        });
        manager.addChangeListener(() -> SwingUtilities.invokeLater(this::refreshList));
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                confirmExit();
            }
        });

        refreshList();
        if (listModel.isEmpty()) {
            showSetup();
        } else {
            serverList.setSelectedIndex(0);
        }
    }

    private JPanel buildSidebar() {
        JLabel logo = new JLabel(Icons.logoIcon(UiScale.scale(46)));
        JLabel name = Theme.heading("Server Haven", 18);
        JPanel brand = new JPanel(new FlowLayout(FlowLayout.LEFT, UiScale.scale(10), 0));
        brand.setOpaque(false);
        brand.add(logo);
        brand.add(name);

        ThemedButton newServer = new ThemedButton("+  New server", ThemedButton.Kind.PRIMARY);
        newServer.addActionListener(e -> showSetup());

        JLabel caption = Theme.hint("SERVERS");
        JPanel top = new JPanel(new BorderLayout(0, UiScale.scale(14)));
        top.setOpaque(false);
        top.add(brand, BorderLayout.NORTH);
        top.add(newServer, BorderLayout.CENTER);
        top.add(caption, BorderLayout.SOUTH);

        serverList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        serverList.setCellRenderer(new ServerCell());
        serverList.setFixedCellHeight(UiScale.scale(52));
        serverList.setBackground(Theme.SIDEBAR);
        serverList.setOpaque(true);
        JScrollPane scroll = new JScrollPane(serverList);
        scroll.setBorder(null);
        scroll.getViewport().setBackground(Theme.SIDEBAR);

        emptyHint.setForeground(Theme.MUTED);
        listCards.setOpaque(false);
        listCards.add(scroll, "list");
        listCards.add(emptyHint, "empty");

        folderLabel.setForeground(Theme.MUTED);
        folderLabel.setFont(folderLabel.getFont().deriveFont(UiScale.scale(11.5f)));
        ThemedButton open = new ThemedButton("Open", ThemedButton.Kind.DEFAULT);
        open.setIcon(Icons.folder(UiScale.scale(15), Theme.ACCENT));
        open.setIconTextGap(UiScale.scale(8));
        open.setToolTipText("Show the servers folder in your file manager");
        open.addActionListener(e -> Folders.open(this, manager.rootDir(), true));
        ThemedButton change = new ThemedButton("Change...", ThemedButton.Kind.DEFAULT);
        change.setToolTipText("Choose a different folder for your servers");
        change.addActionListener(e -> chooseFolder());
        JPanel folderButtons = new JPanel(new GridLayout(1, 2, UiScale.scale(8), 0));
        folderButtons.setOpaque(false);
        folderButtons.add(open);
        folderButtons.add(change);
        JPanel bottom = new JPanel(new GridLayout(0, 1, 0, UiScale.scale(8)));
        bottom.setOpaque(false);
        bottom.add(Theme.hint("Servers are stored in:"));
        bottom.add(folderLabel);
        bottom.add(folderButtons);

        updateSlot.setOpaque(false);
        updateSlot.setLayout(new BoxLayout(updateSlot, BoxLayout.Y_AXIS));
        JLabel version = Theme.hint("Server Haven " + AppVersion.current());
        ThemedButton checkUpdates = new ThemedButton("Check for updates", ThemedButton.Kind.DEFAULT);
        checkUpdates.setToolTipText("Look on GitHub for a newer version of Server Haven");
        checkUpdates.addActionListener(e -> UpdateFlow.checkNow(this, updateHost));
        JPanel versionRow = new JPanel(new GridLayout(0, 1, 0, UiScale.scale(6)));
        versionRow.setOpaque(false);
        versionRow.add(version);
        versionRow.add(checkUpdates);
        JPanel footer = new JPanel(new BorderLayout(0, UiScale.scale(12)));
        footer.setOpaque(false);
        footer.add(updateSlot, BorderLayout.NORTH);
        footer.add(bottom, BorderLayout.CENTER);
        footer.add(versionRow, BorderLayout.SOUTH);

        JPanel sidebar = new JPanel(new BorderLayout(0, UiScale.scale(10)));
        sidebar.setBackground(Theme.SIDEBAR);
        sidebar.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(20), UiScale.scale(16), UiScale.scale(16), UiScale.scale(16)));
        sidebar.setPreferredSize(UiScale.dim(260, 10));
        sidebar.add(top, BorderLayout.NORTH);
        sidebar.add(listCards, BorderLayout.CENTER);
        sidebar.add(footer, BorderLayout.SOUTH);
        return sidebar;
    }

    /** Looks for a newer version in the background, and says how the last update went if one was just installed. */
    public void startUpdateCheck() {
        UpdateFlow.reportLastUpdate(this);
        UpdateFlow.checkQuietly(updateHost);
    }

    /** Puts a note in the sidebar that {@code release} can be installed, which opens the update window. */
    private void showUpdateNote(Updates.Release release) {
        JLabel text = new JLabel("<html><b>Version " + release.version() + " is available</b></html>");
        text.setForeground(Theme.TEXT);
        ThemedButton open = new ThemedButton("See what's new...", ThemedButton.Kind.PRIMARY);
        open.addActionListener(e -> UpdateFlow.offer(this, updateHost, release));
        JPanel note = new JPanel(new GridLayout(0, 1, 0, UiScale.scale(8)));
        note.setBackground(Theme.CARD);
        note.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.ACCENT_DARK),
                BorderFactory.createEmptyBorder(UiScale.scale(10), UiScale.scale(12), UiScale.scale(10), UiScale.scale(12))));
        note.add(text);
        note.add(open);
        note.setAlignmentX(Component.LEFT_ALIGNMENT);
        updateSlot.removeAll();
        updateSlot.add(note);
        updateSlot.revalidate();
        updateSlot.repaint();
    }

    /** The update is downloaded: asks, stops the servers, starts the installer and ends the program. */
    private void installUpdate(Updates.Release release, Path msi) {
        shutDown("Update Server Haven", "Server Haven " + release.version() + " is ready to install. Updating will:",
                true, List.of("close Server Haven and install the new version (Windows asks for permission first)",
                        "open Server Haven again when it is done"),
                "Update now?", "Update now", () -> UpdateInstaller.launch(msi, release.version()));
    }

    private static String entryName(Object entry) {
        return entry instanceof SetupJob job ? job.name() : ((ServerInstance) entry).name();
    }

    /** A row was dragged to another place in the list: that is the order from now on. */
    private void reorder(List<Object> entries) {
        IOException failed = null;
        try {
            manager.saveListOrder(entries.stream().map(MainFrame::entryName).toList());
        } catch (IOException e) {
            failed = e;
        }
        refreshList();
        if (failed != null) {
            JOptionPane.showMessageDialog(this, "The new order couldn't be saved, so it only lasts until Server Haven is"
                    + " closed:\n" + failed.getMessage(), "Couldn't save the order", JOptionPane.WARNING_MESSAGE);
        }
    }

    private void refreshList() {
        Object selected = serverList.getSelectedValue();
        listModel.clear();
        List<Object> entries = new ArrayList<>(manager.servers());
        entries.addAll(jobs);
        entries.sort(Comparator.comparing(MainFrame::entryName, manager.listOrder()));
        for (Object entry : entries) {
            listModel.addElement(entry);
            if (entry instanceof ServerInstance s && watched.add(s)) {
                s.attach(new ServerInstance.Listener() {
                    @Override
                    public void onState(ServerInstance.State state) {
                        SwingUtilities.invokeLater(serverList::repaint);
                    }

                    @Override
                    public void onIcon() {
                        SwingUtilities.invokeLater(serverList::repaint);
                    }
                });
            }
        }
        panels.keySet().removeIf(s -> {
            if (!listModel.contains(s)) {
                ServerPanel gone = panels.get(s);
                content.remove(gone);
                gone.dispose();
                watched.remove(s);
                return true;
            }
            return false;
        });
        if (selected != null && listModel.contains(selected)) {
            serverList.setSelectedValue(selected, true);
        }
        ((CardLayout) listCards.getLayout()).show(listCards, listModel.isEmpty() ? "empty" : "list");
        folderLabel.setText(abbreviate(manager.rootDir().toString(), 34));
        folderLabel.setToolTipText(manager.rootDir().toString());
    }

    private void showSetup() {
        setup.refreshSuggestedPort();
        serverList.clearSelection();
        cards.show(content, SETUP_CARD);
    }

    private void showSelection() {
        Object selected = serverList.getSelectedValue();
        if (selected instanceof SetupJob job) {
            cards.show(content, job.getName());
            return;
        }
        ServerInstance s = (ServerInstance) selected;
        if (s == null) {
            cards.show(content, SETUP_CARD);
            return;
        }
        ServerPanel panel = panels.computeIfAbsent(s, key -> {
            ServerPanel p = new ServerPanel(key, manager, this::afterDelete);
            content.add(p, key.profile().dir().toString());
            return p;
        });
        cards.show(content, s.profile().dir().toString());
        panel.revalidate();
    }

    /** A server was just deleted: land on a neighbour in the list, or on the new-server form if none are left. */
    private void afterDelete() {
        refreshList();
        if (listModel.isEmpty()) {
            showSetup();
        } else if (serverList.getSelectedValue() == null) {
            serverList.setSelectedIndex(Math.min(lastIndex, listModel.size() - 1));
        }
    }

    /** Adds a tab for a server about to be built and starts building it, leaving the form free for the next one. */
    private void startSetup(ServerSetup.Request request) {
        SetupJob job = new SetupJob(manager, request, jobHost);
        job.setName("setup-" + ++jobCounter);
        jobs.add(job);
        content.add(job, job.getName());
        job.start();
        refreshList();
        serverList.setSelectedValue(job, true);
    }

    /** The server is built: its tab becomes the server's own page, and the console opens if the tab was in front. */
    private void onSetupFinished(SetupJob job, ServerSetup.Result result) {
        boolean wasShowing = serverList.getSelectedValue() == job;
        jobs.remove(job);
        content.remove(job);
        manager.add(result.instance());
        refreshList();
        if (wasShowing) {
            serverList.setSelectedValue(result.instance(), true);
            ServerPanel panel = panels.get(result.instance());
            if (panel != null) {
                panel.showConsole();
            }
        }
    }

    /** Takes a setup's tab away (it was cancelled, or its failure was dismissed). */
    private void removeJob(SetupJob job) {
        boolean wasShowing = serverList.getSelectedValue() == job;
        jobs.remove(job);
        content.remove(job);
        job.dispose();
        refreshList();
        if (wasShowing) {
            afterDelete();
        }
    }

    private boolean settingUp() {
        return jobs.stream().anyMatch(SetupJob::isActive);
    }

    private void chooseFolder() {
        if (manager.anyActive() || settingUp()) {
            JOptionPane.showMessageDialog(this, "Stop your servers (and finish any setup) before changing the folder.",
                    "Servers are busy", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        JFileChooser chooser = new JFileChooser(manager.rootDir().toFile());
        chooser.setDialogTitle("Choose where servers are stored");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            try {
                manager.setRootDir(chooser.getSelectedFile().toPath());
                new ArrayList<>(jobs).forEach(this::removeJob);
                setup.resetForm();
            } catch (IOException e) {
                JOptionPane.showMessageDialog(this, "Couldn't use that folder:\n" + e.getMessage(),
                        "Folder not usable", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private void confirmExit() {
        shutDown("Close Server Haven", "Closing Server Haven will:", false, List.of(), "Close anyway?", null, () -> { });
    }

    /**
     * Ends the program: asks first when something would be lost (or always, when {@code alwaysAsk}), cancels the setups in
     * progress, stops the servers and saves their worlds, then runs {@code afterStop} and exits. If {@code afterStop} fails the
     * window comes back, so the user is never left with a program that neither closed nor works. {@code yesLabel} names the
     * button that goes ahead (null keeps the plain OK).
     */
    private void shutDown(String title, String lead, boolean alwaysAsk, List<String> closing, String question, String yesLabel,
                          AfterStop afterStop) {
        List<SetupJob> building = jobs.stream().filter(SetupJob::isActive).toList();
        boolean running = manager.anyActive();
        if (building.isEmpty() && !running && !alwaysAsk) {
            exiter.accept(0);
            return;
        }

        StringBuilder message = new StringBuilder(lead).append('\n');
        if (building.size() == 1) {
            message.append("\n  - cancel the server that's being set up and delete its files");
        } else if (!building.isEmpty()) {
            message.append("\n  - cancel the ").append(building.size()).append(" servers being set up and delete their files");
        }
        if (running) {
            message.append("\n  - stop your running servers (saving their worlds)");
        }
        for (String line : closing) {
            message.append("\n  - ").append(line);
        }
        message.append("\n\n").append(question);
        boolean go;
        if (yesLabel == null) {
            go = JOptionPane.showConfirmDialog(this, message.toString(), title, JOptionPane.OK_CANCEL_OPTION,
                    alwaysAsk ? JOptionPane.QUESTION_MESSAGE : JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION;
        } else {
            Object[] options = {yesLabel, "Cancel"};
            go = JOptionPane.showOptionDialog(this, message.toString(), title, JOptionPane.DEFAULT_OPTION,
                    alwaysAsk ? JOptionPane.QUESTION_MESSAGE : JOptionPane.WARNING_MESSAGE, null, options, options[0]) == 0;
        }
        if (!go) {
            return;
        }

        List<Thread> setupThreads = building.stream().map(SetupJob::cancel).filter(Objects::nonNull).toList();
        setEnabled(false);
        setTitle("Server Haven  -  shutting down, please wait...");
        Thread shutdown = new Thread(() -> {
            try {
                long deadline = System.currentTimeMillis() + 20_000;
                for (Thread setupThread : setupThreads) {
                    setupThread.join(Math.max(1, deadline - System.currentTimeMillis()));
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            manager.stopAll(60_000);
            try {
                afterStop.run();
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> {
                    setEnabled(true);
                    setTitle(TITLE);
                    JOptionPane.showMessageDialog(this, "Server Haven couldn't go on:\n" + e.getMessage()
                            + "\n\nIt stays open. Any servers that were running have been stopped.", title, JOptionPane.ERROR_MESSAGE);
                });
                return;
            }
            exiter.accept(0);
        }, "shutdown");
        shutdown.start();
    }

    private static final class ServerCell extends JLabel implements ListCellRenderer<Object> {
        private static final int TILE_SIZE = UiScale.scale(38);
        private static final String FAILED_COLOR = "#e07a7a";

        ServerCell() {
            setOpaque(true);
            setBorder(BorderFactory.createEmptyBorder(UiScale.scale(6), UiScale.scale(12), UiScale.scale(6), UiScale.scale(8)));
            setIconTextGap(UiScale.scale(12));
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends Object> list, Object value,
                                                      int index, boolean selected, boolean focus) {
            Color ring = selected ? Theme.SELECTION : Theme.SIDEBAR;
            if (value instanceof SetupJob job) {
                boolean failed = job.phase() == SetupJob.Phase.FAILED;
                setIcon(new ServerTile(job.icon(), job.name(),
                        failed ? Theme.DANGER : Icons.colorFor(ServerInstance.State.STARTING), ring, TILE_SIZE));
                setText("<html><b>" + escape(job.name()) + "</b><br><span style='color:#8a929e'>"
                        + escape(job.typeAndVersion()) + "  -  </span>"
                        + (failed ? "<span style='color:" + FAILED_COLOR + "'>" : "<span style='color:#8a929e'>")
                        + job.statusText() + "</span></html>");
            } else {
                ServerInstance server = (ServerInstance) value;
                ServerInstance.State state = server.state();
                String stateText = switch (state) {
                    case STOPPED -> "Stopped";
                    case STARTING -> "Starting...";
                    case RUNNING -> "Running";
                    case STOPPING -> "Stopping...";
                };
                setIcon(new ServerTile(server.icon(), server.name(), Icons.colorFor(state), ring, TILE_SIZE));
                setText("<html><b>" + escape(server.name()) + "</b><br><span style='color:#8a929e'>"
                        + escape(server.profile().typeAndVersion()) + "  -  " + stateText + "</span></html>");
            }
            setBackground(ring);
            setForeground(Theme.TEXT);
            return this;
        }

        private static String escape(String s) {
            return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }
    }

    private static String abbreviate(String path, int max) {
        if (path.length() <= max) {
            return path;
        }
        Path p = Path.of(path);
        String tail = p.getFileName() == null ? path : p.getFileName().toString();
        return path.substring(0, Math.max(3, max - tail.length() - 5)) + "...\\" + tail;
    }
}
