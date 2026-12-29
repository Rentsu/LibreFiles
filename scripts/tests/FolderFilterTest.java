package io.librefiles.app;

import io.librefiles.app.engine.FileEntry;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class FolderFilterTest {
    private static FileEntry row(String name, boolean folder) {
        return new FileEntry(name, "/test/" + name, folder, 0, 0, false, false, 0);
    }

    private static void check(boolean passed, String scenario) {
        if (!passed) {
            throw new AssertionError(scenario);
        }
    }

    public static void main(String[] args) {
        FileEntry archive = row("Final Draft.ZIP", false);
        FileEntry other = row("notes.txt", false);
        FileEntry directory = row("folder.zip", true);
        FileEntry backup = row("draft.zip.bak", false);
        FileEntry second = row("Final.tar.zip", false);
        List<FileEntry> source = Arrays.asList(archive, other, directory, backup, second);
        List<FileEntry> zipped = FolderFilter.match(source, " *.zip ");
        check(zipped.equals(Arrays.asList(archive, second)), "suffix and file type");
        check(FolderFilter.match(source, "  DRAFT ").equals(Arrays.asList(archive, backup)),
                "case-insensitive substring and order");
        check(FolderFilter.match(source, "  ") == source, "clear without copying");
        check(FolderFilter.match(source, "*.tar.zip").equals(Collections.singletonList(second)),
                "multi-part suffix");
        check(FolderFilter.match(source, "missing").isEmpty(), "empty result");
        check(source.size() == 5, "source unchanged");
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            check(FolderFilter.match(source, "*.ZIP").equals(zipped), "locale independence");
        } finally {
            Locale.setDefault(original);
        }
        Set<String> selected = FolderFilter.selectVisible(zipped, Set.of(other.path), false);
        check(selected.equals(Set.of(archive.path, second.path)), "select visible only");
        check(FolderFilter.selectVisible(zipped, Set.of(archive.path, other.path), true)
                .equals(Set.of(second.path)), "invert visible only");
        check(FolderFilter.selectVisible(zipped, selected, true).isEmpty(), "invert all");
        FileEntry tool = new FileEntry("Tool", "app:analysis", true, 0, 0, false, false, 0);
        FileEntry saf = new FileEntry("Tree", "saf://tree", true, 0, 0, false, false, 0);
        check(FolderFilter.selectVisible(Arrays.asList(tool, saf, other), Set.of(), false)
                .equals(Set.of(other.path)), "skip virtual locations");
        check(!FolderFilter.hasOnlyFiles(source, Set.of()), "Empty selection");
        check(FolderFilter.hasOnlyFiles(source, Set.of(other.path)), "One file");
        check(FolderFilter.hasOnlyFiles(source, selected), "Multiple files");
        check(!FolderFilter.hasOnlyFiles(source, Set.of(directory.path)), "Folder");
        check(!FolderFilter.hasOnlyFiles(source, Set.of(archive.path, directory.path)), "Mixed");
        check(!FolderFilter.hasOnlyFiles(zipped, Set.of(other.path)), "Stale selection");
        check(!FolderFilter.hasOnlyFiles(Arrays.asList(archive, archive), Set.of(archive.path, other.path)),
                "Duplicate rows do not hide stale selections");
        System.out.println("18 folder filter and selection checks passed.");
    }
}
