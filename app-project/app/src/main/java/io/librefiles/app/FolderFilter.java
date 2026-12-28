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
