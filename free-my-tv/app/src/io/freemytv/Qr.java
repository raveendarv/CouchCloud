package io.freemytv;

import java.nio.charset.StandardCharsets;

/**
 * A QR code (ISO/IEC 18004) of a short address, for the phone's camera: byte mode, error correction M, versions 1 to 4
 * (up to MAX bytes), which is all Connected Services needs.
 */
final class Qr {
    static final int MAX = 62;
    /** Per version, at M: data codewords, error correction codewords of a block, blocks. */
    private static final int[] DATA = {16, 28, 44, 64}, EC = {10, 16, 26, 18}, BLOCKS = {1, 1, 1, 2};

    private Qr() {}

    /** The modules, [row][column], true = dark, without the quiet zone (4 light modules all around). */
    static boolean[][] encode(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX) throw new IllegalArgumentException("too long for a QR code: " + bytes.length);
        int v = 0;
        while (bytes.length > DATA[v] - 2) v++;   // the mode and the length take 12 bits, the end 4
        int[] words = codewords(bytes, v);
        boolean[][] best = null;
        int least = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] m = draw(words, v, mask);
            int p = penalty(m);
            if (p < least) {
                least = p;
                best = m;
            }
        }
        return best;
    }

    // --- The codewords: data, padding, error correction, interleaved

    private static int[] codewords(byte[] text, int v) {
        int[] data = new int[DATA[v]];
        // 0100 (byte mode), the length in 8 bits, the bytes, 0000: everything sits half a byte off.
        data[0] = 0x40 | text.length >> 4;
        data[1] = (text.length & 15) << 4;
        for (int i = 0; i < text.length; i++) {
            data[i + 1] |= (text[i] & 255) >> 4;
            data[i + 2] = (text[i] & 15) << 4;
        }
        for (int i = text.length + 2, pad = 0xEC; i < data.length; i++, pad ^= 0xEC ^ 0x11) data[i] = pad;

        int blocks = BLOCKS[v], per = data.length / blocks;
        int[] out = new int[data.length + blocks * EC[v]];
        int[] divisor = divisor(EC[v]);
        for (int b = 0; b < blocks; b++) {
            int[] rest = new int[EC[v]];
            for (int i = 0; i < per; i++) {
                int word = data[b * per + i], factor = word ^ rest[0];
                out[i * blocks + b] = word;
                System.arraycopy(rest, 1, rest, 0, rest.length - 1);
                rest[rest.length - 1] = 0;
                for (int j = 0; j < rest.length; j++) rest[j] ^= times(divisor[j], factor);
            }
            for (int i = 0; i < rest.length; i++) out[data.length + i * blocks + b] = rest[i];
        }
        return out;
    }

    /** The Reed-Solomon generator polynomial of this degree, without its leading 1. */
    private static int[] divisor(int degree) {
        int[] d = new int[degree];
        d[degree - 1] = 1;
        for (int i = 0, root = 1; i < degree; i++, root = times(root, 2)) {
            for (int j = 0; j < degree; j++) d[j] = times(d[j], root) ^ (j + 1 < degree ? d[j + 1] : 0);
        }
        return d;
    }

    /** Product in GF(256), modulo x^8 + x^4 + x^3 + x^2 + 1. */
    private static int times(int a, int b) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = z << 1 ^ (z >> 7) * 0x11D;
            z ^= (b >> i & 1) * a;
        }
        return z;
    }

    // --- The modules

    private static boolean[][] draw(int[] words, int v, int mask) {
        int n = 21 + 4 * v;
        boolean[][] m = new boolean[n][n], fixed = new boolean[n][n];
        for (int i = 0; i < n; i++) {   // timing
            set(m, fixed, 6, i, i % 2 == 0);
            set(m, fixed, i, 6, i % 2 == 0);
        }
        square(m, fixed, 3, 3, 4);
        square(m, fixed, 3, n - 4, 4);
        square(m, fixed, n - 4, 3, 4);
        if (v > 0) square(m, fixed, n - 7, n - 7, 2);   // alignment

        int rest = mask;   // format: M is 00, then the mask, its BCH code, and the fixed XOR
        for (int i = 0; i < 10; i++) rest = rest << 1 ^ (rest >> 9) * 0x537;
        int format = (mask << 10 | rest) ^ 0x5412;
        for (int i = 0; i < 15; i++) {
            boolean on = (format >> i & 1) == 1;
            if (i < 6) set(m, fixed, i, 8, on);
            else if (i < 8) set(m, fixed, i + 1, 8, on);
            else if (i == 8) set(m, fixed, 8, 7, on);
            else set(m, fixed, 8, 14 - i, on);
            if (i < 8) set(m, fixed, 8, n - 1 - i, on);
            else set(m, fixed, n - 15 + i, 8, on);
        }
        set(m, fixed, n - 8, 8, true);

        int bit = 0;
        for (int right = n - 1; right > 0; right -= 2) {   // two columns at a time, up and down
            if (right == 6) right = 5;
            boolean up = (right + 1 & 2) == 0;
            for (int i = 0; i < n; i++) {
                int y = up ? n - 1 - i : i;
                for (int x = right; x > right - 2; x--) {
                    if (fixed[y][x]) continue;
                    boolean on = bit < words.length * 8 && (words[bit >> 3] >> 7 - (bit & 7) & 1) == 1;
                    bit++;
                    m[y][x] = on ^ masked(mask, x, y);
                }
            }
        }
        return m;
    }

    private static void set(boolean[][] m, boolean[][] fixed, int row, int column, boolean on) {
        m[row][column] = on;
        fixed[row][column] = true;
    }

    /** A finder with its light border (reach 4) or an alignment square (reach 2) around this module. */
    private static void square(boolean[][] m, boolean[][] fixed, int row, int column, int reach) {
        for (int dy = -reach; dy <= reach; dy++) {
            for (int dx = -reach; dx <= reach; dx++) {
                int y = row + dy, x = column + dx, ring = Math.max(Math.abs(dx), Math.abs(dy));
                if (y < 0 || x < 0 || y >= m.length || x >= m.length) continue;
                set(m, fixed, y, x, reach == 4 ? ring != 2 && ring != 4 : ring != 1);
            }
        }
    }

    private static boolean masked(int mask, int x, int y) {
        switch (mask) {
            case 0: return (x + y) % 2 == 0;
            case 1: return y % 2 == 0;
            case 2: return x % 3 == 0;
            case 3: return (x + y) % 3 == 0;
            case 4: return (x / 3 + y / 2) % 2 == 0;
            case 5: return x * y % 2 + x * y % 3 == 0;
            case 6: return (x * y % 2 + x * y % 3) % 2 == 0;
            default: return ((x + y) % 2 + x * y % 3) % 2 == 0;
        }
    }

    /** How hard this mask is to read: long runs, 2×2 blocks, what looks like a finder, too dark or too light. */
    private static int penalty(boolean[][] m) {
        int n = m.length, p = 0, dark = 0;
        for (int a = 0; a < n; a++) {
            for (int way = 0; way < 2; way++) {
                int run = 0, bits = 0;
                for (int b = 0; b < n; b++) {
                    boolean on = way == 0 ? m[a][b] : m[b][a];
                    boolean same = b > 0 && on == (way == 0 ? m[a][b - 1] : m[b - 1][a]);
                    run = same ? run + 1 : 1;
                    if (run == 5) p += 3;
                    else if (run > 5) p++;
                    bits = (bits << 1 | (on ? 1 : 0)) & 0x7FF;
                    if (b >= 10 && (bits == 0x5D0 || bits == 0x05D)) p += 40;
                }
            }
        }
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (m[y][x]) dark++;
                if (y > 0 && x > 0 && m[y][x] == m[y - 1][x] && m[y][x] == m[y][x - 1] && m[y][x] == m[y - 1][x - 1]) p += 3;
            }
        }
        return p + Math.abs(dark * 20 - n * n * 10) / (n * n) * 10;
    }
}
