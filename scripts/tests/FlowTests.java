package io.librefiles.app;

import io.librefiles.app.engine.FileEntry;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class FlowTests {
    private static int checks;

    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
        checks++;
    }

    private static FileEntry file(String name, boolean directory) {
        return new FileEntry(name, "/work/" + name, directory, 0, 0, false, false, 0);
    }

    private static void selections() {
        FileEntry zip = file("home.ZIP", false);
        FileEntry txt = file("notes.txt", false);
        FileEntry dir = file("folder.zip", true);
        FileEntry next = file("home2.zip", false);
        FileEntry other = file("backup.zip", false);
        FileEntry plain = file(".profile", false);
        FileEntry virtual = new FileEntry("archive.zip", ArchiveFolder.root(zip.path),
                false, 0, 0, false, false, 0);
        List<FileEntry> rows = List.of(zip, txt, dir, virtual, next, other, plain);
        check(FolderFilter.selectedType(rows, Set.of(zip.path)).equals("zip"), "case insensitive");
        check(FolderFilter.selectedType(rows, Set.of(zip.path, next.path)).equals("zip"), "one type");
        check(FolderFilter.selectedType(rows, Set.of(zip.path, txt.path)).isEmpty(), "mixed");
        check(FolderFilter.selectedType(rows, Set.of(zip.path, dir.path)).isEmpty(), "directory");
        check(FolderFilter.selectedType(rows, Set.of(plain.path)).isEmpty(), "no extension");
        check(FolderFilter.selectedType(rows, Set.of(virtual.path)).isEmpty(), "virtual");
        check(FolderFilter.selectedType(rows, Set.of("/work/lost.zip")).isEmpty(), "stale");
        check(FolderFilter.selectedType(rows, Set.of()).isEmpty(), "empty");
        check(FolderFilter.selectType(rows, "zip").equals(Set.of(zip.path, next.path, other.path)),
                "by extension");
        List<FileEntry> filtered = FolderFilter.match(rows, "home");
        check(FolderFilter.selectType(filtered, "zip").equals(Set.of(zip.path, next.path)), "filter");
        Set<String> paths = new LinkedHashSet<>();
        FolderFilter.selectRange(rows, paths, 0, 4);
        check(paths.equals(Set.of(zip.path, txt.path, dir.path, next.path)), "inclusive local");
        paths.clear();
        FolderFilter.selectRange(rows, paths, 4, 0);
        check(paths.equals(Set.of(zip.path, txt.path, dir.path, next.path)), "reverse");
        FolderFilter.selectRange(rows, paths, -1, 6);
        check(!paths.contains(plain.path), "invalid index");
        paths.clear();
        FolderFilter.selectRange(filtered, paths, 0, 1);
        check(paths.equals(Set.of(zip.path, next.path)), "visible only");
    }

    private static void sync() {
        String root = ArchiveFolder.root("/work/!100%/archive.zip");
        check("/work/!100%".equals(ArchiveFolder.syncPath(root)), "escaped name");
        check("/work/!100%".equals(ArchiveFolder.syncPath(root + "nested/sub")), "nested");
        check("/".equals(ArchiveFolder.syncPath(ArchiveFolder.root("/file.zip"))), "root");
        check("/work".equals(ArchiveFolder.syncPath("/work")), "local");
        check(ArchiveFolder.syncPath("saf://tree") == null, "SAF");
        check(ArchiveFolder.syncPath("root://") == null, "virtual");
        check(ArchiveFolder.syncPath(null) == null, "missing");
        check(ArchiveFolder.syncPath("/work/\0") == null, "invalid path");
    }

    private static void lines() {
        LineIndex index = new LineIndex();
        String source = "one\n\nthree\nfour";
        index.reset(source);
        check(index.count() == 4, "logical lines");
        check(index.number(6) == 3, "wrapped text");
        check(slice(index, source, 1, 1).equals("one\n"), "first");
        check(slice(index, source, 2, 2).equals("\n"), "blank");
        check(slice(index, source, 4, 4).equals("four"), "last");
        check(slice(index, source, 4, 2).equals("\nthree\nfour"), "reverse lines");
        check(slice(index, source, 1, 4).equals(source), "whole");
        index.reset("a\n");
        check(slice(index, "a\n", 2, 2).isEmpty(), "trailing newline");
        index.reset("");
        check(slice(index, "", 1, 1).isEmpty(), "empty document");
    }

    private static String slice(LineIndex index, String source, int first, int last) {
        int[] offsets = index.range(first, last);
        return source.substring(offsets[0], offsets[1]);
    }

    public static void main(String[] args) {
        selections();
        sync();
        lines();
        System.out.println("Flow: " + checks + " checks passed.");
    }
}
