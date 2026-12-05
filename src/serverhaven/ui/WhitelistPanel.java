package serverhaven.ui;

import serverhaven.core.PropertiesFile;
import serverhaven.core.ServerInstance;
import serverhaven.core.ServerOptions;
import serverhaven.core.Whitelist;

import javax.swing.BorderFactory;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Manage who may join. */
final class WhitelistPanel extends JPanel {
    private final ServerInstance server;
    private final JCheckBox enabled = new JCheckBox("Whitelist enabled: only the players below can join");
    private final NameListEditor editor = new NameListEditor();
    private final JLabel status = new ClippedLabel(" ");
    private final JLabel mode = Theme.hint(" ");
    private final Timer refreshSoon = new Timer(700, e -> reload());
    private boolean loading;

    WhitelistPanel(ServerInstance server) {
        super(new BorderLayout());
        this.server = server;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(UiScale.scale(14), 0, 0, 0));
        refreshSoon.setRepeats(false);

        editor.setHandlers(this::addPlayers, this::removePlayers);
        enabled.setOpaque(false);
        enabled.addActionListener(e -> toggle());
        status.setFont(status.getFont().deriveFont(UiScale.scale(12f)));

        JPanel top = new JPanel(new BorderLayout(0, UiScale.scale(4)));
        top.setOpaque(false);
        top.add(Theme.heading("Whitelist", 17), BorderLayout.NORTH);
        top.add(enabled, BorderLayout.CENTER);
        top.add(mode, BorderLayout.SOUTH);

        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setOpaque(false);
        bottom.add(status, BorderLayout.WEST);

        Card card = new Card(new BorderLayout(0, UiScale.scale(14)));
        card.add(top, BorderLayout.NORTH);
        card.add(editor, BorderLayout.CENTER);
        card.add(bottom, BorderLayout.SOUTH);
        add(card, BorderLayout.CENTER);

        server.attach(new ServerInstance.Listener() {
            @Override
            public void onLine(String line) {
                if (line.contains("whitelist")) {
                    SwingUtilities.invokeLater(refreshSoon::restart);
                }
            }

            @Override
            public void onState(ServerInstance.State state) {
                SwingUtilities.invokeLater(WhitelistPanel.this::updateAvailability);
            }
        });
        reload();
        updateAvailability();
    }

    /** Re-reads whitelist.json and the on/off setting from disk. */
    void reload() {
        try {
            List<String> names = new ArrayList<>();
            for (Whitelist.Entry e : Whitelist.read(server.profile().dir())) {
                names.add(e.name());
            }
            editor.setNames(names);
        } catch (IOException e) {
            say(e.getMessage(), true);
        }
        loading = true;
        enabled.setSelected(readEnabledFlag());
        loading = false;
    }

    private void updateAvailability() {
        ServerInstance.State s = server.state();
        boolean usable = s == ServerInstance.State.STOPPED || s == ServerInstance.State.RUNNING;
        editor.setEnabled(usable);
        enabled.setEnabled(usable);
        mode.setText(switch (s) {
            case RUNNING -> "The server is running, so changes apply immediately.";
            case STOPPED -> "The server is stopped. Changes are saved to whitelist.json.";
            default -> "Wait for the server to finish " + (s == ServerInstance.State.STARTING ? "starting" : "stopping") + " to make changes.";
        });
    }

    private void toggle() {
        if (loading) {
            return;
        }
        boolean on = enabled.isSelected();
        if (server.state() == ServerInstance.State.RUNNING) {
            server.sendCommand("whitelist " + (on ? "on" : "off"));
            say("Whitelist turned " + (on ? "on" : "off") + ".", false);
            return;
        }
        try {
            java.nio.file.Path file = server.profile().propertiesPath();
            PropertiesFile props = Files.isRegularFile(file) ? PropertiesFile.load(file) : PropertiesFile.empty();
            props.set("white-list", Boolean.toString(on));
            props.set("enforce-whitelist", Boolean.toString(on));
            props.save(file);
            say("Whitelist turned " + (on ? "on" : "off") + ". It takes effect when the server starts.", false);
        } catch (IOException e) {
            say("Couldn't save: " + e.getMessage(), true);
            enabled.setSelected(!on);
        }
    }

    private void addPlayers(List<String> names) {
        if (server.state() == ServerInstance.State.RUNNING) {
            names.forEach(n -> server.sendCommand("whitelist add " + n));
            say("Asked the server to whitelist " + String.join(", ", names) + ".", false);
            refreshSoon.restart();
        } else {
            editFile(names, true);
        }
    }

    private void removePlayers(List<String> names) {
        if (server.state() == ServerInstance.State.RUNNING) {
            names.forEach(n -> server.sendCommand("whitelist remove " + n));
            say("Asked the server to remove " + String.join(", ", names) + ".", false);
            refreshSoon.restart();
        } else {
            editFile(names, false);
        }
    }

    private void editFile(List<String> names, boolean adding) {
        say(adding ? "Looking up players..." : "Removing...", false);
        Thread t = new Thread(() -> {
            List<String> problems = new ArrayList<>();
            try {
                boolean online = Whitelist.isOnlineMode(server.profile().propertiesPath());
                List<Whitelist.Entry> entries = Whitelist.read(server.profile().dir());
                for (String name : names) {
                    if (!adding) {
                        entries.removeIf(e -> e.name().equalsIgnoreCase(name));
                    } else if (entries.stream().noneMatch(e -> e.name().equalsIgnoreCase(name))) {
                        try {
                            Optional<Whitelist.Entry> found = Whitelist.resolve(name, online);
                            if (found.isPresent()) {
                                entries.add(found.get());
                            } else {
                                problems.add("No Minecraft account named \"" + name + "\".");
                            }
                        } catch (IOException e) {
                            problems.add("Couldn't look up \"" + name + "\": " + e.getMessage());
                        }
                    }
                }
                Whitelist.write(server.profile().dir(), entries);
            } catch (IOException e) {
                problems.add(e.getMessage());
            }
            SwingUtilities.invokeLater(() -> {
                reload();
                if (problems.isEmpty()) {
                    say(adding ? "Added." : "Removed.", false);
                } else {
                    say(String.join(" ", problems), true);
                }
            });
        }, "whitelist-edit");
        t.setDaemon(true);
        t.start();
    }

    private boolean readEnabledFlag() {
        try {
            java.nio.file.Path file = server.profile().propertiesPath();
            return Files.isRegularFile(file) && ServerOptions.from(PropertiesFile.load(file)).whitelist();
        } catch (IOException e) {
            return false;
        }
    }

    private void say(String text, boolean problem) {
        status.setForeground(problem ? Theme.WARN : Theme.MUTED);
        status.setText(text.isEmpty() ? " " : text);
    }
}
