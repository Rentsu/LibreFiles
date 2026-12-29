package io.librefiles.app;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.zip.CRC32;

/** Local file integrity checks. MD5 and SHA-1 are only for matching legacy checksums. */
final class FileChecksum {
    enum Algorithm {
        SHA256("SHA-256", 64), SHA512("SHA-512", 128), CRC32("CRC-32", 8),
        MD5("MD5", 32), SHA1("SHA-1", 40);

        final String name;
        final int digits;

        Algorithm(String name, int digits) {
            this.name = name;
            this.digits = digits;
        }

        boolean accepts(String expected) {
            if (expected.length() != digits) return false;
            for (int i = 0; i < expected.length(); i++) {
                char c = expected.charAt(i);
                if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F')) {
                    return false;
                }
            }
            return true;
        }
    }

    private FileChecksum() {
    }

    static String compute(Path path, Algorithm algorithm, SafeArchive.Progress progress)
            throws IOException, NoSuchAlgorithmException {
        BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile()) throw new IOException("Choose a regular file.");
        CRC32 crc = algorithm == Algorithm.CRC32 ? new CRC32() : null;
        MessageDigest digest = crc == null ? MessageDigest.getInstance(algorithm.name) : null;
        byte[] buffer = new byte[64 * 1024];
        long bytes = 0;
        long reported = 0;
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            int n;
            while ((n = input.read(buffer)) >= 0) {
                progress.check();
                if (crc == null) digest.update(buffer, 0, n);
                else crc.update(buffer, 0, n);
                bytes += n;
                if (bytes - reported >= 4 * 1024 * 1024) {
                    progress.update(bytes, path.getFileName().toString());
                    reported = bytes;
                }
            }
        }
        progress.check();
        BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!after.isRegularFile() || before.size() != bytes || after.size() != bytes
                || !before.lastModifiedTime().equals(after.lastModifiedTime())
                || !java.util.Objects.equals(before.fileKey(), after.fileKey())) {
            throw new IOException("The file changed during verification.");
        }
        if (crc != null) return String.format(Locale.ROOT, "%08x", crc.getValue());
        StringBuilder hex = new StringBuilder(algorithm.digits);
        for (byte value : digest.digest()) {
            hex.append(Character.forDigit((value & 255) >>> 4, 16));
            hex.append(Character.forDigit(value & 15, 16));
        }
        return hex.toString();
    }
}
