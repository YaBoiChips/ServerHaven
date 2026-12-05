package serverhaven.ui;

import serverhaven.core.AppVersion;
import serverhaven.core.UpdateInstaller;
import serverhaven.core.UpdateSettings;
import serverhaven.core.Updates;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Looking for a newer Server Haven on GitHub and putting it in: the quiet check when the program starts, the Check for
 * updates button, the "update available" window, the download, and the message after an update that was installed or
 * turned down. Closing the program and running the installer is the main window's job ({@link Host#installUpdate}),
 * because it knows which servers are running.
 */
final class UpdateFlow {
    interface Host {
        /** A newer version exists: keep a note about it in the window. */
        void updateFound(Updates.Release release);

        /** The note about a newer version is no longer wanted. */
        void updateDismissed();

        /** Closes Server Haven (after asking), runs the installer in {@code msi}, and opens the new version. */
        void installUpdate(Updates.Release release, Path msi);
    }

    private UpdateFlow() {}

    /** Looks in the background when the last look was long enough ago, and says nothing unless something newer turns up. */
    static void checkQuietly(Host host) {
        if (!UpdateSettings.dueForCheck()) {
            return;
        }
        Thread t = new Thread(() -> {
            try {
                Optional<Updates.Release> found = Updates.available();
                UpdateSettings.markChecked();
                found.filter(r -> !hidden(r)).ifPresent(r -> SwingUtilities.invokeLater(() -> host.updateFound(r)));
            } catch (IOException | RuntimeException ignored) {
                // Offline, or GitHub is busy: try again the next time Server Haven starts.
            }
        }, "update-check");
        t.setDaemon(true);
        t.start();
    }

    /** Whether the user asked to hear no more about this version (a later one is still announced). */
    private static boolean hidden(Updates.Release release) {
        String skipped = UpdateSettings.skipped();
        return !skipped.isEmpty() && AppVersion.parse(skipped) != null && AppVersion.compare(release.version(), skipped) <= 0;
    }

    /** The Check for updates button: looks now, behind a progress window, and always says what it found. */
    static void checkNow(Component owner, Host host) {
        BusyDialog.Outcome<Optional<Updates.Release>> looked = BusyDialog.run(owner, "Check for updates",
                "Looking for a newer version of Server Haven...", true, progress -> Updates.latest());
        if (looked.cancelled()) {
            return;
        }
        if (!looked.ok()) {
            JOptionPane.showMessageDialog(owner, "<html><body style='width: " + UiScale.scale(340) + "px'>" + escape(looked.failure().getMessage()) + "</body></html>",
                    "Couldn't check for updates", JOptionPane.WARNING_MESSAGE);
            return;
        }
        UpdateSettings.markChecked();
        Optional<Updates.Release> release = looked.value();
        JCheckBox auto = autoBox();
        if (release.isEmpty()) {
            JOptionPane.showMessageDialog(owner, panel("<b>There is nothing newer to get.</b><br>No version of Server Haven has been published on GitHub "
                    + "yet. You have version " + escape(AppVersion.current()) + ".", auto), "Check for updates", JOptionPane.INFORMATION_MESSAGE);
            UpdateSettings.setAutoCheck(auto.isSelected());
            host.updateDismissed();
            return;
        }
        if (!AppVersion.isNewer(release.get().version())) {
            JOptionPane.showMessageDialog(owner, panel("<b>Server Haven is up to date.</b><br>Version " + escape(AppVersion.current())
                    + " is the newest one.", auto), "Check for updates", JOptionPane.INFORMATION_MESSAGE);
            UpdateSettings.setAutoCheck(auto.isSelected());
            host.updateDismissed();
            return;
        }
        offer(owner, host, release.get());
    }

    /** Tells the user a newer version exists and asks what to do about it. */
    static void offer(Component owner, Host host, Updates.Release release) {
        // The sidebar note always names the release the user was last shown, so a "Later", a cancelled download or a
        // refused question leaves a way back to exactly this one.
        host.updateFound(release);
        boolean installed = UpdateInstaller.installed() != null;
        boolean canInstall = installed && release.hasInstaller();

        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.add(line("<b>Server Haven " + escape(release.version()) + " is available.</b>  You have " + escape(AppVersion.current()) + "."));
        if (!release.notes().isBlank()) {
            box.add(Box.createVerticalStrut(UiScale.scale(10)));
            box.add(line("What's new:"));
            JTextArea notes = new JTextArea(release.notes());
            notes.setEditable(false);
            notes.setLineWrap(true);
            notes.setWrapStyleWord(true);
            notes.setCaretPosition(0);
            notes.setBackground(Theme.FIELD);
            notes.setForeground(Theme.TEXT);
            notes.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(6), UiScale.scale(8), UiScale.scale(6), UiScale.scale(8)));
            JScrollPane scroll = new JScrollPane(notes);
            scroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER));
            scroll.setPreferredSize(UiScale.dim(440, 150));
            scroll.setAlignmentX(Component.LEFT_ALIGNMENT);
            box.add(scroll);
        }
        box.add(Box.createVerticalStrut(UiScale.scale(10)));
        if (canInstall) {
            box.add(line("Updating closes Server Haven, installs the new version and opens it again. Your servers and worlds are not touched."));
        } else if (!release.hasInstaller()) {
            box.add(line("This version has no installer attached to it yet. The releases page on GitHub will have it once it is added."));
        } else {
            box.add(line("This copy of Server Haven wasn't put here by the installer, so it can't update itself. "
                    + "Download the new installer from the releases page instead."));
        }
        JCheckBox auto = autoBox();
        box.add(Box.createVerticalStrut(UiScale.scale(8)));
        JPanel check = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        check.add(auto);
        check.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(check);

        Object[] options = {canInstall ? "Update now" : "Open download page", "Later", "Skip this version"};
        int answer = JOptionPane.showOptionDialog(owner, box, "Update available", JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE,
                null, options, options[0]);
        UpdateSettings.setAutoCheck(auto.isSelected());
        if (answer == 2) {
            UpdateSettings.skip(release.version());
            host.updateDismissed();
        } else if (answer == 0) {
            if (canInstall) {
                download(owner, host, release);
            } else {
                Links.open(owner, release.pageUrl());
            }
        }
    }

    private static void download(Component owner, Host host, Updates.Release release) {
        BusyDialog.Outcome<Path> got = BusyDialog.run(owner, "Updating Server Haven", "Downloading Server Haven " + release.version() + "...",
                true, progress -> Updates.download(release, progress));
        if (got.cancelled()) {
            return;
        }
        if (!got.ok()) {
            JOptionPane.showMessageDialog(owner, "<html><body style='width: " + UiScale.scale(380) + "px'>" + escape(got.failure().getMessage())
                    + "<br><br>Nothing was changed. You can try again, or get the installer from<br>" + escape(Updates.releasesPage())
                    + "</body></html>", "Couldn't download the update", JOptionPane.ERROR_MESSAGE);
            return;
        }
        host.installUpdate(release, got.value());
    }

    /** After a restart for an update: says whether it went through, once. */
    static void reportLastUpdate(Component owner) {
        UpdateInstaller.takeResult().ifPresent(outcome -> {
            String now = AppVersion.current();
            boolean worked = outcome.installed() && AppVersion.parse(outcome.version()) != null && AppVersion.compare(now, outcome.version()) >= 0;
            if (worked) {
                JOptionPane.showMessageDialog(owner, "<html><body style='width: " + UiScale.scale(340) + "px'><b>Server Haven was updated.</b><br>You now have version "
                        + escape(now) + ".</body></html>", "Update installed", JOptionPane.INFORMATION_MESSAGE);
                return;
            }
            String why = outcome.status().equals("cancelled")
                    ? "Windows' permission prompt was turned down, or the installer couldn't be started."
                    : outcome.installed() ? "The installer finished, but this is still version " + escape(now) + "."
                    : "The installer reported: " + escape(outcome.detail()) + ".";
            JOptionPane.showMessageDialog(owner, "<html><body style='width: " + UiScale.scale(380) + "px'><b>The update to version " + escape(outcome.version())
                    + " wasn't installed.</b><br>" + why + "<br><br>You are still on version " + escape(now) + ". Nothing was lost. "
                    + "You can try again with Check for updates.</body></html>", "Update not installed", JOptionPane.WARNING_MESSAGE);
        });
    }

    private static JCheckBox autoBox() {
        JCheckBox auto = new JCheckBox("Look for updates when Server Haven starts", UpdateSettings.autoCheck());
        auto.setOpaque(false);
        return auto;
    }

    private static JPanel panel(String html, JCheckBox auto) {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.add(line(html));
        box.add(Box.createVerticalStrut(UiScale.scale(10)));
        JPanel check = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        check.add(auto);
        check.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(check);
        return box;
    }

    private static JLabel line(String html) {
        JLabel l = new JLabel("<html><body style='width: " + UiScale.scale(440) + "px'>" + html + "</body></html>");
        l.setAlignmentX(Component.LEFT_ALIGNMENT);
        return l;
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
