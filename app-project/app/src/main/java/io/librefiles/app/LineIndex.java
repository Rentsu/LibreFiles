package io.librefiles.app;

import java.util.Arrays;

/** Logical newline offsets, not the visual rows produced by wrapping. */
final class LineIndex {
    private int[] starts = new int[128];
    private int count = 1;
    private int length;

    void reset(CharSequence text) {
        length = text.length();
        count = 1;
        starts[0] = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                if (count == starts.length) starts = Arrays.copyOf(starts, starts.length * 2);
                starts[count++] = i + 1;
            }
        }
    }

    /** Update only changed breaks and shift the remaining logical line starts. */
    void replace(CharSequence text, int start, int removed, int added) {
        length = text.length();
        int first = number(start);
        int tail = number(start + removed);
        int delta = added - removed;
        int breaks = 0;
        for (int i = start; i < start + added; i++) {
            if (text.charAt(i) == '\n') breaks++;
        }
        if (first == tail && delta == 0 && breaks == 0) return;

        int next = first + breaks;
        int total = next + count - tail;
        if (total > starts.length) starts = Arrays.copyOf(starts, Math.max(total, starts.length * 2));
        if (next != tail) System.arraycopy(starts, tail, starts, next, count - tail);
        count = total;
        if (delta != 0) {
            for (int i = next; i < count; i++) starts[i] += delta;
        }
        for (int i = start; i < start + added; i++) {
            if (text.charAt(i) == '\n') starts[first++] = i + 1;
        }
    }

    int count() {
        return count;
    }

    int number(int offset) {
        int found = Arrays.binarySearch(starts, 0, count, offset);
        return found >= 0 ? found + 1 : -found - 1;
    }

    int start(int line) {
        return starts[Math.max(0, Math.min(count - 1, line - 1))];
    }

    /** Half-open offsets for both endpoints and every logical line between them. */
    int[] range(int first, int last) {
        int start = Math.min(first, last);
        int end = Math.max(first, last);
        if (start < 1 || end > count) throw new IllegalArgumentException("Invalid line number");
        return new int[] {start(start), end == count ? length : start(end + 1)};
    }

    boolean isStart(int offset) {
        return Arrays.binarySearch(starts, 0, count, offset) >= 0;
    }
}
