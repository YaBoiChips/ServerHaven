package serverhaven.ui;

import serverhaven.core.ModIcon;
import serverhaven.core.Modpack;
import serverhaven.core.Modrinth;
import serverhaven.core.ServerType;
import serverhaven.core.StartingMods;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The "Mods" row of the new-server form, for Forge, Fabric and NeoForge: a modpack, mods picked on Modrinth and jar
 * files from this PC. They are only listed here; {@link serverhaven.core.ServerSetup} installs them before the
 * server's first start.
 */
final class StartingModsField extends JPanel {
    private static final long serialVersionUID = 1L;
    /** A pack with at least this many mods usually doesn't fit in the form's default memory. */
    private static final int BIG_PACK = 60;
    private static final int ENOUGH_FOR_BIG_PACK_MB = 4096;
    private static final int ICON_SIZE = UiScale.scale(24);

    /** Test hooks: when set, these are used instead of showing a file chooser. */
    static volatile Path testPack;
    static volatile List<Path> testFiles;

    interface Host {
        /** Something was added or removed. */
        void changed();

        /** A modpack was chosen; the form should switch to the server it is made for. */
        void packChosen(Modpack.Pack pack);
    }

    private final transient Host host;
    private final transient Map<String, Modrinth.Project> picked = new LinkedHashMap<>();
    private final transient List<Path> files = new ArrayList<>();
    /** Picked mods (by id) that have no version for the server as the form has it now. */
    private final transient Set<String> unavailable = new HashSet<>();
    private transient Modpack.Pack pack;
    private ServerType type = ServerType.VANILLA;
    /** Null while the form has no Minecraft version. */
    private String mcVersion;
    private String build = "";
    private int ramMb = ENOUGH_FOR_BIG_PACK_MB;
    private int checkRequest;

    private final ThemedButton packButton = new ThemedButton("Add modpack...", ThemedButton.Kind.DEFAULT);
    private final ThemedButton findButton = new ThemedButton("Find mods...", ThemedButton.Kind.DEFAULT);
    private final ThemedButton filesButton = new ThemedButton("Add files...", ThemedButton.Kind.DEFAULT);
    private final JPanel list = new JPanel();
    private final JTextArea note = new WrappedHint();

    StartingModsField(Host host) {
        super(new BorderLayout(0, UiScale.scale(6)));
        this.host = host;
        setOpaque(false);

        packButton.setToolTipText("A Modrinth (.mrpack) or CurseForge (.zip) modpack file");
        packButton.addActionListener(e -> choosePack());
        findButton.setToolTipText("Search Modrinth for mods");
        findButton.addActionListener(e -> findMods());
        filesButton.setToolTipText("Mod .jar files you already have on this PC");
        filesButton.addActionListener(e -> chooseFiles());

        // One under the other: the form's column is too narrow to hold them side by side.
        JPanel stack = new JPanel(new GridLayout(0, 1, 0, UiScale.scale(6)));
        stack.setOpaque(false);
        stack.add(packButton);
        stack.add(findButton);
        stack.add(filesButton);
        JPanel buttons = new JPanel(new BorderLayout());
        buttons.setOpaque(false);
        buttons.add(stack, BorderLayout.WEST);

        list.setOpaque(false);
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));

        add(buttons, BorderLayout.NORTH);
        add(list, BorderLayout.CENTER);
        add(note, BorderLayout.SOUTH);
        render();
    }

    // --- what the form tells it -----------------------------------------------------------------------------

    /** The server as the form has it now; {@code version} is null while it isn't known. */
    void setTarget(ServerType newType, String version) {
        if (newType == type && java.util.Objects.equals(version, mcVersion)) {
            return;
        }
        type = newType;
        mcVersion = version;
        checkAvailability();
        render();
    }

    void setBuild(String chosen) {
        build = chosen == null ? "" : chosen;
        updateNote();
    }

    void setRamMb(int mb) {
        ramMb = mb;
        updateNote();
    }

    void clear() {
        pack = null;
        picked.clear();
        files.clear();
        unavailable.clear();
        checkRequest++;
        render();
        host.changed();
    }

    // --- what the form asks -----------------------------------------------------------------------------------

    boolean isEmpty() {
        return pack == null && picked.isEmpty() && files.isEmpty();
    }

    Modpack.Pack pack() {
        return pack;
    }

    /** What to install, leaving out the picked mods that have no version for the server. */
    StartingMods selection() {
        return new StartingMods(pack, picked.values().stream().filter(m -> !unavailable.contains(m.id())).toList(), files);
    }

    /** Why the selection can't go into the server as the form has it, or null. */
    String problem() {
        return new StartingMods(pack, List.copyOf(picked.values()), files).problemFor(type, mcVersion);
    }

    List<String> unavailableTitles() {
        return picked.values().stream().filter(m -> unavailable.contains(m.id())).map(Modrinth.Project::title).toList();
    }

    // --- adding ----------------------------------------------------------------------------------------------

    private void choosePack() {
        Path file = testPack;
        if (file == null) {
            JFileChooser chooser = chooser("Choose a modpack",
                    new FileNameExtensionFilter("Modpacks (.mrpack from Modrinth, .zip from CurseForge)", "mrpack", "zip"));
            if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
                return;
            }
            file = chooser.getSelectedFile().toPath();
        }
        Path chosen = file;
        BusyDialog.Outcome<Modpack.Pack> read = BusyDialog.run(this, "Add modpack", "Reading the modpack...", true, progress -> {
            Modpack.Pack p = Modpack.read(chosen);
            if (p.loader() != null && !p.resolved()) {
                progress.update("Asking CurseForge about the pack's " + p.files().size() + " mods...", -1);
                p = Modpack.resolve(p);
            }
            return p;
        });
        if (read.cancelled()) {
            return;
        }
        if (!read.ok()) {
            JOptionPane.showMessageDialog(this, read.failure().getMessage(), "Can't read the modpack", JOptionPane.WARNING_MESSAGE);
            return;
        }
        Modpack.Pack p = read.value();
        if (p.loader() == null) {
            JOptionPane.showMessageDialog(this, p.loaderName().equals("no mod loader")
                            ? "This modpack doesn't say which mod loader it needs, so Server Haven can't build a server for it."
                            : "This modpack needs " + p.loaderName() + ", which Server Haven can't run.",
                    "Can't use this modpack", JOptionPane.WARNING_MESSAGE);
            return;
        }
        pack = p;
        render();
        host.changed();
        host.packChosen(p);
    }

    private void findMods() {
        if (mcVersion == null) {
            return;
        }
        ModPickerDialog.show(this, type, mcVersion, picked);
        unavailable.retainAll(picked.keySet());
        render();
        host.changed();
    }

    private void chooseFiles() {
        List<Path> chosen = testFiles;
        if (chosen == null) {
            JFileChooser chooser = chooser("Choose mod files", new FileNameExtensionFilter("Mods (.jar)", "jar"));
            chooser.setMultiSelectionEnabled(true);
            if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
                return;
            }
            chosen = new ArrayList<>();
            for (File f : chooser.getSelectedFiles()) {
                chosen.add(f.toPath());
            }
        }
        List<String> refused = new ArrayList<>();
        for (Path file : chosen) {
            Path path = file.toAbsolutePath().normalize();
            String name = path.getFileName().toString();
            if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
                refused.add(name);
            } else {
                // Two files of the same name can't both be in the mods folder, so the newer choice replaces the older.
                files.removeIf(f -> f.getFileName().toString().equalsIgnoreCase(name));
                files.add(path);
            }
        }
        render();
        host.changed();
        if (!refused.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Only .jar files are mods. Left out: " + String.join(", ", refused),
                    "Not a mod", JOptionPane.WARNING_MESSAGE);
        }
    }

    private static JFileChooser chooser(String title, FileNameExtensionFilter filter) {
        File home = new File(System.getProperty("user.home"));
        File downloads = new File(home, "Downloads");
        JFileChooser chooser = new JFileChooser(downloads.isDirectory() ? downloads : home);
        chooser.setDialogTitle(title);
        chooser.setFileFilter(filter);
        return chooser;
    }

    /** After the type or version changes, asks Modrinth which of the picked mods still have a version. */
    private void checkAvailability() {
        int request = ++checkRequest;
        unavailable.clear();
        String loader = Modrinth.loaderName(type);
        if (picked.isEmpty() || mcVersion == null || loader == null) {
            return;
        }
        List<String> ids = new ArrayList<>(picked.keySet());
        String version = mcVersion;
        Thread t = new Thread(() -> {
            Set<String> missing = new HashSet<>();
            for (String id : ids) {
                try {
                    if (Modrinth.newest(id, loader, version) == null) {
                        missing.add(id);
                    }
                } catch (IOException e) {
                    // Not knowing is fine: the setup looks again, and says what it couldn't install.
                }
            }
            SwingUtilities.invokeLater(() -> {
                if (request == checkRequest) {
                    unavailable.addAll(missing);
                    unavailable.retainAll(picked.keySet());
                    render();
                }
            });
        }, "check-picked-mods");
        t.setDaemon(true);
        t.start();
    }

    // --- showing ---------------------------------------------------------------------------------------------

    private void render() {
        list.removeAll();
        if (pack != null) {
            long mods = pack.files().stream().filter(e -> !e.clientOnly()).count();
            long manual = pack.files().stream().filter(e -> !e.clientOnly() && e.url() == null).count();
            String all = mods + (mods == 1 ? " file" : " files");
            String detail = "modpack, " + (manual > 0 ? manual + " of " + mods + " by hand" : all);
            String full = "Modpack with " + all + (manual > 0 ? ", " + manual + " of them to download yourself" : "");
            list.add(row(pack.describe(), detail, full, manual > 0, null, () -> pack = null));
        }
        for (Modrinth.Project mod : picked.values()) {
            boolean missing = unavailable.contains(mod.id());
            String detail = missing ? "no version for " + mcVersion : "from Modrinth";
            String full = missing ? "No version for " + type.displayName() + " " + mcVersion : "From Modrinth";
            list.add(row(mod.title(), detail, full, missing, mod.iconUrl(), () -> {
                picked.remove(mod.id());
                unavailable.remove(mod.id());
            }));
        }
        for (Path file : files) {
            list.add(row(file.getFileName().toString(), "file on this PC", file.toString(), false, null, () -> files.remove(file)));
        }
        list.setVisible(!isEmpty());
        findButton.setEnabled(mcVersion != null);
        updateNote();
        list.revalidate();
        revalidate();
        repaint();
    }

    /** One thing to be installed: its name over a short {@code detail}, and a button to take it off again. */
    private JPanel row(String title, String detail, String full, boolean warning, String iconUrl, Runnable remove) {
        JPanel row = new JPanel(new BorderLayout(UiScale.scale(8), 0));
        row.setOpaque(false);
        row.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, UiScale.scale(1), 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(UiScale.scale(3), 0, UiScale.scale(3), 0)));
        row.setAlignmentX(LEFT_ALIGNMENT);

        ModTile tile = new ModTile(title, ICON_SIZE);
        if (iconUrl != null) {
            ModIcons.load("url:" + iconUrl, () -> ModIcon.download(iconUrl), tile);
        }
        JPanel icon = new JPanel(new GridBagLayout());
        icon.setOpaque(false);
        icon.add(tile);

        JLabel name = new ClippedLabel("");
        // The name comes from a website or a file, so it is shown as it is and never read as HTML.
        name.putClientProperty("html.disable", Boolean.TRUE);
        name.setText(title);
        name.setForeground(Theme.TEXT);
        name.setFont(name.getFont().deriveFont(Font.BOLD));
        JLabel info = Theme.hint(detail);
        info.setForeground(warning ? Theme.WARN : Theme.MUTED);
        info.setToolTipText(full);
        JPanel text = new JPanel(new GridLayout(0, 1));
        text.setOpaque(false);
        text.add(name);
        text.add(info);

        ThemedButton button = new ThemedButton("×", ThemedButton.Kind.DEFAULT);
        button.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(3), UiScale.scale(9), UiScale.scale(3), UiScale.scale(9)));
        button.setToolTipText("Remove " + title);
        button.getAccessibleContext().setAccessibleName("Remove " + title);
        button.addActionListener(e -> {
            remove.run();
            render();
            host.changed();
        });
        JPanel end = new JPanel(new GridBagLayout());
        end.setOpaque(false);
        end.add(button);

        row.add(icon, BorderLayout.WEST);
        row.add(text, BorderLayout.CENTER);
        row.add(end, BorderLayout.EAST);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, row.getPreferredSize().height));
        return row;
    }

    private void updateNote() {
        String problem = isEmpty() ? null : problem();
        String text;
        boolean warning = true;
        if (problem != null) {
            text = problem;
        } else if (!unavailableTitles().isEmpty()) {
            text = "No version for " + type.displayName() + " " + mcVersion + ": " + String.join(", ", unavailableTitles());
        } else if (pack != null && pack.files().size() >= BIG_PACK && ramMb < ENOUGH_FOR_BIG_PACK_MB) {
            text = "A pack this big usually needs 4 GB of memory or more (set it below).";
        } else if (pack != null && !pack.loaderVersion().isEmpty() && !build.isEmpty() && !build.equals(pack.loaderVersion())) {
            text = "The pack was made for " + pack.loaderName() + " " + pack.loaderVersion() + ", not " + build + ".";
        } else {
            warning = false;
            text = "Optional. Installed before the first start, so the world is made with them.";
        }
        note.setForeground(warning ? Theme.WARN : Theme.MUTED);
        note.setText(text);
    }

    /** A hint that wraps onto more lines instead of being cut off, since what it says can be a warning. */
    private static final class WrappedHint extends JTextArea {
        private static final long serialVersionUID = 1L;
        private int laidOutWidth;

        WrappedHint() {
            setEditable(false);
            setFocusable(false);
            setHighlighter(null);
            setCursor(Cursor.getDefaultCursor());
            setOpaque(false);
            // Nimbus paints a text area's background even when it isn't opaque.
            setBackground(new Color(0, 0, 0, 0));
            setBorder(null);
            setLineWrap(true);
            setWrapStyleWord(true);
            setFont(Theme.hint(" ").getFont());
            addComponentListener(new ComponentAdapter() {
                @Override
                public void componentResized(ComponentEvent e) {
                    // How many lines it takes is only known once it has a width.
                    if (getWidth() != laidOutWidth) {
                        laidOutWidth = getWidth();
                        revalidate();
                    }
                }
            });
        }

        @Override
        public Dimension getPreferredSize() {
            // As wide as the column it is in; only the height comes from the text.
            return new Dimension(0, super.getPreferredSize().height);
        }
    }
}
