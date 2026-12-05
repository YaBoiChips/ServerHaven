package serverhaven.ui;

import serverhaven.core.PortCheck;
import serverhaven.core.ServerInstance;
import serverhaven.core.ServerManager;
import serverhaven.core.ServerSetup;
import serverhaven.core.ServerSetup.Status;
import serverhaven.core.ServerSetup.Step;
import serverhaven.core.StartingMods;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One server that is being built: its page (the steps, a progress bar and the log) and the thread doing the work. Each
 * job has its own tab in the server list, so several servers can be set up at the same time.
 */
final class SetupJob extends JPanel {
    private static final long serialVersionUID = 1L;

    /** Only one job asks the user a question at a time, so the pop-ups don't pile up. */
    private static final ReentrantLock PROMPT = new ReentrantLock();

    /** What the window does for a job. */
    interface Host {
        /** The job's status changed, which the server list shows. */
        void changed(SetupJob job);

        /** Every server a new one could clash with on its port. */
        Collection<ServerInstance> servers();

        /** The server is built and running (or at least created): swap this page for the server's own. */
        void finished(SetupJob job, ServerSetup.Result result);

        /** The page isn't needed any more: the setup was cancelled, or its failure was dismissed. */
        void dismiss(SetupJob job);
    }

    enum Phase { RUNNING, CANCELLING, FAILED, DONE }

    private final ServerManager manager;
    private final ServerSetup.Request request;
    private final Host host;
    private final String name;

    private final Map<Step, StepRow> rows = new EnumMap<>(Step.class);
    private final JPanel stepList = new JPanel();
    private final JProgressBar bar = new JProgressBar(0, 1000);
    private final JTextArea log = new JTextArea();
    private final JLabel status = new ClippedLabel("");
    private final ThemedButton cancelButton = new ThemedButton("Cancel", ThemedButton.Kind.DANGER);
    private final ThemedButton retryButton = new ThemedButton("Try again", ThemedButton.Kind.PRIMARY);
    private final ThemedButton dismissButton = new ThemedButton("Dismiss", ThemedButton.Kind.DEFAULT);
    private final Timer spinner = new Timer(80, e -> rows.values().forEach(StepRow::repaintIcon));

    private Phase phase = Phase.RUNNING;
    private volatile Thread worker;
    private volatile ServerInstance instance;
    private ServerInstance.Listener logListener;

    SetupJob(ServerManager manager, ServerSetup.Request request, Host host) {
        super(new BorderLayout(0, UiScale.scale(18)));
        this.manager = manager;
        this.request = request;
        this.host = host;
        this.name = request.dir().getFileName().toString();
        setOpaque(false);
        setBorder(BorderFactory.createEmptyBorder(UiScale.scale(24), UiScale.scale(28), UiScale.scale(24), UiScale.scale(28)));

        add(buildHeader(), BorderLayout.NORTH);
        add(buildCard(), BorderLayout.CENTER);

        cancelButton.addActionListener(e -> cancel());
        retryButton.addActionListener(e -> retry());
        dismissButton.addActionListener(e -> host.dismiss(this));
        showPhase();
    }

    String name() {
        return name;
    }

    /** What is being built, like "Paper 1.21.4". */
    String typeAndVersion() {
        return request.type().displayName() + " " + request.version().id();
    }

    BufferedImage icon() {
        return request.icon();
    }

    int port() {
        return request.options().port();
    }

    Phase phase() {
        return phase;
    }

    /** Whether the server is still being built (as opposed to having failed). */
    boolean isActive() {
        return phase == Phase.RUNNING || phase == Phase.CANCELLING;
    }

    /** The server process, once the setup has created it. */
    ServerInstance instance() {
        return instance;
    }

    /** The short status the server list shows under the name. */
    String statusText() {
        return switch (phase) {
            case RUNNING -> "Setting up...";
            case CANCELLING -> "Cancelling...";
            case FAILED -> "Setup failed";
            case DONE -> "Done";
        };
    }

    /** Sets the name and port aside and starts building. */
    void start() {
        manager.plan(name, port());
        run();
    }

    private JPanel buildHeader() {
        JLabel title = Theme.heading(name, 24);
        JLabel subtitle = new ClippedLabel(typeAndVersion() + "   |   " + ram() + "   |   " + request.dir());
        subtitle.setForeground(Theme.MUTED);
        status.setForeground(Theme.TEXT);
        status.setIconTextGap(UiScale.scale(8));
        JPanel p = new JPanel(new BorderLayout(0, UiScale.scale(4)));
        p.setOpaque(false);
        p.add(title, BorderLayout.NORTH);
        p.add(subtitle, BorderLayout.CENTER);
        p.add(status, BorderLayout.SOUTH);
        return p;
    }

    private String ram() {
        double gb = request.ramMb() / 1024.0;
        return String.format(gb == Math.floor(gb) ? "%.0f GB RAM" : "%.2f GB RAM", gb);
    }

    private Card buildCard() {
        stepList.setOpaque(false);
        stepList.setLayout(new BoxLayout(stepList, BoxLayout.Y_AXIS));
        for (Step step : Step.values()) {
            StepRow row = new StepRow(step);
            row.setTitle(step.label(request.type()));
            rows.put(step, row);
            row.setVisible(switch (step) {
                case INSTALL -> request.type().needsInstall();
                case MODS -> !request.mods().isEmpty();
                default -> true;
            });
            stepList.add(row);
        }

        bar.setStringPainted(false);
        bar.setPreferredSize(UiScale.dim(10, 14));

        log.setEditable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(true);
        log.setFont(Theme.MONO.deriveFont(UiScale.scale(11.5f)));
        log.setMargin(UiScale.insets(6, 8, 6, 8));
        JScrollPane logScroll = new JScrollPane(log);
        logScroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER));

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, UiScale.scale(8), 0));
        buttons.setOpaque(false);
        buttons.add(retryButton);
        buttons.add(dismissButton);
        buttons.add(cancelButton);

        JPanel top = new JPanel(new BorderLayout(0, UiScale.scale(12)));
        top.setOpaque(false);
        top.add(Theme.heading("Processes", 17), BorderLayout.NORTH);
        top.add(stepList, BorderLayout.CENTER);
        top.add(bar, BorderLayout.SOUTH);

        Card card = new Card(new BorderLayout(0, UiScale.scale(12)));
        card.add(top, BorderLayout.NORTH);
        card.add(logScroll, BorderLayout.CENTER);
        card.add(buttons, BorderLayout.SOUTH);
        return card;
    }

    /** Asks a running setup to stop; it deletes what it built. Returns its thread so the caller can wait for it. */
    Thread cancel() {
        Thread t = worker;
        if (t != null && phase == Phase.RUNNING) {
            phase = Phase.CANCELLING;
            showPhase();
            t.interrupt();
        }
        return t;
    }

    /** Stops the page's timer and stops it listening to the server. */
    void dispose() {
        spinner.stop();
        detachLog();
    }

    private void retry() {
        String problem = manager.validateName(name);
        if (problem != null) {
            JOptionPane.showMessageDialog(this, problem + "\nDismiss this one and create the server again under another name.",
                    "Can't try again", JOptionPane.WARNING_MESSAGE);
            return;
        }
        instance = null;
        appendLog("");
        appendLog("Trying again...");
        start();
    }

    private void run() {
        phase = Phase.RUNNING;
        resetProgress();
        showPhase();
        Thread t = new Thread(() -> {
            try {
                ServerSetup.Result result = ServerSetup.run(request, new Bridge());
                SwingUtilities.invokeLater(() -> finished(result, null, false));
            } catch (InterruptedException e) {
                SwingUtilities.invokeLater(() -> finished(null, null, true));
            } catch (IOException | RuntimeException e) {
                SwingUtilities.invokeLater(() -> finished(null, e, false));
            }
        }, "server-setup-" + name);
        t.setDaemon(true);
        worker = t;
        t.start();
    }

    private void finished(ServerSetup.Result result, Exception error, boolean cancelled) {
        worker = null;
        bar.setIndeterminate(false);
        bar.setValue(0);
        if (cancelled) {
            appendLog("Setup cancelled. Nothing was kept.");
            phase = Phase.DONE;
            manager.unplan(name);
            dispose();
            host.dismiss(this);
        } else if (error != null) {
            appendLog("Setup failed: " + error.getMessage());
            if (Files.isDirectory(request.dir())) {
                appendLog("The server's files were kept in " + request.dir() + ".");
            }
            phase = Phase.FAILED;
            manager.unplan(name);
            detachLog();
            showPhase();
            host.changed(this);
        } else {
            phase = Phase.DONE;
            if (!result.launched() && result.eulaDeclined()) {
                boolean missing = result.mods() != null && !result.mods().complete();
                JOptionPane.showMessageDialog(this,
                        "\"" + name + "\" was created, but it can't start until you accept the Minecraft EULA.\n"
                                + "Press Start on its page and you'll be asked again."
                                + (missing ? "\n\nSome of the mods aren't in it. Its console lists them; add them first." : ""),
                        "EULA not accepted", JOptionPane.INFORMATION_MESSAGE);
            } else if (!result.launched() && !result.heldForMods()) {
                JOptionPane.showMessageDialog(this,
                        "\"" + name + "\" was created but not started.\n"
                                + "Change its port in Settings (or stop the other server), then press Start on its page.",
                        "Server not started", JOptionPane.INFORMATION_MESSAGE);
            }
            dispose();
            host.finished(this, result);
            manager.unplan(name);
        }
    }

    /** Shows the buttons and status line that belong to the current phase. */
    private void showPhase() {
        boolean running = phase == Phase.RUNNING;
        cancelButton.setVisible(isActive());
        cancelButton.setEnabled(running);
        cancelButton.setText(running ? "Cancel" : "Cancelling...");
        retryButton.setVisible(phase == Phase.FAILED);
        dismissButton.setVisible(phase == Phase.FAILED);
        status.setIcon(Icons.dot(phase == Phase.FAILED ? Theme.DANGER : Theme.WARN, UiScale.scale(11)));
        status.setText(switch (phase) {
            case RUNNING -> "Setting up...  this tab becomes the server's page when it is ready";
            case CANCELLING -> "Cancelling...  deleting what was built";
            case FAILED -> "Setup failed.  The log below shows why";
            case DONE -> "Done";
        });
        if (isActive()) {
            spinner.start();
        } else {
            spinner.stop();
        }
        host.changed(this);
    }

    private void resetProgress() {
        rows.values().forEach(r -> r.set(Status.PENDING, ""));
        bar.setIndeterminate(false);
        bar.setValue(0);
        bar.setStringPainted(false);
    }

    private void appendLog(String line) {
        log.append(line + "\n");
        String text = log.getText();
        if (text.length() > 60_000) {
            log.setText(text.substring(text.length() - 40_000));
        }
        log.setCaretPosition(log.getDocument().getLength());
    }

    private void detachLog() {
        ServerInstance i = instance;
        if (i != null && logListener != null) {
            i.detach(logListener);
        }
        logListener = null;
    }

    /** Receives progress from the setup thread and shows it on the event thread. */
    private final class Bridge implements ServerSetup.Ui {
        @Override
        public void output(String line) {
            SwingUtilities.invokeLater(() -> appendLog(line));
        }

        @Override
        public void stepChanged(Step step, Status stepStatus, String detail) {
            SwingUtilities.invokeLater(() -> {
                rows.get(step).set(stepStatus, detail == null ? "" : detail);
                if (stepStatus == Status.RUNNING) {
                    bar.setStringPainted(false);
                    bar.setIndeterminate(step != Step.DOWNLOAD);
                    if (step == Step.DOWNLOAD) {
                        bar.setValue(0);
                    }
                } else if (stepStatus == Status.DONE || stepStatus == Status.FAILED) {
                    bar.setIndeterminate(false);
                    bar.setStringPainted(false);
                }
                appendLog("[" + step.label(request.type()) + "] " + stepStatus.name().toLowerCase()
                        + (detail == null || detail.isBlank() ? "" : ": " + detail));
            });
        }

        @Override
        public void stepProgress(Step step, String detail, double fraction) {
            SwingUtilities.invokeLater(() -> {
                rows.get(step).set(Status.RUNNING, detail);
                bar.setStringPainted(false);
                bar.setIndeterminate(fraction < 0);
                if (fraction >= 0) {
                    bar.setValue((int) (fraction * 1000));
                }
            });
        }

        @Override
        public boolean confirmMissingMods(ServerInstance created, StartingMods.Report report) throws InterruptedException {
            return ask(() -> MissingModsDialog.startAnyway(SetupJob.this, name, report));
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
        public void instanceCreated(ServerInstance created) {
            instance = created;
            logListener = new ServerInstance.Listener() {
                @Override
                public void onLine(String line) {
                    SwingUtilities.invokeLater(() -> appendLog(line));
                }
            };
            created.attach(logListener);
        }

        @Override
        public boolean confirmStart(ServerInstance created) throws InterruptedException {
            return ask(() -> {
                String conflict = PortCheck.conflict(created, host.servers(), true);
                return conflict == null || PortDialog.confirmStart(SetupJob.this, created.name(), conflict);
            });
        }

        @Override
        public boolean askEula() throws InterruptedException {
            return ask(() -> EulaDialog.ask(SetupJob.this, name));
        }

        /** Runs a question on the event thread, after any other job's question has been answered. */
        private boolean ask(java.util.function.BooleanSupplier question) throws InterruptedException {
            PROMPT.lockInterruptibly();
            try {
                boolean[] answer = {false};
                try {
                    SwingUtilities.invokeAndWait(() -> answer[0] = question.getAsBoolean());
                } catch (InvocationTargetException e) {
                    throw new IllegalStateException(e.getCause());
                }
                return answer[0];
            } finally {
                PROMPT.unlock();
            }
        }
    }
}
