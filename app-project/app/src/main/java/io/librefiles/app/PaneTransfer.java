package io.librefiles.app;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.util.Collection;
import java.util.Collections;

/** Shared preflight for direct transfers and clipboard paste. No URI is sent to JNI. */
final class PaneTransfer {
    enum Status {
        READY, UNSUPPORTED, UNAVAILABLE, SAME_FOLDER, INSIDE_SOURCE
    }

    enum LinkStatus {
        CREATED, CONFLICT, UNAVAILABLE
    }

    private PaneTransfer() {
    }

    static String direction(boolean fromA) {
        return fromA ? "A → B" : "B → A";
    }

    static boolean isLocal(String path) {
        return path != null && path.startsWith("/") && path.indexOf('\0') < 0;
    }

    static LinkStatus createLink(String path, String directory) {
        if (validate(Collections.singletonList(path), directory) != Status.READY) {
            return LinkStatus.UNAVAILABLE;
        }
        File source = new File(path);
        File link = new File(directory, source.getName());
        try {
            Files.createSymbolicLink(link.toPath(), source.toPath());
            return LinkStatus.CREATED;
        } catch (FileAlreadyExistsException e) {
            return LinkStatus.CONFLICT;
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            return LinkStatus.UNAVAILABLE;
        }
    }

    static Status validate(Collection<String> paths, String directory) {
        if (!isLocal(directory) || paths == null || paths.isEmpty()) {
            return Status.UNSUPPORTED;
        }
        try {
            File target = new File(directory).getCanonicalFile();
            if (!target.isDirectory() || !target.canWrite()) {
                return Status.UNAVAILABLE;
            }
            for (String path : paths) {
                if (!isLocal(path)) {
                    return Status.UNSUPPORTED;
                }
                File source = new File(path);
                if (!source.exists() || !source.canRead()) {
                    return Status.UNAVAILABLE;
                }
                File parent = source.getParentFile();
                if (parent == null || target.equals(parent.getCanonicalFile())) {
                    return Status.SAME_FOLDER;
                }
                if (source.isDirectory() && target.toPath().startsWith(source.getCanonicalFile().toPath())) {
                    return Status.INSIDE_SOURCE;
                }
            }
            return Status.READY;
        } catch (IOException | SecurityException e) {
            return Status.UNAVAILABLE;
        }
    }
}
