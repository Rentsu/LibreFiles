package io.librefiles.app;

import java.io.File;
import java.io.IOException;

/** Local paths only. Keep URI strings out of filesystem operations. */
final class FolderPath {
    private FolderPath() {
    }

    static File readableDirectory(String input) {
        if (input == null || !input.startsWith("/") || input.indexOf('\0') >= 0) {
            return null;
        }
        File directory = new File(input);
        return directory.isDirectory() && directory.canRead() ? directory : null;
    }

    static boolean validName(String name) {
        return name != null && !name.trim().isEmpty() && !".".equals(name) && !"..".equals(name)
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0 && name.indexOf('\0') < 0;
    }

    static boolean createChild(String directory, String name, boolean folder) throws IOException {
        if (!validName(name) || !PaneTransfer.isLocal(directory)) {
            throw new IOException("Invalid path");
        }
        File child = new File(directory, name);
        FileSafety.forWrite(child);
        if (FileSafety.sidecar(name)) throw new IOException("Reserved backup extension.");
        return folder ? child.mkdir() : child.createNewFile();
    }
}
