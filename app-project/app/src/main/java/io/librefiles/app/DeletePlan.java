package io.librefiles.app;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A read-only summary of the selection shown before a destructive operation. */
final class DeletePlan {
    final List<String> paths;
    final long bytes;
    final long files;
    final long folders;
    private final long signature;

    private DeletePlan(List<String> paths, Counter counter) {
        this.paths = Collections.unmodifiableList(paths);
        bytes = counter.bytes;
        files = counter.files;
        folders = counter.folders;
        signature = counter.signature;
    }

    static DeletePlan inspect(List<String> paths, SafeArchive.Progress progress) throws IOException {
        if (paths.isEmpty()) throw new IOException("Select at least one item.");
        List<String> selection = new ArrayList<>(paths);
        Counter counter = new Counter(progress);
        for (String path : selection) {
            progress.check();
            File file = new File(path);
            FileSafety.forWrite(file);
            FileSafety.tree(file, 0, counter);
        }
        return new DeletePlan(selection, counter);
    }

    void verify(SafeArchive.Progress progress) throws IOException {
        DeletePlan current = inspect(paths, progress);
        if (current.bytes != bytes || current.files != files || current.folders != folders
                || current.signature != signature) {
            throw new IOException("The selection changed. Review it again before deleting.");
        }
    }

    private static final class Counter implements FileSafety.Visitor {
        private final SafeArchive.Progress progress;
        private long bytes;
        private long files;
        private long folders;
        private long signature;

        Counter(SafeArchive.Progress progress) {
            this.progress = progress;
        }

        @Override
        public void visit(File file, boolean directory) throws IOException {
            progress.check();
            long size = directory ? 0 : file.length();
            if (directory) folders++;
            else files++;
            if (size > Long.MAX_VALUE - bytes) throw new IOException("Selection is too large.");
            bytes += size;
            // Compare metadata without retaining every entry or depending on iteration order.
            long marker = 31L * file.getPath().hashCode() + file.lastModified();
            signature += 31L * marker + size;
        }
    }
}
