package io.librefiles.app;

import io.librefiles.app.engine.FileEntry;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public final class PlayTests {
    private static int checks;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    private static FileEntry entry(Path file) throws IOException {
        return new FileEntry(file.getFileName().toString(), file.toString(), Files.isDirectory(file),
                Files.size(file), Files.getLastModifiedTime(file).toMillis(), false,
                Files.isSymbolicLink(file), 0);
    }

    private static void comparison(Path base) throws Exception {
        Path a = Files.createDirectory(base.resolve("A"));
        Path b = Files.createDirectory(base.resolve("B"));
        byte[] bytes = new byte[65543];
        Path first = Files.write(a.resolve("log.txt"), bytes);
        Path second = Files.write(b.resolve("log.txt"), bytes);
        FileTime now = FileTime.fromMillis(1500000000000L);
        Files.setLastModifiedTime(first, now);
        Files.setLastModifiedTime(second, FileTime.fromMillis(now.toMillis() + 1000));
        FileEntry left = entry(first);
        FileEntry right = entry(second);
        FileEntry onlyLeft = entry(Files.write(a.resolve("report"), bytes));
        FileEntry onlyRight = entry(Files.write(b.resolve("Report"), bytes));
        FileEntry directory = entry(Files.createDirectory(b.resolve("folder")));
        FileEntry backup = entry(Files.write(a.resolve("report.rbs"), bytes));
        FileEntry link = entry(Files.createSymbolicLink(a.resolve("link"), first));
        Map<String, FolderComparison.State> result = FolderComparison.compare(
                List.of(left, onlyLeft, backup, link), List.of(right, onlyRight, directory),
                SafeArchive.QUIET);
        check(result.get(left.path) == FolderComparison.State.SAME, "byte equality");
        check(result.get(right.path) == FolderComparison.State.SAME, "different times, same content");
        check(result.get(onlyLeft.path) == FolderComparison.State.ONLY_HERE, "only left");
        check(result.get(onlyRight.path) == FolderComparison.State.ONLY_HERE, "case-sensitive names");
        check(!result.containsKey(directory.path), "no directory comparison");
        check(!result.containsKey(backup.path), "skip snapshots");
        check(!result.containsKey(link.path), "skip symlinks");
        bytes[bytes.length - 1] = 1;
        Files.write(second, bytes);
        Files.setLastModifiedTime(second, now);
        result = FolderComparison.compare(List.of(left), List.of(entry(second)), SafeArchive.QUIET);
        check(result.get(left.path) == FolderComparison.State.DIFFERENT, "different final byte");
        Files.setLastModifiedTime(second, FileTime.fromMillis(now.toMillis() + 5000));
        right = entry(second);
        result = FolderComparison.compare(List.of(left), List.of(right), SafeArchive.QUIET);
        check(result.get(left.path) == FolderComparison.State.OLDER, "older");
        check(result.get(right.path) == FolderComparison.State.NEWER, "newer");
        Files.delete(second);
        result = FolderComparison.compare(List.of(left), List.of(right), SafeArchive.QUIET);
        check(result.get(left.path) == FolderComparison.State.UNAVAILABLE, "missing");
        check(result.get(right.path) == FolderComparison.State.UNAVAILABLE, "missing peer");
        check(FolderComparison.compare(List.of(), List.of(), SafeArchive.QUIET).isEmpty(), "empty");
    }

    private static void checksums(Path base) throws Exception {
        Path file = Files.writeString(base.resolve("text.txt"), "abc");
        String[] expected = {"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a"
                        + "2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f",
                "352441c2", "900150983cd24fb0d6963f7d28e17f72",
                "a9993e364706816aba3e25717850c26c9cd0d89d"};
        for (FileChecksum.Algorithm algorithm : FileChecksum.Algorithm.values()) {
            String hash = FileChecksum.compute(file, algorithm, SafeArchive.QUIET);
            check(hash.equals(expected[algorithm.ordinal()]), algorithm.name);
            check(algorithm.accepts(hash.toUpperCase(java.util.Locale.ROOT)), "uppercase input");
            check(!algorithm.accepts(hash + "0"), "invalid length");
            check(!algorithm.accepts("g" + hash.substring(1)), "not hexadecimal");
        }
        Files.write(file, new byte[0]);
        check(FileChecksum.compute(file, FileChecksum.Algorithm.CRC32, SafeArchive.QUIET)
                .equals("00000000"), "empty CRC");
        SafeArchive.Progress stop = new SafeArchive.Progress() {
            @Override public void check() throws IOException { throw new InterruptedIOException(); }
            @Override public void update(long bytes, String name) {}
        };
        try {
            FileChecksum.compute(file, FileChecksum.Algorithm.SHA256, stop);
            throw new AssertionError("Expected cancellation");
        } catch (InterruptedIOException expectedStop) {
            check(true, "cancelled checksum");
        }
        try {
            FolderComparison.compare(List.of(entry(file)), List.of(), stop);
            throw new AssertionError("Expected cancellation");
        } catch (InterruptedIOException expectedStop) {
            check(true, "cancelled comparison");
        }
    }

    private static void offsets() {
        check(HexPage.parseOffset("256") == 256, "decimal");
        check(HexPage.parseOffset(" 0x100 ") == 256, "hex");
        check(HexPage.parseOffset("0XFF") == 255, "upper hex");
        check(HexPage.parseOffset("0x100000000") == 4294967296L, "long offset");
        for (String bad : new String[]{"", "-1", "0x", "0xG1", "0x8000000000000000"}) {
            try {
                HexPage.parseOffset(bad);
                throw new AssertionError("Invalid offset accepted");
            } catch (NumberFormatException expected) {
                check(true, "invalid offset");
            }
        }
    }

    private static void guards() throws IOException {
        FileSafety.checkDocumentWrite("primary:Documents", "primary:Documents/Test", "notes.md");
        check(true, "regular document");
        String[][] cases = {{"primary:Android/data", "primary:Documents", "test"},
                {"primary:Documents", "primary:Android/obb", "test"},
                {"primary:", "primary:", "android"}, {"primary:", "primary:", "test.rbs"},
                {"primary:Docs", "primary:Docs", "../file"}, {"primary:Docs", "primary:Docs/..", "test"}};
        for (String[] test : cases) {
            try {
                FileSafety.checkDocumentWrite(test[0], test[1], test[2]);
                throw new AssertionError("Unsafe document permitted");
            } catch (IOException expected) {
                check(true, "unsafe document blocked");
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory("librefiles-test");
        try {
            comparison(base);
            checksums(base);
            guards();
            offsets();
        } finally {
            try (var paths = Files.walk(base)) {
                for (Path file : paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) {
                    Files.delete(file);
                }
            }
        }
        System.out.println("Play: " + checks + " checks passed.");
    }
}
