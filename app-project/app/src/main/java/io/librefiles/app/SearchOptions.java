package io.librefiles.app;

import io.librefiles.app.engine.ArchiveEntry;
import io.librefiles.app.engine.FileEntry;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** A bounded local scan. Content matches from archives are virtual, read-only results. */
final class SearchOptions {
    private static final int MAX_RESULTS = 5000;
    private static final int MAX_TEXT = 1024 * 1024;
    private static final int MAX_VISITS = 100000;
    private final String name;
    private final NamePattern pattern;
    private final String content;
    private final boolean hidden;
    private final long min;
    private final long max;
    private final long modified;
    private final int mode;
    private int category;
    private static final String[] EXTENSIONS = {
        "", "png jpg jpeg gif bmp webp heic svg avif",
        "mp4 m4v mov mkv webm avi 3gp",
        "mp3 wav m4a ogg flac aac opus",
        "txt doc docx pdf odt xls xlsx ppt pptx md csv rtf",
        "zip jar tar gz tgz 7z rar bz2 xz zst iso"
    };

    static SearchOptions category(int category) {
        if (category < 1 || category > 6) throw new IllegalArgumentException("Invalid category");
        SearchOptions filter = new SearchOptions("", 0, false, "", "", "", "");
        filter.category = category;
        return filter;
    }

    static final class Result {
        final List<FileEntry> rows = new ArrayList<>();
        int scanned;
        int skipped;
        boolean limited;
    }

    SearchOptions(String name, int mode, boolean hidden, String min, String max,
            String date, String content) {
        this.name = name.toLowerCase(Locale.ROOT);
        this.mode = mode;
        this.hidden = hidden;
        this.content = content.toLowerCase(Locale.ROOT);
        this.min = bytes(min, 0);
        this.max = bytes(max, Long.MAX_VALUE);
        if (this.max < this.min) throw new IllegalArgumentException("Invalid size range.");
        this.modified = date.isEmpty() ? Long.MIN_VALUE
                : LocalDate.parse(date).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        pattern = mode == 1 && !name.isEmpty() ? new NamePattern(name, false, true) : null;
    }

    private static long bytes(String value, long fallback) {
        if (value.isEmpty()) return fallback;
        long n = Long.parseLong(value);
        if (n < 0) throw new IllegalArgumentException("Invalid size.");
        return Math.multiplyExact(n, 1024L);
    }

    private boolean fits(FileEntry entry) {
        if (entry.size < min || entry.size > max || entry.mtimeMs < modified) return false;
        if (category == 6) return entry.mtimeMs >= System.currentTimeMillis() - 7L * 86400000L;
        if (category > 0) {
            return !entry.ext().isEmpty() && (" " + EXTENSIONS[category] + " ").contains(" " + entry.ext() + " ");
        }
        if (name.isEmpty()) return true;
        if (mode == 2) return entry.ext().equals(name.startsWith(".") ? name.substring(1) : name);
        if (pattern != null) return pattern.matches(entry.name);
        return entry.name.toLowerCase(Locale.ROOT).contains(name);
    }

    Result scan(File root, SafeArchive.Progress progress) throws IOException {
        Result result = new Result();
        walk(FileSafety.checked(root), 0, progress, result);
        return result;
    }

    private void walk(File directory, int depth, SafeArchive.Progress progress, Result result)
            throws IOException {
        if (depth > 64) {
            result.skipped++;
            return;
        }
        File[] children = directory.listFiles();
        if (children == null) {
            result.skipped++;
            return;
        }
        for (File child : children) {
            progress.check();
            if (result.rows.size() >= MAX_RESULTS || result.scanned >= MAX_VISITS) {
                result.limited = true;
                return;
            }
            String label = child.getName();
            if ((!hidden && label.startsWith(".")) || FileSafety.sidecar(label)
                    || "Android".equalsIgnoreCase(label) || ".trash".equalsIgnoreCase(label)) continue;
            result.scanned++;
            try {
                Path path = child.toPath();
                BasicFileAttributes stat = Files.readAttributes(path, BasicFileAttributes.class,
                        LinkOption.NOFOLLOW_LINKS);
                if (stat.isDirectory()) {
                    walk(child, depth + 1, progress, result);
                } else if (stat.isRegularFile()) {
                    FileEntry row = new FileEntry(label, child.getAbsolutePath(), false, stat.size(),
                            stat.lastModifiedTime().toMillis(), label.startsWith("."), false, 0);
                    inspect(child, row, progress, result);
                }
            } catch (InterruptedIOException e) {
                throw e;
            } catch (IOException | SecurityException e) {
                result.skipped++;
            }
        }
    }

    private void inspect(final File path, FileEntry row, SafeArchive.Progress progress,
            final Result result) throws IOException {
        if (content.isEmpty()) {
            if (fits(row)) result.rows.add(row);
            return;
        }
        FileFormat type = FileFormat.inspect(path, null);
        if (type.category == FileFormat.Category.ARCHIVE) {
            if ("APK".equals(type.label) || "7Z".equals(type.label)) {
                result.skipped++;
                return;
            }
            final List<FileEntry> hits = new ArrayList<>();
            SafeArchive.visitText(path, progress, new SafeArchive.TextVisitor() {
                @Override
                public void visit(ArchiveEntry entry, byte[] bytes) throws IOException {
                    String shortName = new File(entry.name).getName();
                    boolean isHidden = entry.name.startsWith(".") || entry.name.contains("/.");
                    if (isHidden && !hidden) return;
                    FileEntry child = new FileEntry(shortName, ArchiveFolder.root(path.getPath()) + entry.name,
                            false, entry.size, entry.mtimeMs, isHidden, false, 0);
                    if (!fits(child)) return;
                    if (bytes == null) {
                        result.skipped++;
                    } else if (hits.size() + result.rows.size() >= MAX_RESULTS) {
                        result.limited = true;
                    } else if (contains(shortName, bytes)) {
                        hits.add(child);
                    }
                }
            });
            result.rows.addAll(hits);
        } else if (fits(row) && type.category == FileFormat.Category.TEXT && !"AXML".equals(type.encoding)) {
            if (row.size > MAX_TEXT) {
                result.skipped++;
            } else {
                byte[] bytes = new byte[(int) row.size];
                try (java.io.DataInputStream in = new java.io.DataInputStream(
                        Files.newInputStream(path.toPath(), LinkOption.NOFOLLOW_LINKS))) {
                    in.readFully(bytes);
                    if (in.read() != -1) throw new IOException("File changed.");
                }
                if (contains(row.name, bytes)) result.rows.add(row);
            }
        }
    }

    private boolean contains(String name, byte[] bytes) throws IOException {
        int count = Math.min(FileFormat.SAMPLE, bytes.length);
        FileFormat type = FileFormat.detect(name, null, Arrays.copyOf(bytes, count), count < bytes.length, true);
        if (type.category != FileFormat.Category.TEXT || type.encoding == null || "AXML".equals(type.encoding)) {
            return false;
        }
        return Charset.forName(type.encoding).newDecoder().decode(ByteBuffer.wrap(bytes))
                .toString().toLowerCase(Locale.ROOT).contains(content);
    }
}
