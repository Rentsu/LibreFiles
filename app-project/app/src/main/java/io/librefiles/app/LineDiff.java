package io.librefiles.app;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Bounded line comparison. Null means absent, not a blank line. */
final class LineDiff {
    private static final int MAX_LINES = 1000;
    private static final int MAX_BYTES = 256 * 1024;

    static final class Row {
        final int leftNumber;
        final int rightNumber;
        final String left;
        final String right;

        Row(String[] a, String[] b, int i, int j) {
            left = i < 0 ? null : a[i];
            right = j < 0 ? null : b[j];
            leftNumber = i + 1;
            rightNumber = j + 1;
        }

        boolean changed() {
            return left == null || !left.equals(right);
        }
    }

    static int[] changedRange(String text, String other) {
        if (other == null) return new int[]{0, text.length()};
        int start = 0;
        int a = text.length();
        int b = other.length();
        while (start < a && start < b && text.charAt(start) == other.charAt(start)) start++;
        if (start > 0 && start < a && Character.isLowSurrogate(text.charAt(start))) start--;
        while (a > start && b > start && text.charAt(a - 1) == other.charAt(b - 1)) {
            a--;
            b--;
        }
        if (a < text.length() && Character.isLowSurrogate(text.charAt(a))) a++;
        return new int[]{start, a};
    }

    private static String read(File file) throws IOException {
        FileSafety.checked(file);
        if (file.length() > MAX_BYTES) throw new IOException("Compare files up to 256 KiB each.");
        if (file.length() == 0 && file.isFile()) return "";
        TextDocument doc = TextDocument.load(file, null);
        if (doc.revision.size > MAX_BYTES) throw new IOException("File grew during comparison.");
        return doc.text.replace("\r\n", "\n").replace('\r', '\n');
    }

    static List<Row> compare(File left, File right, SafeArchive.Progress progress) throws IOException {
        return compare(read(left), read(right), progress);
    }

    static List<Row> compare(String left, String right, SafeArchive.Progress progress) throws IOException {
        String[] a = left.isEmpty() ? new String[0] : left.split("\n", MAX_LINES + 1);
        String[] b = right.isEmpty() ? new String[0] : right.split("\n", MAX_LINES + 1);
        if (a.length > MAX_LINES || b.length > MAX_LINES) {
            throw new IOException("Compare up to 1,000 lines per file.");
        }
        int[][] lengths = new int[a.length + 1][b.length + 1];
        for (int i = a.length - 1; i >= 0; i--) {
            progress.check();
            for (int j = b.length - 1; j >= 0; j--) {
                lengths[i][j] = a[i].equals(b[j]) ? 1 + lengths[i + 1][j + 1]
                        : Math.max(lengths[i + 1][j], lengths[i][j + 1]);
            }
        }
        List<Row> result = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < a.length || j < b.length) {
            progress.check();
            int startA = i;
            int startB = j;
            while (i < a.length && j < b.length && !a[i].equals(b[j])) {
                if (lengths[i + 1][j] >= lengths[i][j + 1]) i++;
                else j++;
            }
            if (j == b.length) i = a.length;
            if (i == a.length) j = b.length;
            for (int k = 0; k < Math.max(i - startA, j - startB); k++) {
                result.add(new Row(a, b, startA + k < i ? startA + k : -1,
                        startB + k < j ? startB + k : -1));
            }
            if (i < a.length && j < b.length) result.add(new Row(a, b, i++, j++));
        }
        return result;
    }
}
