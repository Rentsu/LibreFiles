package io.librefiles.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class DirectExtractTests {
    private static final SafeArchive.Progress QUIET = SafeArchive.QUIET;
    private static int passed;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        passed++;
    }

    private interface Action {
        void run() throws IOException;
    }

    private static void rejected(Action action, String message) throws IOException {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (IOException expected) {
            passed++;
        }
    }

    private static ZipExtract make(Path file, String... names) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file))) {
            for (String name : names) {
                out.putNextEntry(new ZipEntry(name));
                if (!name.endsWith("/")) out.write(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return ZipExtract.inspect(file.toFile(), QUIET);
    }

    private static void test(Path root) throws Exception {
        Path a = Files.createDirectory(root.resolve("A"));
        Path b = Files.createDirectory(root.resolve("B"));
        Path file = a.resolve("FGD-Markdown-v0.5.3.zip");
        ZipExtract zip = make(file, "README.md", "docs/note.txt", "docs/sub/file", "docs/", "empty/");
        check(zip.suggestedName().equals("FGD-Markdown-v0.5.3"), "default name");
        check(ZipExtract.resolve(a.toFile(), zip.suggestedName() + "/").equals(a.resolve(zip.suggestedName()).toFile()), "relative");
        check(ZipExtract.resolve(b.toFile(), "new/").equals(b.resolve("new").toFile()), "other pane");
        check(ZipExtract.resolve(a.toFile(), b + "/new/").equals(b.resolve("new").toFile()), "absolute");
        for (String bad : Arrays.asList("", ".", "../escape", "a/../b", "a//b", " /a", "/",
                "a\\b", "Android/a", ".trash/here", "a.rbs/b", "a\0b", "a\nb", "bad ")) {
            check(ZipExtract.resolve(a.toFile(), bad) == null, "invalid: " + bad);
        }
        check(ZipExtract.resolve(null, "dir/") == null, "unavailable pane");
        check(ZipExtract.resolve(null, b + "/folder").equals(b.resolve("folder").toFile()), "absolute only");

        check(zip.run(a.toFile(), true, null, QUIET) == ZipExtract.Result.EXTRACTED, "here");
        check(Files.isRegularFile(file), "keep by default");
        check(Files.readString(a.resolve("README.md")).equals("README.md"), "direct output");
        check(Files.readString(a.resolve("docs/note.txt")).equals("docs/note.txt"), "nested");
        check(Files.isDirectory(a.resolve("empty")), "empty folder");
        check(!Files.exists(a.resolve(zip.suggestedName())), "no extra folder");
        Files.createDirectory(b.resolve("docs"));
        Files.writeString(b.resolve("docs/keep.txt"), "keep");
        rejected(new Action() {
            @Override public void run() throws IOException {
                zip.run(b.toFile(), true, null, QUIET);
            }
        }, "no merge");
        check(!Files.exists(b.resolve("README.md")), "preflight before writing");
        check(Files.readString(b.resolve("docs/keep.txt")).equals("keep"), "preserved");
        check(!Files.exists(b.resolve("docs/note.txt")), "no merge");
        check(zip.run(b.resolve("new").toFile(), false, null, QUIET) == ZipExtract.Result.EXTRACTED, "new folder");
        check(Files.exists(b.resolve("new/README.md")), "new folder entry");
        check(Files.exists(file), "source stays");
        TrashStore trash = new TrashStore(root.toFile(), Files.createDirectory(root.resolve("state")).toFile());
        rejected(new Action() {
            @Override public void run() throws IOException {
                zip.run(a.toFile(), true, trash, QUIET);
            }
        }, "no overwrite");
        check(Files.exists(file) && trash.list().isEmpty(), "no trash on conflict");
        check(zip.run(b.resolve("moved").toFile(), false, trash, QUIET) == ZipExtract.Result.TRASHED, "trash");
        check(!Files.exists(file) && trash.list().size() == 1, "one source moved");
        trash.restore(trash.list().get(0), QUIET);
        check(Files.isRegularFile(file), "restore");
    }

    private static void failures(Path root) throws IOException {
        Path here = Files.createDirectory(root.resolve("failures"));
        Path source = here.resolve("input.zip");
        Path out = Files.createDirectory(here.resolve("output"));
        TrashStore trash = new TrashStore(root.toFile(), root.resolve("state").toFile());
        ZipExtract empty = make(source);
        check(!empty.canTrash(trash), "empty cannot auto-trash");
        rejected(new Action() {
            @Override public void run() throws IOException {
                empty.run(out.toFile(), true, null, QUIET);
            }
        }, "empty ZIP");
        ZipExtract self = make(source, "input.zip");
        rejected(new Action() {
            @Override public void run() throws IOException {
                self.run(here.toFile(), true, trash, QUIET);
            }
        }, "cannot replace source");
        check(Files.exists(source) && trash.list().isEmpty(), "source kept");
        ZipExtract zip = make(source, "first", "nested/a", "nested/b");
        Files.createSymbolicLink(out.resolve("nested"), here);
        rejected(new Action() {
            @Override public void run() throws IOException {
                zip.run(out.toFile(), true, trash, QUIET);
            }
        }, "existing symlink");
        check(!Files.exists(here.resolve("a")) && !Files.exists(out.resolve("first")), "no link traversal");
        Files.delete(out.resolve("nested"));
        rejected(new Action() {
            @Override public void run() throws IOException {
                zip.run(out.toFile(), true, trash, new SafeArchive.Progress() {
                    @Override public void check() throws IOException {
                        if (Files.exists(out.resolve("nested/a"))) throw new InterruptedIOException();
                    }
                    @Override public void update(long bytes, String name) {}
                });
            }
        }, "cancel");
        check(!Files.exists(out.resolve("first")) && !Files.exists(out.resolve("nested")), "rolled back");
        check(Files.exists(source) && trash.list().isEmpty(), "cancel keeps source");
        Path blocked = Files.createDirectory(root.resolve("blocked"));
        Files.writeString(blocked.resolve("trash-index"), "blocked");
        TrashStore unavailable = new TrashStore(root.toFile(), blocked.toFile());
        check(zip.run(out.toFile(), true, unavailable, QUIET) == ZipExtract.Result.TRASH_FAILED,
                "partial success reported");
        check(Files.exists(out.resolve("nested/b")) && Files.exists(source), "trash failure preserves both");
        check(!zip.canTrash(new TrashStore(out.toFile(), root.toFile())), "different volume");
        Path android = Files.createDirectory(here.resolve("Android"));
        rejected(new Action() {
            @Override public void run() throws IOException {
                zip.run(android.toFile(), true, trash, QUIET);
            }
        }, "protected");
        check(!Files.exists(android.resolve("first")), "Android untouched");
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("extract-here");
        try {
            test(root);
            failures(root);
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.delete(path);
            }
        }
        System.out.println("Direct extraction: " + passed + " checks passed.");
    }
}
