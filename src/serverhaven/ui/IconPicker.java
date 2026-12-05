package serverhaven.ui;

import serverhaven.core.ServerIcon;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.Cursor;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Picks a server's icon: shows it, chooses an image for it, crops that image to a square, or removes the icon. */
final class IconPicker extends JPanel {
    private static Path lastFolder;

    private final Runnable onChange;
    private final IconPreview preview = new IconPreview(UiScale.scale(ServerIcon.SIZE));
    private final ThemedButton choose = smallButton("Choose image...");
    private final ThemedButton crop = smallButton("Crop...");
    private final ThemedButton remove = smallButton("Remove");
    private BufferedImage saved;
    private BufferedImage source;
    private Rectangle cropArea;
    private BufferedImage staged;
    private boolean removed;
    private boolean existingServer;
    private boolean active = true;

    IconPicker(Runnable onChange) {
        this.onChange = onChange;
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.X_AXIS));
        JPanel buttons = new JPanel();
        buttons.setOpaque(false);
        buttons.setLayout(new BoxLayout(buttons, BoxLayout.Y_AXIS));
        buttons.add(buttonRow(choose));
        buttons.add(Box.createVerticalStrut(UiScale.scale(6)));
        buttons.add(buttonRow(crop, remove));
        preview.setAlignmentY(CENTER_ALIGNMENT);
        buttons.setAlignmentY(CENTER_ALIGNMENT);
        add(preview);
        add(Box.createHorizontalStrut(UiScale.scale(12)));
        add(buttons);
        add(Box.createHorizontalGlue());

        choose.setToolTipText("Pick a PNG, JPG, GIF or BMP. It is resized to 64 x 64.");
        crop.setToolTipText("Choose which square part of the image to use");
        remove.setToolTipText("Give the server no icon");
        preview.getAccessibleContext().setAccessibleName("Server icon");
        choose.addActionListener(e -> chooseFile());
        crop.addActionListener(e -> openCrop());
        remove.addActionListener(e -> removeIcon());
        refresh();
    }

    /** Forgets any unsaved change and shows {@code current}, the icon the server has now (null for none). */
    void reset(BufferedImage current) {
        saved = current;
        source = null;
        cropArea = null;
        staged = null;
        removed = false;
        refresh();
    }

    /** The new 64 x 64 icon to write, or null if no image was chosen. */
    BufferedImage newIcon() {
        return staged;
    }

    /** Whether the icon the server has should be deleted. */
    boolean removalRequested() {
        return removed;
    }

    /** Tells the picker whether this is a server that already exists, which changes what its hint says. */
    void setExistingServer(boolean existing) {
        existingServer = existing;
        refresh();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        active = enabled;
        refresh();
    }

    /** What to say under the picker. */
    String hint() {
        String use = existingServer ? "Press Save to use it." : "Used when you create the server.";
        if (removed) {
            return "The icon is removed when you press Save.";
        }
        if (staged != null) {
            if (cropArea != null) {
                return "Cropped to a square. " + use;
            }
            if (source.getWidth() == source.getHeight()) {
                return "Resized to 64 x 64. " + use;
            }
            return "Fitted, not cropped. " + use;
        }
        if (saved != null) {
            if (hasWrongSize()) {
                return "server-icon.png is " + saved.getWidth() + " x " + saved.getHeight()
                        + ". Minecraft only shows 64 x 64 icons, so choose an image to replace it.";
            }
            return "This server's current icon. Choose an image to replace it.";
        }
        return "Shown in Minecraft's server list, at 64 x 64.";
    }

    /** Whether {@link #hint()} is a warning. */
    boolean hintIsWarning() {
        return !removed && staged == null && saved != null && hasWrongSize();
    }

    /** Uses the image in {@code file}, telling the user if it can't be read. */
    void useFile(Path file) {
        setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        try {
            use(ServerIcon.read(file));
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, e.getMessage(), "Couldn't use that image", JOptionPane.WARNING_MESSAGE);
        } finally {
            setCursor(Cursor.getDefaultCursor());
        }
    }

    /** Uses {@code image}: scaled to fit the icon, with the whole image showing. */
    void use(BufferedImage image) {
        source = image;
        cropArea = null;
        staged = ServerIcon.fit(image);
        removed = false;
        refresh();
    }

    private boolean hasWrongSize() {
        return saved.getWidth() != ServerIcon.SIZE || saved.getHeight() != ServerIcon.SIZE;
    }

    private void chooseFile() {
        JFileChooser chooser = new JFileChooser(lastFolder != null && Files.isDirectory(lastFolder) ? lastFolder.toFile() : null);
        chooser.setDialogTitle("Choose an image for the server icon");
        chooser.setFileFilter(new FileNameExtensionFilter("Images (PNG, JPG, GIF, BMP)", "png", "jpg", "jpeg", "gif", "bmp"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File chosen = chooser.getSelectedFile();
        lastFolder = chosen.toPath().toAbsolutePath().getParent();
        useFile(chosen.toPath());
    }

    private void openCrop() {
        if (source == null) {
            return;
        }
        IconCropDialog.Result result = IconCropDialog.show(this, source, cropArea);
        if (result == null) {
            return;
        }
        cropArea = result.area();
        staged = cropArea == null ? ServerIcon.fit(source) : ServerIcon.crop(source, cropArea);
        refresh();
    }

    private void removeIcon() {
        source = null;
        cropArea = null;
        staged = null;
        removed = saved != null;
        refresh();
    }

    private void refresh() {
        preview.setImage(removed ? null : staged != null ? staged : saved);
        choose.setEnabled(active);
        crop.setEnabled(active && source != null);
        remove.setEnabled(active && (staged != null || (saved != null && !removed)));
        onChange.run();
    }

    private static JPanel buttonRow(ThemedButton... buttons) {
        JPanel row = new JPanel();
        row.setOpaque(false);
        row.setLayout(new BoxLayout(row, BoxLayout.X_AXIS));
        for (int i = 0; i < buttons.length; i++) {
            if (i > 0) {
                row.add(Box.createHorizontalStrut(UiScale.scale(6)));
            }
            row.add(buttons[i]);
        }
        row.add(Box.createHorizontalGlue());
        row.setAlignmentX(LEFT_ALIGNMENT);
        return row;
    }

    private static ThemedButton smallButton(String text) {
        ThemedButton b = new ThemedButton(text, ThemedButton.Kind.DEFAULT);
        b.setBorder(BorderFactory.createEmptyBorder(UiScale.scale(6), UiScale.scale(10), UiScale.scale(6), UiScale.scale(10)));
        return b;
    }
}
