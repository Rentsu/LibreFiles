package io.librefiles.app;

import java.util.Arrays;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Search offsets use UTF-16 code units, matching Android selection offsets. */
final class EditorSearch {
    private static final int MAX_HITS = 10000;
    private static final int MAX_REGEX = 256;
    private static final int REGEX_FILE_LIMIT = 256 * 1024;
    private final String text;
    private final Pattern pattern;
    private final boolean regex;
    private int[] spans = new int[128];
    int count;
    boolean limited;

    EditorSearch(String text, String query, boolean regex, boolean exact) {
        this(text, query, regex, exact, false);
    }

    EditorSearch(String text, String query, boolean regex, boolean exact, boolean whole) {
        this.text = text;
        this.regex = regex;
        if (query.isEmpty() || query.length() > MAX_REGEX) throw new IllegalArgumentException();
        if (regex && text.length() > REGEX_FILE_LIMIT) throw new Limit();
        int flags = Pattern.MULTILINE;
        if (!exact) flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        String expression = regex ? query : Pattern.quote(query);
        if (whole) expression = "(?<![\\p{L}\\p{N}_])(?:" + expression + ")(?![\\p{L}\\p{N}_])";
        pattern = Pattern.compile(expression, flags);
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            if (Thread.currentThread().isInterrupted()) throw new Limit();
            if (count == MAX_HITS) {
                limited = true;
                break;
            }
            if (count * 2 == spans.length) spans = Arrays.copyOf(spans, spans.length * 2);
            spans[count * 2] = matcher.start();
            spans[count * 2 + 1] = matcher.end();
            count++;
        }
    }

    static final class Limit extends IllegalArgumentException {
    }

    int start(int index) { return spans[index * 2]; }
    int end(int index) { return spans[index * 2 + 1]; }

    int nearest(int offset, boolean previous) {
        if (count == 0) return -1;
        if (previous) {
            for (int i = count - 1; i >= 0; i--) {
                if (start(i) < offset) return i;
            }
            return count - 1;
        }
        for (int i = 0; i < count; i++) {
            if (start(i) >= offset) return i;
        }
        return 0;
    }

    int step(int index, boolean previous) {
        if (count == 0) return -1;
        return (index + (previous ? count - 1 : 1)) % count;
    }

    String replacement(String value, int index) {
        if (index == -1 && limited) throw new Limit();
        StringBuffer out = new StringBuffer();
        Matcher m = pattern.matcher(text);
        String inserted = regex ? value : Matcher.quoteReplacement(value);
        int n = 0;
        while (m.find()) {
            if (Thread.currentThread().isInterrupted()) throw new Limit();
            if (index < 0 || index == n) {
                int old = out.length();
                m.appendReplacement(out, inserted);
                if (out.length() > SafeWrite.MAX) throw new Limit();
                if (index >= 0) return out.substring(old + m.start());
            }
            n++;
        }
        if (index >= 0) throw new IllegalArgumentException();
        m.appendTail(out);
        if (out.length() > SafeWrite.MAX) throw new Limit();
        return out.toString();
    }
}
