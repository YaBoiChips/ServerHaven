package serverhaven.ui;

import serverhaven.core.McVersion;
import serverhaven.core.MojangApi;
import serverhaven.core.PortCheck;
import serverhaven.core.ServerInstance;
import serverhaven.core.ServerManager;
import serverhaven.core.ServerOptions;
import serverhaven.core.ServerSetup;
import serverhaven.core.ServerSetup.Status;
import serverhaven.core.ServerSetup.Step;
import serverhaven.core.ServerSources;
import serverhaven.core.ServerType;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The "new server" page: pick the options on the left, press the button, and watch the steps on the right as
 * ServerHaven downloads, generates, configures and launches the server.
 */
public final class SetupPanel extends JPanel {
    private static final String DEFAULT_NAME = "My Server";

    private final ServerManager manager;
    private final Consumer<ServerSetup.Result> onFinished;

    private final JTextField nameField = new JTextField();
    private final TypeSelector typeSelector = new TypeSelector(this::onTypeChanged);
    private final JLabel typeNote = Theme.hint(" ");
    private final JComboBox<McVersion> versionBox = new JComboBox<>();
    private final JCheckBox snapshotBox = new JCheckBox("Include snapshots");
    private final JLabel versionNote = new ClippedLabel(" ");
    private final JComboBox<ServerSources.Build> buildBox = new JComboBox<>();
    private Form.Row buildRow;
    private final ThemedButton retryButton = new ThemedButton("Retry", ThemedButton.Kind.DEFAULT);
    private final OptionsFields options = new OptionsFields();
    private final NameListEditor whitelistNames = new NameListEditor();
    private final ThemedButton createButton = new ThemedButton("Create and start server", ThemedButton.Kind.PRIMARY);

    private final Map<Step, StepRow> rows = new EnumMap<>(Step.class);
    private final JProgressBar bar = new JProgressBar(0, 1000);
    private final JTextArea log = new JTextArea();
    private final ThemedButton cancelButton = new ThemedButton("Cancel", ThemedButton.Kind.DANGER);
    private final Timer spinner = new Timer(80, e -> rows.values().forEach(StepRow::repaintIcon));

    private ServerType type = ServerType.VANILLA;
    /** Mojang's full list of versions. */
    private List<McVersion> mojangVersions = List.of();
    /** What each type supports, once fetched. */
    private final Map<ServerType, List<McVersion>> versionsByType = new EnumMap<>(ServerType.class);
    private List<McVersion> allVersions = List.of();
    /** The version the user last picked. */
    private String preferredVersion;
    private boolean filling;
    /** The versions of each type's own software, keyed by "type/minecraft version". */
    private final Map<String, List<ServerSources.Build>> buildsByVersion = new HashMap<>();
    /** Counts the changes of type or version. */
    private int buildRequest;
    private boolean loadingBuilds;
    private final JPanel stepList = new JPanel();
    private volatile Thread worker;
    private boolean busy;
    /** The port the form was last filled in with. */
    private int suggestedPort;

    public SetupPanel(ServerManager manager, Consumer<ServerSetup.Result> onFinished) {
        super(new BorderLayout(0, 18));
        this.manager = manager;
        this.onFinished = onFinished;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(24, 28, 24, 28));

        add(buildHeader(), BorderLayout.NORTH);

        JPanel columns = new JPanel(new java.awt.GridBagLayout());
        columns.setOpaque(false);
        java.awt.GridBagConstraints gc = new java.awt.GridBagConstraints();
        gc.fill = java.awt.GridBagConstraints.BOTH;
        gc.weighty = 1;
        gc.gridy = 0;
        gc.gridx = 0;
        gc.weightx = 0.6;
        gc.insets = new java.awt.Insets(0, 0, 0, 16);
        columns.add(buildFormCard(), gc);
        gc.gridx = 1;
        gc.weightx = 0.4;
        gc.insets = new java.awt.Insets(0, 0, 0, 0);
        columns.add(buildProgressCard(), gc);
        add(columns, BorderLayout.CENTER);

        nameField.setText(suggestName());
        suggestPort();
        createButton.addActionListener(e -> onCreate());
        retryButton.addActionListener(e -> reloadVersions());
        retryButton.setVisible(false);
        snapshotBox.addActionListener(e -> fillVersions());
        versionBox.addActionListener(e -> {
            if (!filling) {
                McVersion picked = (McVersion) versionBox.getSelectedItem();
                if (picked != null) {
                    preferredVersion = picked.id();
                }
                onVersionSelected();
            }
        });
        buildBox.addActionListener(e -> {
            if (!filling) {
                updateBuildNote();
            }
        });
        options.whitelistCheckBox().addActionListener(e -> whitelistNames.setEnabled(options.whitelistCheckBox().isSelected()));
        whitelistNames.setEnabled(false);
        applyType();
        spinner.start();
        ensureVersions();
    }

    public boolean isBusy() {
        return busy;
    }

    /** Cancels a setup in progress. */
    public Thread cancel() {
        Thread t = worker;
        if (t != null) {
            cancelButton.setEnabled(false);
            cancelButton.setText("Cancelling...");
            t.interrupt();
        }
        return t;
    }

    /** Picks a fresh default name, e.g. after a server was created. */
    public void resetForm() {
        nameField.setText(suggestName());
        options.showIcon(null);
        suggestPort();
    }

    /** Brings the suggested port up to date when the form is shown again, unless the user typed a port of their own. */
    public void refreshSuggestedPort() {
        if (!busy && options.getOptions().port() == suggestedPort) {
            suggestPort();
        }
    }

    private void suggestPort() {
        suggestedPort = manager.suggestPort();
        options.setPort(suggestedPort);
    }

    private JPanel buildHeader() {
        JLabel title = Theme.heading("Create a new server", 24);
        JLabel sub = new JLabel("Choose your settings. Server Haven downloads the server, generates its files, applies your settings and starts it.");
        sub.setForeground(Theme.MUTED);
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setOpaque(false);
        p.add(title, BorderLayout.NORTH);
        p.add(sub, BorderLayout.CENTER);
        return p;
    }

    private JPanel buildFormCard() {
        Form form = new Form();
        form.row("Server name", nameField, "Also the folder name.");

        JPanel typeRow = new JPanel(new BorderLayout(0, 6));
        typeRow.setOpaque(false);
        typeRow.add(typeSelector, BorderLayout.NORTH);
        typeRow.add(typeNote, BorderLayout.CENTER);
        form.row("Server type", typeRow, null);

        snapshotBox.setOpaque(false);
        versionNote.setFont(versionNote.getFont().deriveFont(11.5f));
        versionNote.setForeground(Theme.MUTED);
        JPanel options2 = new JPanel(new BorderLayout(8, 0));
        options2.setOpaque(false);
        options2.add(snapshotBox, BorderLayout.WEST);
        options2.add(retryButton, BorderLayout.EAST);
        JPanel versionRow = new JPanel(new BorderLayout(0, 4));
        versionRow.setOpaque(false);
        versionRow.add(versionBox, BorderLayout.NORTH);
        JPanel under = new JPanel(new BorderLayout(0, 2));
        under.setOpaque(false);
        under.add(options2, BorderLayout.NORTH);
        under.add(versionNote, BorderLayout.SOUTH);
        versionRow.add(under, BorderLayout.CENTER);
        form.row("Minecraft version", versionRow, null);
        buildRow = form.row(ServerType.PAPER.buildLabel(), buildBox, " ");

        options.addTo(form, false);
        form.row("Players to whitelist", whitelistNames, "Add yourself, or you can't join.");
        options.addJavaRow(form, true);
        form.finish();

        JScrollPane scroll = Theme.plainScroll(form);

        nameField.setColumns(18);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        actions.setOpaque(false);
        createButton.setFont(createButton.getFont().deriveFont(Font.BOLD, 14f));
        actions.add(createButton);

        Card card = new Card(new BorderLayout(0, 14));
        card.add(scroll, BorderLayout.CENTER);
        card.add(actions, BorderLayout.SOUTH);
        return card;
    }

    private JPanel buildProgressCard() {
        JPanel steps = stepList;
        steps.setOpaque(false);
        steps.setLayout(new BoxLayout(steps, BoxLayout.Y_AXIS));
        for (Step step : Step.values()) {
            StepRow row = new StepRow(step);
            rows.put(step, row);
            steps.add(row);
        }

        bar.setStringPainted(false);
        bar.setPreferredSize(new Dimension(10, 14));

        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(true);
        log.setFont(Theme.MONO.deriveFont(11.5f));
        log.setMargin(new java.awt.Insets(6, 8, 6, 8));
        JScrollPane logScroll = new JScrollPane(log);
        logScroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER));

        cancelButton.setVisible(false);
        cancelButton.addActionListener(e -> cancel());
        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        south.setOpaque(false);
        south.add(cancelButton);

        JPanel top = new JPanel(new BorderLayout(0, 12));
        top.setOpaque(false);
        top.add(Theme.heading("Processes", 17), BorderLayout.NORTH);
        top.add(steps, BorderLayout.CENTER);
        top.add(bar, BorderLayout.SOUTH);

        Card card = new Card(new BorderLayout(0, 12));
        card.add(top, BorderLayout.NORTH);
        card.add(logScroll, BorderLayout.CENTER);
        card.add(south, BorderLayout.SOUTH);
        return card;
    }

    private void onTypeChanged(ServerType newType) {
        type = newType;
        applyType();
        ensureVersions();
    }

    /** Updates everything that depends on the chosen server type, except the version list itself. */
    private void applyType() {
        typeNote.setText(type.blurb());
        snapshotBox.setVisible(type.offersSnapshots());
        for (Step step : Step.values()) {
            rows.get(step).setTitle(step.label(type));
        }
        rows.get(Step.INSTALL).setVisible(type.needsInstall());
        stepList.revalidate();
        stepList.repaint();
        buildRow.setVisible(type.hasBuildList());
        if (type.hasBuildList()) {
            buildRow.setLabel(type.buildLabel());
        }
        clearBuilds();
    }

    /** Shows the versions for the chosen type, fetching them first if this is the first time. */
    private void ensureVersions() {
        if (mojangVersions.isEmpty()) {
            loadMojangVersions();
            return;
        }
        ServerType wanted = type;
        List<McVersion> known = versionsByType.get(wanted);
        if (known == null && wanted == ServerType.VANILLA) {
            known = mojangVersions;
            versionsByType.put(wanted, known);
        }
        if (known != null) {
            showVersions(known);
            return;
        }

        filling = true;
        versionBox.removeAllItems();
        filling = false;
        retryButton.setVisible(false);
        showNote("Loading " + wanted.displayName() + " versions...", false);
        createButton.setEnabled(false);
        Thread t = new Thread(() -> {
            try {
                List<McVersion> versions = ServerSources.versions(wanted, mojangVersions);
                SwingUtilities.invokeLater(() -> {
                    versionsByType.put(wanted, versions);
                    if (type == wanted) {
                        showVersions(versions);
                    }
                });
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> {
                    if (type == wanted) {
                        showVersionError(e.getMessage());
                    }
                });
            }
        }, "load-" + wanted.id() + "-versions");
        t.setDaemon(true);
        t.start();
    }

    /** Fetches Mojang's version list, the basis for every type's list. */
    private void loadMojangVersions() {
        retryButton.setVisible(false);
        showNote("Loading versions from Mojang...", false);
        createButton.setEnabled(false);
        Thread t = new Thread(() -> {
            try {
                List<McVersion> versions = MojangApi.fetchVersions();
                SwingUtilities.invokeLater(() -> {
                    mojangVersions = versions;
                    ensureVersions();
                });
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> showVersionError(e.getMessage()));
            }
        }, "load-versions");
        t.setDaemon(true);
        t.start();
    }

    private void reloadVersions() {
        versionsByType.remove(type);
        ensureVersions();
    }

    private void showVersions(List<McVersion> versions) {
        allVersions = versions;
        retryButton.setVisible(false);
        fillVersions();
        updateCreateEnabled();
    }

    private void showVersionError(String message) {
        showNote(message, true);
        retryButton.setVisible(true);
    }

    private void fillVersions() {
        filling = true;
        try {
            versionBox.removeAllItems();
            boolean snapshots = type.offersSnapshots() && snapshotBox.isSelected();
            for (McVersion v : allVersions) {
                if (v.isRelease() || snapshots) {
                    versionBox.addItem(v);
                }
            }
            if (preferredVersion != null) {
                for (int i = 0; i < versionBox.getItemCount(); i++) {
                    if (versionBox.getItemAt(i).id().equals(preferredVersion)) {
                        versionBox.setSelectedIndex(i);
                        break;
                    }
                }
            }
        } finally {
            filling = false;
        }
        onVersionSelected();
    }

    /** Everything that depends on which Minecraft version is picked. */
    private void onVersionSelected() {
        McVersion v = (McVersion) versionBox.getSelectedItem();
        updateVersionNote();
        options.setMinecraftVersion(v == null ? null : v.id());
        loadBuilds();
    }

    private void updateVersionNote() {
        McVersion v = (McVersion) versionBox.getSelectedItem();
        if (v == null) {
            return;
        }
        if (type == ServerType.VANILLA && v.hasKnownSecurityIssues()) {
            showNote("Old version with known security holes. Not for public servers.", true);
        } else {
            showNote(type == ServerType.VANILLA ? "Latest release is the default."
                    : "Newest version " + type.displayName() + " supports is the default.", false);
        }
    }

    private void clearBuilds() {
        buildRequest++;
        loadingBuilds = false;
        filling = true;
        try {
            buildBox.removeAllItems();
        } finally {
            filling = false;
        }
        buildBox.setEnabled(false);
        buildRow.setHint(" ");
        updateCreateEnabled();
    }

    /** Fetches (or recalls) the builds of the chosen type for the chosen Minecraft version. */
    private void loadBuilds() {
        clearBuilds();
        McVersion v = (McVersion) versionBox.getSelectedItem();
        ServerType wanted = type;
        if (!wanted.hasBuildList() || v == null) {
            return;
        }
        String key = wanted.id() + "/" + v.id();
        List<ServerSources.Build> known = buildsByVersion.get(key);
        if (known != null) {
            showBuilds(known);
            return;
        }
        int request = buildRequest;
        loadingBuilds = true;
        buildRow.setHint("Loading " + wanted.displayName() + " versions...", false);
        updateCreateEnabled();
        Thread t = new Thread(() -> {
            try {
                List<ServerSources.Build> builds = ServerSources.builds(wanted, v);
                SwingUtilities.invokeLater(() -> {
                    buildsByVersion.put(key, builds);
                    if (request == buildRequest) {
                        showBuilds(builds);
                    }
                });
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> {
                    if (request == buildRequest) {
                        loadingBuilds = false;
                        buildRow.setHint("Couldn't load the list (" + e.getMessage() + "). The newest one will be used.", true);
                        updateCreateEnabled();
                    }
                });
            }
        }, "load-" + wanted.id() + "-builds");
        t.setDaemon(true);
        t.start();
    }

    private void showBuilds(List<ServerSources.Build> builds) {
        loadingBuilds = false;
        filling = true;
        try {
            buildBox.removeAllItems();
            ServerSources.Build preferred = null;
            for (ServerSources.Build b : builds) {
                buildBox.addItem(b);
                if (b.preferred() && preferred == null) {
                    preferred = b;
                }
            }
            if (preferred != null) {
                buildBox.setSelectedItem(preferred);
            }
        } finally {
            filling = false;
        }
        buildBox.setEnabled(!busy && type.canChooseBuild() && buildBox.getItemCount() > 1);
        updateBuildNote();
        updateCreateEnabled();
    }

    private void updateBuildNote() {
        ServerSources.Build picked = (ServerSources.Build) buildBox.getSelectedItem();
        if (picked != null && picked.experimental()) {
            buildRow.setHint("Experimental build. Expect bugs; not for real servers.", true);
            return;
        }
        buildRow.setHint(switch (type) {
            case VANILLA -> " ";
            case SPIGOT -> "BuildTools always compiles the newest build.";
            case PAPER -> "Newest stable build is selected by default.";
            case FABRIC -> "Newest stable loader is selected by default.";
            case FORGE -> "The recommended version is selected by default.";
            case NEOFORGE -> "The newest non-beta version is selected by default.";
        }, false);
    }

    /** The build to install: its id, or blank for "whatever is newest". */
    private String chosenBuild() {
        ServerSources.Build b = (ServerSources.Build) buildBox.getSelectedItem();
        return type.canChooseBuild() && b != null ? b.id() : "";
    }

    private void updateCreateEnabled() {
        createButton.setEnabled(!busy && versionBox.getItemCount() > 0 && !loadingBuilds);
    }

    private void showNote(String text, boolean warning) {
        versionNote.setForeground(warning ? Theme.WARN : Theme.MUTED);
        versionNote.setText(text);
    }

    private String suggestName() {
        if (manager.validateName(DEFAULT_NAME) == null) {
            return DEFAULT_NAME;
        }
        for (int i = 2; i < 1000; i++) {
            String candidate = DEFAULT_NAME + " " + i;
            if (manager.validateName(candidate) == null) {
                return candidate;
            }
        }
        return DEFAULT_NAME;
    }

    private void onCreate() {
        String problem = manager.validateName(nameField.getText());
        if (problem != null) {
            JOptionPane.showMessageDialog(this, problem, "Check the server name", JOptionPane.WARNING_MESSAGE);
            nameField.requestFocusInWindow();
            return;
        }
        McVersion version = (McVersion) versionBox.getSelectedItem();
        if (version == null) {
            JOptionPane.showMessageDialog(this, "Pick a Minecraft version first.", "No version selected", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String optionProblem = options.problem();
        if (optionProblem != null) {
            JOptionPane.showMessageDialog(this, optionProblem, "Check the settings", JOptionPane.WARNING_MESSAGE);
            return;
        }
        ServerOptions chosen = options.getOptions();
        List<String> names = chosen.whitelist() ? whitelistNames.getNames() : List.of();
        if (chosen.whitelist() && names.isEmpty()) {
            int answer = JOptionPane.showConfirmDialog(this,
                    "The whitelist is on but nobody is on it, so no one (including you) will be able to join.\n\nCreate the server anyway?",
                    "Empty whitelist", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (answer != JOptionPane.YES_OPTION) {
                return;
            }
        }

        ServerSetup.Request request = new ServerSetup.Request(
                manager.dirFor(nameField.getText()), version, type, chosenBuild(), chosen, options.getRamMb(),
                options.getJavaPath(), names, options.getResourcePack(), options.getPackAddress(), options.getNewIcon());
        setBusy(true);
        resetProgress();

        Thread t = new Thread(() -> {
            try {
                ServerSetup.Result result = ServerSetup.run(request, new Bridge(type));
                SwingUtilities.invokeLater(() -> finished(result, null, false));
            } catch (InterruptedException e) {
                SwingUtilities.invokeLater(() -> finished(null, null, true));
            } catch (IOException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> finished(null, e, false));
            }
        }, "server-setup");
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    private void finished(ServerSetup.Result result, Exception error, boolean cancelled) {
        worker = null;
        setBusy(false);
        bar.setIndeterminate(false);
        bar.setValue(0);
        if (cancelled) {
            appendLog("Setup cancelled. Nothing was kept.");
            resetProgress();
        } else if (error != null) {
            appendLog("Setup failed: " + error.getMessage());
            JOptionPane.showMessageDialog(this, error.getMessage(), "Setup failed", JOptionPane.ERROR_MESSAGE);
        } else {
            if (!result.launched() && result.eulaDeclined()) {
                JOptionPane.showMessageDialog(this,
                        "The server was created, but it can't start until you accept the Minecraft EULA.\n"
                                + "Press Start on its page and you'll be asked again.",
                        "EULA not accepted", JOptionPane.INFORMATION_MESSAGE);
            } else if (!result.launched()) {
                JOptionPane.showMessageDialog(this,
                        "The server was created but not started.\n"
                                + "Change its port in Settings (or stop the other server), then press Start on its page.",
                        "Server not started", JOptionPane.INFORMATION_MESSAGE);
            }
            onFinished.accept(result);
            resetForm();
        }
    }

    private void setBusy(boolean busy) {
        this.busy = busy;
        updateCreateEnabled();
        nameField.setEnabled(!busy);
        typeSelector.setEnabled(!busy);
        versionBox.setEnabled(!busy);
        buildBox.setEnabled(!busy && type.canChooseBuild() && buildBox.getItemCount() > 1);
        snapshotBox.setEnabled(!busy);
        options.setEnabled(!busy);
        whitelistNames.setEnabled(!busy && options.whitelistCheckBox().isSelected());
        cancelButton.setVisible(busy);
        cancelButton.setEnabled(true);
        cancelButton.setText("Cancel");
    }

    private void resetProgress() {
        rows.values().forEach(r -> r.set(Status.PENDING, ""));
        bar.setIndeterminate(false);
        bar.setValue(0);
        bar.setStringPainted(false);
        log.setText("");
    }

    private void appendLog(String line) {
        log.append(line + "\n");
        String text = log.getText();
        if (text.length() > 60_000) {
            log.setText(text.substring(text.length() - 40_000));
        }
        log.setCaretPosition(log.getDocument().getLength());
    }

    /** Receives progress from the setup thread and shows it on the event thread. */
    private final class Bridge implements ServerSetup.Ui {
        private final ServerType kind;

        Bridge(ServerType kind) {
            this.kind = kind;
        }

        @Override
        public void output(String line) {
            SwingUtilities.invokeLater(() -> appendLog(line));
        }

        @Override
        public void stepChanged(Step step, Status status, String detail) {
            SwingUtilities.invokeLater(() -> {
                rows.get(step).set(status, detail == null ? "" : detail);
                if (status == Status.RUNNING) {
                    bar.setStringPainted(false);
                    bar.setIndeterminate(step != Step.DOWNLOAD);
                    if (step == Step.DOWNLOAD) {
                        bar.setValue(0);
                    }
                } else if (status == Status.DONE || status == Status.FAILED) {
                    bar.setIndeterminate(false);
                    bar.setStringPainted(false);
                }
                appendLog("[" + step.label(kind) + "] " + status.name().toLowerCase() + (detail == null || detail.isBlank() ? "" : ": " + detail));
            });
        }

        @Override
        public void downloadProgress(long done, long total) {
            SwingUtilities.invokeLater(() -> {
                if (total > 0) {
                    bar.setIndeterminate(false);
                    bar.setValue((int) (done * 1000 / total));
                    bar.setStringPainted(true);
                    bar.setString(String.format("%.1f / %.1f MB", done / 1048576.0, total / 1048576.0));
                } else {
                    bar.setIndeterminate(true);
                }
            });
        }

        @Override
        public void instanceCreated(ServerInstance instance) {
            instance.attach(new ServerInstance.Listener() {
                @Override
                public void onLine(String line) {
                    SwingUtilities.invokeLater(() -> appendLog(line));
                }
            });
        }

        @Override
        public boolean confirmStart(ServerInstance instance) throws InterruptedException {
            boolean[] go = {true};
            try {
                SwingUtilities.invokeAndWait(() -> {
                    String conflict = PortCheck.conflict(instance, manager.servers(), true);
                    go[0] = conflict == null || PortDialog.confirmStart(SetupPanel.this, instance.name(), conflict);
                });
            } catch (InvocationTargetException e) {
                throw new IllegalStateException(e.getCause());
            }
            return go[0];
        }

        @Override
        public boolean askEula() throws InterruptedException {
            boolean[] accepted = {false};
            try {
                SwingUtilities.invokeAndWait(() -> accepted[0] = EulaDialog.ask(SetupPanel.this));
            } catch (InvocationTargetException e) {
                throw new IllegalStateException(e.getCause());
            }
            return accepted[0];
        }
    }

    /** One line in the step list: icon, title and a short detail line. */
    private static final class StepRow extends JPanel {
        private final Icons.StepIcon icon = new Icons.StepIcon();
        private final JLabel iconLabel = new JLabel(icon);
        private final JLabel title;
        private final JLabel detail = Theme.hint(" ");

        StepRow(Step step) {
            super(new BorderLayout(10, 0));
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(0, 0, 8, 0));
            title = new JLabel(step.label());
            title.setForeground(Theme.MUTED);
            iconLabel.setVerticalAlignment(JLabel.TOP);

            JPanel text = new JPanel(new BorderLayout(0, 1));
            text.setOpaque(false);
            text.add(title, BorderLayout.NORTH);
            text.add(detail, BorderLayout.CENTER);
            add(iconLabel, BorderLayout.WEST);
            add(text, BorderLayout.CENTER);
            setAlignmentX(Component.LEFT_ALIGNMENT);
        }

        void setTitle(String text) {
            title.setText(text);
        }

        void set(Status status, String text) {
            icon.setStatus(status);
            title.setForeground(status == Status.PENDING || status == Status.SKIPPED ? Theme.MUTED : Theme.TEXT);
            detail.setForeground(status == Status.FAILED ? Theme.DANGER : Theme.MUTED);
            detail.setText(text.isBlank() ? " " : abbreviate(text));
            iconLabel.repaint();
        }

        void repaintIcon() {
            iconLabel.repaint();
        }

        private static String abbreviate(String s) {
            String oneLine = s.replace('\n', ' ');
            return oneLine.length() > 90 ? oneLine.substring(0, 87) + "..." : oneLine;
        }
    }
}
