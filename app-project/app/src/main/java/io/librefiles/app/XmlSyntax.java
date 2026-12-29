package io.librefiles.app;

/** A tolerant scanner for in-progress markup. No entity expansion or network access. */
final class XmlSyntax {
    enum Kind { TAG, ATTRIBUTE, PREFIX, VALUE, COMMENT }

    interface Sink {
        void token(int start, int end, Kind kind);
    }

    static void scan(String xml, Sink sink) {
        int i = 0;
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
            } else if (c == '"' || c == '\'') {
                int end = xml.indexOf(c, i + 1);
                end = end == -1 ? xml.length() : end + 1;
                sink.token(i, end, Kind.VALUE);
                i = end;
            } else if (name(c)) {
                int start = i++;
                while (i < xml.length() && name(xml.charAt(i))) i++;
                if (i < xml.length() && xml.charAt(i) == ':') {
                    sink.token(start, ++i, Kind.PREFIX);
                    start = i;
                    while (i < xml.length() && name(xml.charAt(i))) i++;
                }
                if (start < i) sink.token(start, i, tag ? Kind.TAG : Kind.ATTRIBUTE);
                tag = false;
            } else {
                i++;
            }
        }
    }

    private static boolean name(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '.' || c == '_';
    }

    private XmlSyntax() {
    }
}
