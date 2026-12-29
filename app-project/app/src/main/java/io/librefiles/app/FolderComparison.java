package io.librefiles.app;

import io.librefiles.app.engine.FileEntry;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Compare visible regular files by exact filename, without writing to either folder. */
final class FolderComparison {
    enum State { SAME, NEWER, OLDER, DIFFERENT, ONLY_HERE, UNAVAILABLE }

    private FolderComparison() {
    }

    private static Map<String, FileEntry> files(List<FileEntry> entries) {
        Map<String, FileEntry> result = new LinkedHashMap<>();
        for (FileEntry entry : entries) {
            if (!entry.isDir && !entry.isSymlink && !FileSafety.sidecar(entry.name)
                    && PaneTransfer.isLocal(entry.path)) {
                result.put(entry.name, entry);
            }
        }
        return result;
    }

    static Map<String, State> compare(List<FileEntry> left, List<FileEntry> right,
            SafeArchive.Progress progress) throws IOException {
        Map<String, State> states = new HashMap<>();
        Map<String, FileEntry> remaining = files(right);
        byte[] a = new byte[64 * 1024];
        byte[] b = new byte[a.length];
        for (FileEntry first : files(left).values()) {
            progress.check();
            FileEntry second = remaining.remove(first.name);
            if (second == null) {
                states.put(first.path, State.ONLY_HERE);
                continue;
            }
            State state;
            try {
                state = comparePair(first, second, a, b, progress);
            } catch (InterruptedIOException e) {
                throw e;
            } catch (IOException | SecurityException e) {
                state = State.UNAVAILABLE;
            }
            states.put(first.path, state);
            states.put(second.path, opposite(state));
        }
        for (FileEntry entry : remaining.values()) {
            progress.check();
            states.put(entry.path, State.ONLY_HERE);
        }
        return states;
    }

    private static State opposite(State state) {
        if (state == State.NEWER) return State.OLDER;
        if (state == State.OLDER) return State.NEWER;
        return state;
    }

    private static Path current(FileEntry entry) throws IOException {
        Path path = Paths.get(entry.path);
        BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || attrs.size() != entry.size
                || attrs.lastModifiedTime().toMillis() != entry.mtimeMs) {
            throw new IOException("File changed. Refresh the folder.");
        }
        return path;
    }

    private static DataInputStream stream(Path path) throws IOException {
        return new DataInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS));
    }

    private static boolean matches(byte[] a, byte[] b, int count) {
        for (int i = 0; i < count; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    private static State comparePair(FileEntry first, FileEntry second, byte[] a, byte[] b,
            SafeArchive.Progress progress) throws IOException {
        Path left = current(first);
        Path right = current(second);
        boolean identical = first.size == second.size;
        if (identical && !left.equals(right)) {
            try (DataInputStream x = stream(left); DataInputStream y = stream(right)) {
                long remaining = first.size;
                while (remaining > 0) {
                    progress.check();
                    int count = (int) Math.min(a.length, remaining);
                    x.readFully(a, 0, count);
                    y.readFully(b, 0, count);
                    if (!matches(a, b, count)) {
                        identical = false;
                        break;
                    }
                    remaining -= count;
                    long bytes = first.size - remaining;
                    if (bytes % (4 * 1024 * 1024) == 0) progress.update(bytes, first.name);
                }
            }
            current(first);
            current(second);
        }
        if (identical) return State.SAME;
        if (first.mtimeMs == second.mtimeMs) return State.DIFFERENT;
        return first.mtimeMs > second.mtimeMs ? State.NEWER : State.OLDER;
    }
}
