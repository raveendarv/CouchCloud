package io.freemytv;

import java.util.ArrayList;
import java.util.List;

/** The setup page's HTML: one form per service. Plain Java; every text is escaped here, whoever wrote it. */
final class SetupPage {
    private SetupPage() {}

    static final class Service {
        final String id, name, state;
        final boolean on;
        String help = "", link = "", linkText = "", button = "", notice = "";
        boolean failed;
        final List<String[]> fields = new ArrayList<>();   // {name, label, input type, what is in it}

        Service(String id, String name, boolean on, String state) {
            this.id = id;
            this.name = name;
            this.on = on;
            this.state = state;
        }

        Service field(String name, String label, String type) {
            return field(name, label, type, "");
        }

        Service field(String name, String label, String type, String value) {
            fields.add(new String[] {name, label, type, value});
            return this;
        }
    }

    static String html(String language, String title, String lead, String warning, List<Service> services) {
        StringBuilder b = new StringBuilder("<!DOCTYPE html><html lang=\"").append(esc(language))
                .append("\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>")
                .append(esc(title)).append("</title><style>").append(CSS).append("</style></head><body><main><h1>").append(esc(title))
                .append("</h1><p>").append(esc(lead)).append("</p><p class=\"warn\">").append(esc(warning)).append("</p>");
        for (Service s : services) {
            b.append("<section id=\"").append(esc(s.id)).append("\"><h2>").append(esc(s.name)).append(" <small").append(s.on ? " class=\"on\"" : "")
                    .append('>').append(esc(s.state)).append("</small></h2>");
            if (!s.notice.isEmpty()) b.append("<p role=\"status\" class=\"").append(s.failed ? "bad" : "good").append("\">").append(esc(s.notice)).append("</p>");
            b.append("<p>").append(esc(s.help)).append("</p>");
            if (s.link.startsWith("https://")) {
                b.append("<p><a target=\"_blank\" rel=\"noopener noreferrer\" href=\"").append(esc(s.link)).append("\">").append(esc(s.linkText)).append("</a></p>");
            }
            if (!s.button.isEmpty()) {   // no action: the form goes to this very address, so the page never has to name it
                b.append("<form method=\"post\"><input type=\"hidden\" name=\"service\" value=\"").append(esc(s.id)).append("\">");
                for (String[] f : s.fields) {
                    b.append("<label>").append(esc(f[1])).append("<input name=\"").append(esc(f[0])).append("\" type=\"").append(esc(f[2]))
                            .append("\" value=\"").append(esc(f[3])).append("\" autocomplete=\"off\" autocapitalize=\"none\" autocorrect=\"off\" spellcheck=\"false\"></label>");
                }
                b.append("<button>").append(esc(s.button)).append("</button></form>");
            }
            b.append("</section>");
        }
        return b.append("</main></body></html>").toString();
    }

    static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static final String CSS = ":root{color-scheme:dark}body{margin:0;background:#101318;color:#f5f5f7;font:17px/1.45 system-ui,sans-serif}"
            + "main{max-width:36em;margin:auto;padding:1.2em}h1{font-size:1.6em}h2{font-size:1.2em;margin:0}small{font-weight:400;color:#a9adb8}small.on{color:#7ee2a0}"
            + "section{background:#1c2029;border-radius:16px;padding:1em;margin:1em 0}a{color:#8ab8ff}label{display:block;margin:.8em 0}"
            + "input{display:block;box-sizing:border-box;width:100%;margin-top:.3em;padding:.7em;font:inherit;color:inherit;background:#101318;border:1px solid #6b7280;border-radius:10px}"
            + "button{font:inherit;font-weight:600;padding:.7em 1.4em;border:0;border-radius:10px;background:#f5f5f7;color:#101318}"
            + ".warn{color:#ffc266}.bad{color:#ff9c8f}.good{color:#7ee2a0}";
}
