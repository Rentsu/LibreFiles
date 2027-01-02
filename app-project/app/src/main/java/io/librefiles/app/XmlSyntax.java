package io.librefiles.app;

/** A tolerant scanner for in-progress markup. No entity expansion or network access. */
final class XmlSyntax {
    enum Kind { TAG, ATTRIBUTE, PREFIX, VALUE, COMMENT, CSS, INLINE_CSS }

    interface Sink {
        void token(int start, int end, Kind kind);
    }

    static void scan(String xml, Sink sink) {
        scan(xml, false, sink);
    }

    static void scan(String xml, boolean html, Sink sink) {
        int i = 0;
        String raw = null;
        boolean inlineStyle = false;
        boolean inside = false;
        boolean tag = false;
        while (i < xml.length()) {
            char c = xml.charAt(i);
            if (c == '<') {
                if (xml.startsWith("<!--", i) || xml.startsWith("<![CDATA[", i)) {
                    boolean comment = xml.startsWith("<!--", i);
                    int end = xml.indexOf(comment ? "-->" : "]]>", i + (comment ? 4 : 9));
                    end = end < 0 ? xml.length() : end + 3;
                    sink.token(i, end, comment ? Kind.COMMENT : Kind.VALUE);
                    inside = false;
                    i = end;
                    continue;
                }
                inlineStyle = false;
                raw = null;
                inside = tag = true;
                i++;
                continue;
            }
            if (!inside) {
                i++;
                continue;
            }
            if (c == '>') {
                inside = false;
                i++;
                if (raw != null && xml.charAt(i - 2) != '/') {
                    int end = closingTag(xml, i, raw);
                    if ("style".equals(raw) && end > i) sink.token(i, end, Kind.CSS);
                    i = end;
                }
            } else if (c == '"' || c == '\'') {
                int close = xml.indexOf(c, i + 1);
                int end = close == -1 ? xml.length() : close + 1;
                if (inlineStyle) {
                    int last = close < 0 ? end : close;
                    if (last > i + 1) sink.token(i + 1, last, Kind.INLINE_CSS);
                } else {
                    sink.token(i, end, Kind.VALUE);
                }
                inlineStyle = false;
                i = end;
            } else if (name(c)) {
                int start = i++;
                while (i < xml.length() && name(xml.charAt(i))) i++;
                if (i < xml.length() && xml.charAt(i) == ':') {
                    sink.token(start, ++i, Kind.PREFIX);
                    start = i;
                    while (i < xml.length() && name(xml.charAt(i))) i++;
                }
                if (html && start < i) {
                    if (tag && start > 0 && xml.charAt(start - 1) == '<') {
                        if (matches(xml, start, i, "style")) raw = "style";
                        if (matches(xml, start, i, "script")) raw = "script";
                    }
                    inlineStyle = !tag && matches(xml, start, i, "style");
                }
                if (start < i) sink.token(start, i, tag ? Kind.TAG : Kind.ATTRIBUTE);
                tag = false;
            } else {
                i++;
            }
        }
    }

    private static boolean matches(String xml, int start, int end, String name) {
        return end - start == name.length() && xml.regionMatches(true, start, name, 0, name.length());
    }

    private static int closingTag(String text, int start, String name) {
        int i = start;
        while ((i = text.indexOf("</", i)) >= 0) {
            int end = i + 2 + name.length();
            if (end < text.length() && text.regionMatches(true, i + 2, name, 0, name.length())
                    && (text.charAt(end) == '>' || Character.isWhitespace(text.charAt(end)))) return i;
            i += 2;
        }
        return text.length();
    }

    private static boolean name(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '.' || c == '_';
    }

    private XmlSyntax() {
    }
}
