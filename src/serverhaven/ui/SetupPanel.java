package serverhaven.ui;

import serverhaven.core.McVersion;
import serverhaven.core.Modpack;
import serverhaven.core.Modrinth;
import serverhaven.core.MojangApi;
import serverhaven.core.ServerManager;
import serverhaven.core.ServerOptions;
import serverhaven.core.ServerSetup;
import serverhaven.core.ServerSetup.Step;
import serverhaven.core.ServerSources;
import serverhaven.core.ServerType;
import serverhaven.core.StartingMods;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.IOException;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The "new server" page: pick the options on the left and press the button. The server is then built in a tab of its
 * own (see {@link SetupJob}), and this form is free again for the next one.
 */
public final class SetupPanel extends JPanel {
    private static final String DEFAULT_NAME = "My Server";

    private final ServerManager manager;
    private final Consumer<ServerSetup.Request> onCreate;

    private final JTextField nameField = new JTextField();
    private final TypeSelector typeSelector = new TypeSelector(this::onTypeChanged);
    private final JLabel typeNote = Theme.hint(" ");
    private final JComboBox<McVersion> versionBox = new JComboBox<>();
    private final JCheckBox snapshotBox = new JCheckBox("Include snapshots");
    private final JLabel versionNote = new ClippedLabel(" ");
    private final JComboBox<ServerSources.Build> buildBox = new JComboBox<>();
    private Form.Row buildRow;
    /** The modpack and mods for a Forge, Fabric or NeoForge server. */
    private final StartingModsField modsField = new StartingModsField(new StartingModsField.Host() {
        @Override
        public void changed() {
            if (modsField.pack() == null) {
                preferredBuild = null;
            }
            showPlan();
        }

        @Override
        public void packChosen(Modpack.Pack pack) {
            matchPack(pack);
        }
    });
    private Form.Row modsRow;
    /** The build a chosen modpack was made for, to be picked in the build list when it is shown. */
    private String preferredBuild;
    private final ThemedButton retryButton = new ThemedButton("Retry", ThemedButton.Kind.DEFAULT);
    private final OptionsFields options = new OptionsFields();
    private final NameListEditor whitelistNames = new NameListEditor();
    private final ThemedButton createButton = new ThemedButton("Create and start server", ThemedButton.Kind.PRIMARY);

    /** The numbered list of what pressing the button does, on the right. */
    private final Map<Step, JLabel> planRows = new EnumMap<>(Step.class);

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
    private final JPanel planList = new JPanel();
    /** The port the form was last filled in with. */
    private int suggestedPort;

    /** {@code onCreate} gets the request for the server to build; it starts the setup before it returns. */
    public SetupPanel(ServerManager manager, Consumer<ServerSetup.Request> onCreate) {
        super(new BorderLayout(0, UiScale.scale(18)));
        this.manager = manager;
        this.onCreate = onCreate;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(UiScale.scale(24), UiScale.scale(28), UiScale.scale(24), UiScale.scale(28)));

        add(buildHeader(), BorderLayout.NORTH);

        JPanel columns = new JPanel(new java.awt.GridBagLayout());
        columns.setOpaque(false);
        java.awt.GridBagConstraints gc = new java.awt.GridBagConstraints();
        gc.fill = java.awt.GridBagConstraints.BOTH;
        gc.weighty = 1;
        gc.gridy = 0;
        gc.gridx = 0;
        gc.weightx = 0.6;
        gc.insets = new java.awt.Insets(0, 0, 0, UiScale.scale(16));
        columns.add(buildFormCard(), gc);
        gc.gridx = 1;
        gc.weightx = 0.4;
        gc.insets = new java.awt.Insets(0, 0, 0, 0);
        columns.add(buildPlanCard(), gc);
        add(columns, BorderLayout.CENTER);

        nameField.setText(suggestName());
        suggestPort();
        createButton.addActionListener(e -> create());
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
                preferredBuild = null;
                updateBuildNote();
                modsField.setBuild(chosenBuild());
            }
        });
        options.whitelistCheckBox().addActionListener(e -> whitelistNames.setEnabled(options.whitelistCheckBox().isSelected()));
        whitelistNames.setEnabled(false);
        options.onRamChange(() -> modsField.setRamMb(options.getRamMb()));
        modsField.setRamMb(options.getRamMb());
        applyType();
        ensureVersions();
    }

    /** Picks a fresh default name, e.g. after a server was created. */
    public void resetForm() {
        nameField.setText(suggestName());
        options.showIcon(null);
        suggestPort();
        modsField.clear();
    }

    /** Switches the form to the type, Minecraft version and loader a modpack was made for. */
    private void matchPack(Modpack.Pack pack) {
        if (!pack.minecraft().isEmpty()) {
            preferredVersion = pack.minecraft();
            boolean snapshot = mojangVersions.stream().anyMatch(v -> v.id().equals(pack.minecraft()) && !v.isRelease());
            if (snapshot) {
                snapshotBox.setSelected(true);
            }
        }
        preferredBuild = pack.loaderVersion().isEmpty() ? null : pack.loaderVersion();
        if (type != pack.loader()) {
            typeSelector.select(pack.loader());
        } else if (versionsByType.containsKey(type)) {
            fillVersions();
        }
    }

    /** Brings the suggested port up to date when the form is shown again, unless the user typed a port of their own. */
    public void refreshSuggestedPort() {
        if (options.getOptions().port() == suggestedPort) {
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
        JPanel p = new JPanel(new BorderLayout(0, UiScale.scale(4)));
        p.setOpaque(false);
        p.add(title, BorderLayout.NORTH);
        p.add(sub, BorderLayout.CENTER);
        return p;
    }

    private JPanel buildFormCard() {
        Form form = new Form();
        form.row("Server name", nameField, "Also the folder name.");

        JPanel typeRow = new JPanel(new BorderLayout(0, UiScale.scale(6)));
        typeRow.setOpaque(false);
        typeRow.add(typeSelector, BorderLayout.NORTH);
        typeRow.add(typeNote, BorderLayout.CENTER);
        form.row("Server type", typeRow, null);

        snapshotBox.setOpaque(false);
        versionNote.setFont(versionNote.getFont().deriveFont(UiScale.scale(11.5f)));
        versionNote.setForeground(Theme.MUTED);
        JPanel options2 = new JPanel(new BorderLayout(UiScale.scale(8), 0));
        options2.setOpaque(false);
        options2.add(snapshotBox, BorderLayout.WEST);
        options2.add(retryButton, BorderLayout.EAST);
        JPanel versionRow = new JPanel(new BorderLayout(0, UiScale.scale(4)));
        versionRow.setOpaque(false);
        versionRow.add(versionBox, BorderLayout.NORTH);
        JPanel under = new JPanel(new BorderLayout(0, UiScale.scale(2)));
        under.setOpaque(false);
        under.add(options2, BorderLayout.NORTH);
        under.add(versionNote, BorderLayout.SOUTH);
        versionRow.add(under, BorderLayout.CENTER);
        form.row("Minecraft version", versionRow, null);
        buildRow = form.row(ServerType.PAPER.buildLabel(), buildBox, " ");
        modsRow = form.row("Mods", modsField, null);

        options.addTo(form, false);
        form.row("Players to whitelist", whitelistNames, "Add yourself, or you can't join.");
        options.addJavaRow(form, true);
        form.finish();

        JScrollPane scroll = Theme.plainScroll(form);

        nameField.setColumns(18);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        actions.setOpaque(false);
        createButton.setFont(createButton.getFont().deriveFont(Font.BOLD, UiScale.scale(14f)));
        actions.add(createButton);

        Card card = new Card(new BorderLayout(0, UiScale.scale(14)));
        card.add(scroll, BorderLayout.CENTER);
        card.add(actions, BorderLayout.SOUTH);
        return card;
    }

    /** What pressing the button will do, step by step, and a note that several servers can be built at once. */
    private JPanel buildPlanCard() {
        planList.setOpaque(false);
        planList.setLayout(new BoxLayout(planList, BoxLayout.Y_AXIS));
        for (Step step : Step.values()) {
            JLabel row = new JLabel();
            row.setForeground(Theme.TEXT);
            row.setBorder(BorderFactory.createEmptyBorder(0, 0, UiScale.scale(9), 0));
            row.setAlignmentX(Component.LEFT_ALIGNMENT);
            planRows.put(step, row);
            planList.add(row);
        }

        JLabel note = new JLabel("<html><body style='width: " + UiScale.scale(240) + "px'>Each server is built in a tab of its own under "
                + "<b>Servers</b>, so you can fill in this form again and create another one straight away.</body></html>");
        note.setForeground(Theme.MUTED);

        JPanel top = new JPanel(new BorderLayout(0, UiScale.scale(14)));
        top.setOpaque(false);
        top.add(Theme.heading("What happens next", 17), BorderLayout.NORTH);
        top.add(planList, BorderLayout.CENTER);
        top.add(note, BorderLayout.SOUTH);

        Card card = new Card(new BorderLayout());
        card.add(top, BorderLayout.NORTH);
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
        modsRow.setVisible(Modrinth.supports(type));
        modsField.setTarget(type, null);
        showPlan();
        buildRow.setVisible(type.hasBuildList());
        if (type.hasBuildList()) {
            buildRow.setLabel(type.buildLabel());
        }
        clearBuilds();
    }

    /** Numbers the steps that pressing the button will go through. */
    private void showPlan() {
        int number = 0;
        for (Step step : Step.values()) {
            JLabel row = planRows.get(step);
            boolean shown = switch (step) {
                case INSTALL -> type.needsInstall();
                case MODS -> Modrinth.supports(type) && !modsField.isEmpty();
                default -> true;
            };
            row.setVisible(shown);
            if (shown) {
                row.setText(++number + ".   " + step.label(type));
            }
        }
        planList.revalidate();
        planList.repaint();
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
        modsField.setTarget(type, v == null ? null : v.id());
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
        modsField.setBuild("");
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
            for (ServerSources.Build b : builds) {
                if (b.id().equals(preferredBuild)) {
                    buildBox.setSelectedItem(b);
                }
            }
        } finally {
            filling = false;
        }
        buildBox.setEnabled(type.canChooseBuild() && buildBox.getItemCount() > 1);
        updateBuildNote();
        modsField.setBuild(chosenBuild());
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
        createButton.setEnabled(versionBox.getItemCount() > 0 && !loadingBuilds);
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

    private void create() {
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

        StartingMods mods = StartingMods.NONE;
        if (Modrinth.supports(type) && !modsField.isEmpty()) {
            mods = chosenMods();
            if (mods == null) {
                return;
            }
        }

        ServerSetup.Request request = new ServerSetup.Request(
                manager.dirFor(nameField.getText()), version, type, chosenBuild(), chosen, options.getRamMb(),
                options.getJavaPath(), names, options.getResourcePack(), options.getPackAddress(), options.getNewIcon(), mods);
        onCreate.accept(request);
        resetForm();
    }

    /** The mods to create the server with, or null if the user has to (or wants to) change something first. */
    private StartingMods chosenMods() {
        String problem = modsField.problem();
        if (problem != null) {
            Object[] answers = {"Switch to what the pack needs", "Cancel"};
            int answer = JOptionPane.showOptionDialog(this, problem + "\nRemove the pack, or switch the server to match it.",
                    "The modpack doesn't fit", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, answers, answers[0]);
            if (answer == 0) {
                matchPack(modsField.pack());
            }
            return null;
        }
        List<String> missing = modsField.unavailableTitles();
        if (!missing.isEmpty()) {
            Object[] answers = {"Create without " + (missing.size() == 1 ? "it" : "them"), "Cancel"};
            int answer = JOptionPane.showOptionDialog(this,
                    "No version for this server: " + String.join(", ", missing) + ".", "Some mods aren't available",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, answers, answers[1]);
            if (answer != 0) {
                return null;
            }
        }
        return modsField.selection();
    }
}
