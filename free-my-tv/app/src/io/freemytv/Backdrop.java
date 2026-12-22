package io.freemytv;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;

/**
 * The home screen background made from the recommendation's image, built once in the background:
 *  - the photo cropped to 16:9 at the TV's UI size (1920×1080; 1280×720 on TVs that draw their UI at 720p, like TCL's
 *    1 GB models, where every bitmap here is 2/3 as wide), with the dark scrims already applied (on the left,
 *    where the hero text sits; at the bottom, behind the shelf; a faint one at the top, behind the buttons); the left
 *    scrim gets stronger when the photo is bright there;
 *  - the frosted version (192×108, heavily blurred) of the same image: the background of the frosted glass and of the
 *    bottom drawer;
 *  - the Liquid Glass version (480×270, lightly blurred): the photo shows through the shelf and the cards;
 *  - with forLight: the cards (the wide one cut from the photo, without scrims, with the title's logo over it when
 *    one is given; the tall one from the title's poster, else cut from the photo; already at the focused card size) and
 *    the frosted and glass versions blended with white (by day) and with near-black (at night).
 * Only what is needed gets built (with forLight, no full photo: the cards are lightweight, so every tab's cards of the
 * hour fit in memory, ready); the other fields stay null. The lightened and darkened versions are made the first time
 * they are asked for (a few milliseconds, once, for the backdrop on screen): the cards that only wait in memory hold
 * the frosted and glass versions alone, 0.6 MB instead of 1.3.
 * The final image lives only in GPU memory (HARDWARE): drawing it costs one texture, and the process doesn't hold 8 MB.
 */
final class Backdrop {
    /** The UI's size against 1920×1080 (at most 1): nothing is built bigger than the screen can show. */
    private static final float UI_SCALE = uiScale();
    static final int W = ui(1920), H = ui(1080), FW = 192, FH = 108, GW = 480, GH = 270;
    /** The cards at their focused size (1.05×): the wide one and the two tall ones. */
    static final int WIDE_W = ui(1092), WIDE_H = ui(441), TALL_W = ui(336), TALL_H = ui(441);

    private static float uiScale() {
        android.util.DisplayMetrics m = android.content.res.Resources.getSystem().getDisplayMetrics();
        int longest = Math.max(m.widthPixels, m.heightPixels);
        return longest > 0 ? Math.min(1f, longest / 1920f) : 1f;
    }

    private static int ui(int px) {
        return Math.round(px * UI_SCALE);
    }
    final Bitmap image;
    final int[] frost;      // heavily blurred (frosted glass, bottom drawer)
    final int[] glass;      // lightly blurred (Liquid Glass: the photo shows through the glass)
    final Bitmap wide, tall;            // the photo on the cards
    final BitmapShader wideShader, tallShader;   // theirs, for the rounded cards: they go away with the backdrop
    /** Light design (cards): the lightened and darkened versions below exist; made when first asked for. */
    private final boolean cards;
    private int[] light, lightGlass;     // by day: the frosted and glass versions, lightened
    private Bitmap lightImage;           // by day: the background (the lightened frosted version, scaled up on screen)
    private int[] nightFrost, nightGlass; // at night: frosted (the bottom drawer's frosted glass) and glass, darkened
    private Bitmap nightImage;           // at night: the background (the darkened frosted version)
    private final int[] lightBg, nightBg; // your own photo: its background, ready-made (bw × bh), not the frosted version
    private final int bw, bh;

    private Backdrop(Bitmap image, int[] frost, int[] glass, Bitmap wide, Bitmap tall, boolean cards) {
        this(image, frost, glass, wide, tall, cards, null, null, FW, FH);
    }

    /** `lightBg` and `nightBg` (bw × bh): the background itself, when it isn't the frosted version. */
    private Backdrop(Bitmap image, int[] frost, int[] glass, Bitmap wide, Bitmap tall, boolean cards,
                     int[] lightBg, int[] nightBg, int bw, int bh) {
        this.image = image;
        this.frost = frost;
        this.glass = glass;
        this.wide = wide;
        this.tall = tall;
        wideShader = wide == null ? null : new BitmapShader(wide, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        tallShader = tall == null ? null : new BitmapShader(tall, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        this.cards = cards;
        this.lightBg = lightBg;
        this.nightBg = nightBg;
        this.bw = bw;
        this.bh = bh;
    }

    // The light design's versions, each made once, the first time (on the UI thread, when the backdrop goes on screen:
    // 1 to 3 ms for the glass; the cards waiting in memory never pay it). Null in the full-photo design.

    private int tintNight, tintDay;
    private boolean tinted;

    /**
     * The photo's own color for the home title over its background: bright at night, deep by day; 0 when the photo
     * has none to speak of (gray). Made the first time, from every fourth pixel of the frosted version.
     */
    int tint(boolean atNight) {
        if (!tinted) {
            tinted = true;
            // The hue most of its color is in (12 bins of 30°), not the mean of them all: a blue house under a red
            // title averaged to a violet that is nowhere in the picture.
            long[] r = new long[12], g = new long[12], b = new long[12], w = new long[12];
            long weight = 0;
            for (int i = 0; i < frost.length; i += 4) {
                int p = frost[i], pr = (p >> 16) & 255, pg = (p >> 8) & 255, pb = p & 255;
                int max = Math.max(pr, Math.max(pg, pb)), chroma = max - Math.min(pr, Math.min(pg, pb));   // the colorful pixels decide
                if (chroma == 0) continue;
                float hue = max == pr ? (pg - pb) / (float) chroma : max == pg ? 2 + (pb - pr) / (float) chroma : 4 + (pr - pg) / (float) chroma;   // in sixths of the circle
                int bin = ((int) Math.floor(hue * 2) + 12) % 12;
                r[bin] += pr * chroma;
                g[bin] += pg * chroma;
                b[bin] += pb * chroma;
                w[bin] += chroma;
                weight += chroma;
            }
            int best = 0;
            for (int i = 1; i < 12; i++) if (w[i] > w[best]) best = i;
            if (weight * 4 / frost.length >= 10) {
                float[] hsv = new float[3];
                android.graphics.Color.RGBToHSV((int) (r[best] / w[best]), (int) (g[best] / w[best]), (int) (b[best] / w[best]), hsv);
                tintNight = android.graphics.Color.HSVToColor(new float[] {hsv[0], 0.55f, 1});
                tintDay = android.graphics.Color.HSVToColor(new float[] {hsv[0], 0.8f, 0.5f});
            }
        }
        return atNight ? tintNight : tintDay;
    }

    /** By day: the frosted version, lightened. */
    int[] light() {
        if (light == null && cards) light = whiten(frost.clone(), 0.82f);
        return light;
    }

    /** By day: the glass version, lightened. */
    int[] lightGlass() {
        if (lightGlass == null && cards) lightGlass = whiten(glass.clone(), 0.74f);
        return lightGlass;
    }

    /** At night: the frosted version, darkened. */
    int[] nightFrost() {
        if (nightFrost == null && cards) nightFrost = darken(frost.clone(), 0.76f);
        return nightFrost;
    }

    /** At night: the glass version, darkened. */
    int[] nightGlass() {
        if (nightGlass == null && cards) nightGlass = darken(glass.clone(), 0.56f);
        return nightGlass;
    }

    /**
     * The background's own pixels (FW × FH: the frosted version, lightened by day or darkened at night), for the home
     * screen to mix two of them itself during a fade; null when the background isn't the frosted version (your photo).
     */
    int[] skyPixels(boolean atNight) {
        if (!cards || lightBg != null) return null;
        return atNight ? nightFrost() : light();
    }

    /** By day: the background (your photo's own, or the lightened frosted version, scaled up on screen). */
    Bitmap lightImage() {
        if (lightImage == null && cards) {
            int[] px = lightBg != null ? lightBg : light();
            lightImage = Bitmap.createBitmap(px, bw, bh, Bitmap.Config.ARGB_8888);
        }
        return lightImage;
    }

    /** At night: the background, darkened. */
    Bitmap nightImage() {
        if (nightImage == null && cards) {
            int[] px = nightBg != null ? nightBg : nightFrost();
            nightImage = Bitmap.createBitmap(px, bw, bh, Bitmap.Config.ARGB_8888);
        }
        return nightImage;
    }

    /**
     * Frees the GPU copies (the cards, the full photo). A hardware bitmap's memory is outside the Java heap, so the
     * collector feels no weight from it: without this, every card the rows moved past stayed on the GPU until a
     * collection happened to run, hundreds of MB after a while, and a 2 GB TV swapped. The frosted and glass
     * versions (int arrays, and the small images made from them) stay: the background may still fade from them.
     */
    void release() {
        for (Bitmap b : new Bitmap[] {wide, tall, image}) if (b != null && !b.isRecycled()) b.recycle();
    }

    static Backdrop make(Bitmap src, boolean forLight) {
        return make(src, forLight, false);
    }

    /**
     * `own`: one of your photos (Photos). Its background is less blurred than a pick's; behind the clock, date and
     * weather it is whitened (darkened at night) as much as a pick's, so the text stays readable, then less toward the
     * right, so it still reads as your photo. The glass and the drawer stay as they are.
     */
    static Backdrop make(Bitmap src, boolean forLight, boolean own) {
        return make(src, forLight, own, null, false, null);
    }

    /**
     * `poster`: the title's poster, for the tall card (a tall cut of a wide photo often misses its subject); recycled here.
     * `titled`: the photo is key art with the title on it: the wide card shows all of it (`wholeWide`). `logo`: the title's logo, laid over the wide card's lower left; recycled here.
     */
    static Backdrop make(Bitmap src, boolean forLight, boolean own, Bitmap poster, boolean titled, Bitmap logo) {
        // Cropped to 16:9 at the source's resolution first, then filtered down (no step over 2×).
        Bitmap crop = center(src, (float) W / H);
        if (crop != src) src.recycle();
        Bitmap out = Ui.downscale(crop, W, H);
        if (out != crop) crop.recycle();
        if (!out.isMutable()) {
            Bitmap copy = out.copy(Bitmap.Config.ARGB_8888, true);
            out.recycle();
            out = copy;
        }
        Canvas c = new Canvas(out);
        if (forLight) {
            // Light design: everything comes from the photo without scrims (the lightened and darkened versions later).
            float[] focus = subject(out);   // the faces: a card cut from a plain photo is cut around them, not around the middle
            int[] frost = reduce(out, FW, FH, 3, 3);
            Bitmap wide = titled ? wholeWide(out, frost) : wideCard(out, focus, logo), tall = poster != null ? card(poster, TALL_W, TALL_H, MIDDLE) : card(out, TALL_W, TALL_H, focus);
            if (poster != null) poster.recycle();
            if (titled && logo != null) logo.recycle();
            int[] glass = reduce(out, GW, GH, 2, 2);
            if (own) {
                int[] sharp = reduce(out, GW, GH, 1, 1);
                int[] lightBg = ramp(sharp.clone(), 0.82f, 0.45f, true), nightBg = ramp(sharp, 0.76f, 0.5f, false);
                out.recycle();
                return new Backdrop(null, frost, glass, wide, tall, true, lightBg, nightBg, GW, GH);
            }
            out.recycle();
            return new Backdrop(null, frost, glass, wide, tall, true);
        }

        float boost = Math.max(0, Math.min(0.3f, (luminance(out, 0, 0.22f, 0.5f, 0.62f) - 0.22f) * 1.1f));
        Paint scrim = new Paint(Paint.DITHER_FLAG);
        scrim.setShader(new LinearGradient(0, 0, W * 0.68f, 0,
                new int[] {black(0.66f + boost), black(0.52f + boost * 0.8f), black(0.26f + boost * 0.4f), black(0.07f), 0},
                new float[] {0, 0.25f, 0.55f, 0.8f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H, scrim);
        // At the bottom, a faint scrim: the photo must show through the glass shelf (the glass provides the contrast).
        scrim.setShader(new LinearGradient(0, H, 0, H * 0.4f,
                new int[] {black(0.38f), black(0.3f), black(0.18f), black(0.05f), 0},
                new float[] {0, 0.25f, 0.55f, 0.8f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, H * 0.4f, W, H, scrim);
        // Behind the prices (above the shelf, on the right), a localized scrim for the small text.
        scrim.setShader(new android.graphics.RadialGradient(W * 0.8f, H * 0.65f, W * 0.24f,
                new int[] {black(0.42f), black(0.18f), 0}, new float[] {0, 0.55f, 1}, Shader.TileMode.CLAMP));
        c.save();
        c.scale(1, 0.32f, W * 0.8f, H * 0.65f);
        c.drawCircle(W * 0.8f, H * 0.65f, W * 0.24f, scrim);
        c.restore();
        scrim.setShader(new LinearGradient(0, 0, 0, H * 0.24f, new int[] {black(0.34f), black(0.1f), 0},
                new float[] {0, 0.5f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, W, H * 0.24f, scrim);

        int[] frost = reduce(out, FW, FH, 3, 3);
        int[] glass = reduce(out, GW, GH, 2, 2);
        return new Backdrop(gpu(out), frost, glass, null, null, false);
    }

    /** How many times smaller the screensaver photo's frosted version is (the glass math uses the same number). */
    static final int PHOTO_FROST = 6;

    /**
     * Screensaver: the whole original from disk at w × h (center-cropped to that aspect ratio), filtered down, plus the
     * frosted version (1/6, blurred) for the glass clock. `light` receives the luminance (0 to 1) where the caption
     * (bottom left) and the clock (top right) sit, for the scrims. Returns {photo (mutable), frosted}.
     */
    static Bitmap[] photo(java.io.File f, int w, int h, float[] light) throws java.io.IOException {
        android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(f.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new java.io.IOException("unreadable image");
        android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
        opts.inSampleSize = 1;
        while (bounds.outWidth / (opts.inSampleSize * 2) >= w && bounds.outHeight / (opts.inSampleSize * 2) >= h) opts.inSampleSize *= 2;
        Bitmap src = android.graphics.BitmapFactory.decodeFile(f.getPath(), opts);
        if (src == null) throw new java.io.IOException("unreadable image");
        float ratio = (float) w / h;
        int cw = Math.min(src.getWidth(), Math.round(src.getHeight() * ratio));
        int ch = Math.min(src.getHeight(), Math.round(cw / ratio));
        Bitmap b = Bitmap.createBitmap(src, (src.getWidth() - cw) / 2, (src.getHeight() - ch) / 2, cw, ch);
        if (b != src) src.recycle();
        while (b.getWidth() / 2 >= w) {
            Bitmap half = Bitmap.createScaledBitmap(b, b.getWidth() / 2, b.getHeight() / 2, true);
            b.recycle();
            b = half;
        }
        Bitmap out = b.getWidth() == w && b.getHeight() == h ? b : Bitmap.createScaledBitmap(b, w, h, true);
        if (out != b) b.recycle();
        if (light != null && light.length >= 2) {
            light[0] = luminance(out, 0, 0.6f, 0.5f, 0.95f);
            light[1] = luminance(out, 0.62f, 0.04f, 0.96f, 0.36f);
        }
        int fw = w / PHOTO_FROST, fh = h / PHOTO_FROST;
        Bitmap frost = Bitmap.createBitmap(reduce(out, fw, fh, 3, 2), fw, fh, Bitmap.Config.ARGB_8888);
        if (!out.isMutable()) {
            Bitmap copy = out.copy(Bitmap.Config.ARGB_8888, true);
            out.recycle();
            out = copy;
        }
        return new Bitmap[] {out, frost};
    }

    /** The center of the photo at the card's aspect ratio, filtered down to the exact size. */
    private static Bitmap card(Bitmap full, int w, int h, float[] focus) {
        Bitmap b = around(full, (float) w / h, focus == null ? UPPER : focus);
        Bitmap out = Ui.downscale(b, w, h);
        if (b != full && b != out) b.recycle();
        return out == full ? gpu(full.copy(Bitmap.Config.ARGB_8888, false)) : gpu(out);
    }

    /**
     * Key art whole on the wide card: the card is flatter than the art (it fits 72% of its height), and any cut took
     * the heads at the top or the title at the bottom. The art sits on the right at the card's height; the room left of
     * it is the art's blur mirrored at its left edge, which the art fades into.
     */
    private static Bitmap wholeWide(Bitmap full, int[] frost) {
        int pw = Math.min(WIDE_W, Math.round(WIDE_H * (float) full.getWidth() / full.getHeight())), left = WIDE_W - pw;
        Bitmap art = Ui.downscale(full, pw, WIDE_H), blur = Bitmap.createBitmap(frost, FW, FH, Bitmap.Config.ARGB_8888);
        Bitmap out = Bitmap.createBitmap(WIDE_W, WIDE_H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        android.graphics.RectF at = new android.graphics.RectF(left, 0, WIDE_W, WIDE_H);
        c.drawBitmap(blur, null, at, p);   // under the fading edge
        c.save();
        c.scale(-1, 1, left, 0);
        c.drawBitmap(blur, null, at, p);
        c.restore();
        blur.recycle();
        float fade = pw * 0.14f;
        c.saveLayer(at, null);
        c.drawBitmap(art, null, at, p);
        p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN));
        p.setShader(new LinearGradient(left, 0, left + fade, 0, 0, 0xFF000000, Shader.TileMode.CLAMP));
        c.drawRect(left, 0, left + fade, WIDE_H, p);
        c.restore();
        if (art != full) art.recycle();
        return gpu(out);
    }

    /** The wide card, with the title's logo over its lower left on a soft shade (dark under a light logo, light under a dark one). */
    private static Bitmap wideCard(Bitmap full, float[] focus, Bitmap logo) {
        if (logo == null) return card(full, WIDE_W, WIDE_H, focus);
        Bitmap b = around(full, (float) WIDE_W / WIDE_H, focus == null ? UPPER : focus);
        Bitmap small = Ui.downscale(b, WIDE_W, WIDE_H);
        if (b != full && b != small) b.recycle();
        Bitmap out = small.copy(Bitmap.Config.ARGB_8888, true);
        if (small != full) small.recycle();
        int lw = logo.getWidth(), lh = logo.getHeight();
        int[] px = new int[lw * lh];
        logo.getPixels(px, 0, lw, 0, 0, lw, lh);
        long light = 0, solid = 0;
        for (int p : px) {
            int a = p >>> 24;
            light += a * Math.max((p >> 16) & 255, Math.max((p >> 8) & 255, p & 255));   // its brightest channel: a red logo isn't a dark one
            solid += a;
        }
        if (solid > 255L * lw * lh / 200) {   // not an empty picture
            boolean dark = light / solid < 80;
            float u = WIDE_W / 1092f, scale = Math.min(WIDE_W * 0.36f / lw, WIDE_H * 0.32f / lh);
            float w = lw * scale, h = lh * scale, left = 40 * u, top = WIDE_H - 34 * u - h;
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
            p.setShader(new LinearGradient(0, 0, WIDE_W * 0.6f, 0, dark ? 0x80FFFFFF : 0x99000000, 0, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, WIDE_W * 0.6f, WIDE_H, p);
            p.setShader(null);
            c.drawBitmap(logo, null, new android.graphics.RectF(left, top, left + w, top + h), p);
        }
        logo.recycle();
        return gpu(out);
    }

    /** The center of the image at that aspect ratio (the image itself when it already has it). */
    static Bitmap center(Bitmap b, float ratio) {
        int cw = Math.min(b.getWidth(), Math.round(b.getHeight() * ratio));
        int ch = Math.min(b.getHeight(), Math.round(cw / ratio));
        return Bitmap.createBitmap(b, (b.getWidth() - cw) / 2, (b.getHeight() - ch) / 2, cw, ch);
    }

    /** No face found: the middle across, but a wide card keeps the top (heads sit high in a film's stills). */
    private static final float[] UPPER = {0.5f, 0.3f}, MIDDLE = {0.5f, 0.5f};

    /** The part of the image at that aspect ratio centered on (fx, fy) (0 to 1), kept inside the image. */
    static Bitmap around(Bitmap b, float ratio, float[] focus) {
        int cw = Math.min(b.getWidth(), Math.round(b.getHeight() * ratio));
        int ch = Math.min(b.getHeight(), Math.round(cw / ratio));
        int x = Math.round(focus[0] * b.getWidth() - cw / 2f), y = Math.round(focus[1] * b.getHeight() - ch / 2f);
        x = Math.max(0, Math.min(b.getWidth() - cw, x));
        y = Math.max(0, Math.min(b.getHeight() - ch, y));
        return Bitmap.createBitmap(b, x, y, cw, ch);
    }

    /**
     * Where the people are, as {x, y} from 0 to 1, or null (no face found: the middle, as before). Android's face
     * detector on a small copy (~50 ms): the biggest face, and the others that fit beside it in a tall card's width.
     */
    static float[] subject(Bitmap full) {
        try {
            // 720 across: at 480 the faces of people standing in a wide shot (~15 px) went unseen.
            int sw = 720, sh = Math.max(2, Math.round(720f * full.getHeight() / full.getWidth()) & ~1);
            Bitmap small = Bitmap.createScaledBitmap(full, sw, sh, true);
            Bitmap rgb = small.copy(Bitmap.Config.RGB_565, false);   // the detector reads only RGB_565
            if (small != full) small.recycle();
            android.media.FaceDetector.Face[] faces = new android.media.FaceDetector.Face[6];
            int n = new android.media.FaceDetector(sw, sh, faces.length).findFaces(rgb, faces);
            int[] px = new int[sw * sh];
            rgb.getPixels(px, 0, sw, 0, 0, sw, sh);
            rgb.recycle();
            android.graphics.PointF mid = new android.graphics.PointF();
            android.media.FaceDetector.Face big = null;
            for (int i = 0; i < n; i++) {
                if (faces[i].confidence() < 0.4f) continue;
                if (big == null || faces[i].eyesDistance() > big.eyesDistance()) big = faces[i];
            }
            if (big == null) {   // no face: a wide card keeps the top, unless the top is empty (people sitting low under a big sky: È andata così)
                float empty = Rows.emptyTop(px, sw, sh);
                if (empty < 0.1f) return null;
                AppLog.w("cards cut under an empty top of " + Math.round(empty * 100) + "%");
                return new float[] {0.5f, empty + 0.32f};
            }
            big.getMidPoint(mid);
            // A tall card shows ~43% of a 16:9 photo's width: the faces within that of the biggest one come along.
            float reach = sw * (float) TALL_W / TALL_H * sh / sw * 0.5f, lo = mid.x, hi = mid.x, ys = 0;
            int used = 0;
            for (int i = 0; i < n; i++) {
                if (faces[i].confidence() < 0.4f) continue;
                faces[i].getMidPoint(mid);
                float l = Math.min(lo, mid.x), h = Math.max(hi, mid.x);
                if (h - l > 2 * reach - faces[i].eyesDistance() * 2) continue;
                lo = l;
                hi = h;
                ys += mid.y;
                used++;
            }
            // Down: the face a little above the window's middle. One face alone never past 40% (the window still reaches
            // ~76%, so a low face shows): a false face low in a drawn scene (Hexed) cut off the real heads at the top.
            // Several faces are believed wherever they are: people sitting low under a big sky (È andata così) lost their heads.
            float fx = (lo + hi) / 2 / sw, fy = (used == 0 ? 0.3f : ys / used / sh) + 0.08f;
            if (used < 2) fy = Math.min(0.4f, fy);
            AppLog.w("cards cut around " + used + " of " + n + " faces at " + Math.round(fx * 100) + "%, " + Math.round(fy * 100) + "%");
            return new float[] {fx, fy};
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    /** Copies it to GPU memory (cheap to draw; the process doesn't keep the pixels). */
    static Bitmap gpu(Bitmap b) {
        Bitmap g = b.copy(Bitmap.Config.HARDWARE, false);
        if (g == null) return b;
        b.recycle();
        return g;
    }

    /** Blends with a near-black (the darkest gray of Apple's dark-mode backgrounds), keeping the photo's tint. */
    private static int[] darken(int[] px, float amount) {
        float keep = 1 - amount, base = 11 * amount;
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int r = Math.round(((p >> 16) & 255) * keep + base);
            int g = Math.round(((p >> 8) & 255) * keep + base);
            int b = Math.round((p & 255) * keep + base + 2 * amount);
            px[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        return px;
    }

    /** Whitens (or darkens) by `left` up to 45% of the width, easing to `right` by 70% (a GW × GH image). */
    private static int[] ramp(int[] px, float left, float right, boolean light) {
        int[] col = new int[GH];
        for (int x = 0; x < GW; x++) {
            float t = Math.max(0, Math.min(1, (x / (float) GW - 0.45f) / 0.25f));
            float a = left + (right - left) * t * t * (3 - 2 * t);
            for (int y = 0; y < GH; y++) col[y] = px[y * GW + x];
            if (light) whiten(col, a); else darken(col, a);
            for (int y = 0; y < GH; y++) px[y * GW + x] = col[y];
        }
        return px;
    }

    private static int[] whiten(int[] px, float amount) {
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int r = Math.round(((p >> 16) & 255) * (1 - amount) + 255 * amount);
            int g = Math.round(((p >> 8) & 255) * (1 - amount) + 255 * amount);
            int b = Math.round((p & 255) * (1 - amount) + 255 * amount);
            px[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
        }
        return px;
    }

    /** Halved at each step (a true average, no aliasing), then blurred (box passes of radius r). */
    private static int[] reduce(Bitmap full, int w, int h, int radius, int passes) {
        Bitmap b = full;
        while (b.getWidth() / 2 >= w * 1.5f) {
            Bitmap half = Bitmap.createScaledBitmap(b, b.getWidth() / 2, b.getHeight() / 2, true);
            if (b != full) b.recycle();
            b = half;
        }
        Bitmap small = Bitmap.createScaledBitmap(b, w, h, true);
        if (b != full) b.recycle();
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        small.recycle();
        int[] tmp = new int[px.length];
        for (int pass = 0; pass < passes; pass++) {
            box(px, tmp, w, h, radius, true);
            box(tmp, px, w, h, radius, false);
        }
        return px;
    }

    /** Moving average of radius r in one direction, repeating the edge pixels. */
    private static void box(int[] in, int[] out, int w, int h, int r, boolean horizontal) {
        int n = horizontal ? w : h, lines = horizontal ? h : w, step = horizontal ? 1 : w, lineStep = horizontal ? w : 1;
        float k = 1f / (2 * r + 1);
        for (int line = 0; line < lines; line++) {
            int base = line * lineStep;
            float sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int p = in[base + Math.max(0, Math.min(n - 1, i)) * step];
                sr += (p >> 16) & 255;
                sg += (p >> 8) & 255;
                sb += p & 255;
            }
            for (int i = 0; i < n; i++) {
                out[base + i * step] = 0xFF000000 | (Math.round(sr * k) << 16) | (Math.round(sg * k) << 8) | Math.round(sb * k);
                int add = in[base + Math.min(n - 1, i + r + 1) * step], sub = in[base + Math.max(0, i - r) * step];
                sr += ((add >> 16) & 255) - ((sub >> 16) & 255);
                sg += ((add >> 8) & 255) - ((sub >> 8) & 255);
                sb += (add & 255) - (sub & 255);
            }
        }
    }

    /** Average luminance (0 to 1) of a rectangle given as fractions of the image, by sampling. */
    private static float luminance(Bitmap b, float x0, float y0, float x1, float y1) {
        float sum = 0;
        int count = 0;
        for (int j = 0; j < 24; j++) {
            for (int i = 0; i < 32; i++) {
                int x = Math.round((x0 + (x1 - x0) * (i + 0.5f) / 32) * (b.getWidth() - 1));
                int y = Math.round((y0 + (y1 - y0) * (j + 0.5f) / 24) * (b.getHeight() - 1));
                int p = b.getPixel(x, y);
                sum += (0.2126f * ((p >> 16) & 255) + 0.7152f * ((p >> 8) & 255) + 0.0722f * (p & 255)) / 255f;
                count++;
            }
        }
        return sum / count;
    }

    private static int black(float a) {
        return Math.round(Math.max(0, Math.min(1, a)) * 255) << 24;
    }
}
