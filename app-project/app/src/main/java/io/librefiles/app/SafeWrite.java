package io.librefiles.app;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** RBS1: little-endian, with separate SHA-256 checks for the metadata and payload. */
final class SafeWrite {
    static final int MAX = 8 * 1024 * 1024;
    private static final int HEADER = 92;
    private static final int MAGIC = 0x31534252;
    private static final int MAX_PATH = 4096;
    private static final String CORRUPT = "Invalid or incomplete RBS backup. Nothing was restored.";
    private static final String CHANGED = "File changed on disk. Reopen it before saving.";

    static final class Revision {
        final File file;
        final byte[] hash;
        final long modified;
        final long size;

        Revision(File file, byte[] hash, long modified, long size) {
            this.file = file;
            this.hash = hash;
            this.modified = modified;
            this.size = size;
        }

        void check() throws IOException {
            FileSafety.forWrite(file);
            if (!file.isFile() || file.length() != size || file.lastModified() != modified
                    || !MessageDigest.isEqual(hash, hashFile(file))) {
                throw new IOException(CHANGED);
            }
        }
    }

    static final class Commit {
        final Revision revision;
        final File backup;

        Commit(Revision revision, File backup) {
            this.revision = revision;
            this.backup = backup;
        }
    }

    static final class Snapshot {
        final File file;
        final File target;
        final long time;
        final byte[] hash;
        final long size;

        Snapshot(File file, File target, long time, byte[] hash, long size) {
            this.file = file;
            this.target = target;
            this.time = time;
            this.hash = hash;
            this.size = size;
        }
    }

    interface Cancel {
        void check() throws IOException;
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] hash(byte[] data) {
        return digest().digest(data);
    }

    private static byte[] hashFile(File file) throws IOException {
        MessageDigest sum = digest();
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[65536];
            int n;
            long count = 0;
            while ((n = in.read(data)) != -1) {
                count += n;
                if (count > MAX) throw new IOException("File exceeds the edit limit.");
                sum.update(data, 0, n);
            }
        }
        return sum.digest();
    }

    static Revision revision(File file) throws IOException {
        long size = file.length();
        long time = file.lastModified();
        if (!file.isFile() || size > MAX || FileSafety.sidecar(file.getName())) {
            throw new IOException("Cannot edit this file.");
        }
        return new Revision(file, hashFile(file), time, size);
    }

    private static byte[] metadataHash(byte[] header, byte[] path) {
        MessageDigest sum = digest();
        sum.update(header, 0, 60);
        return sum.digest(path);
    }

    private static byte[] header(Revision original, byte[] path) {
        ByteBuffer b = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(MAGIC).putInt(1).putInt(path.length).putLong(System.currentTimeMillis());
        b.putLong(original.size).put(original.hash).put(metadataHash(b.array(), path));
        return b.array();
    }

    static Snapshot verify(File backup) throws IOException {
        FileSafety.checked(backup);
        try (DataInputStream in = new DataInputStream(new FileInputStream(backup))) {
            byte[] header = new byte[HEADER];
            in.readFully(header);
            ByteBuffer b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
            if (b.getInt() != MAGIC || b.getInt() != 1) throw new IOException(CORRUPT);
            int n = b.getInt();
            long time = b.getLong();
            long size = b.getLong();
            if (n < 1 || n > MAX_PATH || time < 0 || size < 0 || size > MAX
                    || backup.length() != HEADER + n + size) {
                throw new IOException(CORRUPT);
            }
            byte[] payloadHash = new byte[32];
            byte[] metaHash = new byte[32];
            b.get(payloadHash).get(metaHash);
            byte[] path = new byte[n];
            in.readFully(path);
            if (!MessageDigest.isEqual(metaHash, metadataHash(header, path))) {
                throw new IOException(CORRUPT);
            }
            File target = new File(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(path)).toString());
            if (!target.isAbsolute() || !backup.getParentFile().equals(target.getParentFile())
                    || FileSafety.sidecar(target.getName()) || target.equals(backup)) {
                throw new IOException("The backup does not belong to this folder.");
            }
            MessageDigest payload = digest();
            byte[] chunk = new byte[65536];
            long left = size;
            while (left > 0) {
                int read = (int) Math.min(left, chunk.length);
                in.readFully(chunk, 0, read);
                payload.update(chunk, 0, read);
                left -= read;
            }
            if (in.read() != -1 || !MessageDigest.isEqual(payloadHash, payload.digest())) {
                throw new IOException(CORRUPT);
            }
            return new Snapshot(backup, target, time, payloadHash, size);
        } catch (java.io.EOFException e) {
            throw new IOException(CORRUPT, e);
        }
    }

    private static File snapshot(Revision original) throws IOException {
        byte[] path = original.file.getPath().getBytes(StandardCharsets.UTF_8);
        if (path.length > MAX_PATH) throw new IOException("Path too long for RBS.");
        File backup = File.createTempFile("LibreFiles-", ".rbs", original.file.getParentFile());
        boolean verified = false;
        try {
            try (FileInputStream in = new FileInputStream(original.file);
                    FileOutputStream out = new FileOutputStream(backup)) {
                out.write(header(original, path));
                out.write(path);
                byte[] chunk = new byte[65536];
                long left = original.size;
                while (left > 0) {
                    int read = in.read(chunk, 0, (int) Math.min(left, chunk.length));
                    if (read < 0) throw new IOException(CHANGED);
                    out.write(chunk, 0, read);
                    left -= read;
                }
                if (in.read() != -1) throw new IOException(CHANGED);
                out.getFD().sync();
            }
            Snapshot checked = verify(backup);
            if (!original.file.equals(checked.target) || !MessageDigest.isEqual(original.hash, checked.hash)) {
                throw new IOException(CHANGED);
            }
            verified = true;
            return backup;
        } finally {
            if (!verified) backup.delete();
        }
    }

    static synchronized Commit save(Revision original, byte[] bytes, Cancel cancel) throws IOException {
        return commit(original.file, original, bytes, cancel);
    }

    static synchronized Commit saveAs(File target, byte[] bytes, Cancel cancel) throws IOException {
        return commit(target, null, bytes, cancel);
    }

    static synchronized Commit restore(Snapshot shown, Revision current, Cancel cancel) throws IOException {
        Snapshot checked = verify(shown.file);
        if (!checked.target.equals(current.file) || !checked.target.equals(shown.target)
                || checked.time != shown.time || !MessageDigest.isEqual(checked.hash, shown.hash)) {
            throw new IOException(CHANGED);
        }
        byte[] data = new byte[(int) checked.size];
        try (DataInputStream in = new DataInputStream(new FileInputStream(checked.file))) {
            in.readFully(new byte[HEADER + checked.target.getPath().getBytes(StandardCharsets.UTF_8).length]);
            in.readFully(data);
        }
        if (!MessageDigest.isEqual(checked.hash, hash(data))) throw new IOException(CORRUPT);
        return save(current, data, cancel);
    }

    private static Commit commit(File target, Revision original, byte[] bytes, Cancel cancel)
            throws IOException {
        FileSafety.forWrite(target);
        if (bytes.length > MAX || FileSafety.sidecar(target.getName())) {
            throw new IOException("Invalid destination or file exceeds the edit limit.");
        }
        cancel.check();
        if (original != null) {
            original.check();
        } else if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("File already exists. Choose a new name.");
        }
        File backup = original == null ? null : snapshot(original);
        cancel.check();
        File temp = File.createTempFile(".lf-save-", ".tmp", target.getParentFile());
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(bytes);
                out.getFD().sync();
            }
            byte[] expected = hash(bytes);
            if (!MessageDigest.isEqual(hashFile(temp), expected)) {
                throw new IOException("Write verification failed. Original unchanged.");
            }
            long modified = temp.lastModified();
            if (original != null) {
                original.check();
                cancel.check();
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } else {
                cancel.check();
                Files.move(temp.toPath(), target.toPath());
            }
            return new Commit(new Revision(target, expected, modified, bytes.length), backup);
        } finally {
            if (temp.exists()) temp.delete();
        }
    }

    private SafeWrite() {
    }
}
