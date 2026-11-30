package serverhaven.ui;

import javax.swing.SwingUtilities;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Loads the pictures of {@link ModTile}s off the event thread and remembers them, so a list that is rebuilt (after a
 * search, a toggle or an install) doesn't read the jars or download the icons again. Everything but the loading itself
 * runs on the event thread.
 */
final class ModIcons {
    private static final int KEEP = 400;
    private static final long RETRY_AFTER_MS = 120_000;

    /** A finished load. {@code image} is null when there was nothing to show; that is tried again after a while. */
    private record Done(BufferedImage image, long at) {}

    private static final Map<String, Done> DONE = new LinkedHashMap<>(64, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Done> eldest) {
            return size() > KEEP;
        }
    };
    private static final Map<String, List<ModTile>> WAITING = new HashMap<>();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4, task -> {
        Thread t = new Thread(task, "mod-icon");
        t.setDaemon(true);
        return t;
    });

    private ModIcons() {}

    /**
     * Shows the picture for {@code key} on {@code tile} once it is there. {@code source} produces it (it may return null
     * or throw if there is none) and is called on another thread. Must be called on the event thread.
     */
    static void load(String key, Callable<BufferedImage> source, ModTile tile) {
        Done known = DONE.get(key);
        if (known != null && (known.image() != null || System.currentTimeMillis() - known.at() < RETRY_AFTER_MS)) {
            if (known.image() != null) {
                tile.setImage(known.image());
            }
            return;
        }
        List<ModTile> waiting = WAITING.get(key);
        if (waiting != null) {
            waiting.add(tile);
            return;
        }
        List<ModTile> tiles = new ArrayList<>();
        tiles.add(tile);
        WAITING.put(key, tiles);
        POOL.execute(() -> {
            BufferedImage image = null;
            try {
                image = source.call();
            } catch (Exception | OutOfMemoryError ignored) {
                // No picture: the tile keeps its letter.
            }
            BufferedImage result = image;
            SwingUtilities.invokeLater(() -> {
                DONE.put(key, new Done(result, System.currentTimeMillis()));
                List<ModTile> toShow = WAITING.remove(key);
                if (result != null && toShow != null) {
                    toShow.forEach(t -> t.setImage(result));
                }
            });
        });
    }
}
