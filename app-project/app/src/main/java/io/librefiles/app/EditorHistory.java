package io.librefiles.app;

import java.util.ArrayDeque;

/** One edit, including Replace All, is one reversible change. */
final class EditorHistory {
    private static final int MAX_CHANGES = 500;
    private static final int MAX_CHARS = 4 * 1024 * 1024;

    static final class Change {
        final int offset;
        final String before;
        final String after;
        final int previous;
        final int next;

        Change(int offset, String before, String after, int previous, int next) {
            this.offset = offset;
            this.before = before;
            this.after = after;
            this.previous = previous;
            this.next = next;
        }

        int weight() {
            return before.length() + after.length();
        }
    }

    private final ArrayDeque<Change> undo = new ArrayDeque<>();
    private final ArrayDeque<Change> redo = new ArrayDeque<>();
    private int stored;
    private int revision;
    private int saved;
    private int sequence;

    void reset() {
        undo.clear();
        redo.clear();
        stored = revision = saved = sequence = 0;
    }

    void record(int start, String before, String after) {
        if (before.equals(after)) return;
        while (!redo.isEmpty()) stored -= redo.pop().weight();
        Change change = new Change(start, before, after, revision, ++sequence);
        revision = change.next;
        undo.push(change);
        stored += change.weight();
        while (undo.size() > MAX_CHANGES || (stored > MAX_CHARS && undo.size() > 1)) {
            stored -= undo.removeLast().weight();
        }
    }

    Change step(boolean reverse) {
        ArrayDeque<Change> from = reverse ? undo : redo;
        ArrayDeque<Change> to = reverse ? redo : undo;
        if (from.isEmpty()) return null;
        Change change = from.pop();
        to.push(change);
        revision = reverse ? change.previous : change.next;
        return change;
    }

    boolean canUndo() { return !undo.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }
    int revision() { return revision; }
    void saved(int version) { saved = version; }
    void formatChanged() { saved = -1; }
    boolean dirty() { return revision != saved; }
}
