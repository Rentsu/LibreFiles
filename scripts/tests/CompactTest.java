package io.librefiles.app;

import io.librefiles.app.engine.ArchiveEntry;
import io.librefiles.app.engine.FileEntry;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class CompactTest {
    private static int checks;

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
        checks++;
    }

    private static FileEntry row(String name, boolean folder) {
        return new FileEntry(name, "/tmp/" + name, folder, 1, 1000, false, false, 0);
    }

    private static void sorting() {
        FileEntry space = row(" MyDocuments", true);
        FileEntry normal = row("MyDocuments", true);
        FileEntry first = row("Android", true);
        FileEntry last = row("Pictures", true);
        FileEntry two = row("file2.png", false);
        FileEntry ten = row("file10.png", false);
        FileEntry zero = row("file02.png", false);
        FileEntry tab = row("\tfile1.png", false);
        FileEntry nbsp = row("\u00a0file3.png", false);
        FileEntry spaced = row(" notepad.txt ", false);
        for (int key = 0; key <= 3; key++) {
            FileEntry[] array = {space, last, normal, first, ten, zero, two, tab, nbsp, spaced};
            SortOrder.correctNativeOrder(array, key, false);
            check(Arrays.equals(array, new FileEntry[]{first, space, normal, last, tab, two, zero,
                    nbsp, ten, spaced}), "Padding and natural sort, key " + key);
            SortOrder.correctNativeOrder(array, key, true);
            check(Arrays.equals(array, new FileEntry[]{last, normal, space, first, spaced, ten, nbsp,
                    zero, two, tab}), "Reverse with directories first " + key);
        }
        check(space.name.equals(" MyDocuments") && space.path.equals("/tmp/ MyDocuments"), "Raw name and path");
        check(spaced.name.equals(" notepad.txt ") && spaced.path.endsWith("txt "), "Trailing space preserved");
        List<FileEntry> entries = new ArrayList<>(Arrays.asList(space, first, normal));
        SortOrder.sortDocuments(entries, SortOrder.NAME, false);
        check(entries.equals(Arrays.asList(first, space, normal)), "SAF sort");
        FileEntry[] untouched = {ten, two};
        SortOrder.correctNativeOrder(untouched, SortOrder.NAME, false);
        check(untouched[0] == ten, "Do not resort ordinary native listings");
        FileEntry longDigits = row("a1000000000000000000000000000000000000", false);
        FileEntry shortDigits = row("a99", false);
        entries = new ArrayList<>(Arrays.asList(longDigits, shortDigits));
        SortOrder.sortDocuments(entries, SortOrder.NAME, false);
        check(entries.get(0) == shortDigits, "No integer overflow");
        entries = new ArrayList<>(Arrays.asList(row("b.txt", false), row("b 2.txt", false), row("b 10.txt", false)));
        SortOrder.sortDocuments(entries, SortOrder.NAME, false);
        check(entries.get(0).name.equals("b 2.txt") && entries.get(1).name.equals("b 10.txt"),
                "Internal spaces remain meaningful");
    }

    private static ArchiveEntry[] fixture(Path zip) throws Exception {
        String[] entries = {"docs/notes.txt", "docs/chapters/10.txt", "docs/chapters/2.txt",
                "empty/", ".cache/info", ".hidden", "images/a.png", "images/", "images/b.png",
                " MyDocuments/", "Android/", "plain.txt", "docs2/other", "docs/a!/part.txt",
                "../bad.txt", "/outside", "foo/../bar", "C:/escape", "x\\y", "docs/./bad"};
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (String name : entries) {
                ZipEntry item = new ZipEntry(name);
                item.setTime(1700000000000L);
                out.putNextEntry(item);
                if (!item.isDirectory()) {
                    out.write(new byte[]{1, 2, 3});
                }
                out.closeEntry();
            }
        }
        ArrayList<ArchiveEntry> rows = new ArrayList<>();
        try (ZipFile source = new ZipFile(zip.toFile())) {
            Enumeration<? extends ZipEntry> all = source.entries();
            while (all.hasMoreElements()) {
                ZipEntry entry = all.nextElement();
                rows.add(new ArchiveEntry(entry.getName(), entry.isDirectory(), entry.getSize(),
                        entry.getCompressedSize(), entry.getTime(), false, false, false));
            }
        }
        rows.add(new ArchiveEntry("skip", false, 0, 0, 0, false, true, false));
        return rows.toArray(new ArchiveEntry[0]);
    }

    private static List<String> names(List<FileEntry> rows) {
        List<String> result = new ArrayList<>();
        for (FileEntry row : rows) {
            result.add(row.name);
        }
        return result;
    }

    private static void browsing(Path zip) throws Exception {
        ArchiveEntry[] entries = fixture(zip);
        File file = zip.toFile();
        ArchiveFolder folder = new ArchiveFolder(file, entries);
        String root = ArchiveFolder.root(file.getAbsolutePath());
        check(ArchiveFolder.isLocation(root), "Virtual root");
        check(!PaneTransfer.isLocal(root), "Virtual path is not local");
        check(!ArchiveFolder.isLocation(file.getPath()), "Regular path is not virtual");
        check(ArchiveFolder.filePath(root).equals(file.getAbsolutePath()), "Percent and exclamation round trip");
        check(ArchiveFolder.inside(root).isEmpty(), "Empty internal location");
        check(ArchiveFolder.parent(root).equals(file.getParent()), "Up from archive root");
        check(ArchiveFolder.parent(root + "docs").equals(root), "Up from top level");
        check(ArchiveFolder.parent(root + "docs/chapters").equals(root + "docs"), "Up from nested folder");
        check(ArchiveFolder.displayPath(root + "docs/a!").equals(file.getAbsolutePath() + "!/docs/a!"),
                "Readable full path");
        check(ArchiveFolder.filePath(root + "docs/a!/part.txt").equals(file.getAbsolutePath()), "Nested separator");
        check(ArchiveFolder.inside(root + "docs/a!/part.txt").equals("docs/a!/part.txt"), "Nested name unchanged");
        List<FileEntry> rows = folder.children(root, false, SortOrder.NAME, false);
        check(names(rows).equals(Arrays.asList("Android", "docs", "docs2", "empty", "images", " MyDocuments",
                "plain.txt")), "Only safe direct children, folders first: " + names(rows));
        check(rows.get(1).isDir && rows.get(1).mtimeMs == 0, "Implicit folder");
        check(rows.get(4).isDir && rows.get(4).mtimeMs == 1700000000000L, "Explicit folder timestamp");
        check(rows.get(6).size == 3 && rows.get(6).mtimeMs == 1700000000000L, "File metadata");
        check(rows.get(5).path.endsWith("/ MyDocuments"), "Whitespace preserved inside archive");
        check(folder.children(root + "empty", false, 0, false).isEmpty(), "Empty directory");
        check(names(folder.children(root + "docs", false, 0, false)).equals(
                Arrays.asList("a!", "chapters", "notes.txt")), "No sibling or traversal leak");
        check(names(folder.children(root + "docs/chapters", false, 0, false)).equals(
                Arrays.asList("2.txt", "10.txt")), "Natural order in archive");
        check(names(folder.children(root + "docs/chapters", false, 0, true)).equals(
                Arrays.asList("10.txt", "2.txt")), "Reverse order in archive");
        check(folder.children(root, true, 0, false).size() == rows.size() + 2, "Show hidden");
        check(FolderFilter.match(rows, "*.txt").size() == 1, "Archive filtering");
        check(FolderFilter.selectVisible(rows, Collections.emptySet(), false).isEmpty(), "No local file operations");
        check(PaneTransfer.validate(Set.of(root + "plain.txt"), file.getParent()) == PaneTransfer.Status.UNSUPPORTED,
                "No native copy of virtual entries");
        check(ArchiveFolder.matches(entries[0], "docs"), "Select folder descendants");
        check(ArchiveFolder.matches(entries[0], "docs/notes.txt"), "Select exact item");
        check(!ArchiveFolder.matches(entries[12], "docs"), "Do not select similarly named siblings");
        check(!ArchiveFolder.matches(entries[entries.length - 1], "skip"), "Skip symbolic links");
        check(folder.isCurrent(file), "Reuse archive listing");
        check(!folder.isCurrent(file.getParentFile()), "Never reuse wrong archive");
        check(!Files.exists(zip.getParent().resolve("docs")), "Browsing does not extract");
        for (String name : new String[]{"", ".", "..", "..\\x", "../x", "a/../b", "/a", "a//b", "a/\0b",
                "C:/file", "a/./b", "x\\y", "./../a"}) {
            check(ArchiveFolder.safeName(name) == null, "Unsafe: " + name);
        }
        check("a/b".equals(ArchiveFolder.safeName("./a/b/")), "TAR directory prefix");
        check(" x ".equals(ArchiveFolder.safeName(" x ")), "Do not trim stored filename");
        for (String ext : new String[]{"zip", "7z", "jar", "tar", "tgz", "gz"}) {
            check(ArchiveFolder.supports(ext), "Supported: " + ext);
        }
        for (String ext : new String[]{"apk", "rar", "txt", ""}) {
            check(!ArchiveFolder.supports(ext), "Other formats: " + ext);
        }
        check(ArchiveFolder.supports(row("EXAMPLE.ZIP", false).ext()), "Uppercase extensions");
        Files.write(zip, new byte[]{0});
        check(!folder.isCurrent(file), "Changed archive invalidates cache");
    }

    private static void dates() {
        java.util.TimeZone previous = java.util.TimeZone.getDefault();
        try {
            long time = java.time.Instant.parse("2026-12-31T18:23:45Z").toEpochMilli();
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Manila"));
            check("01-01".equals(Util.listDate(time)), "Local short date across year");
            check("2027-01-01 02:23:45".equals(Util.fullDate(time)), "Full timestamp");
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));
            check("12-31".equals(Util.listDate(time)), "Short UTC date");
            check("2026-12-31 18:23:45".equals(Util.fullDate(time)), "Full UTC date");
        } finally {
            java.util.TimeZone.setDefault(previous);
        }
    }

    public static void main(String[] args) throws Exception {
        dates();
        sorting();
        Path temp = Files.createTempDirectory("lf-compact");
        Path special = Files.createDirectory(temp.resolve("pack!"));
        Path zip = special.resolve("test %21.zip");
        try {
            browsing(zip);
        } finally {
            Files.deleteIfExists(zip);
            Files.deleteIfExists(special);
            Files.deleteIfExists(temp);
        }
        System.out.println(checks + " compact sort, date and archive navigation checks passed.");
    }
}
