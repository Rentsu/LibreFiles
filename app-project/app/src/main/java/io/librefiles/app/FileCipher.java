package io.librefiles.app;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** LFE1: magic, 16-byte salt, 12-byte nonce, ciphertext and 16-byte authentication tag. */
final class FileCipher {
    private static final byte[] MAGIC = {'L', 'F', 'E', '1'};
    private static final int HEADER = 32;
    private static final int TAG = 16;
    private static final int LIMIT = 4 * 1024 * 1024;
    private static final String SUFFIX = ".lfenc";

    static boolean encrypted(String path) {
        return path.toLowerCase(Locale.ROOT).endsWith(SUFFIX);
    }

    static List<File> destinations(List<String> paths, boolean decrypt) throws IOException {
        if (paths.isEmpty() || paths.size() > 32) throw new IOException("Choose 1–32 files.");
        Set<File> unique = new HashSet<>();
        List<File> targets = new ArrayList<>();
        for (String path : paths) {
            File src = FileSafety.checked(new File(path));
            if (!src.isFile() || !src.canRead() || FileSafety.sidecar(src.getName())
                    || encrypted(path) != decrypt) throw new IOException("Choose matching local files.");
            if (src.length() > LIMIT + (decrypt ? HEADER + TAG : 0)) {
                throw new IOException("File exceeds the 4 MiB limit.");
            }
            String name = src.getName();
            String output = decrypt ? name.substring(0, name.length() - SUFFIX.length()) + ".restored"
                    : name + SUFFIX;
            File target = new File(src.getParentFile(), output);
            FileSafety.forWrite(target);
            if (!unique.add(target) || Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Destination already exists: " + output);
            }
            targets.add(target);
        }
        return targets;
    }

    static void process(List<String> paths, boolean decrypt, char[] password, SafeWrite.Cancel cancel)
            throws IOException {
        try {
            writeCopies(paths, decrypt, password, cancel);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    static void encryptAndStage(List<String> paths, char[] password, SafeArchive.Progress progress,
            TrashStore store) throws IOException {
        try {
            for (String path : paths) store.original(path);
            List<File> targets = writeCopies(paths, false, password, progress);
            for (int i = 0; i < paths.size(); i++) {
                progress.check();
                verifyCopy(new File(paths.get(i)), targets.get(i), password);
            }
            store.stage(paths, progress);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static List<File> writeCopies(List<String> paths, boolean decrypt, char[] password,
            SafeWrite.Cancel cancel) throws IOException {
        if (password.length < 12 || password.length > 128) throw new IOException("Use 12–128 characters.");
        List<File> targets = destinations(paths, decrypt);
        for (int i = 0; i < paths.size(); i++) {
            cancel.check();
            File source = FileSafety.checked(new File(paths.get(i)));
            long time = source.lastModified();
            byte[] input = read(source, decrypt);
            byte[] output = null;
            try {
                output = transform(input, password, decrypt);
                cancel.check();
                if (source.lastModified() != time || source.length() != input.length) {
                    throw new IOException("Source changed.");
                }
                SafeWrite.saveAs(targets.get(i), output, cancel);
            } finally {
                Arrays.fill(input, (byte) 0);
                if (output != null) Arrays.fill(output, (byte) 0);
            }
        }
        return targets;
    }

    private static byte[] read(File source, boolean encrypted) throws IOException {
        FileSafety.checked(source);
        long length = source.length();
        if (length > LIMIT + (encrypted ? HEADER + TAG : 0)) throw new IOException("File too large.");
        long time = source.lastModified();
        byte[] data = new byte[(int) length];
        try (DataInputStream stream = new DataInputStream(new FileInputStream(source))) {
            stream.readFully(data);
            if (stream.read() != -1 || source.lastModified() != time) throw new IOException("Source changed.");
            return data;
        } catch (IOException failure) {
            Arrays.fill(data, (byte) 0);
            throw failure;
        }
    }

    static void verifyCopy(File source, File encrypted, char[] password) throws IOException {
        byte[] original = read(source, false);
        byte[] data = null;
        byte[] decoded = null;
        try {
            data = read(encrypted, true);
            decoded = transform(data, password, true);
            if (!Arrays.equals(original, decoded)) throw new IOException("Source changed; originals kept.");
        } finally {
            Arrays.fill(original, (byte) 0);
            if (data != null) Arrays.fill(data, (byte) 0);
            if (decoded != null) Arrays.fill(decoded, (byte) 0);
        }
    }

    private static byte[] transform(byte[] input, char[] password, boolean decrypt) throws IOException {
        byte[] header = new byte[HEADER];
        if (decrypt) {
            if (input.length < HEADER + TAG || !Arrays.equals(MAGIC, Arrays.copyOf(input, MAGIC.length))) {
                throw new IOException("Invalid or truncated LFE1 file.");
            }
            System.arraycopy(input, 0, header, 0, HEADER);
        } else {
            new SecureRandom().nextBytes(header);
            System.arraycopy(MAGIC, 0, header, 0, MAGIC.length);
        }
        PBEKeySpec spec = new PBEKeySpec(password, Arrays.copyOfRange(header, 4, 20), 600000, 256);
        byte[] raw = null;
        try {
            raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(decrypt ? Cipher.DECRYPT_MODE : Cipher.ENCRYPT_MODE, new SecretKeySpec(raw, "AES"),
                    new GCMParameterSpec(128, header, 20, 12));
            cipher.updateAAD(header);
            if (decrypt) return cipher.doFinal(input, HEADER, input.length - HEADER);
            byte[] output = Arrays.copyOf(header, HEADER + input.length + TAG);
            cipher.doFinal(input, 0, input.length, output, HEADER);
            return output;
        } catch (AEADBadTagException ex) {
            throw new IOException("Wrong password or damaged encrypted file.");
        } catch (GeneralSecurityException ex) {
            throw new IOException("Encryption is unavailable on this device.", ex);
        } finally {
            if (raw != null) Arrays.fill(raw, (byte) 0);
            spec.clearPassword();
        }
    }
}
