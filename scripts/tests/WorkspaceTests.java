package io.librefiles.app;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class WorkspaceTests {
    private static int passed;

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        passed++;
    }

    private static void formatting() throws Exception {
        String json = "{\"a\":1e+20,\"a\":[true,null,\"\\u0041\\n\",{}]}";
        String out = CodeFormat.apply("test.json", json);
        check(out.contains("\"a\": 1e+20") && out.contains("\"a\": ["), "repeated keys");
        check(out.contains("\"\\u0041\\n\""), "escapes");
        check(out.equals(CodeFormat.apply("test.json", out)), "idempotent JSON");
        check(CodeFormat.apply("test.json", "[]").equals("[]"), "empty array");
        String xml = "<root><sub a=\"b>c\"/><!--note--></root>";
        String pretty = CodeFormat.apply("test.xml", xml);
        check(pretty.contains("\n  <sub a=\"b>c\"/>"), "preserve attributes");
        check(pretty.contains("<!--note-->"), "preserve comments");
        check(pretty.equals(CodeFormat.apply("test.xml", pretty)), "idempotent XML");
        for (String input : new String[]{"[1,]", "{\"a\":0,}", "010", "1.", "1e", "\"\\x\"", "null null"}) {
            try {
                CodeFormat.apply("test.json", input);
                throw new AssertionError("unsafe JSON");
            } catch (java.io.IOException expected) {
                check(true, "reject " + input);
            }
        }
        for (String input : new String[]{"<a>text<b/></a>", "<a><b></a>", "<!DOCTYPE html><a/>",
                "<a xml:space='preserve'><b/></a>", "<x/><y/>"}) {
            try {
                CodeFormat.apply("test.xml", input);
                throw new AssertionError("unsafe XML");
            } catch (java.io.IOException expected) {
                check(true, "reject " + input);
            }
        }
    }

    private static void diff() {
        check(java.util.Arrays.equals(LineDiff.changedRange("abcXYZdef", "abc122def"),
                new int[]{3, 6}), "changed range");
        check(java.util.Arrays.equals(LineDiff.changedRange("a😀b", "a😁b"),
                new int[]{1, 3}), "whole surrogate pair");
        check(java.util.Arrays.equals(LineDiff.changedRange("a", null),
                new int[]{0, 1}), "whole line");
        check(java.util.Arrays.equals(LineDiff.changedRange("a", "a"),
                new int[]{1, 1}), "identical");
    }

    private static void tasks() throws Exception {
        java.nio.file.Path root = java.nio.file.Files.createTempDirectory("lf-queue");
        try {
            java.nio.file.Path src = java.nio.file.Files.writeString(root.resolve("original.txt"), "content");
            java.nio.file.Path folder = java.nio.file.Files.createDirectory(root.resolve("target"));
            java.nio.file.Path dst = folder.resolve("original.txt");
            CopyQueue.Job paused = new CopyQueue.Job(src.toFile(), dst.toFile());
            paused.pause();
            Thread t = new Thread(paused);
            t.start();
            check(paused.state == CopyQueue.State.PAUSED, "pause");
            check(!java.nio.file.Files.exists(dst), "no output while paused");
            paused.pause();
            t.join(5000);
            check(paused.state == CopyQueue.State.DONE, "resume");
            check(java.nio.file.Files.readString(dst).equals("content"), "copy contents");
            check(java.nio.file.Files.readString(src).equals("content"), "source preserved");
            CopyQueue.Job conflict = new CopyQueue.Job(src.toFile(), dst.toFile());
            conflict.run();
            check(conflict.state == CopyQueue.State.FAILED, "conflict");
            java.nio.file.Files.delete(dst);
            CopyQueue.Job cancelled = new CopyQueue.Job(src.toFile(), dst.toFile());
            cancelled.pause();
            Thread other = new Thread(cancelled);
            other.start();
            cancelled.cancel();
            other.join(5000);
            check(cancelled.state == CopyQueue.State.CANCELLED && !java.nio.file.Files.exists(dst), "cancel");
            CopyQueue.Job changed = new CopyQueue.Job(src.toFile(), dst.toFile());
            java.nio.file.Files.writeString(src, "changed file");
            changed.run();
            check(changed.state == CopyQueue.State.FAILED && !java.nio.file.Files.exists(dst), "stale source");
            java.nio.file.Files.writeString(src, "");
            CopyQueue.Job empty = new CopyQueue.Job(src.toFile(), dst.toFile());
            empty.run();
            check(empty.state == CopyQueue.State.DONE && java.nio.file.Files.size(dst) == 0, "empty copy");
            try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(folder)) {
                check(files.count() == 1, "no temp artifacts");
            }
            try {
                CopyQueue.INSTANCE.add(java.util.List.of(src.toString()), root.toString());
                throw new AssertionError("same folder");
            } catch (java.io.IOException expected) {
                check(true, "same folder blocked");
            }
        } finally {
            try (java.util.stream.Stream<java.nio.file.Path> paths = java.nio.file.Files.walk(root)) {
                for (java.nio.file.Path path : paths.sorted(java.util.Comparator.reverseOrder())
                        .toArray(java.nio.file.Path[]::new)) java.nio.file.Files.delete(path);
            }
        }
    }

    private static void lyrics() {
        Lyrics lines = Lyrics.parse("[ar:Metadata]\n[00:02.1]B\n[00:00.50][00:04:125]A\r\n[00:99]bad");
        check(lines.at(499).isEmpty(), "before first cue");
        check("A".equals(lines.at(500)), "centiseconds");
        check("A".equals(lines.at(2099)), "between cues");
        check("B".equals(lines.at(2100)), "tenths");
        check("A".equals(lines.at(4125)), "multiple cues");
        check("A".equals(lines.at(100000)), "invalid seconds ignored");
        check("B".equals(lines.at(3000)), "seek back");
        check(Lyrics.parse("[00:01]X\n[00:02]").at(2000).isEmpty(), "empty cue clears");
    }

    private static void hexAndCipher() throws Exception {
        Path root = Files.createTempDirectory("workspace");
        try {
            Path raw = root.resolve("file.bin");
            Files.write(raw, new byte[19]);
            HexPage page = HexPage.read(raw.toFile(), 0);
            check(page.byteAt(0, 10) == 0, "first byte");
            check(page.byteAt(0, 56) == 15, "last byte");
            check(page.byteAt(0, 74) == 15, "ASCII cursor");
            check(page.byteAt(1, 61) == 2, "partial preview");
            check(page.byteAt(1, 19) == -1, "padding");
            check(page.byteAt(0, 2) == -1, "offset column");
            try (RandomAccessFile f = new RandomAccessFile(raw.toFile(), "rw")) {
                f.setLength(0x100000003L);
            }
            page = HexPage.read(raw.toFile(), 0x100000001L);
            check(page.hexStart(0) == 11 && page.byteAt(0, 60) == 0, "64-bit positions");
            check(page.row(0).length() == page.asciiStart(0) + 3, "64-bit row width");

            Path storage = Files.createDirectory(root.resolve("local"));
            TrashStore trash = new TrashStore(storage.toFile(), Files.createDirectory(root.resolve("private")).toFile());
            Path file = Files.writeString(storage.resolve("note.txt"), "alpha");
            String password = "test-only-secret";
            char[] secret = password.toCharArray();
            FileCipher.encryptAndStage(List.of(file.toString()), secret, SafeArchive.QUIET, trash);
            check(!Files.exists(file) && trash.list().size() == 1, "verified before trash");
            check(secret[0] == 0, "cleared");
            trash.restore(trash.list().get(0), SafeArchive.QUIET);
            check("alpha".equals(Files.readString(file)), "original restored");
            Path copy = storage.resolve("note.txt.lfenc");
            FileCipher.verifyCopy(file.toFile(), copy.toFile(), password.toCharArray());
            Files.writeString(file, "beta");
            try {
                FileCipher.verifyCopy(file.toFile(), copy.toFile(), password.toCharArray());
                throw new AssertionError("changed source");
            } catch (IOException expected) {
                check(Files.exists(file), "changed source preserved");
            }
            Files.writeString(copy, "bad");
            try {
                FileCipher.verifyCopy(file.toFile(), copy.toFile(), password.toCharArray());
                throw new AssertionError("corrupt output");
            } catch (IOException expected) {
                check(Files.exists(file), "bad output rejected");
            }
            try {
                FileCipher.encryptAndStage(List.of(file.toString()), password.toCharArray(), SafeArchive.QUIET, trash);
                throw new AssertionError("overwrite");
            } catch (IOException expected) {
                check(Files.exists(file) && trash.list().isEmpty(), "conflict leaves original");
            }
        } finally {
            try (java.util.stream.Stream<Path> files = Files.walk(root)) {
                for (Path p : files.sorted(java.util.Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(p);
            }
        }
    }

    private static void sql() throws Exception {
        List<String> tables = List.of("notes");
        List<String> columns = List.of("id", "name");
        SqlQuery query = SqlQuery.parse("SELECT * FROM notes WHERE name = 'a''b' LIMIT 3;", tables);
        check("a'b".equals(query.arguments[0]), "quoted value");
        check(query.sql(columns, true).equals("SELECT rowid, * FROM \"notes\" WHERE \"name\" = ? LIMIT 3"),
                "parameter binding");
        check(SqlQuery.parse("select * from notes", tables).limit == 50, "bounded default");
        check(SqlQuery.quote("a\"b").equals("\"a\"\"b\""), "quote identifier");
        for (String bad : List.of("DELETE FROM notes", "SELECT * FROM notes; SELECT * FROM notes",
                "SELECT * FROM notes WHERE id = 0 OR 1=1", "SELECT * FROM notes LIMIT 0",
                "SELECT * FROM notes LIMIT 51", "SELECT * FROM other", "SELECT * FROM notes WHERE other = 2",
                "SELECT * FROM notes -- comment", "SELECT * FROM notes WHERE name = 'x' UNION SELECT 1")) {
            try {
                SqlQuery.parse(bad, tables).sql(columns, false);
                throw new AssertionError(bad);
            } catch (IOException expected) {
                check(true, "rejected " + bad);
            }
        }
    }

    private static void zipEdits() throws Exception {
        Path root = Files.createTempDirectory("zip-check");
        try {
            Path file = root.resolve("notes.zip");
            try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(file))) {
                for (String name : List.of("a.txt", "b.txt")) {
                    zip.putNextEntry(new java.util.zip.ZipEntry(name));
                    zip.write(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
            byte[] original = Files.readAllBytes(file);
            Path text = Files.writeString(root.resolve("new.txt"), "replaced");
            java.io.File source = file.toFile();
            java.io.File cache = root.toFile();
            SafeArchive.Progress quiet = SafeArchive.QUIET;
            java.io.File edited = ZipEdit.save(source, cache, "a.txt", "inside/new.txt", null, quiet);
            SafeArchive copy = SafeArchive.list(edited, quiet);
            check(copy.rows().length == 2, "entry count");
            check(new String(copy.preview("inside/new.txt", quiet), "UTF-8").equals("a.txt"), "move entry");
            check(new String(copy.preview("b.txt", quiet), "UTF-8").equals("b.txt"), "preserve others");
            try {
                ZipEdit.save(source, cache, "a.txt", null, null, quiet);
                throw new AssertionError("existing edited copy overwritten");
            } catch (IOException expected) {
                check(edited.isFile(), "no overwrite");
            }
            Files.delete(edited.toPath());
            edited = ZipEdit.save(source, cache, "a.txt", null, null, quiet);
            check(SafeArchive.list(edited, quiet).rows().length == 1, "delete only from copy");
            Files.delete(edited.toPath());
            edited = ZipEdit.save(source, cache, null, "added.txt", text.toFile(), quiet);
            check(SafeArchive.list(edited, quiet).rows().length == 3, "add entry");
            Files.delete(edited.toPath());
            edited = ZipEdit.save(source, cache, "b.txt", "b.txt", text.toFile(), quiet);
            check(new String(SafeArchive.list(edited, quiet).preview("b.txt", quiet), "UTF-8")
                    .equals("replaced"), "replace entry");
            Files.delete(edited.toPath());
            for (String name : List.of("../bad", "/abs", "Android/x", "a.txt/other", "b.txt",
                    "AndroidManifest.xml", "classes.dex", "META-INF/cert", "file.rbs")) {
                try {
                    ZipEdit.save(source, cache, "a.txt", name, null, quiet);
                    throw new AssertionError("unexpected edit " + name);
                } catch (IOException expected) {
                    check(!edited.exists(), "blocked " + name);
                }
            }
            Path apk = Files.copy(file, root.resolve("app.apk"));
            check(!ZipEdit.supported(apk.toFile(), SafeArchive.list(apk.toFile(), quiet)), "APK locked");
            Path disguise = root.resolve("package.zip");
            try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(disguise))) {
                zip.putNextEntry(new java.util.zip.ZipEntry("AndroidManifest.xml"));
                zip.write(1);
            }
            check(!ZipEdit.supported(disguise.toFile(), SafeArchive.list(disguise.toFile(), quiet)), "APK markers");
            check(java.util.Arrays.equals(original, Files.readAllBytes(file)), "original preserved");
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path p : paths.sorted(java.util.Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(p);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        formatting();
        diff();
        tasks();
        lyrics();
        hexAndCipher();
        sql();
        zipEdits();
        System.out.println("Workspace: " + passed + " checks passed.");
    }
}
