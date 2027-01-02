package io.librefiles.app;

import java.io.File;
import java.io.IOException;

final class PreviewText {
    static boolean supported(File file, FileFormat type) {
        if ("PDF".equals(type.label) || "SQLite".equals(type.label) || "Font".equals(type.label)) return true;
        if (type.category != FileFormat.Category.TEXT || type.encoding == null || "AXML".equals(type.encoding)) {
            return false;
        }
        SourceAction.Kind kind = SourceAction.detect(file.getName(), "");
        return kind == SourceAction.Kind.HTML || (kind == SourceAction.Kind.MARKDOWN && !type.readOnly);
    }

    static int limit(SourceAction.Kind kind) {
        return kind == SourceAction.Kind.HTML ? 1024 * 1024 : 256 * 1024;
    }

    static String load(File file, String encoding) throws IOException {
        return load(file, encoding, SourceAction.Kind.NONE);
    }

    static String load(File file, String encoding, SourceAction.Kind kind) throws IOException {
        int limit = limit(kind);
        String error = "Preview limited to " + limit / 1024 + " KiB.";
        if (file.length() > limit) throw new IOException(error);
        TextDocument doc = TextDocument.load(file, encoding);
        if (doc.revision.size > limit) throw new IOException(error);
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
