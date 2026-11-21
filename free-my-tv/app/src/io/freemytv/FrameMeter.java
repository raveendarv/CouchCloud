package io.freemytv;

import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.FrameMetrics;
import android.view.Window;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Says in the log what the frames cost and which layers were being redrawn in them: Android's own frame timings
 * (FrameMetrics), grouped by the set of layers each frame redrew. "It feels slow" then has a layer to look at.
 * The UI thread only notes which layers a frame drew (two array writes); the sums and the log line are made on the
 * listener's thread, every ten seconds while frames are drawn.
 */
final class FrameMeter implements Window.OnFrameMetricsAvailableListener {
    private static final int RING = 128;
    private static final long REPORT_NS = 10_000_000_000L;
    private final String[] names;
    private final long[] frameAt = new long[RING];
    private final int[] frameDrew = new int[RING];
    private int next;
    private final Map<Integer, long[]> groups = new HashMap<>();   // layers drawn → {frames, total ns, gpu ns, draw commands ns, late frames}
    private long reportedAt;
    private HandlerThread thread;
    private Window window;

    FrameMeter(String... layerNames) {
        names = layerNames;
    }

    void start(Window w) {
        if (window != null || w == null) return;
        thread = new HandlerThread("frame-meter", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();
        window = w;
        w.addOnFrameMetricsAvailableListener(this, new Handler(thread.getLooper()));
    }

    void stop() {
        if (window == null) return;
        try {
            window.removeOnFrameMetricsAvailableListener(this);
        } catch (RuntimeException ignored) {
        }
        thread.quitSafely();
        window = null;
    }

    /** UI thread, from the frame callback: the frame that began at `vsync` redrew these layers (a bit per layer). */
    void drew(long vsync, int layers) {
        synchronized (frameAt) {
            frameAt[next] = vsync;
            frameDrew[next] = layers;
            next = (next + 1) % RING;
        }
    }

    @Override public void onFrameMetricsAvailable(Window w, FrameMetrics m, int dropped) {
        long vsync = m.getMetric(FrameMetrics.VSYNC_TIMESTAMP), intended = m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP);
        int layers = -1;
        synchronized (frameAt) {
            for (int i = 0; i < RING; i++) if (frameAt[i] != 0 && (frameAt[i] == vsync || frameAt[i] == intended)) layers = frameDrew[i];
        }
        long total = m.getMetric(FrameMetrics.TOTAL_DURATION);
        long gpu = Build.VERSION.SDK_INT >= 31 ? m.getMetric(FrameMetrics.GPU_DURATION) : 0;
        long[] g = groups.get(layers);
        if (g == null) groups.put(layers, g = new long[5]);
        g[0]++;
        g[1] += total;
        g[2] += gpu;
        g[3] += m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) + m.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION);
        if (total > 17_000_000L) g[4]++;
        long now = System.nanoTime();
        if (reportedAt == 0) reportedAt = now;
        if (now - reportedAt > REPORT_NS) {
            report();
            reportedAt = now;
        }
    }

    private void report() {
        List<Map.Entry<Integer, long[]>> all = new ArrayList<>(groups.entrySet());
        all.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        StringBuilder s = new StringBuilder("frames (count: total / gpu / draw ms, late)");
        int shown = 0;
        for (Map.Entry<Integer, long[]> e : all) {
            long[] g = e.getValue();
            if (g[0] < 5 || shown++ >= 8) continue;
            s.append("; ").append(label(e.getKey())).append(' ').append(g[0]).append(": ")
                    .append(ms(g[1], g[0])).append(" / ").append(ms(g[2], g[0])).append(" / ").append(ms(g[3], g[0]))
                    .append(", ").append(g[4]).append(" late");
        }
        groups.clear();
        if (shown > 0) AppLog.w(s.toString());
    }

    private String label(int layers) {
        if (layers < 0) return "[?]";
        if (layers == 0) return "[none]";
        StringBuilder s = new StringBuilder("[");
        for (int i = 0; i < names.length; i++) if ((layers & 1 << i) != 0) s.append(s.length() > 1 ? "+" : "").append(names[i]);
        return s.append(']').toString();
    }

    private static String ms(long ns, long frames) {
        return String.format(java.util.Locale.US, "%.1f", ns / 1e6 / frames);
    }
}
