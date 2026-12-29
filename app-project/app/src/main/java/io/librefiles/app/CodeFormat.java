package io.librefiles.app;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Keep all JSON tokens, including repeated keys, numeric spellings and escapes. */
final class CodeFormat {
    private static final int LIMIT = 256 * 1024;
    private static final Pattern NUMBER = Pattern.compile(
            "-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[Ee][+-]?[0-9]+)?");
    private final String input;
    private final StringBuilder out = new StringBuilder();
    private int at;

    private CodeFormat(String text) throws IOException {
        if (text.length() > LIMIT) throw new IOException("Format up to 256 KiB.");
        input = text;
    }

    static boolean supports(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".json") || lower.endsWith(".xml");
    }

    static String apply(String name, String text) throws IOException {
        CodeFormat f = new CodeFormat(text);
        if (name.toLowerCase(Locale.ROOT).endsWith(".json")) {
            f.value(0);
            f.space();
            if (f.at != text.length()) throw invalid();
        } else if (name.toLowerCase(Locale.ROOT).endsWith(".xml")) {
            f.markup();
        } else {
            throw invalid();
        }
        if (text.endsWith("\n")) f.out.append('\n');
        return f.out.toString();
    }

    private static IOException invalid() {
        return new IOException("Invalid or unsupported document. No changes made.");
    }

    private void space() {
        while (at < input.length() && " \t\n\r".indexOf(input.charAt(at)) >= 0) at++;
    }

    private boolean take(char token) {
        space();
        if (at >= input.length() || input.charAt(at) != token) return false;
        at++;
        return true;
    }

    private void line(int depth) throws IOException {
        if (depth > 48 || out.length() > 1024 * 1024) throw invalid();
        if (out.length() > 0) out.append('\n');
        for (int i = 0; i < depth; i++) out.append("  ");
    }

    private void value(int depth) throws IOException {
        space();
        if (at >= input.length() || depth > 48) throw invalid();
        char c = input.charAt(at);
        if (c == '{' || c == '[') {
            at++;
            out.append(c);
            char end = c == '{' ? '}' : ']';
            if (!take(end)) {
                do {
                    line(depth + 1);
                    if (c == '{') {
                        string();
                        if (!take(':')) throw invalid();
                        out.append(": ");
                    }
                    value(depth + 1);
                    if (!take(',')) break;
                    out.append(',');
                } while (true);
                if (!take(end)) throw invalid();
                line(depth);
            }
            out.append(end);
        } else if (c == '"') {
            string();
        } else {
            Matcher number = NUMBER.matcher(input).region(at, input.length());
            if (number.lookingAt()) {
                out.append(input, at, number.end());
                at = number.end();
                return;
            }
            for (String word : new String[]{"true", "false", "null"}) {
                if (!input.startsWith(word, at)) continue;
                at += word.length();
                out.append(word);
                return;
            }
            throw invalid();
        }
    }

    private void string() throws IOException {
        space();
        int start = at;
        if (!take('"')) throw invalid();
        while (at < input.length()) {
            char c = input.charAt(at++);
            if (c == '"') {
                out.append(input, start, at);
                return;
            }
            if (c < 32) throw invalid();
            if (c != '\\') continue;
            if (at == input.length()) throw invalid();
            char escaped = input.charAt(at++);
            if (escaped == 'u') {
                for (int k = 0; k < 4; k++) {
                    if (at == input.length() || "0123456789abcdefABCDEF".indexOf(input.charAt(at++)) < 0) {
                        throw invalid();
                    }
                }
            } else if ("\"\\/bfnrt".indexOf(escaped) < 0) throw invalid();
        }
        throw invalid();
    }

    /** Element-only XML. Reject mixed content, declarations with entities and xml:space. */
    private void markup() throws IOException {
        ArrayDeque<String> elements = new ArrayDeque<>();
        boolean root = false;
        space();
        while (at < input.length()) {
            if (input.charAt(at) != '<') throw invalid();
            int start = at;
            if (input.startsWith("<!--", at)) {
                int end = input.indexOf("-->", at + 4);
                if (end < 0) throw invalid();
                at = end + 3;
            } else if (input.startsWith("<?xml ", at) && !root && out.length() == 0) {
                int end = input.indexOf("?>", at + 6);
                if (end < 0) throw invalid();
                at = end + 2;
            } else {
                boolean close = input.startsWith("</", at);
                at += close ? 2 : 1;
                int tagStart = at;
                while (at < input.length() && " \t\n\r/>".indexOf(input.charAt(at)) < 0) at++;
                String tag = input.substring(tagStart, at);
                if (!tag.matches("[A-Za-z_][A-Za-z0-9_.:-]*")) throw invalid();
                char quote = 0;
                while (at < input.length()) {
                    char c = input.charAt(at++);
                    if (quote != 0) {
                        if (c == quote) quote = 0;
                    } else if (c == '"' || c == '\'') quote = c;
                    else if (c == '<') throw invalid();
                    else if (c == '>') break;
                }
                if (at <= tagStart || input.charAt(at - 1) != '>' || quote != 0
                        || input.substring(start, at).contains("xml:space")) throw invalid();
                if (close) {
                    if (elements.isEmpty() || !tag.equals(elements.pop())) throw invalid();
                } else {
                    if (elements.isEmpty() && root) throw invalid();
                    root = true;
                }
                line(elements.size());
                out.append(input, start, at);
                if (!close && input.charAt(at - 2) != '/') elements.push(tag);
                space();
                continue;
            }
            line(elements.size());
            out.append(input, start, at);
            space();
        }
        if (!root || !elements.isEmpty()) throw invalid();
    }
}
