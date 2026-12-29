package io.librefiles.app;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Hints never override a signature or a binary sample. */
final class FileFormat {
    enum Category { TEXT, BINARY, ARCHIVE, MEDIA, SNAPSHOT }
    enum Viewer { EDITOR, HEX, ARCHIVE, MEDIA, RESTORE }
    enum Confidence { HIGH, MEDIUM, LOW }

    static final int SAMPLE = 8192;
    final Category category;
    final Viewer viewer;
    final String label;
    final String mime;
    final String encoding;
    final String newline;
    final Confidence confidence;
    final boolean readOnly;

    private FileFormat(Category category, String label, String mime, String encoding,
            String newline, Confidence confidence, boolean readOnly) {
        this.category = category;
        this.label = label;
        this.mime = mime;
        this.encoding = encoding;
        this.newline = newline;
        this.confidence = confidence;
        this.readOnly = readOnly || category != Category.TEXT;
        switch (category) {
            case TEXT: viewer = Viewer.EDITOR; break;
            case MEDIA: viewer = Viewer.MEDIA; break;
            case ARCHIVE: viewer = Viewer.ARCHIVE; break;
            case SNAPSHOT: viewer = Viewer.RESTORE; break;
            default: viewer = Viewer.HEX;
        }
    }

    static FileFormat inspect(File file, String mime) throws IOException {
        if (!file.isFile()) {
            throw new java.io.FileNotFoundException(file.getPath());
        }
        int count = (int) Math.min(SAMPLE, file.length());
        byte[] bytes = new byte[count];
        try (FileInputStream in = new FileInputStream(file)) {
            new java.io.DataInputStream(in).readFully(bytes);
        }
        return detect(file.getName(), mime, bytes, file.length() > count,
                !file.canWrite() || file.getParentFile() == null || !file.getParentFile().canWrite()
                        || file.length() > SafeWrite.MAX || !file.equals(file.getCanonicalFile()));
    }

    private static boolean at(byte[] b, int start, int... signature) {
        if (start + signature.length > b.length) {
            return false;
        }
        for (int i = 0; i < signature.length; i++) {
            if ((b[start + i] & 255) != signature[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean matches(byte[] bytes, int start, String signature) {
        if (start + signature.length() > bytes.length) {
            return false;
        }
        for (int i = 0; i < signature.length(); i++) {
            if (bytes[start + i] != signature.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static FileFormat magic(Category kind, String label, String mime) {
        return new FileFormat(kind, label, mime, null, null, Confidence.HIGH, true);
    }

    static FileFormat detect(String name, String hint, byte[] b, boolean more, boolean locked) {
        String lower = name.toLowerCase(Locale.ROOT);
        String ext = lower.substring(lower.lastIndexOf('.') + 1);
        String mime = hint == null ? "" : hint.toLowerCase(Locale.ROOT);
        if (AndroidXml.matches(b)) {
            return new FileFormat(Category.TEXT, "Android XML", "application/xml", "AXML",
                    "LF", Confidence.HIGH, true);
        }
        if (matches(b, 0, "LFE1")) return magic(Category.BINARY, "LFE1", null);
        if (matches(b, 0, "RBS1")) {
            return magic(Category.SNAPSHOT, "RBS", null);
        }
        if (at(b, 0, 80, 75, 3, 4) || at(b, 0, 80, 75, 5, 6)) {
            String kind = ext.equals("apk") ? "APK" : ext.equals("jar") ? "JAR" : "ZIP";
            return magic(Category.ARCHIVE, kind, "application/zip");
        }
        if (at(b, 0, 31, 139)) {
            return magic(Category.ARCHIVE, "GZ", "application/gzip");
        }
        if (matches(b, 257, "ustar")) {
            return magic(Category.ARCHIVE, "TAR", "application/x-tar");
        }
        if (at(b, 0, 55, 122, 188, 175, 39, 28)) {
            return magic(Category.ARCHIVE, "7Z", null);
        }
        if (at(b, 0, 127, 69, 76, 70)) return magic(Category.BINARY, "ELF", null);
        if (matches(b, 0, "dex\n")) return magic(Category.BINARY, "DEX", null);
        if (matches(b, 0, "OTTO") || at(b, 0, 0, 1, 0, 0)) {
            return magic(Category.BINARY, "Font", "font/" + (ext.equals("otf") ? "otf" : "ttf"));
        }
        if (matches(b, 0, "%PDF-")) return magic(Category.BINARY, "PDF", "application/pdf");
        if (matches(b, 0, "SQLite format 3\0")) return magic(Category.BINARY, "SQLite", null);
        if (at(b, 0, 202, 254, 186, 190)) return magic(Category.BINARY, "CLASS", null);
        if (matches(b, 0, "MZ")) return magic(Category.BINARY, "EXE", null);
        if (at(b, 0, 137, 80, 78, 71, 13, 10, 26, 10)) return magic(Category.MEDIA, "PNG", "image/png");
        if (at(b, 0, 255, 216, 255)) return magic(Category.MEDIA, "JPEG", "image/jpeg");
        if (matches(b, 0, "BM") && b.length >= 26) return magic(Category.MEDIA, "BMP", "image/bmp");
        if (matches(b, 0, "GIF87a") || matches(b, 0, "GIF89a")) return magic(Category.MEDIA, "GIF", "image/gif");
        if (matches(b, 0, "RIFF") && matches(b, 8, "WEBP")) return magic(Category.MEDIA, "WebP", "image/webp");
        if (matches(b, 0, "RIFF") && matches(b, 8, "WAVE")) return magic(Category.MEDIA, "WAV", "audio/wav");
        if (matches(b, 0, "RIFF") && matches(b, 8, "AVI ")) return magic(Category.MEDIA, "AVI", "video/x-msvideo");
        if (matches(b, 0, "fLaC")) return magic(Category.MEDIA, "FLAC", "audio/flac");
        if (matches(b, 0, "OggS")) return magic(Category.MEDIA, "Ogg", "audio/ogg");
        if (matches(b, 0, "ID3") || (b.length >= 4 && (b[0] & 255) == 255
                && (b[1] & 0xe6) == 0xe2 && (b[2] & 0xf0) != 0xf0)) {
            return magic(Category.MEDIA, "MP3", "audio/mpeg");
        }
        if (matches(b, 4, "ftyp")) {
            if (matches(b, 8, "heic") || matches(b, 8, "heif")) return magic(Category.MEDIA, "HEIC", "image/heic");
            if (matches(b, 8, "avif")) return magic(Category.MEDIA, "AVIF", "image/avif");
            if (matches(b, 8, "M4A ")) return magic(Category.MEDIA, "M4A", "audio/mp4");
            return magic(Category.MEDIA, "MP4", "video/mp4");
        }
        if (at(b, 0, 26, 69, 223, 163)) return magic(Category.MEDIA, "Matroska", "video/x-matroska");

        if (lower.endsWith(".rbs")) {
            return new FileFormat(Category.SNAPSHOT, "RBS", null, null, null, Confidence.LOW, true);
        }
        boolean textHint = mime.startsWith("text/") || mime.endsWith("/json") || mime.endsWith("/xml")
                || (" txt md markdown htm json xml csv yaml yml ini cfg conf log java kt rs c cpp h js ts html css "
                + "py sh sql toml gradle properties gitignore dockerfile go lua php rb js ts ").contains(" " + ext + " ");
        if (at(b, 0, 255, 254, 0, 0) || at(b, 0, 0, 0, 254, 255)) {
            return magic(Category.BINARY, "UTF-32", null);
        }
        String enc = at(b, 0, 255, 254) ? "UTF-16LE" : at(b, 0, 254, 255) ? "UTF-16BE" : "UTF-8";
        boolean utf16 = !enc.equals("UTF-8");
        boolean bom = utf16 || at(b, 0, 239, 187, 191);
        int bad = 0;
        int zero = 0;
        int lf = 0;
        int crlf = 0;
        int prev = 0;
        for (byte value : b) {
            int c = value & 255;
            if (c == 0) zero++;
            if (c < 32 && c != 9 && c != 10 && c != 13 && c != 12) bad++;
            if (c == 10) {
                lf++;
                if (prev == 13) crlf++;
            }
            prev = c;
        }
        if (utf16) {
            lf = crlf = 0;
            prev = 0;
            for (int i = 2; i + 1 < b.length; i += 2) {
                int c = enc.endsWith("LE") ? (b[i] & 255) | (b[i + 1] & 255) << 8
                        : (b[i + 1] & 255) | (b[i] & 255) << 8;
                if (c == 10) {
                    lf++;
                    if (prev == 13) crlf++;
                }
                prev = c;
            }
        }
        boolean valid = utf16 || StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b),
                java.nio.CharBuffer.allocate(b.length), !more).isUnderflow();
        if (!utf16 && (zero > 0 || bad * 50 > b.length)) {
            return magic(Category.BINARY, "BIN", null);
        }
        if (b.length == 0 && !textHint) {
            return new FileFormat(Category.BINARY, "0 B", null, null, null, Confidence.LOW, true);
        }
        if (!valid && !textHint) {
            return new FileFormat(Category.BINARY, "BIN", null, null, null, Confidence.LOW, true);
        }
        String ending = crlf == 0 ? "LF" : crlf == lf ? "CRLF" : "Mixed";
        return new FileFormat(Category.TEXT, "Text", "text/plain", valid ? enc : null, ending,
                !valid || b.length == 0 ? Confidence.LOW : bom || textHint ? Confidence.HIGH
                        : Confidence.MEDIUM, locked);
    }
}
