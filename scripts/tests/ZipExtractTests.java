package io.librefiles.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class ZipExtractTests {
    private static final SafeArchive.Progress QUIET = SafeArchive.QUIET;
    private static int passed;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        passed++;
    }

    private static void make(Path file, String... names) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file))) {
            for (String name : names) {
                out.putNextEntry(new ZipEntry(name));
                if (!name.endsWith("/")) out.write(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
    }

    private static void reject(Path file) throws IOException {
        try {
            ZipExtract.inspect(file.toFile(), QUIET);
            throw new AssertionError("Unexpected archive: " + file);
        } catch (IOException expected) {
            check(true, "rejected " + file);
        }
    }

    private static void test(Path root) throws Exception {
        Path a = Files.createDirectory(root.resolve("A"));
        Path b = Files.createDirectory(root.resolve("B"));
        Path file = a.resolve("backup.v2.ZIP");
        make(file, "docs/note.txt", "empty/", "test.txt");
        byte[] contents = Files.readAllBytes(file);
        check(ZipExtract.offered(file.toString()), "uppercase");
        check(ZipExtract.offered("/backup.zip"), "lowercase");
        for (String path : List.of("file.zip", "saf://a/file.zip", "archive://a/a.zip", "/a.zip.bak",
                "/file.apk", "/file.jar", "/.zip.rbs", "/ab.zip\0")) {
            check(!ZipExtract.offered(path), "not local ZIP " + path);
        }
        ZipExtract zip = ZipExtract.inspect(file.toFile(), QUIET);
        check(zip.entries == 3, "count");
        check("backup.v2".equals(zip.suggestedName()), "stem");
        check(ZipExtract.available(a.toFile()) && ZipExtract.available(b.toFile()), "two folders");
        check(!ZipExtract.available(file.toFile()), "not directory");
        Path output = zip.extract(b.toFile(), zip.suggestedName(), QUIET).toPath();
        check(output.equals(b.resolve("backup.v2")), "other pane");
        check(Files.readString(output.resolve("docs/note.txt")).equals("docs/note.txt"), "nested payload");
        check(Files.isDirectory(output.resolve("empty")), "empty folder");
        check(Files.readString(output.resolve("test.txt")).equals("test.txt"), "root payload");
        check(Arrays.equals(contents, Files.readAllBytes(file)), "source unchanged");
        check(zip.extract(a.toFile(), "My notes", QUIET).toPath().equals(a.resolve("My notes")), "custom");
        check(zip.extract(a.toFile(), "資料", QUIET).toPath().equals(a.resolve("資料")), "Unicode");
        Files.writeString(output.resolve("test.txt"), "keep");
        try {
            zip.extract(b.toFile(), "backup.v2", QUIET);
            throw new AssertionError("overwritten");
        } catch (IOException expected) {
            check("keep".equals(Files.readString(output.resolve("test.txt"))), "no overwrite");
        }
        for (String invalid : List.of("", " ", "..", ".", "a/b", "a\\b", "Android", "android", ".trash",
                ".TrAsH", "bad.rbs", "foo\n", "/root", "a".repeat(256), " hello", "hello ")) {
            try {
                zip.extract(b.toFile(), invalid, QUIET);
                throw new AssertionError("bad name " + invalid);
            } catch (IOException expected) {
                check(!ZipExtract.validName(invalid), "blocked " + invalid);
            }
        }
        Path android = Files.createDirectory(root.resolve("Android"));
        check(!ZipExtract.available(android.toFile()), "protected");
        try {
            zip.extract(android.toFile(), "test", QUIET);
            throw new AssertionError("protected parent");
        } catch (IOException expected) {
            check(!Files.exists(android.resolve("test")), "protected output");
        }
        Path link = Files.createSymbolicLink(root.resolve("link"), b);
        check(!ZipExtract.available(link.toFile()), "link excluded");
        try {
            zip.extract(link.toFile(), "other", QUIET);
            throw new AssertionError("link");
        } catch (IOException expected) {
            check(!Files.exists(b.resolve("other")), "no link output");
        }
        Path bad = a.resolve("bad.zip");
        Files.writeString(bad, "not an archive");
        reject(bad);
        Files.write(bad, Arrays.copyOf(contents, contents.length - 8));
        reject(bad);
        for (String unsafe : List.of("../outside", "/root", "a/../../escape", "Android/file", ".trash/file",
                "doc.rbs", "AndroidManifest.xml", "a\\b")) {
            make(bad, unsafe);
            reject(bad);
        }
        make(bad, "a.txt", "./a.txt");
        reject(bad);
        reject(Files.copy(file, a.resolve("file.apk")));
        Path large = a.resolve("large.zip");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(large))) {
            out.putNextEntry(new ZipEntry("large.txt"));
            byte[] chunk = new byte[64 * 1024];
            new java.util.Random(11).nextBytes(chunk);
            for (int i = 0; i < 6; i++) out.write(chunk);
            out.closeEntry();
        }
        ZipExtract big = ZipExtract.inspect(large.toFile(), QUIET);
        try {
            big.extract(b.toFile(), "cancel", new SafeArchive.Progress() {
                boolean stop;
                @Override public void check() throws IOException {
                    if (stop) throw new InterruptedIOException();
                }
                @Override public void update(long bytes, String name) { stop = true; }
            });
            throw new AssertionError("cancel ignored");
        } catch (InterruptedIOException expected) {
            check(!Files.exists(b.resolve("cancel")), "cleanup");
        }
        Files.writeString(file, "replaced");
        try {
            zip.extract(b.toFile(), "stale", QUIET);
            throw new AssertionError("changed source");
        } catch (IOException expected) {
            check(!Files.exists(b.resolve("stale")), "source revision");
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("zip-destination");
        try {
            test(root);
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(p);
            }
        }
        System.out.println("Extract: " + passed + " checks passed.");
    }
}
