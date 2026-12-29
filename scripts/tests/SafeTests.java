package io.librefiles.app;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

public final class SafeTests {
    private static int count;
    private static Path root;
    private static Path fixtures;

    private static void check(boolean ok) {
        count++;
        if (!ok) throw new AssertionError("test " + count);
    }

    private interface Op {
        void run() throws IOException;
    }

    private static void fails(Op op) {
        try {
            op.run();
            throw new AssertionError("Expected rejection " + count);
        } catch (IOException expected) {
            count++;
        }
    }

    private static void signature(String label, int... values) {
        byte[] data = new byte[values.length];
        for (int i = 0; i < data.length; i++) data[i] = (byte) values[i];
        check(FileFormat.detect("report.txt", "text/plain", data, false, false).label.equals(label));
    }

    private static void text(String name, String encoding, String ending) throws IOException {
        byte[] raw = Files.readAllBytes(fixtures.resolve(name));
        File file = Files.write(root.resolve(name), raw).toFile();
        TextDocument doc = TextDocument.load(file, null);
        check(doc.encoding.equals(encoding));
        check(doc.ending.equals(ending));
        check(Arrays.equals(raw, doc.encode(doc.text)));
        SafeWrite.Commit saved = SafeWrite.save(doc.revision, doc.encode(doc.text + "\nHello"), OK);
        check(saved.backup.isFile());
        SafeWrite.Snapshot backup = SafeWrite.verify(saved.backup);
        check(backup.target.equals(file) && Arrays.equals(backup.hash, SafeWrite.hash(raw)));
        byte[] current = Files.readAllBytes(file.toPath());
        check(!Arrays.equals(raw, current));
        SafeWrite.Commit restored = SafeWrite.restore(backup, saved.revision, OK);
        check(Arrays.equals(raw, Files.readAllBytes(file.toPath())));
        check(Arrays.equals(SafeWrite.verify(restored.backup).hash, SafeWrite.hash(current)));
        fails(new Op() {
            public void run() throws IOException {
                SafeWrite.save(saved.revision, raw, OK);
            }
        });
        check(Arrays.equals(raw, Files.readAllBytes(file.toPath())));
    }

    private static final SafeWrite.Cancel OK = new SafeWrite.Cancel() {
        public void check() {}
    };

    private static final SafeArchive.Progress PROGRESS = new SafeArchive.Progress() {
        public void check() {}
        public void update(long n, String name) {}
    };

    private static void archiveTests() throws IOException {
        File source = Files.copy(fixtures.resolve("normal.zip"), root.resolve("test.apk")).toFile();
        SafeArchive archive = SafeArchive.list(source, PROGRESS);
        check(archive.format.equals("APK") && archive.entries.size() == 3);
        archive.check(PROGRESS);
        check(archive.preview("docs/notes.txt", PROGRESS).length > 0);
        check(archive.preview("images/test.png", PROGRESS)[0] == -119);
        File extracted = archive.extract(root.toFile(),
                java.util.Collections.singleton("docs/notes.txt"), PROGRESS);
        check(new File(extracted, "docs/notes.txt").isFile());
        check(!new File(extracted, "images").exists());
        fails(new Op() {
            public void run() throws IOException {
                archive.extract(root.toFile(), null, PROGRESS);
            }
        });
        File dir = Files.createDirectory(root.resolve("all")).toFile();
        check(new File(archive.extract(dir, null, PROGRESS), "empty").isDirectory());
        for (String name : new String[]{"ratio-limit.zip", "truncated.zip", "unsafe-names.zip",
                "symlink.zip", "protected.zip", "backslash.zip", "snapshot.zip", "escape.zip",
                "broken.tar", "bad.gz"}) {
            Path input = Files.exists(fixtures.resolve(name)) ? fixtures.resolve(name)
                    : new File("fixtures", name).toPath();
            fails(new Op() {
                public void run() throws IOException {
                    SafeArchive.list(input.toFile(), PROGRESS);
                }
            });
        }
        for (String name : new String[]{"normal.tar", "normal.tar.gz", "plain.gz"}) {
            SafeArchive a = SafeArchive.list(new File("fixtures", name), PROGRESS);
            check(a.entries.size() == 1);
            String item = a.entries.get(0).name;
            check(Arrays.equals("hello".getBytes(), a.preview(item, PROGRESS)));
            check(new File(a.extract(dir, null, PROGRESS), item).length() == 5);
        }
        SafeArchive large = SafeArchive.list(new File("fixtures/big.zip"), PROGRESS);
        fails(new Op() {
            public void run() throws IOException {
                large.extract(dir, null, new SafeArchive.Progress() {
                    boolean stop;
                    public void check() throws IOException {
                        if (stop) throw new IOException("Cancelled");
                    }
                    public void update(long n, String name) { stop = true; }
                });
            }
        });
        check(!new File(dir, "big.zip_x").exists());
        fails(new Op() {
            public void run() throws IOException {
                archive.extract(new File(dir, "Android"), null, PROGRESS);
            }
        });
    }

    public static void main(String[] args) throws Exception {
        fixtures = new File("fixtures").toPath();
        root = Files.createTempDirectory("librefiles-").toRealPath();
        try {
            signature("ELF", 127, 69, 76, 70);
            signature("DEX", 100, 101, 120, 10);
            signature("ZIP", 80, 75, 3, 4);
            signature("ZIP", 80, 75, 5, 6);
            signature("GZ", 31, 139);
            signature("PNG", 137, 80, 78, 71, 13, 10, 26, 10);
            signature("JPEG", 255, 216, 255);
            signature("BIN", 0, 0, 65, 66);
            signature("RBS", 82, 66, 83, 49);
            check(FileFormat.detect("a.apk", "application/octet-stream", new byte[]{80,75,3,4},
                    false, false).viewer == FileFormat.Viewer.ARCHIVE);
            check(FileFormat.detect("fake.apk", null, "plain text".getBytes(), false, false)
                    .viewer == FileFormat.Viewer.EDITOR);
            check(FileFormat.detect("file.bin", null, new byte[0], false, false).readOnly);
            check(FileFormat.inspect(fixtures.resolve("invalid-utf8.txt").toFile(), null).encoding == null);
            text("utf8-crlf.txt", "UTF-8", "CRLF");
            text("utf16le-crlf.txt", "UTF-16LE", "CRLF");
            text("utf16be-lf.txt", "UTF-16BE", "LF");
            File file = Files.write(root.resolve("one.txt"), new byte[]{1, 2, 3}).toFile();
            SafeWrite.Revision original = SafeWrite.revision(file);
            fails(new Op() {
                public void run() throws IOException {
                    SafeWrite.save(original, new byte[]{5}, new SafeWrite.Cancel() {
                        int step;
                        public void check() throws IOException {
                            if (++step == 3) throw new IOException("Cancelled");
                        }
                    });
                }
            });
            check(Arrays.equals(Files.readAllBytes(file.toPath()), new byte[]{1, 2, 3}));
            fails(new Op() {
                public void run() throws IOException {
                    SafeWrite.saveAs(file, new byte[]{5}, OK);
                }
            });
            File copy = root.resolve("two.txt").toFile();
            SafeWrite.saveAs(copy, new byte[]{5}, OK);
            check(copy.length() == 1 && file.length() == 3);
            Files.write(file.toPath(), new byte[]{5, 6, 7});
            file.setLastModified(original.modified);
            fails(new Op() {
                public void run() throws IOException {
                    SafeWrite.save(original, new byte[0], OK);
                }
            });
            SafeWrite.Commit success = SafeWrite.save(SafeWrite.revision(file), new byte[]{9}, OK);
            SafeWrite.Snapshot backup = SafeWrite.verify(success.backup);
            byte[] buf = Files.readAllBytes(backup.file.toPath());
            for (int i : new int[]{0, 4, 12, 60, 92, buf.length - 1, -1}) {
                byte[] damaged = buf.clone();
                if (i < 0) damaged = Arrays.copyOf(damaged, damaged.length - 1);
                else damaged[i] ^= 1;
                Files.write(backup.file.toPath(), damaged);
                fails(new Op() {
                    public void run() throws IOException {
                        SafeWrite.restore(backup, success.revision, OK);
                    }
                });
                check(Arrays.equals(Files.readAllBytes(file.toPath()), new byte[]{9}));
            }
            fails(new Op() {
                public void run() throws IOException {
                    FileSafety.checked(new File("/storage/emulated/0/Android/data"));
                }
            });
            fails(new Op() {
                public void run() throws IOException {
                    FileSafety.tree(root.toFile(), 0);
                }
            });
            check(FileSafety.sidecar("a.RBS"));
            File huge = root.resolve("huge.bin").toFile();
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(huge, "rw")) {
                raf.setLength(5L * 1024 * 1024 * 1024 + 3);
                raf.seek(raf.length() - 3);
                raf.write(new byte[]{65, 0, -1});
            }
            HexPage first = HexPage.read(huge, 0);
            check(first.data.length == 16384 && first.rows() == 1024);
            HexPage last = HexPage.read(huge, huge.length() - 1);
            check(last.start == (5L << 30) && last.rows() == 1 && last.data.length == 3);
            check(last.row(0).contains("140000000") && last.row(0).contains("41 00 FF") && last.row(0).endsWith("A.."));
            fails(new Op() {
                public void run() throws IOException {
                    HexPage.read(huge, huge.length());
                }
            });
            check(HexPage.read(fixtures.resolve("empty.bin").toFile(), 0).rows() == 0);
            check(TextDocument.preview(fixtures.resolve("utf16le-crlf.txt").toFile(), "UTF-16LE").contains("\r\n"));
            Path denied = Files.write(root.resolve("blocked.txt"), new byte[]{97});
            SafeWrite.Revision before = SafeWrite.revision(denied.toFile());
            java.util.Set<java.nio.file.attribute.PosixFilePermission> perms =
                    Files.getPosixFilePermissions(denied);
            Files.setPosixFilePermissions(denied, java.util.Collections.emptySet());
            try {
                fails(new Op() {
                    public void run() throws IOException {
                        FileFormat.inspect(denied.toFile(), "text/plain");
                    }
                });
                fails(new Op() {
                    public void run() throws IOException {
                        SafeWrite.save(before, new byte[]{98}, OK);
                    }
                });
            } finally {
                Files.setPosixFilePermissions(denied, perms);
            }
            check(Files.readAllBytes(denied)[0] == 97);
            Path link = Files.createSymbolicLink(root.resolve("link.txt"), denied);
            fails(new Op() {
                public void run() throws IOException {
                    SafeWrite.save(SafeWrite.revision(link.toFile()), new byte[]{99}, OK);
                }
            });
            check(Files.readAllBytes(denied)[0] == 97);
            check(FileFormat.inspect(link.toFile(), "text/plain").readOnly);
            Path empty = Files.createFile(root.resolve("zero.txt"));
            TextDocument blank = TextDocument.load(empty.toFile(), null);
            check(blank.text.isEmpty());
            check(SafeWrite.verify(SafeWrite.save(blank.revision, new byte[]{98}, OK).backup).size == 0);
            File mixed = Files.write(root.resolve("mixed.txt"), "a\r\nb\n".getBytes()).toFile();
            TextDocument mixedDoc = TextDocument.load(mixed, null);
            check(mixedDoc.ending.equals("Mixed"));
            fails(new Op() {
                public void run() throws IOException {
                    mixedDoc.encode("a");
                }
            });
            archiveTests();
            System.out.println(count + " safety checks passed.");
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(new java.util.function.Consumer<Path>() {
                    public void accept(Path p) { p.toFile().delete(); }
                });
            }
        }
    }
}
