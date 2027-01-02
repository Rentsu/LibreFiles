package io.librefiles.app;

/** Small, platform-independent editing operations. Offsets are UTF-16 like Android selections. */
final class EditorTools {
    private EditorTools() {
    }

    static int cursor(CharSequence text, int position, boolean forward) {
        if (forward && position == text.length() || !forward && position == 0) return position;
        return Character.offsetByCodePoints(text, position, forward ? 1 : -1);
    }

    static final class Stats {
        int words;
        int characters;

        Stats(CharSequence text) {
            boolean inside = false;
            for (int i = 0; i < text.length();) {
                int cp = Character.codePointAt(text, i);
                boolean word = !Character.isWhitespace(cp) && !Character.isSpaceChar(cp);
                if (word && !inside) words++;
                inside = word;
                characters++;
                i += Character.charCount(cp);
            }
        }
    }

    static final class Edit {
        final int start;
        final int end;
        final String text;
        final int caret;

        Edit(int start, int end, String text, int caret) {
            this.start = start;
            this.end = end;
            this.text = text;
            this.caret = caret;
        }
    }

    static Edit indent(CharSequence body, int a, int b, boolean add) {
        int first = Math.min(a, b);
        int last = Math.max(a, b);
        int start = first;
        while (start > 0 && body.charAt(start - 1) != '\n') start--;
        int end = last;
        if (last == first || body.charAt(last - 1) != '\n') {
            while (end < body.length() && body.charAt(end) != '\n') end++;
        }
        int caret = first;
        StringBuilder result = new StringBuilder(end - start);
        int line = start;
        do {
            int stop = line;
            while (stop < end && body.charAt(stop) != '\n') stop++;
            int skip = 0;
            if (add) {
                result.append("    ");
                caret += 4;
            } else if (line < stop && body.charAt(line) == '\t') {
                skip = 1;
            } else {
                while (skip < 4 && line + skip < stop && body.charAt(line + skip) == ' ') skip++;
            }
            if (line == start) caret -= Math.min(skip, first - start);
            result.append(body, line + skip, stop);
            if (stop < end) result.append('\n');
            line = stop + 1;
        } while (line < end);
        if (!add && result.length() == end - start) return null;
        return new Edit(start, end, result.toString(), first == last ? caret : -1);
    }
}
