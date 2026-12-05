package serverhaven.ui;

import serverhaven.core.AddonCheck;
import serverhaven.core.McVersion;
import serverhaven.core.ModInstaller;
import serverhaven.core.MojangApi;
import serverhaven.core.ServerInstance;
import serverhaven.core.ServerManager;
import serverhaven.core.ServerSources;
import serverhaven.core.ServerType;
import serverhaven.core.ServerUpgrade;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Moving a stopped server to a newer Minecraft version (or the newest build of its own): pick the version, see what
 * every mod, plugin and data pack would do there, choose what to update and what to turn off, and let Server Haven do it.
 */
final class UpdateServerDialog {
    /** Where the lists of versions and builds come from. A seam for tests; normally Mojang and the server software's own site. */
    interface Catalog {
        /** Every Minecraft version {@code type} can run, newest first. */
        List<McVersion> supported(ServerType type) throws IOException;

        List<ServerSources.Build> builds(ServerType type, McVersion version) throws IOException;
    }

    static volatile Catalog catalog = new Catalog() {
        @Override
        public List<McVersion> supported(ServerType type) throws IOException {
            return ServerSources.versions(type, MojangApi.fetchVersions());
        }

        @Override
        public List<ServerSources.Build> builds(ServerType type, McVersion version) throws IOException {
            return ServerSources.builds(type, version);
        }
    };

    private record Choice(McVersion version, boolean current) {
        @Override
        public String toString() {
            return current ? version.id() + "   (the version it is on now)" : version.toString();
        }
    }

    /** What the review page lets the user decide: a box per add-on (keyed as {@link AddonCheck.Item#key}), and the backup. */
    record Review(JPanel panel, Map<String, JCheckBox> boxes, JCheckBox backup) {}

    private static final int WIDTH = UiScale.scale(760);
    private static final int ROW_HEIGHT = UiScale.scale(58);

    private final Window owner;
    private final ServerInstance server;
    private final ServerManager manager;
    private final JDialog dialog;
    private final CardLayout cards = new CardLayout();
    private final JPanel stage = new JPanel(cards);

    private final JComboBox<Choice> versionBox = new JComboBox<>();
    private final JCheckBox snapshotBox = new JCheckBox("Include snapshots");
    private final JComboBox<ServerSources.Build> buildBox = new JComboBox<>();
    private final JLabel buildLabel = new JLabel();
    private final JLabel loading = new JLabel(" ");
    private final ThemedButton check = new ThemedButton("Check what can be updated", ThemedButton.Kind.PRIMARY);
    private final ThemedButton retry = new ThemedButton("Try again", ThemedButton.Kind.DEFAULT);
    private final JPanel reviewHolder = new JPanel(new BorderLayout());
    private final JPanel doneHolder = new JPanel(new BorderLayout());
    private final ThemedButton update = new ThemedButton("Update", ThemedButton.Kind.PRIMARY);

    private List<McVersion> supported = List.of();
    private ServerUpgrade.Plan plan;
    private Review review;
    private boolean filling;
    private int buildRequest;
    private boolean changed;

    private UpdateServerDialog(Window owner, ServerInstance server, ServerManager manager) {
        this.owner = owner;
        this.server = server;
        this.manager = manager;
        this.dialog = new JDialog(owner, "Update " + server.name(), Dialog.ModalityType.APPLICATION_MODAL);

        stage.setOpaque(false);
        stage.add(buildChoosePage(), "choose");
        stage.add(reviewHolder, "review");
        stage.add(doneHolder, "done");
        reviewHolder.setOpaque(false);
        doneHolder.setOpaque(false);

        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.CARD);
        root.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(22), UiScale.scale(24), UiScale.scale(18), UiScale.scale(24)));
        root.add(stage, BorderLayout.CENTER);
        dialog.setContentPane(root);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.setPreferredSize(new Dimension(WIDTH + UiScale.scale(48), UiScale.scale(640)));
        dialog.pack();
        dialog.setResizable(false);
        dialog.setLocationRelativeTo(owner);
        loadVersions();
    }

    /** Opens the window for a server. Returns true if the server was changed. */
    static boolean run(Component parent, ServerInstance server, ServerManager manager) {
        Window owner = parent == null ? null : SwingUtilities.getWindowAncestor(parent);
        if (server.state() != ServerInstance.State.STOPPED) {
            JOptionPane.showMessageDialog(owner, "Stop \"" + server.name() + "\" before updating it.", "Can't update the server",
                    JOptionPane.WARNING_MESSAGE);
            return false;
        }
        UpdateServerDialog d = new UpdateServerDialog(owner, server, manager);
        d.dialog.setVisible(true);
        return d.changed;
    }

    // --- 1. choosing the version ------------------------------------------------------------------------------

    private JPanel buildChoosePage() {
        ServerType type = server.profile().type();
        String build = server.profile().build();
        JLabel title = Theme.heading("Update \"" + server.name() + "\"", 18);
        JLabel now = text("It runs " + escape(server.profile().typeAndVersion()) + (build.isBlank() ? "" : " (" + escape(build) + ")") + " now.",
                Theme.MUTED, 12.5f);
        JLabel intro = text("Pick what to move to. Server Haven then looks up, for every mod, plugin and data pack, whether a version "
                + "that works there exists, and shows you what can be updated and what can't. <b>Nothing is changed until you press Update.</b>",
                Theme.TEXT, 13f);

        versionBox.setPrototypeDisplayValue(new Choice(new McVersion("1.99.99-pre9", "release", "", ""), true));
        snapshotBox.setOpaque(false);
        snapshotBox.setVisible(type.offersSnapshots());
        snapshotBox.addActionListener(e -> fillVersions());
        versionBox.addActionListener(e -> {
            if (!filling) {
                loadBuilds();
            }
        });
        buildLabel.setText(type.buildLabel() + ":");
        buildLabel.setForeground(Theme.TEXT);
        buildBox.setPrototypeDisplayValue(new ServerSources.Build("x", "Newest, a long label for the build", true, false));
        boolean buildPicker = type.canChooseBuild();
        buildLabel.setVisible(buildPicker);
        buildBox.setVisible(buildPicker);

        JLabel versionLabel = new JLabel("Move to Minecraft:");
        versionLabel.setForeground(Theme.TEXT);
        JPanel pick = new JPanel(new java.awt.GridBagLayout());
        pick.setOpaque(false);
        java.awt.GridBagConstraints c = new java.awt.GridBagConstraints();
        c.anchor = java.awt.GridBagConstraints.WEST;
        c.insets = UiScale.insets(4, 0, 4, 10);
        c.gridx = 0;
        c.gridy = 0;
        pick.add(versionLabel, c);
        c.gridx = 1;
        pick.add(versionBox, c);
        c.gridx = 2;
        pick.add(snapshotBox, c);
        c.gridx = 0;
        c.gridy = 1;
        pick.add(buildLabel, c);
        c.gridx = 1;
        pick.add(buildBox, c);

        loading.setForeground(Theme.MUTED);
        JLabel bullets = text("A copy of the world is saved before anything changes, because Minecraft can't open a world in an older "
                + "version once a newer one has changed it. The old server.jar is kept in the server's old-server folder, and replaced "
                + "mods, plugins and data packs are moved to old-mods, old-plugins or old-datapacks.", Theme.MUTED, 12f);

        check.setEnabled(false);
        check.addActionListener(e -> check());
        retry.setVisible(false);
        retry.addActionListener(e -> loadVersions());
        ThemedButton cancel = new ThemedButton("Cancel", ThemedButton.Kind.DEFAULT);
        cancel.addActionListener(e -> dialog.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        buttons.setOpaque(false);
        buttons.add(retry);
        buttons.add(cancel);
        buttons.add(check);

        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        addRow(top, title, 4);
        addRow(top, now, 14);
        addRow(top, intro, 16);
        addRow(top, pick, 6);
        addRow(top, loading, 18);
        addRow(top, bullets, 0);

        JPanel page = new JPanel(new BorderLayout(0, UiScale.scale(18)));
        page.setOpaque(false);
        page.add(top, BorderLayout.NORTH);
        page.add(buttons, BorderLayout.SOUTH);
        return page;
    }

    private void loadVersions() {
        retry.setVisible(false);
        check.setEnabled(false);
        loading.setForeground(Theme.MUTED);
        loading.setText("Looking up the versions " + server.profile().type().displayName() + " has...");
        ServerType type = server.profile().type();
        Thread t = new Thread(() -> {
            List<McVersion> found = List.of();
            String problem = null;
            try {
                found = catalog.supported(type);
            } catch (IOException e) {
                problem = e.getMessage();
            }
            List<McVersion> result = found;
            String message = problem;
            SwingUtilities.invokeLater(() -> {
                if (message != null) {
                    loading.setForeground(Theme.WARN);
                    loading.setText("Couldn't look up the versions: " + message);
                    retry.setVisible(true);
                    return;
                }
                supported = result;
                fillVersions();
            });
        }, "update-versions");
        t.setDaemon(true);
        t.start();
    }

    private void fillVersions() {
        ServerType type = server.profile().type();
        String current = server.profile().version();
        filling = true;
        try {
            versionBox.removeAllItems();
            boolean known = false;
            for (McVersion v : supported) {
                if (v.id().equals(current)) {
                    versionBox.addItem(new Choice(v, true));
                    known = true;
                }
            }
            List<McVersion> newer = ServerUpgrade.newerVersions(type, current, supported, snapshotBox.isSelected());
            for (McVersion v : newer) {
                versionBox.addItem(new Choice(v, false));
            }
            if (!newer.isEmpty()) {
                versionBox.setSelectedIndex(known ? 1 : 0);
            }
            loading.setForeground(Theme.MUTED);
            loading.setText(newer.isEmpty()
                    ? known ? "This server is already on the newest version " + type.displayName() + " has. You can still update its build "
                    + "and its mods, plugins and data packs."
                    : "Nothing newer than " + current + " was found."
                    : newer.size() + (newer.size() == 1 ? " newer version" : " newer versions") + " available.");
        } finally {
            filling = false;
        }
        check.setEnabled(versionBox.getItemCount() > 0);
        loadBuilds();
    }

    /** Fills the build list for the chosen version, with the preferred one selected. */
    private void loadBuilds() {
        ServerType type = server.profile().type();
        Choice choice = (Choice) versionBox.getSelectedItem();
        buildBox.removeAllItems();
        if (!type.canChooseBuild() || choice == null) {
            return;
        }
        int request = ++buildRequest;
        check.setEnabled(false);
        Thread t = new Thread(() -> {
            List<ServerSources.Build> builds = List.of();
            try {
                builds = catalog.builds(type, choice.version());
            } catch (IOException ignored) {
                // The newest build is used when the list can't be read.
            }
            List<ServerSources.Build> result = builds;
            SwingUtilities.invokeLater(() -> {
                if (request != buildRequest) {
                    return;
                }
                ServerSources.Build preferred = null;
                for (ServerSources.Build b : result) {
                    buildBox.addItem(b);
                    if (preferred == null && b.preferred()) {
                        preferred = b;
                    }
                }
                if (preferred != null) {
                    buildBox.setSelectedItem(preferred);
                }
                check.setEnabled(versionBox.getItemCount() > 0);
            });
        }, "update-builds");
        t.setDaemon(true);
        t.start();
    }

    // --- 2. what would happen ---------------------------------------------------------------------------------

    private void check() {
        Choice choice = (Choice) versionBox.getSelectedItem();
        if (choice == null) {
            return;
        }
        ServerSources.Build build = (ServerSources.Build) buildBox.getSelectedItem();
        String buildId = server.profile().type().canChooseBuild() && build != null ? build.id() : null;
        BusyDialog.Outcome<ServerUpgrade.Plan> result = BusyDialog.run(dialog, "Checking " + server.name(), "Looking up what is available...",
                true, progress -> ServerUpgrade.prepare(server.profile(), choice.version(), buildId, progress));
        if (result.cancelled()) {
            return;
        }
        if (!result.ok()) {
            JOptionPane.showMessageDialog(dialog, "<html><body style='width: " + UiScale.scale(400) + "px'>" + escape(String.valueOf(result.failure().getMessage()))
                    + "</body></html>", "Couldn't check", JOptionPane.WARNING_MESSAGE);
            return;
        }
        plan = result.value();
        boolean offerBackup = !plan.sameVersion() && !manager.worldsOf(server).isEmpty();
        review = buildReview(plan, manager.defaultArchiveDir().toString(), offerBackup);
        reviewHolder.removeAll();
        reviewHolder.add(reviewPage(), BorderLayout.CENTER);
        reviewHolder.revalidate();
        cards.show(stage, "review");
    }

    private JPanel reviewPage() {
        ThemedButton back = new ThemedButton("Back", ThemedButton.Kind.DEFAULT);
        back.addActionListener(e -> cards.show(stage, "choose"));
        ThemedButton cancel = new ThemedButton("Cancel", ThemedButton.Kind.DEFAULT);
        cancel.addActionListener(e -> dialog.dispose());
        for (java.awt.event.ActionListener l : update.getActionListeners()) {
            update.removeActionListener(l);
        }
        update.setText(plan.sameVersion() && !plan.softwareChanges() ? "Update add-ons" : "Update the server");
        update.addActionListener(e -> apply());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        buttons.setOpaque(false);
        buttons.add(back);
        buttons.add(cancel);
        buttons.add(update);
        JPanel page = new JPanel(new BorderLayout(0, UiScale.scale(14)));
        page.setOpaque(false);
        page.add(review.panel(), BorderLayout.CENTER);
        page.add(buttons, BorderLayout.SOUTH);
        return page;
    }

    /** The page that says what each mod, plugin and data pack would do, with a box for each choice to make. */
    static Review buildReview(ServerUpgrade.Plan plan, String backupDir, boolean offerBackup) {
        AddonCheck.Report report = plan.addons();
        boolean same = plan.sameVersion();
        Map<String, JCheckBox> boxes = new LinkedHashMap<>();

        String heading = same ? plan.softwareChanges() ? "Update " + plan.profile().type().displayName() + " to its newest build"
                : "Update mods, plugins and data packs" : "Update to Minecraft " + plan.target().id();
        JLabel title = Theme.heading(heading, 18);
        String from = plan.profile().typeAndVersion() + (plan.profile().build().isBlank() ? "" : " (" + plan.profile().build() + ")");
        String to = plan.profile().type().displayName() + " " + plan.target().id() + (plan.source().build().isBlank() ? "" : " (" + plan.source().build() + ")");
        JLabel sub = text(plan.softwareChanges() ? escape(from) + "  to  <b>" + escape(to) + "</b>"
                : "The server software stays at " + escape(from) + ".", Theme.MUTED, 12.5f);

        List<AddonCheck.Item> cannot = report.cannotUpdate();
        List<AddonCheck.Item> updates = report.withStatus(AddonCheck.Status.UPDATE);
        List<AddonCheck.Item> fine = report.withStatus(AddonCheck.Status.COMPATIBLE);
        List<String> parts = new ArrayList<>();
        if (!updates.isEmpty()) {
            parts.add("<span style='color:#3ea64a'>" + updates.size() + " can be updated</span>");
        }
        if (!fine.isEmpty()) {
            parts.add(fine.size() + (same ? " up to date" : " already work"));
        }
        long noVersion = cannot.stream().filter(i -> i.status() != AddonCheck.Status.UNKNOWN).count();
        long unknown = cannot.size() - noVersion;
        if (noVersion > 0) {
            parts.add("<span style='color:#e0a93a'>" + noVersion + " can't be updated</span>");
        }
        if (unknown > 0) {
            parts.add(unknown + " can't be checked");
        }
        JLabel summary = text(report.items().isEmpty() ? "This server has no mods, plugins or data packs to check."
                : String.join("   |   ", parts), Theme.TEXT, 13f);

        JPanel rows = new JPanel();
        rows.setOpaque(false);
        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        if (!cannot.isEmpty()) {
            String what = same ? "These aren't changed."
                    : "These have no version for " + escape(plan.profile().type().displayName() + " " + plan.target().id())
                    + " that Server Haven can use. Tick the ones to turn off, so the server can still start.";
            rows.add(section("Can't be updated (" + cannot.size() + ")", what, Theme.WARN));
            for (AddonCheck.Item item : cannot) {
                JCheckBox box = null;
                if (!same && item.canTurnOff()) {
                    box = new JCheckBox("Turn off");
                    box.setSelected(item.status() != AddonCheck.Status.UNKNOWN);
                    boxes.put(item.key(), box);
                }
                rows.add(addonRow(item, box, plan));
            }
        }
        if (!updates.isEmpty()) {
            rows.add(section("Can be updated (" + updates.size() + ")",
                    "Untick the ones to leave as they are. An older file is moved to the old-mods, old-plugins or old-datapacks folder, "
                            + "not deleted.", Theme.OK));
            for (AddonCheck.Item item : updates) {
                JCheckBox box = new JCheckBox("Update");
                box.setSelected(true);
                boxes.put(item.key(), box);
                rows.add(addonRow(item, box, plan));
            }
        }
        if (!fine.isEmpty()) {
            rows.add(section((same ? "Up to date (" : "Already work (") + fine.size() + ")",
                    same ? "Nothing newer exists." : "These list the new version as supported, so they stay as they are.", Theme.MUTED));
            for (AddonCheck.Item item : fine) {
                rows.add(addonRow(item, null, plan));
            }
        }
        for (String note : report.notes()) {
            rows.add(noteRow(note));
        }
        JPanel holder = new ScrollColumn();
        holder.setBackground(Theme.FIELD);
        holder.add(rows, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(holder);
        scroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        scroll.getViewport().setBackground(Theme.FIELD);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(ROW_HEIGHT);

        JCheckBox backup = null;
        JPanel options = new JPanel();
        options.setOpaque(false);
        options.setLayout(new BoxLayout(options, BoxLayout.Y_AXIS));
        if (offerBackup) {
            backup = new JCheckBox("Save a copy of the world first (recommended)");
            backup.setOpaque(false);
            backup.setSelected(true);
            backup.setToolTipText("A zip of the world goes in " + backupDir);
            addRow(options, backup, 2);
            addRow(options, pathLine("A zip of the world goes in " + backupDir + "."), 0);
            addRow(options, text("A newer Minecraft changes the world as it opens it, and an older one can't open it afterwards.",
                    Theme.MUTED, 12f), 0);
        } else if (!same) {
            addRow(options, text("This server has no world yet, so there is nothing to save a copy of.", Theme.MUTED, 12f), 0);
        }

        JPanel head = new JPanel();
        head.setOpaque(false);
        head.setLayout(new BoxLayout(head, BoxLayout.Y_AXIS));
        addRow(head, title, 4);
        addRow(head, sub, 10);
        addRow(head, summary, 10);

        JPanel panel = new JPanel(new BorderLayout(0, UiScale.scale(10)));
        panel.setOpaque(false);
        panel.add(head, BorderLayout.NORTH);
        panel.add(scroll, BorderLayout.CENTER);
        panel.add(options, BorderLayout.SOUTH);
        return new Review(panel, boxes, backup);
    }

    private static JPanel section(String title, String caption, Color color) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, UiScale.scale(1), 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(UiScale.scale(10), UiScale.scale(12), UiScale.scale(8), UiScale.scale(12))));
        JLabel t = new JLabel(title);
        t.setForeground(color);
        t.setFont(t.getFont().deriveFont(java.awt.Font.BOLD, UiScale.scale(13f)));
        JLabel c = text(caption, Theme.MUTED, 11.5f, WIDTH - UiScale.scale(80));
        addRow(p, t, 2);
        addRow(p, c, 0);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, p.getPreferredSize().height + UiScale.scale(6)));
        return p;
    }

    private static JComponent noteRow(String note) {
        JLabel l = text(escape(note), Theme.MUTED, 11.5f, WIDTH - UiScale.scale(80));
        l.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(8), UiScale.scale(12), UiScale.scale(8), UiScale.scale(12)));
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        l.setMaximumSize(new Dimension(Integer.MAX_VALUE, l.getPreferredSize().height + UiScale.scale(4)));
        return l;
    }

    /** One mod, plugin or data pack: its name and versions, what would happen to it, and its box. */
    private static JComponent addonRow(AddonCheck.Item item, JCheckBox box, ServerUpgrade.Plan plan) {
        JPanel row = new JPanel(new BorderLayout(UiScale.scale(12), 0));
        row.setOpaque(false);
        row.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, UiScale.scale(1), 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(UiScale.scale(6), UiScale.scale(12), UiScale.scale(6), UiScale.scale(10))));
        row.setPreferredSize(new Dimension(UiScale.scale(10), ROW_HEIGHT));
        row.setMinimumSize(new Dimension(0, ROW_HEIGHT));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, ROW_HEIGHT));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);

        String versions = item.status() == AddonCheck.Status.UPDATE || item.status() == AddonCheck.Status.MANUAL
                ? (item.current().isBlank() ? "" : escape(item.current())) + (item.latest().isBlank() ? "" : "  to  <b>" + escape(item.latest()) + "</b>")
                : escape(item.current());
        JLabel title = new ClippedLabel("<html><span style='white-space:nowrap'><b>" + escape(item.title()) + "</b>  <span style='color:#8a929e'>"
                + item.kind().label().toLowerCase(java.util.Locale.ROOT) + (versions.isBlank() ? "" : "  |  " + versions)
                + "</span></span></html>");
        JLabel sub = new ClippedLabel(item.detail());
        sub.setForeground(Theme.MUTED);
        sub.setFont(sub.getFont().deriveFont(UiScale.scale(11.5f)));
        sub.setToolTipText("<html><body style='width: " + UiScale.scale(380) + "px'>" + escape(item.detail()) + "<br>" + escape(item.fileName()) + "</body></html>");
        title.setToolTipText(sub.getToolTipText());
        JPanel text = new JPanel(new java.awt.GridLayout(0, 1, 0, UiScale.scale(3)));
        text.setOpaque(false);
        text.add(title);
        text.add(sub);
        row.add(text, BorderLayout.CENTER);

        JPanel east = new JPanel();
        east.setOpaque(false);
        east.setLayout(new BoxLayout(east, BoxLayout.X_AXIS));
        if (item.page() != null && !item.page().isBlank() && item.status() != AddonCheck.Status.COMPATIBLE && item.status() != AddonCheck.Status.UPDATE) {
            ThemedButton open = new ThemedButton("Open page", ThemedButton.Kind.DEFAULT);
            open.setToolTipText(item.page());
            open.addActionListener(e -> Links.open(row, item.page()));
            east.add(open);
            east.add(Box.createHorizontalStrut(UiScale.scale(10)));
        }
        if (box != null) {
            box.setOpaque(false);
            box.setForeground(Theme.TEXT);
            Dimension d = UiScale.dim(86, 28);
            box.setPreferredSize(d);
            box.setMinimumSize(d);
            box.setMaximumSize(d);
            east.add(box);
        } else {
            JLabel tag = new JLabel(switch (item.status()) {
                case COMPATIBLE -> plan.sameVersion() ? "Up to date" : "Works as it is";
                case UNKNOWN -> item.canTurnOff() ? "" : "Can't be turned off";
                case MANUAL -> "Download it yourself";
                case NO_VERSION -> "No version";
                case UPDATE -> "";
            }, JLabel.RIGHT);
            tag.setForeground(item.status() == AddonCheck.Status.COMPATIBLE ? Theme.OK : Theme.MUTED);
            tag.setFont(tag.getFont().deriveFont(UiScale.scale(11.5f)));
            east.add(tag);
        }
        JPanel centered = new JPanel(new java.awt.GridBagLayout());
        centered.setOpaque(false);
        centered.add(east);
        row.add(centered, BorderLayout.EAST);
        return row;
    }

    // --- 3. doing it ------------------------------------------------------------------------------------------

    private void apply() {
        if (plan == null || review == null) {
            return;
        }
        if (server.state() != ServerInstance.State.STOPPED) {
            JOptionPane.showMessageDialog(dialog, "The server is running. Stop \"" + server.name() + "\" first.", "Can't update",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }
        Set<String> skip = new HashSet<>();
        Set<String> turnOff = new HashSet<>();
        for (AddonCheck.Item item : plan.addons().items()) {
            JCheckBox box = review.boxes().get(item.key());
            if (box == null) {
                continue;
            }
            if (item.status() == AddonCheck.Status.UPDATE && !box.isSelected()) {
                skip.add(item.key());
            } else if (item.status() != AddonCheck.Status.UPDATE && box.isSelected()) {
                turnOff.add(item.key());
            }
        }
        Path backupDir = review.backup() != null && review.backup().isSelected() ? manager.defaultArchiveDir() : null;
        ServerUpgrade.Options options = new ServerUpgrade.Options(backupDir, skip, turnOff);
        String before = server.profile().version();
        BusyDialog.Outcome<ServerUpgrade.Result> result = BusyDialog.run(dialog, "Updating " + server.name(), "Starting...", false,
                progress -> ServerUpgrade.apply(server, plan, options, progress));
        boolean softwareMoved = !server.profile().version().equals(before);
        if (result.ok() || softwareMoved) {
            changed = true;
            manager.touch();
        }
        if (!result.ok()) {
            String message = String.valueOf(result.failure().getMessage());
            JOptionPane.showMessageDialog(dialog, "<html><body style='width: " + UiScale.scale(420) + "px'>" + escape(message)
                    + (softwareMoved ? "<br><br>The server software was already updated to " + escape(server.profile().version())
                    + ", but updating the mods, plugins and data packs didn't finish." : "<br><br>The server was not changed.")
                    + "</body></html>", "Couldn't update the server", JOptionPane.ERROR_MESSAGE);
            if (softwareMoved) {
                dialog.dispose();
            }
            return;
        }
        doneHolder.removeAll();
        doneHolder.add(buildDone(result.value(), plan), BorderLayout.CENTER);
        doneHolder.revalidate();
        cards.show(stage, "done");
    }

    /** What happened, after an update. */
    JPanel buildDone(ServerUpgrade.Result r, ServerUpgrade.Plan plan) {
        JPanel body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        JPanel column = new ScrollColumn();
        column.setOpaque(false);
        column.add(body, BorderLayout.NORTH);

        boolean problems = !r.addons().failed().isEmpty() || !r.dataPacks().failed().isEmpty() || !r.notTurnedOff().isEmpty();
        addRow(body, Theme.heading(r.softwareChanged() ? "Updated to " + plan.profile().type().displayName() + " " + r.to()
                : "Mods, plugins and data packs updated", 18), 6);
        if (r.softwareChanged()) {
            addRow(body, text("The server now runs <b>" + escape(plan.profile().type().displayName() + " " + r.to()) + "</b>"
                    + (plan.source().build().isBlank() ? "" : " (" + escape(plan.source().build()) + ")") + " on " + escape(r.java()) + ".",
                    Theme.TEXT, 13f), 6);
            if (r.savedJar() != null) {
                addRow(body, pathLine("The old server.jar is saved as " + r.savedJar() + "."), 4);
            }
        }
        if (r.backup() != null) {
            JPanel line = new JPanel(new BorderLayout(UiScale.scale(8), 0));
            line.setOpaque(false);
            line.add(pathLine("A copy of the world is in " + r.backup() + "."), BorderLayout.CENTER);
            ThemedButton show = new ThemedButton("Show", ThemedButton.Kind.DEFAULT);
            show.addActionListener(e -> Folders.open(dialog, r.backup().getParent(), false));
            line.add(show, BorderLayout.EAST);
            addRow(body, line, 10);
        }

        List<String> done = new ArrayList<>();
        r.addons().installed().stream().filter(s -> !s.endsWith("(already installed)")).forEach(done::add);
        r.dataPacks().installed().stream().filter(s -> !s.endsWith("(already installed)")).forEach(done::add);
        if (!done.isEmpty()) {
            addRow(body, text("<b>Updated (" + done.size() + "):</b> " + escape(String.join(", ", done)), Theme.TEXT, 12.5f), 6);
        }
        if (!r.turnedOff().isEmpty()) {
            addRow(body, text("<b>Turned off (" + r.turnedOff().size() + "):</b> " + escape(String.join(", ", r.turnedOff()))
                    + ". They are still in their folders, with .disabled on the name.", Theme.TEXT, 12.5f), 6);
        }
        if (!r.addons().clientOnly().isEmpty() || !r.dataPacks().clientOnly().isEmpty()) {
            List<String> client = new ArrayList<>(r.addons().clientOnly());
            client.addAll(r.dataPacks().clientOnly());
            addRow(body, text("Left out because they are for the game client only: " + escape(String.join(", ", client)) + ".", Theme.MUTED, 12f), 6);
        }
        Map<String, String> failed = new LinkedHashMap<>(r.addons().failed());
        failed.putAll(r.dataPacks().failed());
        failed.putAll(r.notTurnedOff());
        if (!failed.isEmpty()) {
            addRow(body, text("<span style='color:#e0a93a'><b>These didn't work:</b></span>", Theme.TEXT, 12.5f), 2);
            failed.forEach((title, why) -> addRow(body, text(escape(title) + ": " + escape(why), Theme.MUTED, 12f), 2));
            addRow(body, Box.createVerticalStrut(UiScale.scale(4)), 0);
        }
        List<AddonCheck.Item> byHand = plan.addons().withStatus(AddonCheck.Status.MANUAL);
        if (!byHand.isEmpty()) {
            addRow(body, text("<b>Get these from their page yourself.</b> Their authors don't let other apps download them. Put the file in "
                    + "the folder, then press Refresh on its tab.", Theme.TEXT, 12.5f), 4);
            for (AddonCheck.Item item : byHand) {
                JPanel line = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, UiScale.scale(2)));
                line.setOpaque(false);
                JLabel name = new JLabel(item.title() + "  ");
                name.setForeground(Theme.TEXT);
                line.add(name);
                ThemedButton open = new ThemedButton("Open page", ThemedButton.Kind.DEFAULT);
                open.addActionListener(e -> Links.open(dialog, item.download() != null && item.download().page() != null ? item.download().page() : item.page()));
                line.add(open);
                addRow(body, line, 0);
            }
            addRow(body, Box.createVerticalStrut(UiScale.scale(8)), 0);
        }
        for (ModInstaller.Manual m : concat(r.addons().manual(), r.dataPacks().manual())) {
            JPanel line = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, UiScale.scale(2)));
            line.setOpaque(false);
            JLabel name = new JLabel(m.title() + "  ");
            name.setForeground(Theme.TEXT);
            line.add(name);
            ThemedButton open = new ThemedButton("Open page", ThemedButton.Kind.DEFAULT);
            open.addActionListener(e -> Links.open(dialog, m.page()));
            line.add(open);
            addRow(body, line, 0);
        }
        addRow(body, text(r.softwareChanged() && !plan.sameVersion()
                ? "Start the server to finish. The first start on a new Minecraft version takes longer, because the server converts the world."
                : "The changes apply when the server starts.", problems ? Theme.WARN : Theme.MUTED, 12.5f), 0);

        ThemedButton close = new ThemedButton("Close", ThemedButton.Kind.PRIMARY);
        close.addActionListener(e -> dialog.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        buttons.setOpaque(false);
        buttons.add(close);
        JScrollPane scroll = new JScrollPane(column);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        JPanel page = new JPanel(new BorderLayout(0, UiScale.scale(14)));
        page.setOpaque(false);
        page.add(scroll, BorderLayout.CENTER);
        page.add(buttons, BorderLayout.SOUTH);
        return page;
    }

    private static <T> List<T> concat(List<T> a, List<T> b) {
        List<T> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    // --- small helpers ----------------------------------------------------------------------------------------

    private static void addRow(JPanel panel, Component c, int gapAfter) {
        ((JComponent) c).setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(c);
        if (gapAfter > 0) {
            panel.add(Box.createVerticalStrut(UiScale.scale(gapAfter)));
        }
    }

    private static JLabel text(String html, Color color, float size) {
        return text(html, color, size, WIDTH - UiScale.scale(60));
    }

    /** A line that can't wrap, such as a path: it is cut short with the whole of it in the tooltip, never wider than the window. */
    private static JComponent pathLine(String message) {
        JLabel label = new ClippedLabel(message);
        label.setForeground(Theme.MUTED);
        label.setFont(label.getFont().deriveFont(UiScale.scale(12f)));
        JPanel line = new JPanel(new BorderLayout());
        line.setOpaque(false);
        line.add(label, BorderLayout.CENTER);
        return line;
    }

    /** A column that is always as wide as the scroll pane showing it, so what is on its right edge is never cut off. */
    private static final class ScrollColumn extends JPanel implements Scrollable {
        private static final long serialVersionUID = 1L;

        ScrollColumn() {
            super(new BorderLayout());
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
            return ROW_HEIGHT;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
            return Math.max(ROW_HEIGHT, visible.height - ROW_HEIGHT);
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }
    }

    private static JLabel text(String html, Color color, float size, int width) {
        // A table's width is used as it is (unlike a CSS width on the body, which the screen scales on its own and
        // would wrap the text wider than the window). So width has to come in already scaled - every caller above
        // passes one built from the already-scaled WIDTH constant.
        JLabel l = new JLabel("<html><table width='" + width + "' cellpadding='0' cellspacing='0' border='0'><tr><td>" + html
                + "</td></tr></table></html>");
        l.setForeground(color);
        l.setFont(l.getFont().deriveFont(UiScale.scale(size)));
        return l;
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
