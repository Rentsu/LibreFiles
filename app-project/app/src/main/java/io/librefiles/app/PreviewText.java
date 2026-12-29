package io.librefiles.app;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

final class PreviewText {
    static boolean supported(File file, FileFormat type) {
        if ("PDF".equals(type.label) || "SQLite".equals(type.label) || "Font".equals(type.label)) return true;
        if (type.category != FileFormat.Category.TEXT || type.encoding == null || type.readOnly) return false;
        String name = file.getName().toLowerCase(Locale.ROOT);
        return name.endsWith(".md") || name.endsWith(".markdown")
                || name.endsWith(".html") || name.endsWith(".htm");
    }

    static String load(File file, String encoding) throws IOException {
        if (file.length() > 256 * 1024) throw new IOException("Preview limited to 256 KiB.");
        TextDocument doc = TextDocument.load(file, encoding);
        if (doc.revision.size > 256 * 1024) throw new IOException("Preview limited to 256 KiB.");
        return doc.text;
    }

    /** Small, inert Markdown subset. Never pass raw markup to the HTML renderer. */
    static String markdown(String content) {
        StringBuilder result = new StringBuilder();
        boolean code = false;
        for (String line : content.split("\n", -1)) {
            if (line.startsWith("```")) {
                code = !code;
                continue;
            }
            String escaped = line.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
            if (code) {
                result.append("<tt>").append(escaped.replace(" ", "&nbsp;")).append("</tt>");
            } else if (line.startsWith("# ") || line.startsWith("## ") || line.startsWith("### ")) {
                result.append("<b>").append(escaped.substring(line.indexOf(' ') + 1)).append("</b>");
            } else if (line.startsWith("- ") || line.startsWith("* ")) {
                result.append("• ").append(escaped.substring(2));
            } else {
                result.append(escaped);
            }
            result.append("<br>");
        }
        return result.toString();
    }
}
