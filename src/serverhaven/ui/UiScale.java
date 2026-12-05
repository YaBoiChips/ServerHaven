package serverhaven.ui;

import java.awt.Dimension;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Rectangle;

/**
 * An extra scale factor on top of whatever DPI scaling Windows itself applies, so the window stays a
 * comfortable, consistent size on a high-resolution screen that is left at 100% scaling (common on
 * 1440p/4K monitors, since Java already enlarges everything when Windows scaling is turned up). It is
 * based on the primary screen's logical resolution - the same number Windows' own scaling would have
 * shrunk back down to a normal-looking size - so an already-scaled display is left alone and only a
 * screen that is simply high-resolution gets the extra factor. Fixed pixel sizes (fonts, icons, padding,
 * borders) scattered through the UI classes should be passed through {@link #scale(int)} or one of the
 * other helpers here instead of used directly.
 */
public final class UiScale {
    /** The resolution the existing pixel sizes were designed to look right at. */
    private static final double BASELINE_DIAGONAL = Math.hypot(1920, 1080);
    /** Keeps an unusually large or multi-monitor-spanning screen from blowing the window up absurdly. */
    private static final double MAX_FACTOR = 2.25;

    private static final double FACTOR = computeFactor();

    private UiScale() {}

    /** The scale factor in effect for this screen (1.0 = no change). */
    public static double factor() {
        return FACTOR;
    }

    /** A pixel size scaled for this screen, rounded to the nearest pixel. */
    public static int scale(int px) {
        return Math.round((float) (px * FACTOR));
    }

    /** A point size (e.g. for {@code Font.deriveFont}) scaled for this screen. */
    public static float scale(float px) {
        return (float) (px * FACTOR);
    }

    /** A {@link Dimension} with both sides scaled for this screen. */
    public static Dimension dim(int width, int height) {
        return new Dimension(scale(width), scale(height));
    }

    /** An {@link Insets} with every side scaled for this screen. */
    public static Insets insets(int top, int left, int bottom, int right) {
        return new Insets(scale(top), scale(left), scale(bottom), scale(right));
    }

    private static double computeFactor() {
        try {
            GraphicsDevice device = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
            Rectangle bounds = device.getDefaultConfiguration().getBounds();
            double diagonal = Math.hypot(bounds.width, bounds.height);
            return Math.max(1.0, Math.min(diagonal / BASELINE_DIAGONAL, MAX_FACTOR));
        } catch (RuntimeException e) {
            return 1.0;
        }
    }
}
