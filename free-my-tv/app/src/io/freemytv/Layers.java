package io.freemytv;

import java.util.Locale;

/** Layer policy for the home regions and their overlays. */
final class Layers {
    private Layers() {}

    static boolean on(String mode, boolean legacy, boolean homeRegion) {
        if (mode != null) mode = mode.trim().toLowerCase(Locale.ROOT);
        return !legacy && !"none".equals(mode) && !("home".equals(mode) && homeRegion);
    }
}
