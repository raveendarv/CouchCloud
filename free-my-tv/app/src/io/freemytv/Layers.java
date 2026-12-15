package io.freemytv;

/** Layer policy for the home regions and their overlays. */
final class Layers {
    private Layers() {}

    static boolean on(String mode, boolean legacy, boolean homeRegion) {
        return !legacy && !"none".equals(mode) && !("home".equals(mode) && homeRegion);
    }
}
