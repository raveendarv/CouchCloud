package io.freemytv;

/** Run by tools/test.sh: against codes made by macOS's own encoder (CoreImage's CIQRCodeGenerator, level M). */
public final class QrTest {
    /** Rows in hex, dark = 1. Version 1, and version 4 (two blocks, interleaved), the longest we make. */
    private static final String V1 = "1fc47f,104241,175d5d,17535d,17555d,105941,1fd57f,1a00,17c97c,19be13,19f3a6,f9f0e,253f2,1495,1fcb0e,1059ad,175b53,175234,"
            + "175f48,104fac,1fdcca";
    private static final String V4 = "1fc0d3b7f,1049f1c41,175cb3a5d,17577a15d,1752a325d,105b3dc41,1fd55557f,1226c00,17cbec57c,c201724d,1f582cdd6,1aad53e5c,"
            + "1ccb047b8,16a6ff64b,152c1516,12bd9089c,558ca531,384fa6f,457290d6,1a079de5e,17fe726bb,1f3367a4d,12c3348de,13baa3fa5,1774fc5f2,1056915,1fc2a5f56,"
            + "105db1f16,1755255f8,1752fb5bb,175d00e68,104812cbc,1fded87b2";

    private static String hex(boolean[][] m) {
        StringBuilder b = new StringBuilder();
        for (boolean[] row : m) {
            long bits = 0;
            for (boolean on : row) bits = bits << 1 | (on ? 1 : 0);
            b.append(b.length() == 0 ? "" : ",").append(Long.toHexString(bits));
        }
        return b.toString();
    }

    private static void eq(Object want, Object got, String what) {
        if (!want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    public static void main(String[] args) {
        eq(V1, hex(Qr.encode("exactly14bytes")), "version 1, full");
        eq(V4, hex(Qr.encode("http://a-long-name-for-a-tv.example/connected-services")), "version 4");
        eq(25, Qr.encode("one more than 14").length, "version 2");
        String longest = "http://192.168.100.100:65535/" + SetupServer.token();
        eq(true, longest.length() <= Qr.MAX, "the longest setup address fits");
        eq(33, Qr.encode(longest).length, "the setup address: version 4");
        try {
            Qr.encode(new String(new char[Qr.MAX + 1]).replace('\0', 'a'));
            throw new AssertionError("too long: refused");
        } catch (IllegalArgumentException expected) {
        }
        System.out.println("QrTest: ok");
    }
}
