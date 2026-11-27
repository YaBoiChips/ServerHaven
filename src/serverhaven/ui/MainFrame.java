package serverhaven.ui;

import serverhaven.core.ServerInstance;
import serverhaven.core.ServerManager;
import serverhaven.core.ServerSetup;

import javax.swing.BorderFactory;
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
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** The application window: a server list on the left, the setup form or a server's page on the right. */
public final class MainFrame extends JFrame {
    private static final String SETUP_CARD = "setup";

    private final ServerManager manager;
    private final DefaultListModel<ServerInstance> listModel = new DefaultListModel<>();
    private final JList<ServerInstance> serverList = new JList<>(listModel);
    private final CardLayout cards = new CardLayout();
    private final JPanel content = new JPanel(cards);
    private final SetupPanel setup;
    private final Map<ServerInstance, ServerPanel> panels = new HashMap<>();
    private final Set<ServerInstance> watched = new HashSet<>();
    private final JLabel folderLabel = new JLabel();
    private final JLabel emptyHint = new JLabel("<html><div style='text-align:center'>No servers yet.<br>Create your first one.</div></html>", JLabel.CENTER);
    private final JPanel listCards = new JPanel(new CardLayout());
    /** Where in the list the last selected server was. */
    private int lastIndex;

    public MainFrame(ServerManager manager) {
        super("Server Haven  -  Minecraft Server Builder");
        this.manager = manager;
        setIconImages(Icons.logoImages());
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(1100, 700));
        setSize(1240, 780);
        setLocationRelativeTo(null);

        setup = new SetupPanel(manager, this::onSetupFinished);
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
        JLabel logo = new JLabel(Icons.logoIcon(46));
        JLabel name = Theme.heading("Server Haven", 18);
        JPanel brand = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        brand.setOpaque(false);
        brand.add(logo);
        brand.add(name);

        ThemedButton newServer = new ThemedButton("+  New server", ThemedButton.Kind.PRIMARY);
        newServer.addActionListener(e -> showSetup());

        JLabel caption = Theme.hint("YOUR SERVERS");
        JPanel top = new JPanel(new BorderLayout(0, 14));
        top.setOpaque(false);
        top.add(brand, BorderLayout.NORTH);
        top.add(newServer, BorderLayout.CENTER);
        top.add(caption, BorderLayout.SOUTH);

        serverList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        serverList.setCellRenderer(new ServerCell());
        serverList.setFixedCellHeight(52);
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
        folderLabel.setFont(folderLabel.getFont().deriveFont(11.5f));
        ThemedButton open = new ThemedButton("Open", ThemedButton.Kind.DEFAULT);
        open.setIcon(Icons.folder(15, Theme.ACCENT));
        open.setIconTextGap(8);
        open.setToolTipText("Show the servers folder in your file manager");
        open.addActionListener(e -> Folders.open(this, manager.rootDir(), true));
        ThemedButton change = new ThemedButton("Change...", ThemedButton.Kind.DEFAULT);
        change.setToolTipText("Choose a different folder for your servers");
        change.addActionListener(e -> chooseFolder());
        JPanel folderButtons = new JPanel(new GridLayout(1, 2, 8, 0));
        folderButtons.setOpaque(false);
        folderButtons.add(open);
        folderButtons.add(change);
        JPanel bottom = new JPanel(new GridLayout(0, 1, 0, 8));
        bottom.setOpaque(false);
        bottom.add(Theme.hint("Servers are stored in:"));
        bottom.add(folderLabel);
        bottom.add(folderButtons);

        JPanel sidebar = new JPanel(new BorderLayout(0, 10));
        sidebar.setBackground(Theme.SIDEBAR);
        sidebar.setBorder(BorderFactory.createEmptyBorder(20, 16, 16, 16));
        sidebar.setPreferredSize(new Dimension(260, 10));
        sidebar.add(top, BorderLayout.NORTH);
        sidebar.add(listCards, BorderLayout.CENTER);
        sidebar.add(bottom, BorderLayout.SOUTH);
        return sidebar;
    }

    private void refreshList() {
        ServerInstance selected = serverList.getSelectedValue();
        listModel.clear();
        for (ServerInstance s : manager.servers()) {
            listModel.addElement(s);
            if (watched.add(s)) {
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
        ServerInstance s = serverList.getSelectedValue();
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

    private void onSetupFinished(ServerSetup.Result result) {
        manager.add(result.instance());
        refreshList();
        serverList.setSelectedValue(result.instance(), true);
        ServerPanel panel = panels.get(result.instance());
        if (panel != null) {
            panel.showConsole();
        }
    }

    private void chooseFolder() {
        if (manager.anyActive() || setup.isBusy()) {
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
                setup.resetForm();
            } catch (IOException e) {
                JOptionPane.showMessageDialog(this, "Couldn't use that folder:\n" + e.getMessage(),
                        "Folder not usable", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private void confirmExit() {
        boolean settingUp = setup.isBusy();
        boolean running = manager.anyActive();
        if (!settingUp && !running) {
            System.exit(0);
            return;
        }

        StringBuilder message = new StringBuilder("Closing Server Haven will:\n");
        if (settingUp) {
            message.append("\n  - cancel the server that's being set up and delete its files");
        }
        if (running) {
            message.append("\n  - stop your running servers (saving their worlds)");
        }
        message.append("\n\nClose anyway?");
        int answer = JOptionPane.showConfirmDialog(this, message.toString(), "Close Server Haven",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) {
            return;
        }

        Thread setupThread = settingUp ? setup.cancel() : null;
        setEnabled(false);
        setTitle("Server Haven  -  shutting down, please wait...");
        Thread shutdown = new Thread(() -> {
            try {
                if (setupThread != null) {
                    setupThread.join(20_000);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            manager.stopAll(60_000);
            System.exit(0);
        }, "shutdown");
        shutdown.start();
    }

    private static final class ServerCell extends JLabel implements ListCellRenderer<ServerInstance> {
        private static final int TILE_SIZE = 38;

        ServerCell() {
            setOpaque(true);
            setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 8));
            setIconTextGap(12);
        }

        @Override
        public Component getListCellRendererComponent(JList<? extends ServerInstance> list, ServerInstance value,
                                                      int index, boolean selected, boolean focus) {
            ServerInstance.State state = value.state();
            String stateText = switch (state) {
                case STOPPED -> "Stopped";
                case STARTING -> "Starting...";
                case RUNNING -> "Running";
                case STOPPING -> "Stopping...";
            };
            setIcon(new ServerTile(value.icon(), value.name(), Icons.colorFor(state),
                    selected ? Theme.SELECTION : Theme.SIDEBAR, TILE_SIZE));
            setText("<html><b>" + escape(value.name()) + "</b><br><span style='color:#8a929e'>"
                    + escape(value.profile().typeAndVersion()) + "  -  " + stateText + "</span></html>");
            setBackground(selected ? Theme.SELECTION : Theme.SIDEBAR);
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
