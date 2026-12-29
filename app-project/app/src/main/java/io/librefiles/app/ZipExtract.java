package io.librefiles.app;

import io.librefiles.app.engine.ArchiveEntry;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.Locale;

/** The menu uses a cheap hint; opening and extracting always require a validated ZIP. */
final class ZipExtract {
    enum Result { EXTRACTED, TRASHED, TRASH_FAILED }

    final File source;
    final int entries;
    private final SafeArchive archive;

    private ZipExtract(File source, SafeArchive archive) {
        this.source = source;
        this.archive = archive;
        entries = archive.entries.size();
    }

    static boolean offered(String path) {
        return PaneTransfer.isLocal(path) && path.toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    static ZipExtract inspect(File file, SafeArchive.Progress progress) throws IOException {
        FileSafety.checked(file);
        if (!offered(file.getPath())) throw new IOException("Select a local ZIP file.");
        SafeArchive archive = SafeArchive.list(file, progress);
        if (!"ZIP".equals(archive.format)) throw new IOException("Not a ZIP archive.");
        for (ArchiveEntry item : archive.entries) {
            progress.check();
            if ("AndroidManifest.xml".equalsIgnoreCase(ArchiveFolder.safeName(item.name))) {
                throw new IOException("App packages are read-only. Use Archive tools to inspect.");
            }
        }
        return new ZipExtract(file, archive);
    }

    static boolean available(File parent) {
        if (parent == null) return false;
        try {
            return FileSafety.checked(parent).isDirectory() && parent.canWrite();
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    static boolean validName(String name) {
        if (!FolderPath.validName(name) || FileSafety.sidecar(name) || name.equalsIgnoreCase("Android")
                || name.equalsIgnoreCase(".trash") || !name.equals(name.trim())) return false;
        for (int i = 0; i < name.length(); i++) {
            if (Character.isISOControl(name.charAt(i))) return false;
        }
        return name.getBytes(StandardCharsets.UTF_8).length <= 255;
    }

    /** A relative path follows the selected pane. An absolute path selects its own parent. */
    static File resolve(File base, String path) {
        if (path == null || path.isEmpty() || path.length() > 4096) return null;
        boolean absolute = path.startsWith("/");
        if (!absolute && base == null) return null;
        String value = path.substring(absolute ? 1 : 0);
        if (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        for (String part : value.split("/", -1)) {
            if (!validName(part)) return null;
        }
        return absolute ? new File("/", value) : new File(base, value);
    }

    String suggestedName() {
        String name = source.getName();
        String stem = name.substring(0, name.length() - 4);
        return validName(stem) ? stem : "archive";
    }

    File extract(File parent, String folder, SafeArchive.Progress progress) throws IOException {
        if (parent == null || !validName(folder)) throw new IOException("Choose a valid new folder name.");
        return archive.extractTo(parent, folder, null, progress);
    }

    boolean canTrash(TrashStore trash) {
        if (entries == 0) return false;
        try {
            trash.original(source.getPath());
            FileSafety.forWrite(source);
            return true;
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    private String checksum(SafeArchive.Progress progress) throws IOException {
        archive.unchanged();
        try {
            return FileChecksum.compute(source.toPath(), FileChecksum.Algorithm.SHA256, progress);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException("Cannot verify the original ZIP.", unavailable);
        }
    }

    Result run(File target, boolean direct, TrashStore trash, SafeArchive.Progress progress)
            throws IOException {
        if (target == null) throw new IOException("Choose a destination.");
        FileSafety.checked(source);
        if (entries == 0) throw new IOException("This ZIP is empty.");
        if (trash != null && !canTrash(trash)) throw new IOException("Trash is unavailable for this ZIP.");
        String before = trash == null ? null : checksum(progress);
        if (direct) {
            archive.extractHere(target, progress);
        } else {
            extract(target.getParentFile(), target.getName(), progress);
        }
        if (trash == null) return Result.EXTRACTED;
        // Extraction is complete. An unsuccessful optional move must not undo the output.
        try {
            if (!before.equals(checksum(progress))) return Result.TRASH_FAILED;
            archive.unchanged();
            trash.stage(Collections.singletonList(source.getPath()), progress);
            return Result.TRASHED;
        } catch (IOException | SecurityException failed) {
            return Result.TRASH_FAILED;
        }
    }
}
