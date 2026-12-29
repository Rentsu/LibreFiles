package io.librefiles.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class TransferTest {
    private static int checks;

    private static void expect(boolean result, String description) {
        if (!result) throw new AssertionError(description);
        checks++;
    }

    private static void route(PaneTransfer.Status expected, Path dest, String... paths) {
        PaneTransfer.Status value = PaneTransfer.validate(Arrays.asList(paths), dest.toString());
        expect(value == expected, "Route expected: " + expected + " actual " + value);
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("lf-test");
        try {
            Path a = Files.createDirectory(root.resolve("A Files"));
            Path b = Files.createDirectory(root.resolve("B files"));
            Path nested = Files.createDirectory(a.resolve("child"));
            Path twin = Files.createDirectory(root.resolve("A Files Other"));
            Path source = Files.write(a.resolve("example.txt"), "untouched".getBytes(StandardCharsets.UTF_8));
            Path other = Files.write(b.resolve("examples.txt"), "second".getBytes(StandardCharsets.UTF_8));
            Path duplicate = Files.write(b.resolve("example.txt"), "old".getBytes(StandardCharsets.UTF_8));
            Path alias = Files.createSymbolicLink(root.resolve("alias"), a);
            expect("A → B".equals(PaneTransfer.direction(true)), "A to B");
            expect("B → A".equals(PaneTransfer.direction(false)), "B to A");
            route(PaneTransfer.Status.READY, b, source.toString());
            route(PaneTransfer.Status.READY, a, other.toString());
            route(PaneTransfer.Status.READY, b, source.toString(), nested.toString());
            route(PaneTransfer.Status.READY, twin, a.toString());
            route(PaneTransfer.Status.READY, b, a.toString());
            route(PaneTransfer.Status.SAME_FOLDER, a, source.toString());
            route(PaneTransfer.Status.SAME_FOLDER, alias, source.toString());
            route(PaneTransfer.Status.SAME_FOLDER, b, other.toString());
            route(PaneTransfer.Status.SAME_FOLDER, a.resolve("child/.."), source.toString());
            route(PaneTransfer.Status.INSIDE_SOURCE, a, a.toString());
            route(PaneTransfer.Status.INSIDE_SOURCE, nested, a.toString());
            route(PaneTransfer.Status.INSIDE_SOURCE, alias.resolve("child"), a.toString());
            route(PaneTransfer.Status.INSIDE_SOURCE, nested, other.toString(), a.toString());
            route(PaneTransfer.Status.UNSUPPORTED, b, "saf://tree/document");
            route(PaneTransfer.Status.UNSUPPORTED, b, "relative");
            route(PaneTransfer.Status.UNSUPPORTED, b, "root://");
            route(PaneTransfer.Status.UNSUPPORTED, b, "/tmp/\0bad");
            route(PaneTransfer.Status.UNSUPPORTED, b);
            route(PaneTransfer.Status.UNAVAILABLE, b, root.resolve("missing").toString());
            route(PaneTransfer.Status.UNAVAILABLE, root.resolve("missing"), source.toString());
            route(PaneTransfer.Status.UNAVAILABLE, other, source.toString());
            List<String> selected = Collections.singletonList(source.toString());
            for (String target : Arrays.asList("root://", "saf://a", "relative", null)) {
                expect(PaneTransfer.validate(selected, target) == PaneTransfer.Status.UNSUPPORTED, "Virtual target");
            }
            expect("old".equals(Files.readString(duplicate)), "Conflict left to existing resolver");
            expect("untouched".equals(Files.readString(source)), "Source left intact");
            for (String invalid : Arrays.asList("", "  ", ".", "..", "../escape", "a/b", "a\\b", "x\0y", null)) {
                expect(!FolderPath.validName(invalid), "Invalid name");
            }
            expect(FolderPath.createChild(b.toString(), "new file.txt", false), "Create empty file");
            expect(Files.size(b.resolve("new file.txt")) == 0, "File was empty");
            expect(!FolderPath.createChild(b.toString(), "example.txt", false), "No overwrite");
            expect("old".equals(Files.readString(duplicate)), "Existing file preserved");
            expect(FolderPath.createChild(b.toString(), "new folder", true), "Create folder");
            expect(!FolderPath.createChild(b.toString(), "new folder", true), "No duplicate folder");
            expect(Files.isDirectory(b.resolve("new folder")), "Directory exists");
            expect(PaneTransfer.createLink(source.toString(), b.toString()) == PaneTransfer.LinkStatus.CONFLICT,
                    "No overwrite when a regular file exists");
            expect("old".equals(Files.readString(duplicate)), "Conflict preserved destination");
            expect(PaneTransfer.createLink(source.toString(), twin.toString()) == PaneTransfer.LinkStatus.CREATED,
                    "Created link to a file");
            Path link = twin.resolve(source.getFileName());
            expect(Files.isSymbolicLink(link) && Files.isSameFile(link, source), "Link resolves to the source");
            expect(PaneTransfer.createLink(source.toString(), twin.toString()) == PaneTransfer.LinkStatus.CONFLICT,
                    "No overwrite when a link exists");
            expect(PaneTransfer.createLink(a.toString(), b.toString()) == PaneTransfer.LinkStatus.CREATED,
                    "Created link to a folder");
            expect(Files.isSymbolicLink(b.resolve(a.getFileName())), "Folder is a link, not a copy");
            expect(PaneTransfer.createLink(a.toString(), nested.toString()) == PaneTransfer.LinkStatus.UNAVAILABLE,
                    "Prevent recursive folder links");
            expect(PaneTransfer.createLink(source.toString(), a.toString()) == PaneTransfer.LinkStatus.UNAVAILABLE,
                    "No link to the same folder");
            expect(PaneTransfer.createLink("saf://a", b.toString()) == PaneTransfer.LinkStatus.UNAVAILABLE,
                    "Reject non-local sources");
            expect(PaneTransfer.createLink(source.toString(), "root://") == PaneTransfer.LinkStatus.UNAVAILABLE,
                    "Reject virtual destinations");
            System.out.println(checks + " transfer, file creation and link checks passed.");
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path p : paths.sorted(java.util.Comparator.reverseOrder()).toArray(Path[]::new)) {
                    Files.delete(p);
                }
            }
        }
    }
}
