package io.librefiles.app;

/** Clamp editor motion to the content rather than the unwrapped layout's virtual width. */
final class EditorScroll {
    private EditorScroll() {
    }

    static int limit(int content, int viewport) {
        return Math.max(0, content - Math.max(0, viewport));
    }

    static int bound(int position, int limit) {
        return Math.max(0, Math.min(position, limit));
    }
}
