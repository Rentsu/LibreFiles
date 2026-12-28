package io.librefiles.app;

import io.librefiles.app.engine.FileEntry;

import java.util.Comparator;
import java.util.List;

/** Shared mapping for the sort menu, native directory listings and SAF. */
final class SortOrder {
    static final int NAME = 0;
    static final int SIZE = 1;
    static final int MODIFIED = 2;
    static final int EXTENSION = 3;

    private SortOrder() {
    }

    static int choice(int key, boolean reverse) {
        if (key < NAME || key > EXTENSION) {
            return 0;
        }
        return key * 2 + (reverse ? 1 : 0);
    }

    static int key(int choice) {
        return choice / 2;
    }

    static boolean reversed(int choice) {
        return choice % 2 != 0;
    }

    /** SAF entries are already in memory. Folders stay first in both directions. */
    static void sortDocuments(List<FileEntry> files, final int key, final boolean reverse) {
        files.sort(new Comparator<FileEntry>() {
            @Override
            public int compare(FileEntry a, FileEntry b) {
                if (a.isDir != b.isDir) {
                    return a.isDir ? -1 : 1;
                }
                int result;
                switch (key) {
                    case SIZE:
                        result = Long.compare(a.size, b.size);
                        break;
                    case MODIFIED:
                        result = Long.compare(b.mtimeMs, a.mtimeMs);
                        break;
                    case EXTENSION:
                        result = a.ext().compareTo(b.ext());
                        break;
                    default:
                        result = 0;
                }
                if (result == 0) {
                    result = a.name.compareToIgnoreCase(b.name);
                }
                if (result == 0) {
                    result = a.path.compareTo(b.path);
                }
                return reverse ? -result : result;
            }
        });
    }
}
