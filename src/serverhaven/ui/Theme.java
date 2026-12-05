package serverhaven.ui;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.Painter;
import javax.swing.UIDefaults;
import javax.swing.UIManager;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.InsetsUIResource;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.util.Arrays;
import java.util.List;

/** Colours, fonts and the dark Nimbus look shared by every screen. */
public final class Theme {
    public static final Color SIDEBAR = new Color(0x14171c);
    public static final Color BG = new Color(0x1b1e23);
    public static final Color CARD = new Color(0x23272e);
    public static final Color FIELD = new Color(0x161a1f);
    public static final Color BORDER = new Color(0x363b44);
    public static final Color TEXT = new Color(0xdfe3e8);
    public static final Color MUTED = new Color(0x8a929e);
    /** The blue of the castle logo. */
    public static final Color ACCENT = new Color(0x00a2ff);
    /** A deeper shade of the logo blue. */
    public static final Color ACCENT_DARK = new Color(0x0a78c4);
    public static final Color SELECTION = new Color(0x1b3b57);
    /** The status colours: green, amber and red. */
    public static final Color OK = new Color(0x3ea64a);
    public static final Color DANGER = new Color(0xc24f4f);
    public static final Color WARN = new Color(0xe0a93a);

    public static final Font MONO = pickFont(UiScale.scale(14), Font.PLAIN, "Cascadia Mono", "Consolas", "Menlo", Font.MONOSPACED);
    private static final String UI_FONT = pickFamily("Segoe UI", "SF Pro Text", "Helvetica Neue", "Dialog");

    private Theme() {}

    public static void install() {
        UIManager.put("defaultFont", new FontUIResource(UI_FONT, Font.PLAIN, UiScale.scale(13)));
        UIManager.put("control", CARD);
        UIManager.put("info", CARD);
        UIManager.put("nimbusBase", new Color(0x34373c));
        UIManager.put("nimbusBlueGrey", new Color(0x44474d));
        UIManager.put("nimbusLightBackground", FIELD);
        UIManager.put("nimbusFocus", ACCENT);
        UIManager.put("nimbusOrange", ACCENT);
        UIManager.put("nimbusGreen", ACCENT);
        UIManager.put("nimbusSelectionBackground", ACCENT_DARK);
        UIManager.put("nimbusSelectedText", Color.WHITE);
        UIManager.put("nimbusDisabledText", new Color(0x6a6e75));
        UIManager.put("nimbusAlertYellow", WARN);
        UIManager.put("nimbusBorder", BORDER);
        UIManager.put("text", TEXT);
        UIManager.put("textForeground", TEXT);
        UIManager.put("menuText", TEXT);
        UIManager.put("OptionPane.background", CARD);
        UIManager.put("Panel.background", CARD);
        UIManager.put("ToolTip.background", new Color(0x34373c));
        UIManager.put("ToolTip.foreground", TEXT);
        UIManager.put("ToolTip.border", BorderFactory.createLineBorder(BORDER));

        Painter<JComponent> disabledFill = (g, c, w, h) -> {
            g.setColor(FIELD);
            g.fillRect(0, 0, w, h);
        };
        Painter<JComponent> disabledEdge = (g, c, w, h) -> {
            g.setColor(new Color(0x2e3035));
            g.drawRect(0, 0, w - 1, h - 1);
        };
        try {
            for (UIManager.LookAndFeelInfo info : UIManager.getInstalledLookAndFeels()) {
                if ("Nimbus".equals(info.getName())) {
                    UIManager.setLookAndFeel(info.getClassName());
                    break;
                }
            }
        } catch (Exception ignored) { }
        UIDefaults laf = UIManager.getLookAndFeelDefaults();
        for (String field : new String[] {"TextField", "FormattedTextField", "PasswordField"}) {
            laf.put(field + "[Disabled].backgroundPainter", disabledFill);
            laf.put(field + "[Disabled].borderPainter", disabledEdge);
            laf.put(field + "[Disabled].textForeground", new Color(0x6a6e75));
        }
        scaleInsets(laf, "Button.contentMargins", "ToggleButton.contentMargins", "TextField.contentMargins",
                "FormattedTextField.contentMargins", "PasswordField.contentMargins", "ComboBox.contentMargins",
                "CheckBox.contentMargins", "RadioButton.contentMargins", "Spinner.contentMargins",
                "TabbedPane.tabInsets", "TabbedPane.selectedTabPadInsets", "TabbedPane.contentBorderInsets",
                "ScrollPane.viewportBorderInsets");
        FlatUI.install();
    }

    /**
     * Scales the insets Nimbus already uses for the given UIDefaults keys, so buttons, fields and tabs stay
     * proportioned on a screen {@link UiScale} is enlarging things for. Left alone when a key isn't an Insets
     * (Nimbus keeps a few odd ones) or isn't present at all.
     */
    private static void scaleInsets(UIDefaults laf, String... keys) {
        if (UiScale.factor() == 1.0) {
            return;
        }
        for (String key : keys) {
            Object value = laf.get(key);
            if (value instanceof Insets insets) {
                laf.put(key, new InsetsUIResource(UiScale.scale(insets.top), UiScale.scale(insets.left),
                        UiScale.scale(insets.bottom), UiScale.scale(insets.right)));
            }
        }
    }

    /** A scroll pane with no border or background of its own, for use inside a card. */
    public static JScrollPane plainScroll(Component view) {
        JScrollPane scroll = new JScrollPane(view);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setViewportBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        return scroll;
    }

    /** A small muted caption for under a field. */
    public static JLabel hint(String text) {
        JLabel l = new ClippedLabel(text);
        l.setForeground(MUTED);
        l.setFont(l.getFont().deriveFont(Font.PLAIN, UiScale.scale(11.5f)));
        return l;
    }

    /** {@code size} is the point size at the design baseline (1920x1080, no OS scaling) - it is scaled here. */
    public static JLabel heading(String text, float size) {
        JLabel l = new JLabel(text);
        l.setForeground(TEXT);
        l.setFont(l.getFont().deriveFont(Font.BOLD, UiScale.scale(size)));
        return l;
    }

    private static String pickFamily(String... candidates) {
        List<String> available = Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
        for (String c : candidates) {
            if (available.contains(c)) {
                return c;
            }
        }
        return candidates[candidates.length - 1];
    }

    private static Font pickFont(int size, int style, String... candidates) {
        return new Font(pickFamily(candidates), style, size);
    }
}
