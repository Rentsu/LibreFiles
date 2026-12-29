package io.librefiles.app;

import io.librefiles.app.engine.FileEntry;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Filters a loaded listing without touching storage or changing its order. */
final class FolderFilter {
    private FolderFilter() {
    }

    static List<FileEntry> match(List<FileEntry> entries, String query) {
        String term = query.trim().toLowerCase(Locale.ROOT);
        if (term.isEmpty()) {
            return entries;
        }

        boolean suffix = term.startsWith("*.") && term.length() > 2;
        String needle = suffix ? term.substring(1) : term;
        List<FileEntry> matches = new ArrayList<>();
        for (FileEntry entry : entries) {
            String name = entry.name.toLowerCase(Locale.ROOT);
            if (suffix ? !entry.isDir && name.endsWith(needle) : name.contains(needle)) {
                matches.add(entry);
            }
        }
        return matches;
    }

    static boolean hasOnlyFiles(List<FileEntry> visible, Set<String> selected) {
        if (selected.isEmpty()) {
            return false;
        }
        Set<String> remaining = new LinkedHashSet<>(selected);
        for (FileEntry entry : visible) {
            if (remaining.remove(entry.path)) {
                if (entry.isDir) {
                    return false;
                }
                if (remaining.isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Only offer a type when the entire selection has one unambiguous extension. */
    static String selectedType(List<FileEntry> visible, Set<String> selected) {
        if (selected.isEmpty()) return "";
        String type = "";
        int matched = 0;
        for (FileEntry entry : visible) {
            if (!selected.contains(entry.path)) continue;
            if (entry.isDir || !PaneTransfer.isLocal(entry.path)) return "";
            String ext = entry.ext();
            if (ext.isEmpty() || (!type.isEmpty() && !type.equals(ext))) return "";
            type = ext;
            matched++;
        }
        return matched == selected.size() ? type : "";
    }

    static Set<String> selectType(List<FileEntry> visible, String type) {
        Set<String> paths = new LinkedHashSet<>();
        if (type.isEmpty()) return paths;
        for (FileEntry entry : visible) {
            if (!entry.isDir && PaneTransfer.isLocal(entry.path) && type.equals(entry.ext())) {
                paths.add(entry.path);
            }
        }
        return paths;
    }

    /** Extend the current selection using the order actually displayed, not raw directory order. */
    static void selectRange(List<FileEntry> visible, Set<String> selected, int a, int b) {
        int start = Math.min(a, b);
        int end = Math.max(a, b);
        if (start < 0 || end >= visible.size()) return;
        for (int i = start; i <= end; i++) {
            String path = visible.get(i).path;
            if (PaneTransfer.isLocal(path)) selected.add(path);
        }
    }

    /** Never carry invisible selections or virtual tool shortcuts into a file operation. */
    static Set<String> selectVisible(List<FileEntry> visible, Set<String> selected, boolean invert) {
        Set<String> paths = new LinkedHashSet<>();
        for (FileEntry entry : visible) {
            if (entry.path.startsWith("/") && (!invert || !selected.contains(entry.path))) {
                paths.add(entry.path);
            }
        }
        return paths;
    }
}
