package io.librefiles.app;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/** Fixed-length replacement for raw data only. The approved preview is tied to a file revision. */
final class BinaryEdit {
    private static final int MAX_FILE = 2 * 1024 * 1024;
    private static final int MAX_CHANGE = 256;
    final SafeWrite.Revision revision;
    final byte[] before;
    final byte[] after;
    final int offset;
    private final byte[] updated;

    private BinaryEdit(SafeWrite.Revision rev, byte[] data, int start, byte[] replacement) {
        revision = rev;
        offset = start;
        before = Arrays.copyOfRange(data, start, start + replacement.length);
        after = replacement.clone();
        updated = data;
        System.arraycopy(after, 0, updated, start, after.length);
    }

    static boolean eligible(File file) {
        String name = file.getName().toLowerCase(Locale.ROOT);
        return (name.endsWith(".bin") || name.endsWith(".dat")) && file.length() <= MAX_FILE;
    }

    static byte[] parse(String value, boolean asText) {
        if (asText) return value.getBytes(StandardCharsets.UTF_8);
        String cleaned = value.replaceAll("\\s", "");
        if (!cleaned.matches("[a-fA-F0-9]+") || cleaned.length() % 2 != 0) {
            throw new IllegalArgumentException("Invalid hex.");
        }
        byte[] bytes = new byte[cleaned.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(cleaned.substring(i * 2, i * 2 + 2), 16);
        }
        return bytes;
    }

    static BinaryEdit prepare(File file, long offset, byte[] replacement) throws IOException {
        FileSafety.forWrite(file);
        if (!eligible(file) || !file.isFile() || replacement.length < 1 || replacement.length > MAX_CHANGE) {
            throw new IOException("Select 1–256 bytes in a raw .bin or .dat file up to 2 MiB.");
        }
        long time = file.lastModified();
        long size = file.length();
        if (size > MAX_FILE || offset < 0 || offset > size - replacement.length) {
            throw new IOException("Replacement is outside the file.");
        }
        byte[] bytes = new byte[(int) size];
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            in.readFully(bytes);
            if (in.read() != -1 || file.lastModified() != time) throw new IOException("File changed.");
        }
        FileFormat format = FileFormat.detect(file.getName(), null,
                Arrays.copyOf(bytes, Math.min(FileFormat.SAMPLE, bytes.length)),
                size > FileFormat.SAMPLE, false);
        if (!"BIN".equals(format.label)) throw new IOException("Recognized file formats are read-only.");
        SafeWrite.Revision rev = new SafeWrite.Revision(file, SafeWrite.hash(bytes), time, size);
        BinaryEdit edit = new BinaryEdit(rev, bytes, (int) offset, replacement);
        if (Arrays.equals(edit.before, edit.after)) throw new IOException("No changes.");
        return edit;
    }

    SafeWrite.Commit save(SafeWrite.Cancel cancel) throws IOException {
        return SafeWrite.save(revision, updated, cancel);
    }

    static String hex(byte[] data) {
        StringBuilder result = new StringBuilder();
        for (byte value : data) {
            if (result.length() != 0) result.append(' ');
            result.append(String.format(Locale.ROOT, "%02X", value & 255));
        }
        return result.toString();
    }
}
