package serverhaven.ui;

import serverhaven.core.JavaRuntimes;
import serverhaven.core.ResourcePacks;
import serverhaven.core.ServerOptions;
import serverhaven.core.SystemInfo;
import serverhaven.core.Worlds;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.DecimalFormat;
import java.util.concurrent.ExecutionException;

/**
 * The settings every server has: port, game mode, difficulty, world, resource pack, render and simulation distance,
 * RAM, message of the day, icon, player cap, spawn protection, flight, the Nether, command blocks and the whitelist.
 */
public final class OptionsFields {
    private static final int RAM_STEP_MB = 256;
    private static final int MIN_RAM_MB = 512;
    private static final String SIMULATION_HINT = "Chunks that run mobs and crops. Lower = less lag.";
    private static final String SIMULATION_UNSUPPORTED = "Only exists in Minecraft 1.18 and newer.";
    private static final String PORT_HINT = "From " + ServerOptions.MIN_PORT + " to " + ServerOptions.MAX_PORT
            + ". One server per port.";
    private static final String WORLD_HINT = "Names the folder the world is saved in.";
    private static final String PACK_HINT = "Offered to players when they join. Folder or .zip.";

    private final NumberField port = new NumberField(ServerOptions.MIN_PORT, ServerOptions.MAX_PORT, ServerOptions.DEFAULT_PORT);
    private final JComboBox<ServerOptions.GameMode> gameMode = new JComboBox<>(ServerOptions.GameMode.values());
    private final JComboBox<ServerOptions.Difficulty> difficulty = new JComboBox<>(ServerOptions.Difficulty.values());
    private final JComboBox<String> levelName = new JComboBox<>();
    private final ThemedButton browseWorld = new ThemedButton("Browse...", ThemedButton.Kind.DEFAULT);
    private final JTextField resourcePack = new JTextField();
    private final ThemedButton packFolder = smallButton("Folder...");
    private final ThemedButton packZip = smallButton("Zip...");
    private final ThemedButton packClear = smallButton("Clear");
    private final JTextField packAddress = new JTextField();
    private final JSlider viewDistance = new JSlider(2, 32, ServerOptions.DEFAULTS.viewDistance());
    private final JLabel viewDistanceValue = new JLabel();
    private final JSlider simulationDistance = new JSlider(ServerOptions.MIN_SIMULATION_DISTANCE,
            ServerOptions.MAX_SIMULATION_DISTANCE, ServerOptions.DEFAULTS.simulationDistance());
    private final JLabel simulationDistanceValue = new JLabel();
    private final JSlider ram;
    private final JLabel ramValue = new JLabel();
    private final JTextField motd = new JTextField(ServerOptions.DEFAULTS.motd());
    private final IconPicker icon = new IconPicker(this::updateIconHint);
    private final NumberField maxPlayers = new NumberField(1, 1000, ServerOptions.DEFAULTS.maxPlayers());
    private final NumberField spawnProtection = new NumberField(0, ServerOptions.MAX_SPAWN_PROTECTION,
            ServerOptions.DEFAULTS.spawnProtection());
    private final JCheckBox allowFlight = new JCheckBox();
    private final JCheckBox allowNether = new JCheckBox();
    private final JCheckBox commandBlocks = new JCheckBox();
    private final JCheckBox whitelist = new JCheckBox();
    private final JTextField javaPath = new JTextField();
    private final ThemedButton browseJava = new ThemedButton("Browse...", ThemedButton.Kind.DEFAULT);
    private final int physicalMb = SystemInfo.totalMemoryMb();

    private Form.Row simulationRow;
    private Form.Row portRow;
    private Form.Row iconRow;
    private Form.Row levelRow;
    private Form.Row packRow;
    private Form.Row packAddressRow;
    private Form.Row javaRow;
    private boolean javaAutomatic;
    private String minecraftVersion;
    private boolean allEnabled = true;
    private boolean simulationSupported = true;
    /** The server's folder, once there is one. */
    private Path serverDir;
    private boolean copyingWorld;
    private String lanAddress;

    public OptionsFields() {
        int maxMb = Math.max(2048, Math.min(32 * 1024, physicalMb - 1536));
        ram = new JSlider(MIN_RAM_MB / RAM_STEP_MB, maxMb / RAM_STEP_MB, 2048 / RAM_STEP_MB);

        viewDistance.addChangeListener(e -> updateLabels());
        simulationDistance.addChangeListener(e -> updateLabels());
        ram.addChangeListener(e -> updateLabels());
        motd.setColumns(18);
        javaPath.setColumns(18);
        resourcePack.setColumns(10);
        packAddress.setColumns(10);
        levelName.setEditable(true);
        motd.setToolTipText("Shown in the multiplayer server list. Type \\n for a line break.");
        for (JCheckBox box : new JCheckBox[] {allowFlight, allowNether, commandBlocks, whitelist}) {
            box.setOpaque(false);
        }
        port.setToolTipText("The port players connect to, from " + ServerOptions.MIN_PORT + " to " + ServerOptions.MAX_PORT
                + ". Each server running at the same time needs its own.");
        gameMode.setToolTipText("What new players start in. Players who have joined before keep the mode they were in.");
        difficulty.setToolTipText("How hard the world is: mob damage, hunger and whether hostile mobs spawn.");
        allowFlight.setToolTipText("Without this, the server kicks anyone it thinks is flying. "
                + "Mods and plugins that add flight need it on.");
        allowNether.setToolTipText("Off disables Nether portals.");
        commandBlocks.setToolTipText("Off stops every command block from running.");
        packAddress.setToolTipText("The address players download the resource pack from. Players on your own network "
                + "can use this PC's network address. Players over the internet need your public address (or a host name) "
                + "and the pack's port (8099) forwarded on your router. Add :port to use a different port.");
        resourcePack.getDocument().addDocumentListener(new SimpleDocumentListener(this::updatePackRows));
        packFolder.addActionListener(e -> choosePack(true));
        packZip.addActionListener(e -> choosePack(false));
        packClear.addActionListener(e -> resourcePack.setText(""));
        browseWorld.addActionListener(e -> browseForWorld());
        browseWorld.setVisible(false);
        setOptions(ServerOptions.DEFAULTS);
        updateLabels();
    }

    public void addTo(Form form, boolean includeJava) {
        form.row("Render distance", sliderRow(viewDistance, viewDistanceValue),
                "Chunks players can see. Higher = more CPU and RAM.");
        simulationRow = form.row("Simulation distance", sliderRow(simulationDistance, simulationDistanceValue),
                SIMULATION_HINT);
        form.row("Memory (RAM)", sliderRow(ram, ramValue),
                "Your PC has " + formatRam(physicalMb) + ". 2-4 GB suits most servers.");
        form.row("Message of the day", motd, "Shown in the server list. \\n makes a new line.");
        iconRow = form.row("Server icon", icon, icon.hint());
        updateIconHint();
        JPanel players = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        players.setOpaque(false);
        players.add(maxPlayers);
        form.row("Max players", players, null);
        JPanel portBox = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        portBox.setOpaque(false);
        portBox.add(port);
        portRow = form.row("Server port", portBox, PORT_HINT);
        form.row("Game mode", comboBox(gameMode), "What new players start in.");
        form.row("Difficulty", comboBox(difficulty), "Mob damage and hunger. Peaceful: no hostile mobs.");

        JPanel world = new JPanel(new BorderLayout(UiScale.scale(8), 0));
        world.setOpaque(false);
        world.add(levelName, BorderLayout.CENTER);
        world.add(browseWorld, BorderLayout.EAST);
        levelRow = form.row("World folder", world, WORLD_HINT);

        JPanel pack = new JPanel(new BorderLayout(0, UiScale.scale(6)));
        pack.setOpaque(false);
        JPanel packButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, UiScale.scale(6), 0));
        packButtons.setOpaque(false);
        packButtons.add(packFolder);
        packButtons.add(packZip);
        packButtons.add(packClear);
        pack.add(resourcePack, BorderLayout.NORTH);
        pack.add(packButtons, BorderLayout.CENTER);
        packRow = form.row("Resource pack", pack, PACK_HINT);
        packAddressRow = form.row("Pack address", packAddress, " ");

        JPanel spawn = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        spawn.setOpaque(false);
        spawn.add(spawnProtection);
        form.row("Spawn protection", spawn, "Radius in blocks only ops can change. 0 = off.");
        form.check("Allow flight", allowFlight);
        form.check("Allow Nether", allowNether);
        form.check("Command blocks", commandBlocks);
        form.check("Whitelist", whitelist);
        if (includeJava) {
            addJavaRow(form, false);
        }
        updateSimulationRow();
        updatePackRows();
        updateWorldRow();
    }

    /** Tells the fields which Minecraft version the server runs. */
    public void setMinecraftVersion(String versionId) {
        simulationSupported = ServerOptions.supportsSimulationDistance(versionId);
        updateSimulationRow();
        minecraftVersion = versionId;
        updateJavaHint();
    }

    /** Tells the fields which folder the server lives in. */
    public void setServerDir(Path dir) {
        serverDir = dir;
        icon.setExistingServer(dir != null);
        refreshWorlds();
        updateWorldRow();
    }

    private void updateJavaHint() {
        if (javaRow == null || !javaAutomatic) {
            return;
        }
        var needed = JavaRuntimes.guessRequired(minecraftVersion);
        javaRow.setHint(needed.isPresent()
                ? "Blank: Server Haven sets up Java " + needed.getAsInt() + " for you."
                : "Blank: Server Haven sets up the right Java for you.");
    }

    private void updateSimulationRow() {
        simulationDistance.setEnabled(allEnabled && simulationSupported);
        simulationDistanceValue.setForeground(simulationSupported ? Theme.TEXT : Theme.MUTED);
        if (simulationRow != null) {
            simulationRow.setHint(simulationSupported ? SIMULATION_HINT : SIMULATION_UNSUPPORTED);
        }
    }

    private void updateWorldRow() {
        browseWorld.setVisible(serverDir != null);
        browseWorld.setEnabled(allEnabled && !copyingWorld);
        if (levelRow != null) {
            levelRow.setHint(serverDir == null ? WORLD_HINT
                    : "Pick one of this server's worlds, bring one in with Browse, or type a new name.");
        }
    }

    /** Fills the world box with the worlds in the server's folder, keeping what is typed. */
    private void refreshWorlds() {
        String current = getLevelName();
        levelName.removeAllItems();
        for (String world : Worlds.list(serverDir)) {
            levelName.addItem(world);
        }
        levelName.setSelectedItem(current);
    }

    /** The "Browse..." button of the world box: choose a world folder anywhere on this PC. */
    private void browseForWorld() {
        if (serverDir == null) {
            return;
        }
        Path home = serverDir.toAbsolutePath().normalize();
        JFileChooser chooser = new JFileChooser(home.toFile());
        chooser.setDialogTitle("Choose a world folder (the one that contains level.dat)");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(browseWorld) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path chosen = chooser.getSelectedFile().toPath().toAbsolutePath().normalize();
        if (!Worlds.isWorld(chosen)) {
            JOptionPane.showMessageDialog(browseWorld, "That folder isn't a Minecraft world: it has no level.dat in it.\n"
                    + "Choose the world's own folder.", "Not a world", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (home.equals(chosen.getParent())) {
            String name = chosen.getFileName().toString();
            String problem = ServerOptions.levelNameProblem(name);
            if (problem != null) {
                JOptionPane.showMessageDialog(browseWorld, "The folder \"" + name + "\" can't be used as it is.\n" + problem
                        + "\nRename the folder and try again.", "Can't use this folder name", JOptionPane.WARNING_MESSAGE);
                return;
            }
            setLevelName(name);
            return;
        }
        int answer = JOptionPane.showConfirmDialog(browseWorld,
                "A server only loads worlds from its own folder, so Server Haven will copy \"" + chosen.getFileName()
                        + "\" into\n" + home + "\nThe original isn't changed. Big worlds take a while to copy.\n\nCopy it now?",
                "Copy the world into the server", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer == JOptionPane.OK_OPTION) {
            copyWorld(home, chosen);
        }
    }

    private void copyWorld(Path home, Path source) {
        copyingWorld = true;
        updateWorldRow();
        JProgressBar bar = new JProgressBar();
        bar.setIndeterminate(true);
        JPanel body = new JPanel(new BorderLayout(0, UiScale.scale(10)));
        body.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(16), UiScale.scale(20), UiScale.scale(16), UiScale.scale(20)));
        body.add(new JLabel("Copying \"" + source.getFileName() + "\"..."), BorderLayout.NORTH);
        body.add(bar, BorderLayout.CENTER);
        JDialog busy = new JDialog(SwingUtilities.getWindowAncestor(browseWorld), "Copying the world", Dialog.ModalityType.MODELESS);
        busy.setContentPane(body);
        busy.setSize(UiScale.dim(340, 120));
        busy.setLocationRelativeTo(browseWorld);
        busy.setVisible(true);

        new SwingWorker<String, Void>() {
            @Override
            protected String doInBackground() throws Exception {
                return Worlds.copyInto(home, source);
            }

            @Override
            protected void done() {
                busy.dispose();
                copyingWorld = false;
                updateWorldRow();
                try {
                    String name = get();
                    refreshWorlds();
                    setLevelName(name);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    JOptionPane.showMessageDialog(browseWorld, "Couldn't copy the world:\n" + e.getCause().getMessage(),
                            "Copy failed", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void choosePack(boolean folder) {
        String current = getResourcePack();
        Path start = null;
        try {
            start = current.isEmpty() ? null : Path.of(current).toAbsolutePath().getParent();
        } catch (java.nio.file.InvalidPathException ignored) { }
        JFileChooser chooser = new JFileChooser(start != null && Files.isDirectory(start) ? start.toFile() : null);
        if (folder) {
            chooser.setDialogTitle("Choose the resource pack folder (the one that contains pack.mcmeta)");
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        } else {
            chooser.setDialogTitle("Choose a resource pack zip");
            chooser.setFileFilter(new FileNameExtensionFilter("Zip files (*.zip)", "zip"));
        }
        if (chooser.showOpenDialog(resourcePack) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        String path = chooser.getSelectedFile().getAbsolutePath();
        String problem = ResourcePacks.problem(path);
        if (problem != null) {
            JOptionPane.showMessageDialog(resourcePack, problem, "Not a resource pack", JOptionPane.WARNING_MESSAGE);
            return;
        }
        resourcePack.setText(path);
    }

    /** Hides the pack address until there is a pack, and says what will happen to the chosen one. */
    private void updatePackRows() {
        String pack = getResourcePack();
        if (packAddressRow != null) {
            if (lanAddress == null) {
                lanAddress = ResourcePacks.lanAddress();
            }
            packAddressRow.setVisible(!pack.isEmpty());
            packAddressRow.setHint("Blank = this PC's network address (" + lanAddress + ").");
        }
        if (packRow != null) {
            if (pack.isEmpty()) {
                packRow.setHint(PACK_HINT);
            } else if (isFolder(pack)) {
                packRow.setHint("A folder: zipped each time the server starts.");
            } else {
                packRow.setHint("A zip: shared with players while the server runs.");
            }
        }
        packClear.setEnabled(allEnabled && !pack.isEmpty());
    }

    private static boolean isFolder(String path) {
        try {
            return Files.isDirectory(Path.of(path));
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
    }

    /** The optional "which java to run it with" row. */
    public void addJavaRow(Form form, boolean automatic) {
        javaAutomatic = automatic;
        JPanel row = new JPanel(new BorderLayout(UiScale.scale(8), 0));
        row.setOpaque(false);
        browseJava.addActionListener(e -> {
            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("Choose a java executable");
            if (chooser.showOpenDialog(row) == JFileChooser.APPROVE_OPTION) {
                javaPath.setText(chooser.getSelectedFile().getAbsolutePath());
            }
        });
        row.add(javaPath, BorderLayout.CENTER);
        row.add(browseJava, BorderLayout.EAST);
        javaRow = form.row("Java executable", row,
                "Blank = Server Haven's own Java (version " + Runtime.version().feature() + ").");
        updateJavaHint();
    }

    /** What is wrong with the values as they stand, as a message for the user, or null if they can be saved. */
    public String problem() {
        String world = ServerOptions.levelNameProblem(getLevelName());
        if (world != null) {
            return world;
        }
        return ResourcePacks.problem(getResourcePack());
    }

    public ServerOptions getOptions() {
        return new ServerOptions(
                motd.getText(),
                maxPlayers.getValue(),
                viewDistance.getValue(),
                simulationDistance.getValue(),
                spawnProtection.getValue(),
                allowFlight.isSelected(),
                allowNether.isSelected(),
                commandBlocks.isSelected(),
                whitelist.isSelected(),
                port.getValue(),
                (ServerOptions.GameMode) gameMode.getSelectedItem(),
                (ServerOptions.Difficulty) difficulty.getSelectedItem(),
                getLevelName());
    }

    public void setOptions(ServerOptions o) {
        motd.setText(o.motd());
        maxPlayers.setValue(o.maxPlayers());
        viewDistance.setValue(Math.max(2, Math.min(32, o.viewDistance())));
        simulationDistance.setValue(Math.max(ServerOptions.MIN_SIMULATION_DISTANCE,
                Math.min(ServerOptions.MAX_SIMULATION_DISTANCE, o.simulationDistance())));
        spawnProtection.setValue(o.spawnProtection());
        allowFlight.setSelected(o.allowFlight());
        allowNether.setSelected(o.allowNether());
        commandBlocks.setSelected(o.commandBlocks());
        whitelist.setSelected(o.whitelist());
        port.setValue(o.port());
        updatePortHint(o.port());
        gameMode.setSelectedItem(o.gameMode());
        difficulty.setSelectedItem(o.difficulty());
        setLevelName(o.levelName());
    }

    public int getRamMb() {
        return ram.getValue() * RAM_STEP_MB;
    }

    public void setRamMb(int mb) {
        ram.setValue(Math.max(ram.getMinimum(), Math.min(ram.getMaximum(), mb / RAM_STEP_MB)));
    }

    /** Runs {@code action} whenever the memory slider moves. */
    void onRamChange(Runnable action) {
        ram.addChangeListener(e -> action.run());
    }

    /** Sets the port box, e.g. to a free one for a new server. */
    public void setPort(int value) {
        port.setValue(value);
        updatePortHint(port.getValue());
    }

    /** Warns under the port box when a server's own port was outside the allowed range and has been moved into it. */
    private void updatePortHint(int requested) {
        if (portRow == null) {
            return;
        }
        boolean outside = requested < ServerOptions.MIN_PORT || requested > ServerOptions.MAX_PORT;
        if (outside) {
            portRow.setHint("Was on port " + requested + ", outside the range. Saving changes it.", true);
        } else {
            portRow.setHint(PORT_HINT);
        }
    }

    public String getLevelName() {
        Object typed = levelName.getEditor().getItem();
        return typed == null ? "" : typed.toString().strip();
    }

    public void setLevelName(String name) {
        levelName.setSelectedItem(name == null || name.isBlank() ? ServerOptions.DEFAULT_LEVEL_NAME : name);
    }

    /** The folder or zip chosen as the resource pack, or an empty string for none. */
    public String getResourcePack() {
        return resourcePack.getText().strip();
    }

    /** The address players download the pack from; blank means this PC's network address. */
    public String getPackAddress() {
        return packAddress.getText().strip();
    }

    public void setResourcePack(String pack, String address) {
        resourcePack.setText(pack == null ? "" : pack);
        packAddress.setText(address == null ? "" : address);
        updatePackRows();
    }

    /** Shows the icon the server has now (null for none) and drops any image chosen but not yet used. */
    public void showIcon(BufferedImage current) {
        icon.reset(current);
    }

    /** The new 64 x 64 icon chosen for the server, or null if none was chosen. */
    public BufferedImage getNewIcon() {
        return icon.newIcon();
    }

    /** Whether the user asked for the server's icon to be removed. */
    public boolean isIconRemoved() {
        return icon.removalRequested();
    }

    private void updateIconHint() {
        if (iconRow != null) {
            iconRow.setHint(icon.hint(), icon.hintIsWarning());
        }
    }

    public String getJavaPath() {
        return javaPath.getText().strip();
    }

    public void setJavaPath(String path) {
        javaPath.setText(path == null ? "" : path);
    }

    public javax.swing.JCheckBox whitelistCheckBox() {
        return whitelist;
    }

    public void setEnabled(boolean enabled) {
        allEnabled = enabled;
        viewDistance.setEnabled(enabled);
        ram.setEnabled(enabled);
        motd.setEnabled(enabled);
        icon.setEnabled(enabled);
        maxPlayers.setEnabled(enabled);
        port.setEnabled(enabled);
        gameMode.setEnabled(enabled);
        difficulty.setEnabled(enabled);
        levelName.setEnabled(enabled);
        resourcePack.setEnabled(enabled);
        packFolder.setEnabled(enabled);
        packZip.setEnabled(enabled);
        packAddress.setEnabled(enabled);
        spawnProtection.setEnabled(enabled);
        allowFlight.setEnabled(enabled);
        allowNether.setEnabled(enabled);
        commandBlocks.setEnabled(enabled);
        whitelist.setEnabled(enabled);
        javaPath.setEnabled(enabled);
        browseJava.setEnabled(enabled);
        updateSimulationRow();
        updatePackRows();
        updateWorldRow();
    }

    private void updateLabels() {
        viewDistanceValue.setText(viewDistance.getValue() + " chunks");
        simulationDistanceValue.setText(simulationDistance.getValue() + " chunks");
        int mb = getRamMb();
        ramValue.setText(formatRam(mb));
        boolean high = mb > physicalMb * 0.75;
        ramValue.setForeground(high ? Theme.WARN : Theme.TEXT);
        ramValue.setToolTipText(high ? "That's a lot of your PC's memory; Windows may start swapping." : null);
    }

    private static JPanel comboBox(JComboBox<?> box) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        p.setOpaque(false);
        box.setPreferredSize(new Dimension(UiScale.scale(170), box.getPreferredSize().height));
        p.add(box);
        return p;
    }

    private static ThemedButton smallButton(String text) {
        ThemedButton b = new ThemedButton(text, ThemedButton.Kind.DEFAULT);
        b.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(6), UiScale.scale(10), UiScale.scale(6), UiScale.scale(10)));
        return b;
    }

    private static JPanel sliderRow(JSlider slider, JLabel value) {
        value.setForeground(Theme.TEXT);
        value.setHorizontalAlignment(JLabel.RIGHT);
        value.setPreferredSize(new Dimension(UiScale.scale(74), value.getPreferredSize().height));
        JPanel p = new JPanel(new BorderLayout(UiScale.scale(10), 0));
        p.setOpaque(false);
        p.add(slider, BorderLayout.CENTER);
        p.add(value, BorderLayout.EAST);
        return p;
    }

    private static String formatRam(int mb) {
        if (mb < 1024) {
            return mb + " MB";
        }
        return new DecimalFormat("0.##").format(mb / 1024.0) + " GB";
    }
}
