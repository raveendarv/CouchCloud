package io.freemytv;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * The four digits that lead out of a kids' profile, kept as a salted hash. After FREE wrong ones each try makes the next
 * wait longer; the count and the wait are saved, so starting again doesn't help. Plain Java (tools/test.sh).
 */
final class Pin {
    static final int DIGITS = 4, FREE = 3;
    private static final long[] WAITS = {30_000L, 60_000L, 5 * 60_000L, 15 * 60_000L, 60 * 60_000L};
    private static final int ROUNDS = 10_000;

    private String salt = "", hash = "";
    private int wrong;
    private long triedAt;   // wall clock: it goes on while the TV is off

    boolean set() { return !hash.isEmpty(); }

    static boolean valid(String digits) { return digits != null && digits.matches("[0-9]{" + DIGITS + "}"); }

    void choose(String digits) {
        if (!valid(digits)) throw new IllegalArgumentException("not a PIN");
        byte[] s = new byte[16];
        new SecureRandom().nextBytes(s);
        salt = hex(s);
        hash = hash(digits, s);
        wrong = 0;
    }

    /**
     * How long until the next try, ms; 0: now. A clock set back (or a TV that starts in 1970, before it is online) waits
     * the whole time again, never longer. shortcut: a clock set forward ends the wait; Android's settings can do that,
     * and they are out of a kids' profile's reach here.
     */
    long waitLeft(long now) {
        if (wrong < FREE) return 0;
        long wait = WAITS[Math.min(wrong - FREE, WAITS.length - 1)], since = now - triedAt;
        return since < 0 ? wait : Math.max(0, wait - since);
    }

    /** Counts a try before it is checked: save now, then check(). A TV switched off in between has used it up. */
    void tried(long now) {
        wrong = Math.min(wrong + 1, 1000);
        triedAt = now;
    }

    /** Slow on purpose: off the UI thread. Right: the count starts over. */
    boolean check(String digits) {
        if (!set() || !valid(digits)) return false;
        boolean right = MessageDigest.isEqual(hash.getBytes(), hash(digits, bytes(salt)).getBytes());
        if (right) wrong = 0;
        return right;
    }

    Map<String, Object> map() {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("salt", salt);
        o.put("hash", hash);
        o.put("wrong", wrong);
        o.put("triedAt", triedAt);
        return o;
    }

    static Pin of(Map<?, ?> o) {
        Pin p = new Pin();
        String salt = Simkl.text(o, "salt"), hash = Simkl.text(o, "hash");
        if (!salt.matches("([0-9a-f]{2})+") || hash.isEmpty()) return p;
        p.salt = salt;
        p.hash = hash;
        p.wrong = (int) Math.max(0, Simkl.number(o, "wrong", 0));
        p.triedAt = Simkl.number(o, "triedAt", 0);
        return p;
    }

    private static String hash(String digits, byte[] salt) {
        try {
            return hex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(digits.toCharArray(), salt, ROUNDS, 256)).getEncoded());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);   // every Android from 8 has it
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return s.toString();
    }

    private static byte[] bytes(String hex) {
        byte[] b = new byte[hex.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
