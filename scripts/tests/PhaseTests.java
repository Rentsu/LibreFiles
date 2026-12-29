package io.librefiles.app;

import io.librefiles.app.engine.FileEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

public final class PhaseTests {
    private static int checks;

    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
        checks++;
    }

    private static void trash(Path root) throws Exception {
        Path storage = Files.createDirectory(root.resolve("local"));
        Path index = Files.createDirectory(root.resolve("private"));
        TrashStore store = new TrashStore(storage.toFile(), index.toFile());
        SafeArchive.Progress quiet = SafeArchive.QUIET;
        Path folder = Files.createDirectory(storage.resolve("Docs"));
        Path file = Files.writeString(folder.resolve(" sample.txt"), "original");
        check(store.stage(List.of(file.toString()), quiet) == 1, "moved");
        check(!Files.exists(file), "source removed");
        store = new TrashStore(storage.toFile(), index.toFile());
        TrashStore.Item item = store.list().get(0);
        check(item.original.equals(file), "path retained");
        Files.writeString(file, "new");
        try {
            store.restore(item, quiet);
            throw new AssertionError("overwritten");
        } catch (IOException expected) {
            check(Files.readString(file).equals("new"), "no overwrite");
            check(store.list().size() == 1, "kept staged file");
        }
        Files.delete(file);
        store.restore(item, quiet);
        check(Files.readString(file).equals("original"), "restored data");
        check(store.list().isEmpty(), "removed staged entry");
        store.stage(List.of(folder.toString()), quiet);
        store.restore(store.list().get(0), quiet);
        check(Files.readString(file).equals("original"), "folder restore");
        Path backup = Files.writeString(folder.resolve("log.rbs"), "backup");
        try {
            store.stage(List.of(folder.toString()), quiet);
            throw new AssertionError("staged backup");
        } catch (IOException expected) {
            check(Files.exists(backup), "backup preserved");
        }
        Path restricted = Files.createDirectory(storage.resolve("Android"));
        Path protectedFile = Files.writeString(restricted.resolve("foo"), "inside");
        try {
            store.stage(List.of(file.toString(), protectedFile.toString()), quiet);
            throw new AssertionError("staged Android");
        } catch (IOException expected) {
            check(Files.exists(file) && Files.exists(protectedFile), "batch preflight");
        }
        try {
            store.stage(List.of(index.toString()), quiet);
            throw new AssertionError("outside");
        } catch (IOException expected) {
            check(Files.exists(index), "outside storage blocked");
        }
        Files.delete(backup);
        store.stage(List.of(folder.toString()), quiet);
        long now = store.list().get(0).time;
        check(store.clean(0, Long.MAX_VALUE, quiet).size() == 1, "manual retention");
        check(store.clean(7, now + 604799999L, quiet).size() == 1, "not expired");
        check(store.clean(7, now + 604800000L, quiet).isEmpty(), "expired");
        check(!Files.exists(folder), "purge does not restore");
        check(FileSafety.inTrash("/local/.trash/LibreFiles"), "hidden");
        check(!FileSafety.inTrash("/local/.trash-log"), "similar but different");
        try {
            FileSafety.checked(storage.resolve(".trash").toFile());
            throw new AssertionError("trash path writable");
        } catch (IOException expected) {
            check(true, "reserved");
        }
    }

    private static void patterns(Path root) throws Exception {
        NamePattern wildcard = new NamePattern("IMG_??*.JPG", false, true);
        check(wildcard.matches("img_001.jpg"), "wildcard");
        check(!wildcard.matches("img_1.jpg"), "wildcard count");
        check(!wildcard.matches("img_001.jpg.txt"), "full match");
        NamePattern regex = new NamePattern("IMG_(\\d+)\\.jpg", true, true);
        Path first = Files.writeString(root.resolve("IMG_001.jpg"), "image");
        Path second = Files.writeString(root.resolve("IMG_002.jpg"), "image");
        List<String> sources = List.of(first.toString(), second.toString());
        check(regex.rename(sources, "Photo_$1.jpg").get(1).getName().equals("Photo_002.jpg"), "group");
        check(Files.exists(first), "preview is read only");
        try {
            regex.rename(sources, "Photo.jpg");
            throw new AssertionError("duplicate accepted");
        } catch (IOException expected) {
            check(true, "collision");
        }
        Files.writeString(root.resolve("Photo_002.jpg"), "other");
        try {
            regex.rename(sources, "Photo_$1.jpg");
            throw new AssertionError("existing target accepted");
        } catch (IOException expected) {
            check(true, "existing file");
        }
        for (String bad : new String[]{"(a+)+", "(x|y)*", "[", ""}) {
            try {
                new NamePattern(bad, true, true);
                throw new AssertionError("unsafe regex");
            } catch (IllegalArgumentException expected) {
                check(true, "unsupported regex");
            }
        }
        FileEntry row = new FileEntry(first.getFileName().toString(), first.toString(), false, 5, 0,
                false, false, 0);
        FileEntry shortcut = new FileEntry("IMG_01.jpg", "saf://test", false, 5, 0, false, false, 0);
        check(wildcard.select(List.of(row, shortcut), SafeArchive.QUIET).equals(Set.of(first.toString())),
                "select only local");
    }

    private static void searchAndExport(Path root) throws Exception {
        Path scan = Files.createDirectory(root.resolve("scan"));
        Path sub = Files.createDirectory(scan.resolve("sub"));
        Path text = Files.writeString(sub.resolve("a.txt"), "abc text token");
        Files.writeString(sub.resolve(".hidden"), "token");
        Files.writeString(sub.resolve("password.rbs"), "token");
        Files.write(scan.resolve("large.txt"), new byte[2000]);
        Files.createSymbolicLink(scan.resolve("loop"), scan);
        Path archive = scan.resolve("docs.zip");
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new java.util.zip.ZipEntry("notes/readme.txt"));
            zip.write("archive content TOKEN".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new java.util.zip.ZipEntry("other.txt"));
            zip.write("no match".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        SearchOptions.Result result = new SearchOptions("*.txt", 1, false, "", "1",
                "2000-01-01", "token").scan(scan.toFile(), SafeArchive.QUIET);
        check(result.rows.size() == 2, "local and archive text");
        check(result.rows.stream().anyMatch(r -> r.path.equals(text.toString())), "local hit");
        check(result.rows.stream().anyMatch(r -> ArchiveFolder.isLocation(r.path)), "virtual hit");
        check(new SearchOptions("txt", 2, false, "1", "2", "", "").scan(scan.toFile(),
                SafeArchive.QUIET).rows.size() == 1, "size range");
        check(new SearchOptions("txt", 2, false, "", "", "2099-01-01", "").scan(scan.toFile(),
                SafeArchive.QUIET).rows.isEmpty(), "date range");
        check(SearchOptions.category(5).scan(scan.toFile(), SafeArchive.QUIET).rows.size() == 1,
                "archive filter");
        check(SearchOptions.category(6).scan(scan.toFile(), SafeArchive.QUIET).rows.size() == 3,
                "recent filter");
        Path output = ListingExport.save(scan.toString(), "listing.txt", false, false,
                SafeArchive.QUIET).toPath();
        String listing = Files.readString(output);
        check(listing.contains("sub/a.txt"), "plain paths");
        check(!listing.contains("password.rbs") && !listing.contains(".hidden")
                && !listing.contains("loop"), "exclude reserved entries");
        try {
            ListingExport.save(scan.toString(), "listing.txt", true, false, SafeArchive.QUIET);
            throw new AssertionError("overwritten listing");
        } catch (IOException expected) {
            check(Files.readString(output).equals(listing), "protect existing file");
        }
        Path tree = ListingExport.save(scan.toString(), "tree.txt", true, false,
                SafeArchive.QUIET).toPath();
        check(Files.readString(tree).contains("  a.txt"), "tree");
        Path zip = ListingExport.save(ArchiveFolder.root(archive.toString()) + "notes",
                "zip-list.txt", false, false, SafeArchive.QUIET).toPath();
        check(Files.readString(zip).trim().equals("readme.txt"), "archive export");
        check(new EditorSearch("file filename my_file FILE", "file", false, false, true).count == 2,
                "whole words");
    }

    private static void conversions(Path root) throws Exception {
        Path file = Files.writeString(root.resolve("notes.txt"), "a\nb");
        TextDocument doc = TextDocument.load(file.toFile(), null);
        String edits = "Text\n你好\n";
        for (String enc : List.of("UTF-8", "UTF-16LE", "UTF-16BE", "GBK")) {
            TextDocument next = doc.convert(enc, "CRLF", edits);
            Path out = Files.write(root.resolve(enc + ".txt"), next.encode(edits));
            TextDocument back = TextDocument.load(out.toFile(), enc);
            check(back.text.equals(edits) && back.ending.equals("CRLF"), "convert " + enc);
            check(next.revision == doc.revision, "preserve revision " + enc);
        }
        try {
            doc.convert("US-ASCII", "LF", edits);
            throw new AssertionError("lossy conversion");
        } catch (java.nio.charset.CharacterCodingException expected) {
            check(Files.readString(file).equals("a\nb"), "original is unchanged");
        }
        EditorHistory history = new EditorHistory();
        history.record(0, "", "a");
        history.formatChanged();
        check(history.dirty() && history.canUndo(), "keep undo");
        history.step(true);
        check(history.dirty(), "format stays dirty");
        history.saved(history.revision());
        check(!history.dirty(), "save clears dirty flag");
    }

    private static void compareText(Path root) throws Exception {
        Path a = Files.writeString(root.resolve("diff-a.txt"), "same\r\nold\r\nend");
        Path b = Files.writeString(root.resolve("diff-b.txt"), "same\nnew\nadded\nend");
        List<LineDiff.Row> rows = LineDiff.compare(a.toFile(), b.toFile(), SafeArchive.QUIET);
        check(rows.size() == 4 && !rows.get(0).changed(), "normalize newline");
        check(rows.get(1).left.equals("old") && rows.get(1).right.equals("new"), "paired change");
        check(rows.get(2).left == null && rows.get(2).right.equals("added"), "insert");
        check(rows.get(3).leftNumber == 3 && rows.get(3).rightNumber == 4, "line numbers");
        check(LineDiff.compare("abc", "", SafeArchive.QUIET).get(0).right == null, "remove");
        check(LineDiff.compare("", "", SafeArchive.QUIET).isEmpty(), "empty");
        check(LineDiff.compare("a\n", "a", SafeArchive.QUIET).get(1).changed(), "final newline");
        try {
            LineDiff.compare("x\n".repeat(1000), "", SafeArchive.QUIET);
            throw new AssertionError("too many lines");
        } catch (IOException expected) {
            check(true, "limit");
        }
    }

    private static void previews(Path root) throws Exception {
        Path file = Files.writeString(root.resolve("note.md"), "# Header\n- item\n<script>hello</script>");
        FileFormat doc = FileFormat.inspect(file.toFile(), null);
        check(PreviewText.supported(file.toFile(), doc), "markdown");
        String result = PreviewText.markdown(PreviewText.load(file.toFile(), doc.encoding));
        check(result.contains("<b>Header</b>") && result.contains("• item"), "render markdown");
        check(!result.contains("<script>") && result.contains("&lt;script&gt;"), "raw html escaped");
        Path font = Files.write(root.resolve("font.bin"), new byte[]{0, 1, 0, 0, 0});
        check("Font".equals(FileFormat.inspect(font.toFile(), null).label), "font signature");
        Path fake = Files.write(root.resolve("test.ttf"), new byte[]{0, 0, 0, 0});
        check(!PreviewText.supported(fake.toFile(), FileFormat.inspect(fake.toFile(), null)), "fake font");
        Path pdf = Files.writeString(root.resolve("readme.md"), "%PDF-1.6\n");
        check("PDF".equals(FileFormat.inspect(pdf.toFile(), null).label), "pdf signature");
        Files.writeString(file, "x".repeat(256 * 1024 + 1));
        try {
            PreviewText.load(file.toFile(), "UTF-8");
            throw new AssertionError("too large");
        } catch (IOException expected) {
            check(true, "limit");
        }
    }

    private static void crypto(Path root) throws Exception {
        Path source = Files.writeString(root.resolve("private.txt"), "Text and 你好");
        Path second = Files.write(root.resolve("zero.bin"), new byte[0]);
        String password = "test-only-password";
        List<String> files = List.of(source.toString(), second.toString());
        char[] secret = password.toCharArray();
        FileCipher.process(files, false, secret, SafeArchive.QUIET);
        check(secret[0] == 0 && secret[secret.length - 1] == 0, "clear password");
        Path sealed = root.resolve("private.txt.lfenc");
        Path empty = root.resolve("zero.bin.lfenc");
        Path result = root.resolve("private.txt.restored");
        byte[] good = Files.readAllBytes(sealed);
        check("LFE1".equals(FileFormat.inspect(sealed.toFile(), null).label), "LFE1 signature");
        check(!new String(good, java.nio.charset.StandardCharsets.UTF_8).contains("Text and"), "not plaintext");
        try {
            FileCipher.process(files, false, password.toCharArray(), SafeArchive.QUIET);
            throw new AssertionError("overwrite");
        } catch (IOException expected) {
            check(java.util.Arrays.equals(good, Files.readAllBytes(sealed)), "no overwrite");
        }
        List<String> encrypted = List.of(sealed.toString(), empty.toString());
        for (int test = 0; test < 3; test++) {
            byte[] bad = good.clone();
            if (test == 1) bad[bad.length - 1] ^= 1;
            if (test == 2) bad = java.util.Arrays.copyOf(bad, 20);
            Files.write(sealed, bad);
            try {
                FileCipher.process(encrypted, true, (test == 0 ? "wrong-password" : password).toCharArray(),
                        SafeArchive.QUIET);
                throw new AssertionError("unverified data");
            } catch (IOException expected) {
                check(!Files.exists(result), "no output for invalid input");
            }
        }
        Files.write(sealed, good);
        FileCipher.process(encrypted, true, password.toCharArray(), SafeArchive.QUIET);
        check(Files.readString(result).equals(Files.readString(source)), "roundtrip");
        check(Files.size(root.resolve("zero.bin.restored")) == 0, "empty file");
        check(Files.exists(source) && Files.exists(sealed), "keep both originals");
    }

    private static void binary(Path root) throws Exception {
        byte[] data = new byte[]{0, 1, 2, 3, 4, 5};
        Path source = Files.write(root.resolve("data.bin"), data);
        BinaryEdit edit = BinaryEdit.prepare(source.toFile(), HexPage.parseOffset("0x2"),
                BinaryEdit.parse("AB CD", false));
        check(BinaryEdit.hex(edit.before).equals("02 03"), "preview before");
        check(BinaryEdit.hex(edit.after).equals("AB CD"), "preview after");
        check(java.util.Arrays.equals(data, Files.readAllBytes(source)), "no auto save");
        SafeWrite.Commit saved = edit.save(SafeArchive.QUIET);
        check(SafeWrite.verify(saved.backup).size == data.length, "valid RBS");
        check(java.util.Arrays.equals(Files.readAllBytes(source), new byte[]{0, 1, -85, -51, 4, 5}),
                "replace at offset");
        check(BinaryEdit.parse("你好", true).length == 6, "UTF-8 bytes");
        BinaryEdit stale = BinaryEdit.prepare(source.toFile(), 1, new byte[]{9});
        Files.write(source, data);
        try {
            stale.save(SafeArchive.QUIET);
            throw new AssertionError("stale edit");
        } catch (IOException expected) {
            check(java.util.Arrays.equals(data, Files.readAllBytes(source)), "no stale write");
        }
        try {
            BinaryEdit.prepare(source.toFile(), 6, new byte[]{1});
            throw new AssertionError("range");
        } catch (IOException expected) {
            check(true, "range");
        }
        for (String type : List.of("dex\n035\0", "PK\003\004", "\177ELF", "RBS1", "LFE1")) {
            Files.writeString(source, type);
            try {
                BinaryEdit.prepare(source.toFile(), 0, new byte[]{9});
                throw new AssertionError("recognized input");
            } catch (IOException expected) {
                check(true, "readonly " + type);
            }
        }
    }

    private static void offsets(Path root) throws Exception {
        Path file = Files.writeString(root.resolve("lines.txt"), "a\n你好");
        TextDocument doc = TextDocument.load(file.toFile(), null);
        String text = doc.text;
        TextDocument utf16 = doc.convert("UTF-16LE", "CRLF", text);
        check(utf16.cursorAtByte(text, 1) == 0, "inside BOM");
        check(utf16.cursorAtByte(text, 4) == 1, "after first character");
        check(utf16.cursorAtByte(text, 8) == 2, "after CRLF");
        check(utf16.cursorAtByte(text, 9) == 2, "partial UTF16");
        check(doc.cursorAtByte(text, 4) == 2, "partial UTF8");
        check(doc.cursorAtByte(text, 8) == 4, "end of file");
        check(TextDocument.indentation("a\n\t  b", 6).equals("\t  "), "indent");
        check(TextDocument.indentation("a\nb  ", 5).isEmpty(), "no trailing spaces");
        check(TextDocument.indentation("  a\n", 4).isEmpty(), "new line");
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("librefiles-next");
        try {
            trash(root);
            conversions(root);
            compareText(root);
            previews(root);
            crypto(root);
            binary(root);
            offsets(root);
            patterns(root);
            searchAndExport(root);
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) {
                    Files.delete(path);
                }
            }
        }
        System.out.println("Phase: " + checks + " checks passed.");
    }
}
