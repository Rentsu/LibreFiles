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

    /** Leave the native sort alone unless a name has padding that affects its order. */
    static void correctNativeOrder(FileEntry[] entries, int key, boolean reverse) {
        for (FileEntry entry : entries) {
            if (sortName(entry.name) != entry.name) {
                sortDocuments(java.util.Arrays.asList(entries), key, reverse);
                return;
            }
        }
    }

    private static String sortName(String name) {
        int start = 0;
        int end = name.length();
        while (start < end && isSpace(name.charAt(start))) {
            start++;
        }
        while (end > start && isSpace(name.charAt(end - 1))) {
            end--;
        }
        return start == 0 && end == name.length() ? name : name.substring(start, end);
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    /** Compare digit runs without parsing them as bounded integers. */
    private static int compareNames(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            if (digit(a.charAt(i)) && digit(b.charAt(j))) {
                int left = i;
                int right = j;
                while (i < a.length() && digit(a.charAt(i))) {
                    i++;
                }
                while (j < b.length() && digit(b.charAt(j))) {
                    j++;
                }
                int x = left;
                int y = right;
                while (x < i && a.charAt(x) == '0') {
                    x++;
                }
                while (y < j && b.charAt(y) == '0') {
                    y++;
                }
                int result = Integer.compare(i - x, j - y);
                if (result != 0) {
                    return result;
                }
                while (x < i) {
                    result = a.charAt(x++) - b.charAt(y++);
                    if (result != 0) {
                        return result;
                    }
                }
                if (i - left != j - right) {
                    return Integer.compare(i - left, j - right);
                }
            } else {
                int result = Character.toLowerCase(a.charAt(i++)) - Character.toLowerCase(b.charAt(j++));
                if (result != 0) {
                    return result;
                }
            }
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot + 1) : "";
    }

    /** Folders stay first in both directions. Compare display keys, never rename files. */
    static void sortDocuments(List<FileEntry> files, final int key, final boolean reverse) {
        files.sort(new Comparator<FileEntry>() {
            @Override
            public int compare(FileEntry a, FileEntry b) {
                if (a.isDir != b.isDir) {
                    return a.isDir ? -1 : 1;
                }
                String left = sortName(a.name);
                String right = sortName(b.name);
                int result;
                switch (key) {
                    case SIZE:
                        result = Long.compare(a.size, b.size);
                        break;
                    case MODIFIED:
                        result = Long.compare(b.mtimeMs, a.mtimeMs);
                        break;
                    case EXTENSION:
                        result = extension(left).compareToIgnoreCase(extension(right));
                        break;
                    default:
                        result = 0;
                }
                if (result == 0) {
                    result = compareNames(left, right);
                }
                if (result == 0) {
                    result = a.path.compareTo(b.path);
                }
                return reverse ? -result : result;
            }
        });
    }
}
