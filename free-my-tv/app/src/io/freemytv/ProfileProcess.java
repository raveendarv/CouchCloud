package io.freemytv;

import java.nio.charset.StandardCharsets;

final class ProfileProcess {
    private ProfileProcess() {}

    static boolean isHome(String packageName, String processName) {
        return (packageName + ":home").equals(processName);
    }

    static String nameFromCmdline(byte[] bytes) {
        int end = 0;
        while (end < bytes.length && bytes[end] != 0) end++;
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }
}
