package io.librefiles.app;

import io.librefiles.app.engine.ArchiveEntry;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Single-entry ZIP edits only. No extraction tree, package edits or in-place overwrites. */
final class ZipEdit {
    static boolean supported(File source, SafeArchive archive) {
        if (archive == null || !"ZIP".equals(archive.format) || source.length() > SafeWrite.MAX
                || !source.getName().toLowerCase(Locale.ROOT).endsWith(".zip")) return false;
        long total = 0;
        for (ArchiveEntry entry : archive.rows()) {
            total += entry.size;
            if (total > SafeWrite.MAX || !ordinary(entry.name)) return false;
        }
        return true;
    }

    private static boolean ordinary(String path) {
        String name = ArchiveFolder.safeName(path);
        if (name == null || !(name.equals(path) || (name + "/").equals(path))) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.equals("androidmanifest.xml") || lower.equals("meta-inf")
                || lower.startsWith("meta-inf/") || lower.endsWith(".dex") || lower.endsWith(".apk")
                || lower.endsWith(".rbs") || lower.endsWith(".aab") || lower.endsWith(".jar")) return false;
        for (String part : name.split("/")) {
            if (!FolderPath.validName(part) || "Android".equalsIgnoreCase(part)
                    || ".trash".equalsIgnoreCase(part)) return false;
        }
        return true;
    }

    /** Null old name adds a file. Null new name removes it. A replacement supplies a local file. */
    static File save(File source, File cache, String oldName, String newName, File replacement,
            SafeArchive.Progress progress) throws IOException {
        FileSafety.checked(source);
        SafeWrite.Revision original = SafeWrite.revision(source);
        SafeArchive archive = SafeArchive.list(source, progress);
        if (!supported(source, archive)) throw new IOException("Only ordinary ZIP files up to 8 MiB.");
        if (oldName == null && replacement == null || newName == null && (oldName == null || replacement != null)
                || newName != null && (!ordinary(newName) || newName.endsWith("/"))) {
            throw new IOException("Invalid ZIP change.");
        }
        File target = new File(source.getParentFile(), source.getName() + ".edited.zip");
        FileSafety.forWrite(target);
        if (Files.exists(target.toPath())) throw new IOException("Edited ZIP already exists.");
        SafeWrite.Revision data = null;
        if (replacement != null) {
            FileSafety.checked(replacement);
            if (source.equals(replacement) || !ordinary(replacement.getName())) {
                throw new IOException("Choose an ordinary local file.");
            }
            data = SafeWrite.revision(replacement);
        }
        long total = data == null ? 0 : data.size;
        boolean found = oldName == null;
        Set<String> names = new HashSet<>();
        for (ArchiveEntry entry : archive.rows()) {
            if (entry.name.equals(oldName)) {
                if (entry.isDir) throw new IOException("Select a file, not a directory.");
                found = true;
                if (replacement == null && newName != null) total += entry.size;
            } else {
                total += entry.size;
                names.add(ArchiveFolder.safeName(entry.name));
            }
        }
        if (!found || total > SafeWrite.MAX) throw new IOException("Missing entry or size limit exceeded.");
        if (newName != null) {
            for (String name : names) {
                if (newName.equals(name) || name.startsWith(newName + "/")) {
                    throw new IOException("Entry already exists.");
                }
            }
            for (ArchiveEntry entry : archive.rows()) {
                if (!entry.isDir && newName.startsWith(entry.name + "/")) throw new IOException("Invalid parent.");
            }
        }
        archive.check(progress);
        File temp = File.createTempFile("zip-edit-", ".zip", cache);
        try {
            rewrite(source, temp, oldName, newName, replacement, progress);
            SafeArchive result = SafeArchive.list(temp, progress);
            if (!supported(temp, result)) throw new IOException("Output exceeds limits.");
            result.check(progress);
            original.check();
            if (data != null) data.check();
            SafeWrite.saveAs(target, Files.readAllBytes(temp.toPath()), progress);
            return target;
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }

    private static void rewrite(File source, File temp, String oldName, String newName, File replacement,
            SafeArchive.Progress progress) throws IOException {
        byte[] buffer = new byte[32768];
        try (ZipFile zip = new ZipFile(source);
             FileOutputStream file = new FileOutputStream(temp);
             ZipOutputStream output = new ZipOutputStream(file)) {
            output.setLevel(0);
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                progress.check();
                ZipEntry entry = entries.nextElement();
                boolean selected = entry.getName().equals(oldName);
                if (selected && (newName == null || replacement != null)) continue;
                ZipEntry target = new ZipEntry(selected ? newName : entry.getName());
                if (entry.getTime() > 0) target.setTime(entry.getTime());
                output.putNextEntry(target);
                try (InputStream input = zip.getInputStream(entry)) {
                    copy(input, output, buffer, entry.getSize(), progress);
                }
                output.closeEntry();
            }
            if (replacement != null) {
                output.putNextEntry(new ZipEntry(newName));
                try (InputStream input = new FileInputStream(replacement)) {
                    copy(input, output, buffer, replacement.length(), progress);
                }
                output.closeEntry();
            }
            output.finish();
            file.getFD().sync();
        }
    }

    private static void copy(InputStream input, ZipOutputStream output, byte[] buffer, long expected,
            SafeArchive.Progress progress) throws IOException {
        long size = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            progress.check();
            size += count;
            if (size > expected || size > SafeWrite.MAX) throw new IOException("Entry changed.");
            output.write(buffer, 0, count);
        }
        if (size != expected) throw new IOException("Truncated entry.");
    }
}
