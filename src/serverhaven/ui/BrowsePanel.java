package serverhaven.ui;

import serverhaven.core.CurseForge;
import serverhaven.core.DataPacks;
import serverhaven.core.Hangar;
import serverhaven.core.InstalledIndex;
import serverhaven.core.ModFolder;
import serverhaven.core.ModIcon;
import serverhaven.core.ModInstaller;
import serverhaven.core.Modrinth;
import serverhaven.core.ServerManager;
import serverhaven.core.ServerProfile;
import serverhaven.core.ServerType;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Finds and installs mods from Modrinth (Forge, Fabric and NeoForge servers), plugins from Hangar (Paper and
 * Spigot servers), or, in data pack mode, data packs from Modrinth or CurseForge (any server). It lists only what has a
 * version for the server's Minecraft version and loader, leaves out mods for the game client only, and installs the file
 * with whatever it requires. For a server that is still to be built, the mods are only picked here (see {@link Picker})
 * and installed when it is.
 */
final class BrowsePanel extends JPanel {
    /** What the Plugins or Mods tab tells this panel about the server. */
    interface Host {
        /** Whether files may be added to the folder right now, and whether replacing an older one is wanted. */
        boolean canInstall(boolean replacing);

        String blockedReason();

        void installed(String message, boolean any, boolean problem);

        void back();

        /** Non-null to only choose mods here, without installing them. */
        default Picker picker() {
            return null;
        }
    }

    /** The mods chosen for a server that doesn't exist yet. */
    interface Picker {
        boolean chosen(String projectId);

        /** Chooses the mod, or takes it off the list if it was chosen already. */
        void toggle(Modrinth.Project mod);
    }

    private record Item(String title, String author, String description, long downloads, String page, String source,
                        String projectId, String fileId, boolean downloadable, String tag, Object candidate, String iconUrl) {}

    private record Found(List<Item> items, int next, boolean more, int hidden) {}

    private static final int PAGE = 20;
    private static final int ROW_HEIGHT = UiScale.scale(74);
    private static final int ICON_SIZE = UiScale.scale(48);

    private final ServerProfile profile;
    private final Host host;
    private final Picker picker;
    private final boolean dataPacks;
    private final boolean hangar;
    /** The site being searched: Hangar, Modrinth, or (for data packs only) CurseForge. */
    private String source;
    private final String noun;
    private final JLabel heading;
    private final JComboBox<String> siteBox = new JComboBox<>(new String[] {"Modrinth", "CurseForge"});
    private final JTextField queryField = new JTextField(18);
    private final JPanel rows = new JPanel();
    private final JLabel status = new ClippedLabel(" ");
    private final JLabel hint = Theme.hint(" ");
    private final ThemedButton more = new ThemedButton("Show more", ThemedButton.Kind.DEFAULT);
    private final ThemedButton searchButton = new ThemedButton("Search", ThemedButton.Kind.PRIMARY);

    private final List<Item> items = new ArrayList<>();
    private int searchId;
    private int nextIndex;
    private boolean hasMore;
    private int hidden;
    private boolean busy;
    private boolean loadedOnce;
    private String query = "";

    BrowsePanel(ServerProfile profile, Host host) {
        this(profile, host, false);
    }

    /** {@code dataPacks}: find data packs (on Modrinth or CurseForge) instead of the server's plugins or mods. */
    BrowsePanel(ServerProfile profile, Host host, boolean dataPacks) {
        super(new BorderLayout());
        this.profile = profile;
        this.host = host;
        this.picker = host.picker();
        this.dataPacks = dataPacks;
        this.hangar = !dataPacks && profile.type().reloadsPlugins();
        this.source = hangar ? "Hangar" : "Modrinth";
        this.noun = dataPacks ? "data packs" : hangar ? "plugins" : "mods";
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(UiScale.scale(14), 0, 0, 0));

        ThemedButton back = new ThemedButton(picker != null ? "Done" : "Back to installed " + noun,
                picker != null ? ThemedButton.Kind.PRIMARY : ThemedButton.Kind.DEFAULT);
        back.addActionListener(e -> host.back());
        JPanel titleRow = new JPanel(new BorderLayout(UiScale.scale(10), 0));
        titleRow.setOpaque(false);
        heading = Theme.heading("Find " + noun + " on " + source, 17);
        titleRow.add(heading, BorderLayout.WEST);
        JPanel titleTools = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        titleTools.setOpaque(false);
        if (dataPacks) {
            siteBox.setToolTipText("Where to look for data packs");
            siteBox.addActionListener(e -> {
                String chosen = (String) siteBox.getSelectedItem();
                if (chosen != null && !chosen.equals(source)) {
                    source = chosen;
                    heading.setText("Find " + noun + " on " + source);
                    search(queryField.getText());
                }
            });
            titleTools.add(new JLabel("Look on:"));
            titleTools.add(siteBox);
        }
        titleTools.add(back);
        titleRow.add(titleTools, BorderLayout.EAST);

        queryField.setToolTipText("Part of a name. Leave it empty to see the most downloaded " + noun + ".");
        queryField.addActionListener(e -> search(queryField.getText()));
        searchButton.addActionListener(e -> search(queryField.getText()));
        JPanel searchRow = new JPanel(new FlowLayout(FlowLayout.LEFT, UiScale.scale(8), 0));
        searchRow.setOpaque(false);
        searchRow.add(new JLabel("Search:"));
        searchRow.add(queryField);
        searchRow.add(searchButton);

        JPanel notes = new JPanel(new GridLayout(0, 1, 0, UiScale.scale(6)));
        notes.setOpaque(false);
        notes.add(searchRow);
        notes.add(hint);
        JPanel top = new JPanel(new BorderLayout(0, UiScale.scale(8)));
        top.setOpaque(false);
        top.add(titleRow, BorderLayout.NORTH);
        top.add(notes, BorderLayout.CENTER);

        rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
        rows.setOpaque(false);
        JPanel holder = new JPanel(new BorderLayout());
        holder.setBackground(Theme.FIELD);
        holder.add(rows, BorderLayout.NORTH);
        JScrollPane scroll = new JScrollPane(holder);
        scroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
        scroll.getViewport().setBackground(Theme.FIELD);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(ROW_HEIGHT);
        more.addActionListener(e -> {
            more.setEnabled(false);
            loadPage(searchId, nextIndex);
        });
        more.setVisible(false);

        status.setFont(status.getFont().deriveFont(UiScale.scale(12f)));
        JPanel bottom = new JPanel(new BorderLayout(UiScale.scale(10), 0));
        bottom.setOpaque(false);
        bottom.add(status, BorderLayout.CENTER);
        bottom.add(more, BorderLayout.EAST);

        Card card = new Card(new BorderLayout(0, UiScale.scale(12)));
        card.add(top, BorderLayout.NORTH);
        card.add(scroll, BorderLayout.CENTER);
        card.add(bottom, BorderLayout.SOUTH);
        add(card, BorderLayout.CENTER);
        updateHint();
    }

    /** Called when the page is shown: searches the first time, and refreshes what is marked installed after that. */
    void activate() {
        if (!loadedOnce) {
            loadedOnce = true;
            startSearch();
        } else {
            renderRows();
        }
    }

    /** Searches for {@code text}. */
    void search(String text) {
        queryField.setText(text == null ? "" : text.strip());
        loadedOnce = true;
        startSearch();
    }

    private void updateHint() {
        ServerType t = profile.type();
        if (dataPacks) {
            hint.setText("Showing data packs for Minecraft " + profile.version() + ". A data pack works on every kind of server and is "
                    + "put in the world \"" + profile.levelName() + "\".");
        } else if (hangar) {
            hint.setText("Showing plugins for Minecraft " + profile.version() + ". Hangar plugins are made for Paper"
                    + (t == ServerType.SPIGOT ? "; many also run on Spigot, but not all do." : "."));
        } else {
            hint.setText("Showing mods for " + t.displayName() + " " + profile.version()
                    + ". Mods that are only for the game client are left out."
                    + (picker != null ? " What a mod needs is added for you." : ""));
        }
    }

    // --- searching ------------------------------------------------------------------------------------------

    private void startSearch() {
        query = queryField.getText().strip();
        int id = ++searchId;
        items.clear();
        nextIndex = 0;
        hasMore = false;
        hidden = 0;
        more.setVisible(false);
        renderRows();
        say("Searching " + source + "...", false);
        loadPage(id, 0);
    }

    private void loadPage(int id, int index) {
        String q = query;
        Thread t = new Thread(() -> {
            try {
                Found found = fetch(q, index);
                SwingUtilities.invokeLater(() -> {
                    if (id != searchId) {
                        return;
                    }
                    items.addAll(found.items());
                    nextIndex = found.next();
                    hasMore = found.more();
                    hidden += found.hidden();
                    more.setVisible(hasMore);
                    more.setEnabled(true);
                    renderRows();
                    String shown = items.size() + (items.size() == 1 ? " result" : " results");
                    String hiddenText = hidden + " client-only " + (hidden == 1 ? "mod" : "mods");
                    say(items.isEmpty() ? "Nothing found" + (hidden > 0 ? " (" + hiddenText + " hidden)." : ".")
                            : shown + (hidden > 0 ? "   |   " + hiddenText + " hidden" : ""), false);
                });
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> {
                    if (id == searchId) {
                        more.setEnabled(true);
                        say(e.getMessage(), true);
                    }
                });
            }
        }, "browse-" + source);
        t.setDaemon(true);
        t.start();
    }

    private Found fetch(String q, int index) throws IOException {
        List<Item> out = new ArrayList<>();
        if (dataPacks && source.equals("CurseForge")) {
            CurseForge.DataPackPage page = CurseForge.searchDataPacks(q, profile.version(), index, PAGE);
            for (CurseForge.DataPackCandidate c : page.items()) {
                CurseForge.File f = c.file();
                String tag = f.url() == null ? "Its author doesn't allow downloads" : f.release() ? "" : f.releaseType() == 2 ? "Beta" : "Alpha";
                out.add(new Item(c.pack().name(), c.pack().author(), c.pack().summary(), c.pack().downloads(), c.pack().page(), "curseforge",
                        Long.toString(c.pack().id()), Long.toString(f.id()), f.url() != null, tag, c, c.pack().logoUrl()));
            }
            return new Found(out, page.next(), page.more(), 0);
        }
        if (dataPacks) {
            Modrinth.Page page = Modrinth.searchDataPacks(q, profile.version(), index, PAGE);
            for (Modrinth.Candidate c : page.items()) {
                Modrinth.Version v = c.version();
                String tag = v.release() || v.type().isEmpty() ? ""
                        : v.type().substring(0, 1).toUpperCase(Locale.ROOT) + v.type().substring(1).toLowerCase(Locale.ROOT);
                out.add(new Item(c.project().title(), c.project().author(), c.project().description(), c.project().downloads(),
                        c.project().page(), "modrinth", c.project().id(), v.id(), true, tag, c, c.project().iconUrl()));
            }
            return new Found(out, page.next(), page.more(), 0);
        }
        if (hangar) {
            Hangar.Page page = Hangar.search(q, profile.version(), index, PAGE);
            for (Hangar.Candidate c : page.items()) {
                Hangar.Release r = c.release();
                boolean downloadable = r.url() != null;
                String tag = !downloadable ? "Hosted on the author's site" : r.channel().isEmpty() || r.channel().equalsIgnoreCase("Release") ? ""
                        : r.channel();
                out.add(new Item(c.project().name(), c.project().owner(), c.project().description(), c.project().downloads(),
                        r.url() == null && r.externalUrl() != null ? r.externalUrl() : c.project().page(), "hangar",
                        c.project().owner() + "/" + c.project().slug(), r.name(), downloadable, tag, c, null));
            }
            return new Found(out, page.next(), page.more(), 0);
        }
        Modrinth.Page page = Modrinth.search(q, profile.type(), profile.version(), index, PAGE);
        for (Modrinth.Candidate c : page.items()) {
            Modrinth.Version v = c.version();
            String tag = v.release() || v.type().isEmpty() ? ""
                    : v.type().substring(0, 1).toUpperCase(Locale.ROOT) + v.type().substring(1).toLowerCase(Locale.ROOT);
            out.add(new Item(c.project().title(), c.project().author(), c.project().description(), c.project().downloads(),
                    c.project().page(), "modrinth", c.project().id(), v.id(), true, tag, c, c.project().iconUrl()));
        }
        return new Found(out, page.next(), page.more(), page.hidden());
    }

    // --- the list -------------------------------------------------------------------------------------------

    private void renderRows() {
        rows.removeAll();
        // When only picking, the server doesn't exist yet, so nothing is installed.
        InstalledIndex index = picker != null ? null
                : dataPacks ? InstalledIndex.loadDataPacks(profile.dir()) : InstalledIndex.load(profile.dir());
        Set<String> present = new HashSet<>();
        try {
            if (dataPacks) {
                for (DataPacks.Entry e : DataPacks.scan(DataPacks.folderOf(profile))) {
                    present.add(e.packName().toLowerCase(Locale.ROOT));
                }
            } else if (picker == null) {
                for (ModFolder.Entry e : ModFolder.scan(ModFolder.folderOf(profile))) {
                    present.add(e.jarName().toLowerCase(Locale.ROOT));
                }
            }
        } catch (IOException ignored) { }
        for (Item item : items) {
            rows.add(new Row(item, index, present));
        }
        if (items.isEmpty()) {
            JLabel none = new JLabel(" ");
            none.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(14), UiScale.scale(14), UiScale.scale(14), UiScale.scale(14)));
            rows.add(none);
        }
        rows.revalidate();
        rows.repaint();
    }

    private void say(String text, boolean problem) {
        status.setForeground(problem ? Theme.WARN : Theme.MUTED);
        status.setText(text.isEmpty() ? " " : text);
        status.setToolTipText(text.isBlank() ? null : text);
    }

    private static String compact(long n) {
        if (n >= 1_000_000_000L) {
            return String.format(Locale.ROOT, "%.1fB", n / 1e9);
        }
        if (n >= 1_000_000L) {
            return String.format(Locale.ROOT, "%.1fM", n / 1e6);
        }
        if (n >= 1_000L) {
            return String.format(Locale.ROOT, "%.0fK", n / 1e3);
        }
        return Long.toString(n);
    }

    // --- installing -----------------------------------------------------------------------------------------

    private void install(Item item, boolean replacing) {
        if (busy) {
            return;
        }
        if (!host.canInstall(replacing)) {
            say(host.blockedReason(), true);
            return;
        }
        busy = true;
        renderRows();
        say("Checking what " + item.title() + " needs...", false);
        Thread planner = new Thread(() -> {
            ModInstaller.Plan plan = null;
            IOException failure = null;
            try {
                InstalledIndex index = InstalledIndex.load(profile.dir());
                if (dataPacks) {
                    plan = item.candidate() instanceof CurseForge.DataPackCandidate c
                            ? ModInstaller.planCurseForgeDataPack(c)
                            : ModInstaller.planModrinthDataPack((Modrinth.Candidate) item.candidate(), profile);
                } else {
                    plan = hangar
                            ? ModInstaller.planHangar((Hangar.Candidate) item.candidate(), ModFolder.scan(ModFolder.folderOf(profile)))
                            : ModInstaller.planModrinth((Modrinth.Candidate) item.candidate(), profile, index);
                }
            } catch (IOException e) {
                failure = e;
            }
            ModInstaller.Plan p = plan;
            IOException f = failure;
            SwingUtilities.invokeLater(() -> {
                if (f != null) {
                    finish(f.getMessage(), true);
                } else {
                    confirmAndInstall(item, p);
                }
            });
        }, "plan-" + item.title());
        planner.setDaemon(true);
        planner.start();
    }

    private void confirmAndInstall(Item item, ModInstaller.Plan plan) {
        if (plan.downloads().size() > 1 || !plan.notes().isEmpty()) {
            StringBuilder text = new StringBuilder("<html><body style='width: " + UiScale.scale(380) + "px'><b>" + escape(item.title()) + "</b> will be installed.");
            if (plan.downloads().size() > 1) {
                text.append("<br><br>It needs these too, so they are installed with it:<ul>");
                plan.downloads().stream().filter(ModInstaller.Download::dependency)
                        .forEach(d -> text.append("<li>").append(escape(d.title())).append("</li>"));
                text.append("</ul>");
            }
            for (String note : plan.notes()) {
                text.append("<br>").append(escape(note));
            }
            text.append("</body></html>");
            Object[] options = {"Install", "Cancel"};
            int answer = JOptionPane.showOptionDialog(this, text.toString(), "Install " + item.title(), JOptionPane.DEFAULT_OPTION,
                    JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
            if (answer != 0) {
                finish("Cancelled.", false);
                return;
            }
        }
        say("Installing " + item.title() + "...", false);
        Thread worker = new Thread(() -> {
            ModInstaller.Outcome outcome = null;
            IOException failure = null;
            try {
                ServerManager.Progress progress = (text, fraction) -> SwingUtilities.invokeLater(() -> say(text, false));
                outcome = dataPacks ? ModInstaller.installDataPacks(plan.downloads(), profile, progress)
                        : ModInstaller.install(plan.downloads(), profile, progress);
            } catch (InterruptedIOException e) {
                failure = new IOException("Cancelled.");
            } catch (IOException e) {
                failure = e;
            }
            ModInstaller.Outcome o = outcome;
            IOException f = failure;
            SwingUtilities.invokeLater(() -> {
                if (f != null) {
                    finish(f.getMessage(), true);
                } else {
                    report(item, plan, o);
                }
            });
        }, "install-" + item.title());
        worker.setDaemon(true);
        worker.start();
    }

    private void report(Item item, ModInstaller.Plan plan, ModInstaller.Outcome o) {
        StringBuilder message = new StringBuilder();
        if (!o.installed().isEmpty()) {
            message.append("Installed ").append(String.join(", ", o.installed())).append(". ");
        }
        for (String r : o.replaced()) {
            message.append("Replaced ").append(r).append(". ");
        }
        if (!o.clientOnly().isEmpty()) {
            message.append(String.join(", ", o.clientOnly())).append(" is for the game client only, so it was left out. ");
        }
        boolean problem = !o.failed().isEmpty() || !o.manual().isEmpty() || o.installed().isEmpty();
        List<String> lines = new ArrayList<>();
        o.failed().forEach((title, why) -> lines.add(title + ": " + why));
        if (!lines.isEmpty()) {
            message.append("Couldn't install ").append(String.join(" ", lines));
        }
        if (message.length() == 0) {
            message.append("Nothing was installed.");
        }
        for (String note : plan.notes()) {
            message.append(' ').append(note);
        }
        busy = false;
        renderRows();
        host.installed(message.toString().strip(), !o.installed().isEmpty() && o.installed().stream().anyMatch(s -> !s.endsWith("(already installed)")), problem);
        say(message.toString().strip(), problem);
        if (!o.failed().isEmpty() || !o.manual().isEmpty()) {
            showProblems(item, o);
        }
    }

    private void showProblems(Item item, ModInstaller.Outcome o) {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        if (!o.failed().isEmpty()) {
            box.add(new JLabel("<html><body style='width: " + UiScale.scale(420) + "px'><b>These couldn't be installed:</b></body></html>"));
            o.failed().forEach((title, why) -> box.add(new JLabel("<html><body style='width: " + UiScale.scale(420) + "px'>" + escape(title) + ": " + escape(why) + "</body></html>")));
            box.add(Box.createVerticalStrut(UiScale.scale(8)));
        }
        if (!o.manual().isEmpty()) {
            box.add(new JLabel("<html><body style='width: " + UiScale.scale(420) + "px'><b>Get these from their page yourself.</b> Their authors don't let "
                    + "other apps download them. Put the jar in the folder, then press Refresh.</body></html>"));
            for (ModInstaller.Manual m : o.manual()) {
                JPanel line = new JPanel(new FlowLayout(FlowLayout.LEFT, UiScale.scale(8), UiScale.scale(2)));
                line.add(new JLabel(m.title()));
                ThemedButton open = new ThemedButton("Open page", ThemedButton.Kind.DEFAULT);
                open.addActionListener(e -> Links.open(this, m.page()));
                line.add(open);
                box.add(line);
            }
            box.add(Box.createVerticalStrut(UiScale.scale(8)));
        }
        JOptionPane.showMessageDialog(this, box, item.title(), o.failed().isEmpty() ? JOptionPane.INFORMATION_MESSAGE : JOptionPane.WARNING_MESSAGE);
    }

    private void finish(String message, boolean problem) {
        busy = false;
        renderRows();
        say(message, problem);
        if (problem) {
            JOptionPane.showMessageDialog(this, message, "Couldn't install", JOptionPane.WARNING_MESSAGE);
        }
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** One result: its name, what it does, how many downloads, and the button that installs it. */
    private final class Row extends JPanel {
        private static final long serialVersionUID = 1L;

        Row(Item item, InstalledIndex index, Set<String> present) {
            super(new BorderLayout(UiScale.scale(12), 0));
            setOpaque(false);
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, UiScale.scale(1), 0, Theme.BORDER),
                    BorderFactory.createEmptyBorder(UiScale.scale(6), UiScale.scale(12), UiScale.scale(6), UiScale.scale(10))));
            setPreferredSize(new Dimension(UiScale.scale(10), ROW_HEIGHT));
            setMinimumSize(new Dimension(0, ROW_HEIGHT));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, ROW_HEIGHT));
            setAlignmentX(LEFT_ALIGNMENT);

            var found = index == null ? null : index.findProject(item.source(), item.projectId());
            boolean installed = found != null && present.contains(found.getKey());
            boolean same = installed && found.getValue().fileId().equals(item.fileId());

            JLabel title = new ClippedLabel("<html><span style='white-space:nowrap'><b>" + escape(item.title()) + "</b>"
                    + (item.author().isEmpty() ? "" : "  <span style='color:#8a929e'>by " + escape(item.author()) + "</span>")
                    + "</span></html>");
            JLabel sub = new ClippedLabel(item.description().isEmpty() ? " " : item.description());
            sub.setForeground(Theme.MUTED);
            sub.setFont(sub.getFont().deriveFont(UiScale.scale(11.5f)));
            JPanel text = new JPanel(new GridLayout(0, 1, 0, UiScale.scale(3)));
            text.setOpaque(false);
            text.add(title);
            text.add(sub);
            String tip = "<html><b>" + escape(item.title()) + "</b><br>" + escape(item.description()) + "</html>";
            setToolTipText(tip);
            title.setToolTipText(tip);
            sub.setToolTipText(tip);

            boolean picked = picker != null && picker.chosen(item.projectId());
            String tagText = picked ? "Added" : same ? "Installed" : !item.tag().isEmpty() ? item.tag()
                    : installed ? "An older version is installed" : "";
            JLabel tag = new JLabel(tagText, JLabel.RIGHT);
            tag.setForeground(same || picked ? Theme.OK : Theme.WARN);
            tag.setFont(tag.getFont().deriveFont(UiScale.scale(11.5f)));
            fix(tag, UiScale.scale(230), UiScale.scale(20));
            JLabel downloads = new JLabel(compact(item.downloads()) + " downloads", JLabel.RIGHT);
            downloads.setForeground(Theme.MUTED);
            downloads.setFont(downloads.getFont().deriveFont(UiScale.scale(11.5f)));
            fix(downloads, UiScale.scale(110), UiScale.scale(20));

            boolean update = installed && !same;
            String label = !item.downloadable() ? "Open page" : picker != null ? picked ? "Remove" : "Add"
                    : same ? "Installed" : update ? "Update" : "Install";
            ThemedButton button = new ThemedButton(label,
                    same || picked || !item.downloadable() ? ThemedButton.Kind.DEFAULT : ThemedButton.Kind.PRIMARY);
            if (picker != null) {
                button.setToolTipText(picked ? "Don't put " + item.title() + " in the new server"
                        : "Put " + item.title() + " in the new server");
                button.addActionListener(e -> {
                    picker.toggle(((Modrinth.Candidate) item.candidate()).project());
                    renderRows();
                });
            } else if (!item.downloadable()) {
                button.setToolTipText("Open its page in your browser");
                button.addActionListener(e -> Links.open(BrowsePanel.this, item.page()));
            } else if (same) {
                button.setEnabled(false);
            } else {
                boolean allowed = !busy && host.canInstall(update);
                button.setEnabled(allowed);
                button.setToolTipText(busy ? "Wait for the other install to finish" : allowed
                        ? (update ? "Replace the installed version with the newest one"
                        : "Download it and put it in the " + (dataPacks ? "datapacks" : profile.type().extrasFolder()) + " folder")
                        : host.blockedReason());
                button.addActionListener(e -> install(item, update));
            }
            fix(button, UiScale.scale(96), UiScale.scale(32));

            JPanel east = new JPanel();
            east.setOpaque(false);
            east.setLayout(new BoxLayout(east, BoxLayout.X_AXIS));
            east.add(tag);
            east.add(Box.createHorizontalStrut(UiScale.scale(6)));
            east.add(downloads);
            east.add(Box.createHorizontalStrut(UiScale.scale(10)));
            east.add(button);
            JPanel centered = new JPanel(new GridBagLayout());
            centered.setOpaque(false);
            centered.add(east);
            ModTile tile = new ModTile(item.title(), ICON_SIZE);
            tile.setToolTipText(tip);
            if (item.iconUrl() != null) {
                ModIcons.load("url:" + item.iconUrl(), () -> ModIcon.download(item.iconUrl()), tile);
            }
            JPanel icon = new JPanel(new GridBagLayout());
            icon.setOpaque(false);
            icon.add(tile);
            add(icon, BorderLayout.WEST);
            add(text, BorderLayout.CENTER);
            add(centered, BorderLayout.EAST);
        }

        private void fix(java.awt.Component c, int w, int h) {
            Dimension d = new Dimension(w, h);
            c.setPreferredSize(d);
            c.setMinimumSize(d);
            c.setMaximumSize(d);
        }
    }
}
