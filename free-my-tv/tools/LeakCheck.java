import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/**
 * java tools/LeakCheck.java app.apk config.properties: fails when the value of any *_key or *_url of config.properties
 * is inside the APK, in any of its files. Names the setting, never the value. Without a config.properties there is nothing to look for.
 */
class LeakCheck {
    public static void main(String[] args) throws Exception {
        Path config = Paths.get(args[1]);
        if (!Files.exists(config)) return;
        Map<String, String> secrets = new LinkedHashMap<>();
        for (String line : Files.readAllLines(config, StandardCharsets.UTF_8)) {   // read as build.sh's prop() does
            int eq = line.indexOf('=');
            String name = eq < 0 ? "" : line.substring(0, eq).trim();
            if (!name.matches("\\w+_(key|url)")) continue;
            String value = line.substring(eq + 1).replaceAll("[\"\\\\]", "").trim().replaceAll("/+$", "");
            if (!value.isEmpty()) secrets.put(name + "\n" + value, value);
        }
        boolean leaked = false;
        try (ZipFile apk = new ZipFile(args[0])) {
            for (ZipEntry e : Collections.list(apk.entries())) leaked |= search(e.getName(), apk.getInputStream(e).readAllBytes(), secrets);
        }
        leaked |= search("the APK itself", Files.readAllBytes(Paths.get(args[0])), secrets);
        if (leaked) System.exit(1);
    }

    private static boolean search(String where, byte[] bytes, Map<String, String> secrets) {
        String text = new String(bytes, StandardCharsets.ISO_8859_1);   // one char per byte
        boolean found = false;
        for (Map.Entry<String, String> s : secrets.entrySet()) {
            String utf8 = new String(s.getValue().getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
            String utf16 = new String(s.getValue().getBytes(StandardCharsets.UTF_16LE), StandardCharsets.ISO_8859_1);   // resources.arsc
            if (!text.contains(utf8) && !text.contains(utf16)) continue;
            System.err.println("Your " + s.getKey().split("\n")[0] + " from config.properties is inside " + where + ": this build can't be shared.");
            found = true;
        }
        return found;
    }
}
