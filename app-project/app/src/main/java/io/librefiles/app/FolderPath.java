package io.librefiles.app;

import java.io.File;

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
}
