package serverhaven.ui;

import serverhaven.core.PropertiesFile;
import serverhaven.core.ServerIcon;
import serverhaven.core.ServerInstance;
import serverhaven.core.ServerOptions;
import serverhaven.core.ServerProfile;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

/**
 * Edit a server's settings: port, game mode, difficulty, world, resource pack, distances, MOTD, icon, player cap, spawn
 * protection, flight..., plus RAM and the Java path.
 */
final class SettingsPanel extends JPanel {
    private final ServerInstance server;
    private final Runnable onSaved;
    private final BooleanSupplier restartOk;
    private final OptionsFields options = new OptionsFields();
    private final JLabel status = new ClippedLabel(" ");
    private final ThemedButton restartButton = new ThemedButton("Save and restart", ThemedButton.Kind.DEFAULT);
    private boolean savedWhitelist;

    /** Asked before a restart that follows a save; false cancels the restart. */
    SettingsPanel(ServerInstance server, Runnable onSaved, BooleanSupplier restartOk) {
        super(new BorderLayout());
        this.server = server;
        this.onSaved = onSaved;
        this.restartOk = restartOk;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(UiScale.scale(14), 0, 0, 0));

        Form form = new Form();
        options.addTo(form, true);
        form.finish();

        ThemedButton save = new ThemedButton("Save", ThemedButton.Kind.PRIMARY);
        ThemedButton revert = new ThemedButton("Revert", ThemedButton.Kind.DEFAULT);
        ThemedButton raw = new ThemedButton("Edit server.properties", ThemedButton.Kind.DEFAULT);
        save.addActionListener(e -> save(false));
        restartButton.addActionListener(e -> save(true));
        revert.addActionListener(e -> reload());
        raw.addActionListener(e -> openRawFile());

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, UiScale.scale(8), 0));
        buttons.setOpaque(false);
        buttons.add(save);
        buttons.add(restartButton);
        buttons.add(revert);
        buttons.add(raw);

        status.setFont(status.getFont().deriveFont(UiScale.scale(12f)));
        JPanel south = new JPanel(new BorderLayout(0, UiScale.scale(8)));
        south.setOpaque(false);
        south.add(buttons, BorderLayout.NORTH);
        south.add(status, BorderLayout.SOUTH);

        JScrollPane scroll = Theme.plainScroll(form);

        Card card = new Card(new BorderLayout(0, UiScale.scale(16)));
        card.add(Theme.heading("Server settings", 17), BorderLayout.NORTH);
        card.add(scroll, BorderLayout.CENTER);
        card.add(south, BorderLayout.SOUTH);
        add(card, BorderLayout.CENTER);

        server.attach(new ServerInstance.Listener() {
            @Override
            public void onState(ServerInstance.State state) {
                javax.swing.SwingUtilities.invokeLater(SettingsPanel.this::updateButtons);
            }
        });
        reload();
        updateButtons();
    }

    /** Loads the current values from disk, discarding unsaved edits. */
    void reload() {
        ServerProfile profile = server.profile();
        ServerOptions current = ServerOptions.DEFAULTS;
        try {
            if (Files.isRegularFile(profile.propertiesPath())) {
                current = ServerOptions.from(PropertiesFile.load(profile.propertiesPath()));
            }
        } catch (IOException e) {
            say("Couldn't read server.properties: " + e.getMessage(), true);
        }
        options.setOptions(current);
        options.setServerDir(profile.dir());
        server.refreshIcon();
        options.showIcon(server.icon());
        options.setResourcePack(profile.resourcePack(), profile.packAddress());
        options.setMinecraftVersion(profile.version());
        options.setRamMb(profile.ramMb());
        options.setJavaPath(profile.javaPath());
        savedWhitelist = current.whitelist();
        say(" ", false);
    }

    private void updateButtons() {
        restartButton.setEnabled(server.state() == ServerInstance.State.RUNNING);
    }

    private void save(boolean restart) {
        ServerProfile profile = server.profile();
        String problem = options.problem();
        if (problem != null) {
            say(problem, true);
            JOptionPane.showMessageDialog(this, problem, "Check the settings", JOptionPane.WARNING_MESSAGE);
            return;
        }
        ServerOptions chosen = options.getOptions();
        try {
            if (options.getNewIcon() != null) {
                ServerIcon.write(profile.dir(), options.getNewIcon());
            } else if (options.isIconRemoved()) {
                ServerIcon.remove(profile.dir());
            }
            Path file = profile.propertiesPath();
            PropertiesFile props = Files.isRegularFile(file) ? PropertiesFile.load(file) : PropertiesFile.empty();
            chosen.applyTo(props, profile.version());
            props.save(file);

            profile.setRamMb(options.getRamMb());
            profile.setJavaPath(options.getJavaPath());
            profile.setResourcePack(options.getResourcePack());
            profile.setPackAddress(options.getPackAddress());
            profile.save();
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Couldn't save the settings:\n" + e.getMessage(),
                    "Save failed", JOptionPane.ERROR_MESSAGE);
            return;
        }

        boolean running = server.state() == ServerInstance.State.RUNNING;
        if (running && chosen.whitelist() != savedWhitelist) {
            server.sendCommand("whitelist " + (chosen.whitelist() ? "on" : "off"));
        }
        savedWhitelist = chosen.whitelist();
        server.refreshIcon();
        options.showIcon(server.icon());
        onSaved.run();

        if (restart && running) {
            if (!restartOk.getAsBoolean()) {
                say("Saved. The server wasn't restarted.", false);
                return;
            }
            server.restart();
            say("Saved. Restarting the server...", false);
        } else if (server.isActive()) {
            say("Saved. Restart the server for the changes to take effect.", false);
        } else {
            say("Saved. The changes apply the next time you start the server.", false);
        }
    }

    private void openRawFile() {
        Path file = server.profile().propertiesPath();
        try {
            if (!Files.isRegularFile(file)) {
                say("server.properties doesn't exist yet. Start the server once to create it.", true);
            } else if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(file.toFile());
            } else {
                say("Open this file yourself: " + file, true);
            }
        } catch (IOException e) {
            say("Couldn't open the file: " + e.getMessage(), true);
        }
    }

    private void say(String text, boolean problem) {
        status.setForeground(problem ? Theme.WARN : Theme.MUTED);
        status.setText(text);
    }
}
