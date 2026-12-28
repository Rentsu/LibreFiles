package io.librefiles.app;

import io.librefiles.app.engine.FileEntry;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class NavigationTest {
    private static int checks;

    private static void check(boolean result, String description) {
        if (!result) {
            throw new AssertionError(description);
        }
        checks++;
    }

    private static FileEntry entry(String name, boolean directory, long size, long time) {
        return new FileEntry(name, "/test/" + name, directory, size, time, false, false, 0);
    }

    private static void checkSorting() {
        FileEntry folder = entry("Z", true, 0, 0);
        FileEntry a = entry("Alpha.ZIP", false, 40, 10);
        FileEntry b = entry("bravo.txt", false, 5, 30);
        FileEntry c = entry("charlie.pdf", false, 20, 20);
        List<List<FileEntry>> expected = Arrays.asList(
                Arrays.asList(folder, a, b, c), Arrays.asList(folder, c, b, a),
                Arrays.asList(folder, b, c, a), Arrays.asList(folder, a, c, b),
                Arrays.asList(folder, b, c, a), Arrays.asList(folder, a, c, b),
                Arrays.asList(folder, c, b, a), Arrays.asList(folder, a, b, c));
        for (int choice = 0; choice < expected.size(); choice++) {
            int key = SortOrder.key(choice);
            boolean reverse = SortOrder.reversed(choice);
            check(SortOrder.choice(key, reverse) == choice, "sort round-trip: " + choice);
            List<FileEntry> rows = new ArrayList<>(Arrays.asList(c, folder, b, a));
            SortOrder.sortDocuments(rows, key, reverse);
            check(rows.equals(expected.get(choice)), "sort: " + choice);
            check(FolderFilter.match(rows, "*.zip").equals(Arrays.asList(a)), "filter after sort");
        }
        check(SortOrder.choice(99, true) == 0, "invalid stored sort key");
        FileEntry tie = entry("Another.txt", false, 5, 10);
        List<FileEntry> equalSizes = new ArrayList<>(Arrays.asList(b, tie, a));
        SortOrder.sortDocuments(equalSizes, SortOrder.SIZE, false);
        check(equalSizes.equals(Arrays.asList(tie, b, a)), "name breaks size ties");
    }

    private static void checkPaths() throws Exception {
        Path root = Files.createTempDirectory("lf-folder");
        Path folder = root.resolve("two words");
        Path file = root.resolve("notes.txt");
        try {
            Files.createDirectory(folder);
            Files.createFile(file);
            File actual = FolderPath.readableDirectory(folder.toString() + "/");
            check(folder.toFile().equals(actual), "directory with spaces");
            check(FolderPath.readableDirectory(file.toString()) == null, "file rejected");
            check(FolderPath.readableDirectory(root.resolve("absent").toString()) == null,
                    "missing folder");
            check(FolderPath.readableDirectory(".") == null, "relative path");
            check(FolderPath.readableDirectory("content://tree") == null, "content URI");
            check(FolderPath.readableDirectory("saf://tree") == null, "SAF token");
            check(FolderPath.readableDirectory("") == null, "empty path");
            check(FolderPath.readableDirectory(null) == null, "null path");
            check(FolderPath.readableDirectory("/bad\0path") == null, "invalid path");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(folder);
            Files.deleteIfExists(root);
        }
    }

    public static void main(String[] args) throws Exception {
        checkSorting();
        checkPaths();
        System.out.println(checks + " navigation checks passed.");
    }
}
