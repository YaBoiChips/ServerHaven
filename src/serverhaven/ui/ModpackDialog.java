package serverhaven.ui;

import serverhaven.core.ApiKeys;
import serverhaven.core.CurseForge;
import serverhaven.core.ModFolder;
import serverhaven.core.ModInstaller;
import serverhaven.core.Modpack;
import serverhaven.core.ServerInstance;
import serverhaven.core.ServerProfile;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.Component;
import java.awt.FlowLayout;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Importing a Modrinth or CurseForge modpack into a stopped server: pick the file, look it over, confirm, download. */
final class ModpackDialog {
    interface Done {
        void finished(String message, boolean problem);
    }

    /** Test hook: when set, this file is used instead of showing the file chooser. */
    static volatile Path testFile;

    private ModpackDialog() {}

    static void run(Component owner, ServerInstance server, Done done) {
        Path file = testFile != null ? testFile : choose(owner);
        if (file == null) {
            return;
        }
        ServerProfile profile = server.profile();

        BusyDialog.Outcome<Modpack.Pack> read;
        while (true) {
            read = BusyDialog.run(owner, "Import modpack", "Reading the modpack...", true, progress -> {
                Modpack.Pack pack = Modpack.read(file);
                if (!pack.resolved()) {
                    progress.update("Asking CurseForge about the pack's " + pack.files().size() + " mods...", -1);
                    pack = Modpack.resolve(pack);
                }
                return pack;
            });
            if (read.cancelled()) {
                return;
            }
            // Only a CurseForge pack needs a key, because it lists its mods by number. Ask for it right here.
            if (!read.ok() && (read.failure() instanceof CurseForge.MissingKeyException || read.failure() instanceof CurseForge.KeyRejectedException)) {
                if (askForKey(owner, read.failure().getMessage())) {
                    continue;
                }
                done.finished("The modpack needs a CurseForge API key.", true);
                return;
            }
            break;
        }
        if (!read.ok()) {
            JOptionPane.showMessageDialog(owner, read.failure().getMessage(), "Can't read the modpack", JOptionPane.WARNING_MESSAGE);
            done.finished("Couldn't read the modpack.", true);
            return;
        }
        Modpack.Pack pack = read.value();

        String problem = Modpack.problemFor(pack, profile);
        if (problem != null) {
            JOptionPane.showMessageDialog(owner, "<html><body style='width: 400px'><b>" + escape(pack.describe()) + "</b><br><br>"
                    + escape(problem) + "</body></html>", "This modpack doesn't fit this server", JOptionPane.WARNING_MESSAGE);
            done.finished("The modpack doesn't fit this server.", true);
            return;
        }

        List<ModFolder.Entry> existing = List.of();
        try {
            existing = ModFolder.scan(ModFolder.folderOf(profile)).stream().filter(ModFolder.Entry::enabled).toList();
        } catch (IOException ignored) { }
        JCheckBox turnOff = new JCheckBox(existing.size() == 1 ? "Turn off the 1 mod already in this server"
                : "Turn off the " + existing.size() + " mods already in this server");
        turnOff.setToolTipText("They get .disabled added to their names, so the pack runs on its own. You can turn them back on.");
        long clientOnly = pack.clientOnlyCount();
        long manual = pack.files().stream().filter(e -> !e.clientOnly() && e.url() == null).count();
        long toDownload = pack.files().size() - clientOnly - manual;

        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.add(line("<b>" + escape(pack.describe()) + "</b>" + (pack.author().isEmpty() ? "" : " by " + escape(pack.author()))));
        box.add(line("For " + pack.loaderName() + (pack.loaderVersion().isEmpty() ? "" : " " + escape(pack.loaderVersion()))
                + " on Minecraft " + escape(pack.minecraft())));
        box.add(Box.createVerticalStrut(8));
        box.add(line(toDownload + " mods and files will be downloaded."));
        if (clientOnly > 0) {
            box.add(line(clientOnly == 1 ? "1 is only for the game client, so it is left out. The server would crash on it."
                    : clientOnly + " are only for the game client, so they are left out. The server would crash on them."));
        }
        if (manual > 0) {
            box.add(line(manual == 1 ? "1 can't be downloaded from here, because its author doesn't allow it. You get a link to get it yourself."
                    : manual + " can't be downloaded from here, because their authors don't allow it. You get links to get them yourself."));
        }
        String warning = Modpack.warningFor(pack, profile);
        if (warning != null) {
            box.add(Box.createVerticalStrut(6));
            box.add(line("<span style='color:#e0a93a'>" + escape(warning) + "</span>"));
        }
        if (!existing.isEmpty()) {
            box.add(Box.createVerticalStrut(8));
            JPanel check = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            check.add(turnOff);
            box.add(check);
        }
        Object[] options = {"Import", "Cancel"};
        int answer = JOptionPane.showOptionDialog(owner, box, "Import modpack", JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
        if (answer != 0) {
            return;
        }

        Modpack.Options choice = new Modpack.Options(!existing.isEmpty() && turnOff.isSelected());
        BusyDialog.Outcome<Modpack.Result> run = BusyDialog.run(owner, "Importing " + pack.name(), "Starting...", true,
                progress -> Modpack.install(pack, profile, choice, progress));
        if (run.cancelled()) {
            JOptionPane.showMessageDialog(owner, "Cancelled. Some of the pack's mods may already have been downloaded.",
                    "Import cancelled", JOptionPane.INFORMATION_MESSAGE);
            done.finished("The import was cancelled.", true);
            return;
        }
        if (!run.ok()) {
            JOptionPane.showMessageDialog(owner, run.failure().getMessage(), "Couldn't import the modpack", JOptionPane.ERROR_MESSAGE);
            done.finished("Couldn't import the modpack.", true);
            return;
        }
        showResult(owner, pack, run.value(), done);
    }

    private static void showResult(Component owner, Modpack.Pack pack, Modpack.Result r, Done done) {
        boolean problems = !r.failed().isEmpty() || !r.manual().isEmpty();
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.add(line("<b>" + escape(pack.describe()) + "</b> was imported."));
        box.add(line(r.mods() + " mods and files downloaded, " + r.configFiles() + " settings files copied."));
        if (!r.turnedOff().isEmpty()) {
            box.add(line(r.turnedOff().size() == 1 ? "1 mod that was already here was turned off."
                    : r.turnedOff().size() + " mods that were already here were turned off."));
        }
        if (!r.clientOnly().isEmpty()) {
            box.add(line(r.clientOnly().size() == 1 ? "1 client-only mod was left out." : r.clientOnly().size() + " client-only mods were left out."));
        }
        if (!r.failed().isEmpty()) {
            box.add(Box.createVerticalStrut(8));
            box.add(line("<b>These couldn't be imported:</b>"));
            int shown = 0;
            for (Map.Entry<String, String> e : r.failed().entrySet()) {
                if (shown++ == 8) {
                    box.add(line("...and " + (r.failed().size() - 8) + " more."));
                    break;
                }
                box.add(line(escape(e.getKey()) + ": " + escape(e.getValue())));
            }
        }
        if (!r.manual().isEmpty()) {
            box.add(Box.createVerticalStrut(8));
            box.add(line("<b>Download these yourself</b> (their authors don't allow other apps to), put the jars in the mods folder, and press Refresh:"));
            int shown = 0;
            for (ModInstaller.Manual m : r.manual()) {
                if (shown++ == 10) {
                    box.add(line("...and " + (r.manual().size() - 10) + " more."));
                    break;
                }
                JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
                row.add(new JLabel(m.title()));
                ThemedButton open = new ThemedButton("Open page", ThemedButton.Kind.DEFAULT);
                open.addActionListener(e -> Links.open(owner, m.page()));
                row.add(open);
                box.add(row);
            }
        }
        JOptionPane.showMessageDialog(owner, box, problems ? "Modpack imported, with problems" : "Modpack imported",
                problems ? JOptionPane.WARNING_MESSAGE : JOptionPane.INFORMATION_MESSAGE);
        String summary = "Imported " + pack.describe() + ": " + r.mods() + " mods and files, " + r.clientOnly().size()
                + " client-only left out" + (r.manual().isEmpty() ? "" : ", " + r.manual().size() + " to download yourself")
                + (r.failed().isEmpty() ? "." : ", " + r.failed().size() + " failed.");
        done.finished(summary, problems);
    }

    /**
     * Asks for a CurseForge API key and remembers it. Returns true when a key was saved and the pack should be read
     * again, false when the user gave up.
     */
    private static boolean askForKey(Component owner, String problem) {
        JTextField field = new JTextField(36);
        field.setName("curseforge-key");
        ThemedButton open = new ThemedButton("Open console.curseforge.com", ThemedButton.Kind.DEFAULT);
        open.addActionListener(e -> Links.open(owner, "https://console.curseforge.com/"));
        JPanel openRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        openRow.add(open);
        openRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        JPanel fieldRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        fieldRow.add(field);
        fieldRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        String message = problem;
        while (true) {
            JPanel box = new JPanel();
            box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
            box.add(line("<b>This pack comes from CurseForge.</b>"));
            box.add(line(escape(message)));
            box.add(Box.createVerticalStrut(6));
            box.add(line("A CurseForge pack lists its mods by number, and CurseForge only tells apps that have a free API key what they are. "
                    + "Sign in at <b>console.curseforge.com</b>, open <b>API keys</b>, and paste the key here. Server Haven keeps it on this PC, "
                    + "never in a server's folder, and uses it only for CurseForge packs. (Finding mods to install doesn't need it.)"));
            box.add(Box.createVerticalStrut(8));
            box.add(fieldRow);
            box.add(Box.createVerticalStrut(6));
            box.add(openRow);
            Object[] options = {"Save key and import", "Cancel"};
            int answer = JOptionPane.showOptionDialog(owner, box, "CurseForge API key", JOptionPane.DEFAULT_OPTION,
                    JOptionPane.QUESTION_MESSAGE, null, options, options[0]);
            if (answer != 0) {
                return false;
            }
            try {
                ApiKeys.saveCurseForge(field.getText());
            } catch (IOException e) {
                message = e.getMessage();
                continue;
            }
            if (ApiKeys.hasCurseForge()) {
                return true;
            }
            message = "Paste the key first.";
        }
    }

    private static Path choose(Component owner) {
        JFileChooser chooser = new JFileChooser(new File(System.getProperty("user.home"), "Downloads").isDirectory()
                ? new File(System.getProperty("user.home"), "Downloads") : new File(System.getProperty("user.home")));
        chooser.setDialogTitle("Choose a modpack");
        chooser.setFileFilter(new FileNameExtensionFilter("Modpacks (.mrpack from Modrinth, .zip from CurseForge)", "mrpack", "zip"));
        return chooser.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION ? chooser.getSelectedFile().toPath() : null;
    }

    private static JLabel line(String html) {
        JLabel l = new JLabel("<html><body style='width: 440px'>" + html + "</body></html>");
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
