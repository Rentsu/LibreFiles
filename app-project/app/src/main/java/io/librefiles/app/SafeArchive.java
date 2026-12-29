package io.librefiles.app;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import io.librefiles.app.engine.ArchiveEntry;

/** Bounded, read-only archive reader. Extraction owns only newly created files and directories. */
final class SafeArchive {
    private static final int MAX_ENTRIES = 50000;
    private static final int MAX_NAME = 4096;
    private static final long MAX_ITEM = 512L << 20;
    private static final long MAX_TOTAL = 2L << 30;
    private static final int RATIO = 200;
    private static final String INVALID = "Invalid, truncated or unsupported archive.";
    private static final String LIMIT = "Archive exceeds the size, entry count or compression limit.";
    private static final String UNSAFE = "Unsafe path, link or duplicate entry.";
    private static final String ENCRYPTED = "Encrypted archives cannot be opened safely in this version.";

    interface Progress extends SafeWrite.Cancel {
        void update(long bytes, String name);
    }

    static final Progress QUIET = new Progress() {
        @Override public void check() {}
        @Override public void update(long bytes, String name) {}
    };

    private final File source;
    private final long size;
    private final long modified;
    final String format;
    final List<ArchiveEntry> entries = new ArrayList<>();
    private final Set<String> names = new HashSet<>();
    private long nameBytes;
    private final Progress progress;
    private final byte[] buffer = new byte[65536];
    private long total;
    private long lastUpdate;
    private File destination;
    private Set<String> selected;
    private String preview;
    private byte[] result;
    private boolean verify;
    private TextVisitor visitor;
    private static final int TEXT_LIMIT = 1024 * 1024;

    interface TextVisitor {
        void visit(ArchiveEntry entry, byte[] data) throws IOException;
    }

    static void visitText(File source, Progress progress, TextVisitor visitor) throws IOException {
        SafeArchive reader = new SafeArchive(source, progress);
        if ("APK".equals(reader.format)) throw new IOException("APK content search is disabled.");
        reader.visitor = visitor;
        reader.scan();
    }

    private SafeArchive(File file, Progress progress) throws IOException {
        source = file;
        size = file.length();
        modified = file.lastModified();
        this.progress = progress;
        FileFormat type = FileFormat.inspect(file, null);
        if (type.viewer != FileFormat.Viewer.ARCHIVE || type.label.equals("7Z")) {
            throw new IOException(INVALID);
        }
        format = type.label;
    }

    static SafeArchive list(File file, Progress progress) throws IOException {
        SafeArchive archive = new SafeArchive(file, progress);
        archive.scan();
        return archive;
    }

    ArchiveEntry[] rows() {
        return entries.toArray(new ArchiveEntry[0]);
    }

    void unchanged() throws IOException {
        if (source.length() != size || source.lastModified() != modified || !source.isFile()) {
            throw new IOException("Archive changed. Reload before continuing.");
        }
    }

    void check(Progress progress) throws IOException {
        unchanged();
        SafeArchive reader = new SafeArchive(source, progress);
        reader.verify = true;
        reader.scan();
    }

    byte[] preview(String name, Progress progress) throws IOException {
        unchanged();
        SafeArchive reader = new SafeArchive(source, progress);
        reader.preview = name;
        reader.scan();
        if (reader.result == null) throw new IOException("Entry unavailable.");
        return reader.result;
    }

    File extract(File parent, Set<String> selection, Progress progress) throws IOException {
        return extractTo(parent, source.getName() + "_x", selection, progress);
    }

    File extractTo(File parent, String folder, Set<String> selection, Progress progress) throws IOException {
        if (!FolderPath.validName(folder) || FileSafety.sidecar(folder)) throw new IOException(UNSAFE);
        return write(parent, folder, selection, progress);
    }

    File extractHere(File parent, Progress progress) throws IOException {
        if (!"ZIP".equals(format)) throw new IOException(INVALID);
        return write(parent, null, null, progress);
    }

    private File write(File parent, String folder, Set<String> selection, Progress progress)
            throws IOException {
        progress.check();
        unchanged();
        FileSafety.checked(parent);
        if (!parent.isDirectory() || !parent.canWrite()) {
            throw new IOException("Destination is read-only or unavailable.");
        }
        SafeArchive reader = new SafeArchive(source, progress);
        reader.selected = selection;
        File dest = parent;
        if (folder == null) {
            checkRoots(parent, progress);
        } else {
            dest = new File(parent, folder);
            FileSafety.forWrite(dest);
            if (!dest.mkdir()) {
                throw new IOException("Destination exists or cannot be created. Choose another folder.");
            }
            reader.owned.add(dest);
        }
        reader.destination = dest;
        boolean complete = false;
        try {
            reader.scan();
            progress.check();
            if (selection != null) {
                for (String name : selection) {
                    if (!reader.names.contains(ArchiveFolder.safeName(name))) throw new IOException(INVALID);
                }
            }
            complete = true;
            return dest;
        } finally {
            if (!complete) reader.cleanup();
        }
    }

    private void checkRoots(File parent, Progress progress) throws IOException {
        Set<String> roots = new HashSet<>();
        for (ArchiveEntry entry : entries) {
            progress.check();
            String name = ArchiveFolder.safeName(entry.name);
            int slash = name.indexOf('/');
            String root = slash < 0 ? name : name.substring(0, slash);
            if (roots.add(root) && Files.exists(new File(parent, root).toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Already exists: " + root + ". Choose a new folder instead.");
            }
        }
    }

    private final List<File> owned = new ArrayList<>();
    private final Set<File> createdFolders = new HashSet<>();

    private void cleanup() throws IOException {
        for (int i = owned.size() - 1; i >= 0; i--) {
            File f = FileSafety.checked(owned.get(i));
            if (!f.delete()) throw new IOException("Cannot remove incomplete output: " + f.getName());
        }
    }

    private void scan() throws IOException {
        progress.check();
        if (format.equals("TAR") || format.equals("GZ")) {
            scanStream();
        } else {
            scanZip();
        }
        unchanged();
    }

    private void add(ArchiveEntry entry) throws IOException {
        progress.check();
        String name = ArchiveFolder.safeName(entry.name);
        if (name == null || name.length() > MAX_NAME || name.split("/").length > 64
                || FileSafety.sidecar(name) || FileSafety.inTrash(name) || !names.add(name) || entry.isSymlink) {
            throw new IOException(UNSAFE);
        }
        for (String part : name.split("/")) {
            if (part.equalsIgnoreCase("Android")) throw new IOException(UNSAFE);
        }
        nameBytes += name.getBytes(StandardCharsets.UTF_8).length;
        if (nameBytes > (8 << 20)) throw new IOException(LIMIT);
        if (entry.encrypted) throw new IOException(ENCRYPTED);
        if (entries.size() >= MAX_ENTRIES || entry.size < 0 || entry.size > MAX_ITEM
                || total > MAX_TOTAL - entry.size || (entry.compressedSize > 0
                && entry.size > RATIO * entry.compressedSize)) {
            throw new IOException(LIMIT);
        }
        entries.add(entry);
        total += entry.size;
    }

    private File target(ArchiveEntry entry) throws IOException {
        File parent = destination;
        String[] parts = ArchiveFolder.safeName(entry.name).split("/");
        for (int i = 0; i < parts.length; i++) {
            File child = FileSafety.checked(new File(parent, parts[i]));
            if (entry.isDir || i != parts.length - 1) {
                if (child.mkdir()) {
                    createdFolders.add(child);
                    owned.add(child);
                } else if (!createdFolders.contains(child) || !child.isDirectory()) {
                    throw new IOException("Cannot create folder: " + child.getName());
                }
            } else {
                if (!child.createNewFile()) throw new IOException(UNSAFE);
                owned.add(child);
            }
            parent = child;
        }
        return parent;
    }

    private boolean wanted(ArchiveEntry entry) {
        return verify || visitor != null || entry.name.equals(preview)
                || (destination != null && (selected == null || selected.contains(entry.name)));
    }

    private long processed;

    private void stream(ArchiveEntry entry, InputStream input, long crc) throws IOException {
        boolean extract = destination != null && wanted(entry);
        boolean capture = visitor != null && entry.size <= TEXT_LIMIT;
        boolean show = capture || entry.name.equals(preview);
        if (show && entry.size > 8 * 1024 * 1024) throw new IOException("Preview exceeds 8 MiB.");
        File target = extract ? target(entry) : null;
        if (entry.isDir) {
            if (entry.size != 0 || crc > 0) throw new IOException(INVALID);
            return;
        }
        ByteArrayOutputStream bytes = show ? new ByteArrayOutputStream() : null;
        CRC32 check = new CRC32();
        try (FileOutputStream out = extract ? new FileOutputStream(target) : null) {
            long remaining = entry.size;
            while (remaining > 0) {
                progress.check();
                int n = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (n <= 0) throw new IOException(INVALID);
                if (extract) out.write(buffer, 0, n);
                if (show) bytes.write(buffer, 0, n);
                if (crc >= 0) check.update(buffer, 0, n);
                remaining -= n;
                processed += n;
                if (processed - lastUpdate >= 256 * 1024) {
                    progress.update(processed, entry.name);
                    lastUpdate = processed;
                }
            }
            if (crc >= 0 && (input.read() != -1 || check.getValue() != crc)) {
                throw new IOException(INVALID);
            }
            if (extract) out.getFD().sync();
        }
        if (capture) visitor.visit(entry, bytes.toByteArray());
        else if (visitor != null) visitor.visit(entry, null);
        else if (show) result = bytes.toByteArray();
    }

    private static int u16(byte[] b, int i) {
        return (b[i] & 255) | (b[i + 1] & 255) << 8;
    }

    private static long u32(byte[] b, int i) {
        return u16(b, i) | ((long) u16(b, i + 2) << 16);
    }

    /** ZipEntry does not expose Unix link flags. Check the central directory before reading. */
    private int checkDirectory() throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(source, "r")) {
            int tailSize = (int) Math.min(65557, size);
            byte[] tail = new byte[tailSize];
            in.seek(size - tailSize);
            in.readFully(tail);
            int start = tail.length - 22;
            while (start >= 0 && (u32(tail, start) != 0x06054b50L
                    || u16(tail, start + 20) != tail.length - start - 22)) {
                start--;
            }
            if (start < 0 || u16(tail, start + 4) != 0 || u16(tail, start + 6) != 0) {
                throw new IOException(INVALID);
            }
            int count = u16(tail, start + 10);
            long offset = u32(tail, start + 16);
            long length = u32(tail, start + 12);
            if (count > MAX_ENTRIES || count != u16(tail, start + 8)
                    || offset + length != size - tailSize + start || length > (32L << 20)) {
                throw new IOException(LIMIT);
            }
            in.seek(offset);
            byte[] header = new byte[46];
            for (int i = 0; i < count; i++) {
                progress.check();
                in.readFully(header);
                int kind = u16(header, 40) & 0xf000;
                if (u32(header, 0) != 0x02014b50L || (kind != 0 && kind != 0x8000 && kind != 0x4000)
                        || (u16(header, 38) & 0x400) != 0) {
                    throw new IOException(UNSAFE);
                }
                if ((u16(header, 8) & 1) != 0) throw new IOException(ENCRYPTED);
                int nameLength = u16(header, 28);
                if (nameLength < 1 || nameLength > MAX_NAME || u32(header, 20) == 0xffffffffL
                        || u32(header, 24) == 0xffffffffL || u32(header, 42) >= offset) {
                    throw new IOException(INVALID);
                }
                in.seek(in.getFilePointer() + nameLength + u16(header, 30) + u16(header, 32));
            }
            if (in.getFilePointer() != offset + length) throw new IOException(INVALID);
            return count;
        }
    }

    private void scanZip() throws IOException {
        int expected = checkDirectory();
        try (ZipFile zip = new ZipFile(source)) {
            if (zip.size() != expected) throw new IOException(INVALID);
            Enumeration<? extends ZipEntry> items = zip.entries();
            while (items.hasMoreElements()) {
                ZipEntry item = items.nextElement();
                long compressed = item.getCompressedSize();
                if (compressed < 0 || compressed > size || (compressed == 0 && item.getSize() > 0)
                        || item.getCrc() < 0) {
                    throw new IOException(INVALID);
                }
                ArchiveEntry row = new ArchiveEntry(item.getName(), item.isDirectory(), item.getSize(),
                        compressed, Math.max(0, item.getTime()), false, false, false);
                add(row);
                if (wanted(row)) {
                    try (InputStream in = zip.getInputStream(item)) {
                        stream(row, in, item.getCrc());
                    }
                }
            }
            if (entries.size() != expected) throw new IOException(INVALID);
        }
    }

    private static long octal(byte[] header, int start, int length) throws IOException {
        long n = 0;
        for (int i = start; i < start + length; i++) {
            int c = header[i] & 255;
            if (c == 0 || c == ' ') continue;
            if (c < '0' || c > '7' || n > Long.MAX_VALUE / 8) throw new IOException(INVALID);
            n = 8 * n + c - '0';
        }
        return n;
    }

    private static String field(byte[] header, int start, int length) throws IOException {
        int end = start;
        while (end < start + length && header[end] != 0) end++;
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(header, start, end - start)).toString();
    }

    private void scanStream() throws IOException {
        boolean gzip = format.equals("GZ");
        try (InputStream file = new FileInputStream(source);
                BufferedInputStream in = new BufferedInputStream(gzip ? new GZIPInputStream(file) : file)) {
            in.mark(512);
            byte[] head = new byte[512];
            int count = 0;
            while (count < head.length) {
                int n = in.read(head, count, head.length - count);
                if (n < 0) break;
                count += n;
            }
            in.reset();
            if (!gzip || (count == 512 && "ustar".equals(fieldMagic(head)))) {
                readTar(new DataInputStream(in), gzip);
            } else {
                if (source.getName().toLowerCase(Locale.ROOT).endsWith(".tgz")
                        || source.getName().toLowerCase(Locale.ROOT).endsWith(".tar.gz")) {
                    throw new IOException(INVALID);
                }
                readGzip(in);
            }
        }
    }

    private static String fieldMagic(byte[] header) {
        return new String(header, 257, 5, StandardCharsets.US_ASCII);
    }

    private void readGzip(InputStream in) throws IOException {
        String name = source.getName().replaceFirst("(?i)\\.gz$", "");
        if (name.isEmpty() || name.equals(source.getName())) name = "payload";
        ArchiveEntry placeholder = new ArchiveEntry(name, false, 0, size, 0, false, false, false);
        add(placeholder);
        boolean extract = destination != null && wanted(placeholder);
        File target = extract ? target(placeholder) : null;
        ByteArrayOutputStream bytes = visitor != null || name.equals(preview)
                ? new ByteArrayOutputStream() : null;
        try (FileOutputStream out = extract ? new FileOutputStream(target) : null) {
            int n;
            while ((n = in.read(buffer)) != -1) {
                progress.check();
                processed += n;
                if (processed > MAX_ITEM || processed > RATIO * size
                        || (bytes != null && processed > (8 << 20))) {
                    throw new IOException(LIMIT);
                }
                if (visitor != null && processed > TEXT_LIMIT) bytes = null;
                if (bytes != null) bytes.write(buffer, 0, n);
                if (extract) out.write(buffer, 0, n);
                if (processed - lastUpdate >= (256 << 10)) {
                    progress.update(processed, name);
                    lastUpdate = processed;
                }
            }
            if (extract) out.getFD().sync();
        }
        if (bytes != null) result = bytes.toByteArray();
        entries.set(0, new ArchiveEntry(name, false, processed, size, 0, false, false, false));
        if (visitor != null) visitor.visit(entries.get(0), result);
    }

    private void readTar(DataInputStream in, boolean gzip) throws IOException {
        byte[] head = new byte[512];
        byte[] zero = new byte[512];
        long unpacked = 0;
        while (true) {
            progress.check();
            in.readFully(head);
            if (Arrays.equals(head, zero)) {
                in.readFully(head);
                if (!Arrays.equals(head, zero)) throw new IOException(INVALID);
                int n;
                while ((n = in.read(buffer)) != -1) {
                    progress.check();
                    unpacked += n;
                    if (unpacked > MAX_TOTAL + 64 * 1024 * 1024
                            || (gzip && unpacked > RATIO * size)) throw new IOException(LIMIT);
                    for (int i = 0; i < n; i++) {
                        if (buffer[i] != 0) throw new IOException(INVALID);
                    }
                }
                break;
            }
            long checksum = 0;
            for (int i = 0; i < head.length; i++) {
                checksum += i >= 148 && i < 156 ? 32 : head[i] & 255;
            }
            if (!"ustar".equals(fieldMagic(head)) || octal(head, 148, 8) != checksum) {
                throw new IOException(INVALID);
            }
            byte type = head[156];
            if (type != 0 && type != '0' && type != '5') throw new IOException(UNSAFE);
            String name = field(head, 0, 100);
            String prefix = field(head, 345, 155);
            if (!prefix.isEmpty()) name = prefix + "/" + name;
            long length = octal(head, 124, 12);
            long time = octal(head, 136, 12);
            if (time > Long.MAX_VALUE / 1000) throw new IOException(INVALID);
            ArchiveEntry row = new ArchiveEntry(name, type == '5', length, 0,
                    time * 1000, false, false, false);
            add(row);
            int padding = (int) ((512 - length % 512) % 512);
            unpacked += 512 + length + padding;
            if (gzip && unpacked > RATIO * size) throw new IOException(LIMIT);
            stream(row, in, -1);
            in.readFully(buffer, 0, padding);
        }
    }
}
