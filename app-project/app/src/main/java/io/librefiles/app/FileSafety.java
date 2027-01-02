package io.librefiles.app;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Reject ambiguous paths and unsafe trees before handing them to the existing native engine. */
final class FileSafety {
    static boolean inTrash(String path) {
        for (String part : path.split("/")) {
            if (".trash".equalsIgnoreCase(part)) return true;
        }
        return false;
    }

    static boolean sidecar(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".rbs");
    }

    static void checkDocumentWrite(String treeId, String docId, String name) throws IOException {
        if (!FolderPath.validName(name) || sidecar(name)) {
            throw new IOException("Invalid or reserved name.");
        }
        for (String id : new String[] {treeId, docId, name}) {
            for (String part : id.split("[/:]")) {
                if (".trash".equalsIgnoreCase(part)) throw new IOException("Reserved trash directory.");
                if ("Android".equalsIgnoreCase(part) || "..".equals(part)) {
                    throw new IOException("Changes in /Android are blocked.");
                }
            }
        }
    }

    static File checked(File file) throws IOException {
        if (!file.isAbsolute() || !file.equals(file.getCanonicalFile())) {
            throw new IOException("Unsafe path or symbolic link.");
        }
        if (inTrash(file.getPath())) throw new IOException("Use the Recycle Bin for these files.");
        Path path = file.toPath();
        for (Path part : path) {
            if ("Android".equalsIgnoreCase(part.toString())) {
                throw new IOException("Changes in /Android are blocked.");
            }
        }
        if (Files.isSymbolicLink(path)) {
            throw new IOException("Symbolic links are not supported.");
        }
        return file;
    }

    static void forWrite(File file) throws IOException {
        checked(file);
        File parent = file.getParentFile();
        if (parent == null || !parent.isDirectory() || !parent.canWrite()
                || (file.exists() && !file.canWrite())) {
            throw new IOException("Read-only location or permission denied.");
        }
    }

    interface Visitor {
        void visit(File file, boolean directory) throws IOException;
    }

    static void tree(File file, int depth) throws IOException {
        tree(file, depth, null);
    }

    static void tree(File file, int depth, Visitor visitor) throws IOException {
        checked(file);
        if (depth > 64 || sidecar(file.getName())) {
            throw new IOException("Folder contains a backup or exceeds the safe depth. Select individual files.");
        }
        if (file.isDirectory()) {
            if (visitor != null) visitor.visit(file, true);
            File[] children = file.listFiles();
            if (children == null) {
                throw new IOException("Cannot read folder. Check permissions.");
            }
            for (File child : children) {
                tree(child, depth + 1, visitor);
            }
        } else if (!file.isFile()) {
            throw new IOException("File not found or unsupported file type.");
        } else if (visitor != null) {
            visitor.visit(file, false);
        }
    }

    static void trees(Iterable<String> paths) throws IOException {
        for (String path : paths) {
            tree(new File(path), 0);
        }
    }

    private FileSafety() {
    }
}
