package serverhaven.ui;

import serverhaven.core.AutoRestart;
import serverhaven.core.Ops;
import serverhaven.core.ServerInstance;
import serverhaven.core.ServerProfile;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.BadLocationException;
import javax.swing.text.Element;
import javax.swing.text.Style;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;

/** Live server log with filtering, a command line, and the list of players who are online. */
final class ConsolePanel extends JPanel {
    private static final int MAX_LINES = 4000;
    private static final int PLAYER_ROW_HEIGHT = UiScale.scale(36);
    private static final String STOPPED_HINT = "Start the server to send commands";

    private enum Level { INFO, WARN, ERROR, ECHO, SYSTEM }

    private final ServerInstance server;
    /** A text pane that always wraps to the window width. */
    private final JTextPane pane = new JTextPane() {
        private static final long serialVersionUID = 1L;

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }
    };
    private final JScrollPane scroll = new JScrollPane(pane);
    private final StyledDocument doc = pane.getStyledDocument();
    private final Map<Level, Style> styles = new EnumMap<>(Level.class);
    private final ConcurrentLinkedQueue<String> incoming = new ConcurrentLinkedQueue<>();
    private final Timer flushTimer = new Timer(60, e -> flush());

    private final JTextField filterField = new JTextField(14);
    private final JComboBox<String> levelBox = new JComboBox<>(new String[] {"All messages", "Warnings and errors", "Errors only"});
    private final JCheckBox autoScroll = new JCheckBox("Auto-scroll", true);
    private final JTextField input = new JTextField();
    private final ThemedButton sendButton = new ThemedButton("Send", ThemedButton.Kind.PRIMARY);

    /** One row per online player, each with its OP, Kick and Ban buttons. */
    private final JPanel playerRows = new JPanel();
    private final JLabel playerHeader = Theme.heading("Players online", 13);

    private final JCheckBox autoRestart = new JCheckBox("Auto restart");
    private final JComboBox<Every> autoRestartEvery = new JComboBox<>();
    private final JLabel autoRestartHint = Theme.hint(" ");
    private final JLabel autoRestartNote = Theme.hint(" ");
    private boolean syncingAutoRestart;

    private final List<String> history = new ArrayList<>();
    private int historyIndex;
    private int lineCount;
    private boolean placeholderShown;

    /** One choice of the auto restart drop-down: no timer, or a restart every so often. */
    private record Every(Duration every) {
        @Override
        public String toString() {
            return AutoRestart.label(every);
        }
    }

    ConsolePanel(ServerInstance server) {
        super(new BorderLayout(0, UiScale.scale(10)));
        this.server = server;
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(UiScale.scale(14), 0, 0, 0));

        pane.setEditable(false);
        pane.setFont(Theme.MONO.deriveFont(UiScale.scale(13f)));
        pane.setBackground(Theme.FIELD);
        pane.setForeground(Theme.TEXT);
        pane.setMargin(UiScale.insets(8, 10, 8, 10));
        scroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        scroll.getVerticalScrollBar().setUnitIncrement(24);
        buildStyles();

        add(buildToolbar(), BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
        add(buildSidePanel(), BorderLayout.EAST);
        add(buildInputBar(), BorderLayout.SOUTH);

        List<String> existing = server.attach(new ServerInstance.Listener() {
            @Override
            public void onLine(String line) {
                incoming.add(line);
            }

            @Override
            public void onState(ServerInstance.State state) {
                SwingUtilities.invokeLater(ConsolePanel.this::updateInputState);
            }

            @Override
            public void onPlayers(List<String> players) {
                SwingUtilities.invokeLater(() -> showPlayers(players));
            }

            @Override
            public void onAutoRestart() {
                SwingUtilities.invokeLater(ConsolePanel.this::updateAutoRestartHints);
            }
        });
        incoming.addAll(existing);
        showPlayers(server.players());
        showAutoRestart();
        updateInputState();
        flushTimer.start();
    }

    /** Stops the timer that feeds the log in. */
    void dispose() {
        flushTimer.stop();
    }

    private void buildStyles() {
        Map<Level, Color> colors = Map.of(
                Level.INFO, new Color(0xcfd2d8),
                Level.WARN, new Color(0xe5c07b),
                Level.ERROR, new Color(0xf0707a),
                Level.ECHO, new Color(0x6cc6f0),
                Level.SYSTEM, new Color(0x62d26f));
        for (Level level : Level.values()) {
            Style s = pane.addStyle(level.name(), null);
            StyleConstants.setForeground(s, colors.get(level));
            if (level == Level.SYSTEM) {
                StyleConstants.setBold(s, true);
            }
            styles.put(level, s);
        }
    }

    private JPanel buildToolbar() {
        filterField.setToolTipText("Show only lines containing this text");
        filterField.getDocument().addDocumentListener(new SimpleDocumentListener(this::rerender));
        levelBox.addActionListener(e -> rerender());
        autoScroll.setOpaque(false);

        ThemedButton clear = new ThemedButton("Clear", ThemedButton.Kind.DEFAULT);
        clear.addActionListener(e -> {
            server.clearLog();
            rerender();
        });
        ThemedButton copy = new ThemedButton("Copy all", ThemedButton.Kind.DEFAULT);
        copy.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(pane.getText().replace("\r", "")), null));

        JPanel left = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, UiScale.scale(8), 0));
        left.setOpaque(false);
        left.add(new JLabel("Filter:"));
        left.add(filterField);
        left.add(levelBox);
        left.add(autoScroll);

        JPanel right = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, UiScale.scale(8), 0));
        right.setOpaque(false);
        right.add(copy);
        right.add(clear);

        JPanel bar = new JPanel(new BorderLayout());
        bar.setOpaque(false);
        bar.add(left, BorderLayout.WEST);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    private JPanel buildSidePanel() {
        playerRows.setLayout(new BoxLayout(playerRows, BoxLayout.Y_AXIS));
        playerRows.setOpaque(false);
        JPanel top = new JPanel(new BorderLayout());
        top.setBackground(Theme.FIELD);
        top.add(playerRows, BorderLayout.NORTH);
        JScrollPane playerScroll = new JScrollPane(top);
        playerScroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        playerScroll.getViewport().setBackground(Theme.FIELD);
        playerScroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        playerScroll.getVerticalScrollBar().setUnitIncrement(PLAYER_ROW_HEIGHT);

        ThemedButton save = quickButton("Save world", "save-all");
        ThemedButton day = quickButton("Set daytime", "time set day");
        ThemedButton weather = quickButton("Clear weather", "weather clear");
        ThemedButton reload = quickButton("Reload server", server.profile().type().reloadCommand());
        reload.setToolTipText(server.profile().type().reloadsPlugins()
                ? "Reloads the plugins and their settings (/reload confirm). A plugin that misbehaves after a reload needs a restart."
                : "Reloads data packs and functions (/reload).");
        JPanel quick = new JPanel(new GridLayout(0, 1, 0, UiScale.scale(6)));
        quick.setOpaque(false);
        quick.add(save);
        quick.add(day);
        quick.add(weather);
        quick.add(reload);

        JPanel side = new JPanel(new BorderLayout(0, UiScale.scale(8)));
        side.setOpaque(false);
        side.setPreferredSize(UiScale.dim(300, 10));
        side.add(playerHeader, BorderLayout.NORTH);
        side.add(playerScroll, BorderLayout.CENTER);
        JPanel south = new JPanel(new BorderLayout(0, UiScale.scale(14)));
        south.setOpaque(false);
        south.add(quick, BorderLayout.NORTH);
        south.add(buildAutoRestart(), BorderLayout.SOUTH);
        side.add(south, BorderLayout.SOUTH);

        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setOpaque(false);
        wrap.setBorder(BorderFactory.createEmptyBorder(0, UiScale.scale(12), 0, 0));
        wrap.add(side);
        return wrap;
    }

    private JPanel buildAutoRestart() {
        autoRestartEvery.addItem(new Every(null));
        for (Duration interval : AutoRestart.INTERVALS) {
            autoRestartEvery.addItem(new Every(interval));
        }
        autoRestart.setOpaque(false);
        autoRestart.setToolTipText("Starts the server again when it stops by itself, such as after a crash. Stop and Kill "
                + "still stop it. If it stops again soon after being restarted, it stays stopped until you start it.");
        autoRestartEvery.setToolTipText("When stopped: restart only after the server stops by itself. Every...: also "
                + "restart on that schedule, counted from when the server started.");
        autoRestart.addActionListener(e -> applyAutoRestart());
        autoRestartEvery.addActionListener(e -> applyAutoRestart());

        JPanel row = new JPanel(new BorderLayout(UiScale.scale(10), 0));
        row.setOpaque(false);
        row.add(autoRestart, BorderLayout.WEST);
        row.add(autoRestartEvery, BorderLayout.CENTER);

        JPanel hints = new JPanel(new GridLayout(0, 1, 0, UiScale.scale(2)));
        hints.setOpaque(false);
        hints.add(autoRestartHint);
        hints.add(autoRestartNote);

        JPanel block = new JPanel(new BorderLayout(0, UiScale.scale(6)));
        block.setOpaque(false);
        block.add(row, BorderLayout.NORTH);
        block.add(hints, BorderLayout.CENTER);
        return block;
    }

    /** Shows the server's saved auto restart setting. */
    private void showAutoRestart() {
        AutoRestart saved = server.profile().autoRestart();
        syncingAutoRestart = true;
        try {
            autoRestart.setSelected(saved.enabled());
            Every match = null;
            for (int i = 0; i < autoRestartEvery.getItemCount(); i++) {
                if (java.util.Objects.equals(autoRestartEvery.getItemAt(i).every(), saved.every())) {
                    match = autoRestartEvery.getItemAt(i);
                }
            }
            if (match == null) {
                match = new Every(saved.every());
                autoRestartEvery.addItem(match);
            }
            autoRestartEvery.setSelectedItem(match);
        } finally {
            syncingAutoRestart = false;
        }
        updateAutoRestartHints();
    }

    /** Saves what the check box and drop-down say as the server's auto restart setting. */
    private void applyAutoRestart() {
        if (syncingAutoRestart) {
            return;
        }
        ServerProfile profile = server.profile();
        AutoRestart before = profile.autoRestart();
        AutoRestart chosen = new AutoRestart(autoRestart.isSelected(), ((Every) autoRestartEvery.getSelectedItem()).every());
        if (chosen.equals(before)) {
            updateAutoRestartHints();
            return;
        }
        profile.setAutoRestart(chosen);
        try {
            profile.save();
        } catch (IOException e) {
            profile.setAutoRestart(before);
            showAutoRestart();
            JOptionPane.showMessageDialog(this, "Couldn't save the auto restart setting:\n" + e.getMessage(),
                    "Save failed", JOptionPane.ERROR_MESSAGE);
            return;
        }
        updateAutoRestartHints();
    }

    private void updateAutoRestartHints() {
        boolean on = autoRestart.isSelected();
        Duration every = ((Every) autoRestartEvery.getSelectedItem()).every();
        autoRestartEvery.setEnabled(on);
        boolean gaveUp = on && server.autoRestartGaveUp();
        if (!on) {
            autoRestartHint.setText("Off: a server that stops by itself stays stopped.");
            autoRestartNote.setText(" ");
        } else {
            autoRestartHint.setText(every == null ? "Starts it again if it stops by itself."
                    : "Restarts " + AutoRestart.label(every).toLowerCase(Locale.ROOT) + " and if it stops by itself.");
            autoRestartNote.setText(gaveUp ? "Crashed again after restarting. Start it yourself."
                    : "A crash right after a restart isn't retried.");
        }
        autoRestartNote.setForeground(gaveUp ? Theme.WARN : Theme.MUTED);
    }

    private ThemedButton quickButton(String text, String command) {
        ThemedButton b = new ThemedButton(text, ThemedButton.Kind.DEFAULT);
        b.addActionListener(e -> {
            if (!server.sendCommand(command)) {
                Toolkit.getDefaultToolkit().beep();
            }
        });
        return b;
    }

    private JPanel buildInputBar() {
        JLabel prompt = new JLabel(">");
        prompt.setForeground(Theme.ACCENT);
        prompt.setFont(Theme.MONO.deriveFont(java.awt.Font.BOLD, UiScale.scale(15f)));
        input.setFont(Theme.MONO.deriveFont(UiScale.scale(13f)));

        input.addActionListener(e -> sendCommand());
        sendButton.addActionListener(e -> sendCommand());
        input.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "history-up");
        input.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "history-down");
        input.getActionMap().put("history-up", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                browseHistory(-1);
            }
        });
        input.getActionMap().put("history-down", new javax.swing.AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                browseHistory(1);
            }
        });

        JPanel bar = new JPanel(new BorderLayout(UiScale.scale(8), 0));
        bar.setOpaque(false);
        bar.add(prompt, BorderLayout.WEST);
        bar.add(input, BorderLayout.CENTER);
        bar.add(sendButton, BorderLayout.EAST);
        return bar;
    }

    private void sendCommand() {
        if (placeholderShown) {
            return;
        }
        String command = input.getText().strip();
        if (command.isEmpty()) {
            return;
        }
        if (command.startsWith("/")) {
            command = command.substring(1);
        }
        if (server.sendCommand(command)) {
            if (history.isEmpty() || !history.get(history.size() - 1).equals(command)) {
                history.add(command);
            }
            historyIndex = history.size();
            input.setText("");
        } else {
            Toolkit.getDefaultToolkit().beep();
        }
    }

    private void browseHistory(int direction) {
        if (history.isEmpty() || placeholderShown) {
            return;
        }
        historyIndex = Math.max(0, Math.min(history.size(), historyIndex + direction));
        input.setText(historyIndex == history.size() ? "" : history.get(historyIndex));
    }

    private void updateInputState() {
        boolean active = server.isActive();
        input.setEnabled(active);
        sendButton.setEnabled(active);
        if (!active) {
            input.setText(STOPPED_HINT);
            placeholderShown = true;
        } else if (placeholderShown) {
            input.setText("");
            placeholderShown = false;
        }
    }

    private void showPlayers(List<String> players) {
        Set<String> ops = Ops.names(server.profile().dir());
        playerRows.removeAll();
        if (players.isEmpty()) {
            JLabel none = new JLabel("Nobody is online.");
            none.setForeground(Theme.MUTED);
            none.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(10), UiScale.scale(10), UiScale.scale(10), UiScale.scale(10)));
            playerRows.add(none);
        }
        for (String name : players) {
            playerRows.add(new PlayerRow(name, ops.contains(name.toLowerCase(Locale.ROOT))));
        }
        playerRows.revalidate();
        playerRows.repaint();
        playerHeader.setText("Players online (" + players.size() + ")");
    }

    /** Sends a command for a player's button; beeps if the server isn't taking commands. */
    private void act(String command) {
        if (!server.sendCommand(command)) {
            Toolkit.getDefaultToolkit().beep();
        }
    }

    private void confirmBan(String name) {
        if (JOptionPane.showConfirmDialog(this, "Ban " + name + " from this server?", "Ban player",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION) {
            act("ban " + name);
        }
    }

    /** A player's name with its buttons beside it. */
    private final class PlayerRow extends JPanel {
        private static final long serialVersionUID = 1L;

        PlayerRow(String name, boolean operator) {
            super(new BorderLayout(UiScale.scale(6), 0));
            setOpaque(false);
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER),
                    BorderFactory.createEmptyBorder(0, UiScale.scale(10), 0, UiScale.scale(6))));
            setPreferredSize(new Dimension(UiScale.scale(10), PLAYER_ROW_HEIGHT));
            setMinimumSize(new Dimension(0, PLAYER_ROW_HEIGHT));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, PLAYER_ROW_HEIGHT));
            setAlignmentX(LEFT_ALIGNMENT);

            JLabel label = new ClippedLabel(name);
            label.setForeground(Theme.TEXT);
            label.setIcon(Icons.dot(operator ? Theme.WARN : Theme.OK, UiScale.scale(9)));
            label.setIconTextGap(UiScale.scale(7));
            label.setToolTipText(name + (operator ? " (operator)" : "") + " - right-click for more");

            JPanel buttons = new JPanel(new java.awt.GridBagLayout());
            buttons.setOpaque(false);
            java.awt.GridBagConstraints at = new java.awt.GridBagConstraints();
            at.insets = UiScale.insets(0, 2, 0, 2);
            ThemedButton op = rowButton(operator ? "De-op" : "OP", ThemedButton.Kind.DEFAULT,
                    operator ? "Take away " + name + "'s operator powers" : "Make " + name + " an operator");
            op.addActionListener(e -> {
                act((operator ? "deop " : "op ") + name);
                Timer later = new Timer(800, t -> showPlayers(server.players()));
                later.setRepeats(false);
                later.start();
            });
            ThemedButton kick = rowButton("Kick", ThemedButton.Kind.DEFAULT, "Remove " + name + " from the server; they can rejoin");
            kick.addActionListener(e -> act("kick " + name));
            ThemedButton ban = rowButton("Ban", ThemedButton.Kind.DANGER, "Ban " + name + " from the server");
            ban.addActionListener(e -> confirmBan(name));
            buttons.add(op, at);
            buttons.add(kick, at);
            buttons.add(ban, at);

            add(label, BorderLayout.CENTER);
            add(buttons, BorderLayout.EAST);

            MouseAdapter menu = new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    maybeShowMenu(e, name);
                }

                @Override
                public void mouseReleased(MouseEvent e) {
                    maybeShowMenu(e, name);
                }
            };
            addMouseListener(menu);
            label.addMouseListener(menu);
        }

        private void maybeShowMenu(MouseEvent e, String name) {
            if (!e.isPopupTrigger()) {
                return;
            }
            JPopupMenu menu = new JPopupMenu();
            menu.add(menuItem("Add to whitelist", () -> act("whitelist add " + name)));
            menu.add(menuItem("Copy name", () -> Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(name), null)));
            menu.show(e.getComponent(), e.getX(), e.getY());
        }
    }

    private static ThemedButton rowButton(String text, ThemedButton.Kind kind, String tooltip) {
        ThemedButton b = new ThemedButton(text, kind);
        b.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(3), UiScale.scale(8), UiScale.scale(3), UiScale.scale(8)));
        b.setFont(b.getFont().deriveFont(UiScale.scale(11.5f)));
        b.setToolTipText(tooltip);
        return b;
    }

    private static javax.swing.JMenuItem menuItem(String text, Runnable action) {
        javax.swing.JMenuItem item = new javax.swing.JMenuItem(text);
        item.addActionListener(e -> action.run());
        return item;
    }

    private void flush() {
        if (incoming.isEmpty()) {
            return;
        }
        List<String> batch = new ArrayList<>();
        for (String line; (line = incoming.poll()) != null; ) {
            batch.add(line);
        }
        if (batch.size() > MAX_LINES) {
            batch = batch.subList(batch.size() - MAX_LINES, batch.size());
        }
        for (String line : batch) {
            appendLine(line);
        }
        trim();
        if (autoScroll.isSelected()) {
            SwingUtilities.invokeLater(() -> {
                JScrollBar bar = scroll.getVerticalScrollBar();
                bar.setValue(bar.getMaximum());
            });
        }
    }

    private void appendLine(String line) {
        Level level = classify(line);
        if (!passesFilter(line, level)) {
            return;
        }
        try {
            doc.insertString(doc.getLength(), line + "\n", styles.get(level));
            lineCount++;
        } catch (BadLocationException ignored) { }
    }

    private void trim() {
        int excess = lineCount - MAX_LINES;
        if (excess <= 0) {
            return;
        }
        try {
            Element root = doc.getDefaultRootElement();
            doc.remove(0, root.getElement(excess - 1).getEndOffset());
            lineCount -= excess;
        } catch (BadLocationException ignored) { }
    }

    /** Rebuilds the view from the server's buffer, applying the current filters. */
    private void rerender() {
        AtomicReference<List<String>> snapshot = new AtomicReference<>(List.of());
        server.withLog(copy -> {
            incoming.clear();
            snapshot.set(copy);
        });
        pane.setText("");
        lineCount = 0;
        List<String> lines = snapshot.get();
        int from = Math.max(0, lines.size() - MAX_LINES);
        for (String line : lines.subList(from, lines.size())) {
            appendLine(line);
        }
        trim();
        SwingUtilities.invokeLater(() -> {
            JScrollBar bar = scroll.getVerticalScrollBar();
            bar.setValue(bar.getMaximum());
        });
    }

    private boolean passesFilter(String line, Level level) {
        String needle = filterField.getText().strip().toLowerCase(Locale.ROOT);
        if (!needle.isEmpty() && !line.toLowerCase(Locale.ROOT).contains(needle)) {
            return false;
        }
        return switch (levelBox.getSelectedIndex()) {
            case 1 -> level == Level.WARN || level == Level.ERROR || level == Level.SYSTEM;
            case 2 -> level == Level.ERROR || level == Level.SYSTEM;
            default -> true;
        };
    }

    private static Level classify(String line) {
        if (line.startsWith("[Server Haven]")) {
            return Level.SYSTEM;
        }
        if (line.startsWith("> ")) {
            return Level.ECHO;
        }
        String head = line.length() > 70 ? line.substring(0, 70) : line;
        if (head.contains("ERROR") || head.contains("FATAL")) {
            return Level.ERROR;
        }
        if (head.contains("WARN")) {
            return Level.WARN;
        }
        if (line.startsWith("\tat ") || line.startsWith("Caused by:") || line.startsWith("Exception in thread")) {
            return Level.ERROR;
        }
        return Level.INFO;
    }
}
