package io.freemytv;

public final class LayersTest {
    private static void check(boolean expected, String mode, boolean legacy, boolean home) {
        boolean got = Layers.on(mode, legacy, home);
        if (got != expected) throw new AssertionError("mode=" + mode + ", legacy=" + legacy + ", home=" + home
                + ": want " + expected + ", got " + got);
    }

    public static void main(String[] args) {
        check(true, "", false, true);
        check(true, "", false, false);
        check(true, null, false, false);
        check(true, "all", false, true);
        check(false, "none", false, false);
        check(false, "home", false, true);
        check(true, "home", false, false);
        check(false, "HOME", false, true);
        check(true, "HOME", false, false);
        check(false, " none", false, false);
        check(true, "bogus", false, true);
        check(false, "all", true, false);
        check(false, "", true, true);
        System.out.println("LayersTest: ok");
    }
}
