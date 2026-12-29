package io.librefiles.app;

import io.librefiles.app.engine.ArchiveEntry;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Arrays;
import java.util.Comparator;

/** Export UTF-8 paths or an indented tree into a new, non-overwriting file. */
final class ListingExport {
    private final boolean tree;
    private final boolean hidden;
    private final SafeArchive.Progress progress;
    private final File temp;
    private int count;

    private ListingExport(File temp, boolean tree, boolean hidden, SafeArchive.Progress progress) {
        this.temp = temp;
        this.tree = tree;
        this.hidden = hidden;
        this.progress = progress;
    }

    static File save(String location, String name, boolean tree, boolean hidden,
            SafeArchive.Progress progress) throws IOException {
        boolean archive = ArchiveFolder.isLocation(location);
        File source = FileSafety.checked(new File(archive ? ArchiveFolder.filePath(location) : location));
        File parent = archive ? source.getParentFile() : source;
        if (!FolderPath.validName(name) || !name.toLowerCase(java.util.Locale.ROOT).endsWith(".txt")) {
            throw new IOException("Choose a new .txt filename.");
        }
        File output = new File(parent, name);
        FileSafety.forWrite(output);
        if (Files.exists(output.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Already exists. Choose a different filename.");
        }
        File temporary = File.createTempFile(".lf-list-", ".tmp", parent);
        try {
            ListingExport export = new ListingExport(temporary, tree, hidden, progress);
            try (FileOutputStream stream = new FileOutputStream(temporary);
                    BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(stream,
                            StandardCharsets.UTF_8))) {
                if (archive) export.archive(source, ArchiveFolder.inside(location), writer);
                else export.folder(source, "", 0, writer);
                writer.flush();
                stream.getFD().sync();
            }
            progress.check();
            Files.move(temporary.toPath(), output.toPath());
            return output;
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    private void write(String relative, boolean directory, BufferedWriter writer) throws IOException {
        progress.check();
        if (++count > 100000) throw new IOException("Listing too large. Choose a smaller folder.");
        String[] components = relative.split("/");
        if (tree) {
            for (int i = 1; i < components.length; i++) writer.write("  ");
        }
        String text = tree ? components[components.length - 1] : relative;
        writer.write(text.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r"));
        if (directory) writer.write('/');
        writer.newLine();
    }

    private void folder(File parent, String prefix, int depth, BufferedWriter writer) throws IOException {
        if (depth > 64) throw new IOException("Folder nesting limit reached.");
        File[] files = parent.listFiles();
        if (files == null) throw new IOException("A folder could not be read.");
        Arrays.sort(files, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File file : files) {
            String name = file.getName();
            if (file.equals(temp) || (!hidden && name.startsWith(".")) || FileSafety.sidecar(name)
                    || ".trash".equalsIgnoreCase(name) || "Android".equalsIgnoreCase(name)
                    || Files.isSymbolicLink(file.toPath())) continue;
            String relative = prefix + name;
            boolean directory = file.isDirectory();
            write(relative, directory, writer);
            if (directory) folder(file, relative + "/", depth + 1, writer);
        }
    }

    private void archive(File file, String directory, BufferedWriter writer) throws IOException {
        String prefix = directory.isEmpty() ? "" : directory + "/";
        SafeArchive source = SafeArchive.list(file, progress);
        if ("APK".equals(source.format)) throw new IOException("APK listings are read-only.");
        for (ArchiveEntry entry : source.entries) {
            String label = ArchiveFolder.safeName(entry.name);
            if (label == null || !label.startsWith(prefix) || label.equals(directory)) continue;
            String relative = label.substring(prefix.length());
            if (!hidden && (relative.startsWith(".") || relative.contains("/."))) continue;
            write(relative, entry.isDir, writer);
        }
    }
}
