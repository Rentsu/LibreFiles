package io.librefiles.app;

/** CSS tokens for an editor, not a CSS validator. Offsets stay in the original document. */
final class CssSyntax {
    enum Kind { SELECTOR, PROPERTY, VALUE, STRING, COMMENT, NUMBER, COLOR }

    interface Sink {
        void token(int start, int end, Kind kind, int background);
    }

    private CssSyntax() {
    }

    static void scan(String text, int start, int end, boolean inline, int paper, Sink sink) {
        int depth = inline ? 1 : 0;
        boolean value = false;
        int i = start;
        while (i < end) {
            char c = text.charAt(i);
            int from = i++;
            if (c == '/' && i < end && text.charAt(i) == '*') {
                int close = text.indexOf("*/", i + 1);
                i = close < 0 ? end : Math.min(end, close + 2);
                sink.token(from, i, Kind.COMMENT, 0);
            } else if (c == '"' || c == '\'') {
                while (i < end) {
                    char next = text.charAt(i++);
                    if (next == c) break;
                    if (next == '\\' && i < end) i++;
                }
                sink.token(from, i, Kind.STRING, 0);
            } else if (c == '{' || c == '}' || c == ';') {
                if (c == '{') depth++;
                if (c == '}') depth = Math.max(0, depth - 1);
                value = false;
            } else if (c == ':' && depth > 0) {
                value = true;
            } else if (c == '#' && value) {
                while (i < end && word(text.charAt(i))) i++;
                int color = parse(text, from + 1, i, paper);
                if (color != 0) sink.token(from, i, Kind.COLOR, color);
            } else if (word(c) || c == '@' || c == '#') {
                while (i < end && word(text.charAt(i))) i++;
                if (value && i - from == 3 && text.regionMatches(true, from, "url", 0, 3)
                        && i < end && text.charAt(i) == '(') {
                    int close = text.indexOf(')', i + 1);
                    i = close < 0 ? end : Math.min(end, close + 1);
                    sink.token(from, i, Kind.STRING, 0);
                } else {
                    Kind kind = depth == 0 ? Kind.SELECTOR : !value ? Kind.PROPERTY
                            : Character.isDigit(c) ? Kind.NUMBER : Kind.VALUE;
                    sink.token(from, i, kind, 0);
                }
            }
        }
    }

    private static boolean word(char c) {
        return c == '-' || c == '_' || Character.isLetterOrDigit(c);
    }

    private static int parse(String text, int start, int end, int paper) {
        int count = end - start;
        if (count != 3 && count != 4 && count != 6 && count != 8) return 0;
        int color = 0;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            int digit = c < 128 ? Character.digit(c, 16) : -1;
            if (digit < 0) return 0;
            color = count <= 4 ? (color << 8) | digit * 17 : (color << 4) | digit;
        }
        if (count == 3 || count == 6) return 0xFF000000 | color;
        // CSS places alpha last, unlike Android's #AARRGGBB.
        int alpha = color & 255;
        int opaque = 0xFF000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            int fg = (color >>> (shift + 8)) & 255;
            int bg = (paper >>> shift) & 255;
            opaque |= ((fg * alpha + bg * (255 - alpha) + 127) / 255) << shift;
        }
        return opaque;
    }

    static int ink(int background) {
        double light = 0.2126 * channel(background >> 16)
                + 0.7152 * channel(background >> 8) + 0.0722 * channel(background);
        // The crossover for black vs white is where their contrast ratios are equal.
        return light >= 0.179129 ? 0xFF000000 : 0xFFFFFFFF;
    }

    private static double channel(int channel) {
        double x = (channel & 255) / 255.0;
        return x <= 0.04045 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4);
    }
}
