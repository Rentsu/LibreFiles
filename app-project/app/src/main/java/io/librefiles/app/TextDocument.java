package io.librefiles.app;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharacterCodingException;
import java.util.Arrays;

/** Strict codec: never turn malformed input into replacement characters on save. */
final class TextDocument {
    final SafeWrite.Revision revision;
    final String text;
    final String encoding;
    final String ending;
    final byte[] bom;

    private TextDocument(SafeWrite.Revision revision, String text, String encoding,
            String ending, byte[] bom) {
        this.revision = revision;
        this.text = text;
        this.encoding = encoding;
        this.ending = ending;
        this.bom = bom;
    }

    static final int SHARED_LIMIT = 1024 * 1024;

    static TextDocument blank() {
        return new TextDocument(null, "", "UTF-8", "LF", new byte[0]);
    }

    static TextDocument readShared(InputStream input, String name, SafeWrite.Cancel cancel) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            cancel.check();
            if (out.size() + count > SHARED_LIMIT) throw new IOException("Open (SAF) supports up to 1 MiB.");
            out.write(buffer, 0, count);
        }
        cancel.check();
        return decode(name, out.toByteArray(), null, null);
    }

    static String preview(File file, String encoding) throws IOException {
        if (encoding == null) throw new CharacterCodingException();
        int length = (int) Math.min(file.length(), 256 * 1024);
        byte[] bytes = new byte[length];
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            in.readFully(bytes);
        }
        java.nio.charset.CharsetDecoder decoder = Charset.forName(encoding).newDecoder();
        CharBuffer out = CharBuffer.allocate(length);
        java.nio.charset.CoderResult result = decoder.decode(ByteBuffer.wrap(bytes), out, false);
        if (result.isError()) result.throwException();
        out.flip();
        if (out.length() > 0 && out.get(0) == '\ufeff') out.position(1);
        return out.toString();
    }

    static TextDocument load(File file, String choice) throws IOException {
        if (!file.isFile() || file.length() > SafeWrite.MAX) {
            throw new IOException("Cannot load file for editing.");
        }
        long time = file.lastModified();
        byte[] bytes = new byte[(int) file.length()];
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            in.readFully(bytes);
            if (in.read() != -1 || file.lastModified() != time) {
                throw new IOException("File changed while opening.");
            }
        }
        SafeWrite.Revision rev = new SafeWrite.Revision(file, SafeWrite.hash(bytes), time, bytes.length);
        return decode(file.getName(), bytes, choice, rev);
    }

    private static TextDocument decode(String name, byte[] bytes, String choice, SafeWrite.Revision rev)
            throws IOException {
        FileFormat format = FileFormat.detect(name, null,
                Arrays.copyOf(bytes, Math.min(FileFormat.SAMPLE, bytes.length)),
                bytes.length > FileFormat.SAMPLE, false);
        if (AndroidXml.matches(bytes)) throw new IOException("Android XML is read-only.");
        if (format.category != FileFormat.Category.TEXT && bytes.length != 0) {
            throw new IOException("Not a text file. Open in Hex instead.");
        }
        String enc = choice == null ? format.encoding : choice;
        if (enc == null) throw new CharacterCodingException();
        Charset codec = Charset.forName(enc);
        int skip = 0;
        if (enc.equals("UTF-8") && bytes.length >= 3 && bytes[0] == -17
                && bytes[1] == -69 && bytes[2] == -65) {
            skip = 3;
        } else if (enc.startsWith("UTF-16") && bytes.length >= 2 && enc.equals(format.encoding)) {
            skip = 2;
        }
        String raw = codec.newDecoder().decode(ByteBuffer.wrap(bytes, skip, bytes.length - skip)).toString();
        if (raw.indexOf('\0') >= 0) throw new CharacterCodingException();
        boolean lf = false;
        boolean crlf = false;
        boolean cr = false;
        for (int i = 0; i < raw.length(); i++) {
            if (raw.charAt(i) == '\r') {
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '\n') {
                    crlf = true;
                    i++;
                } else {
                    cr = true;
                }
            } else if (raw.charAt(i) == '\n') {
                lf = true;
            }
        }
        String ending = (lf && crlf) || (cr && (lf || crlf)) ? "Mixed"
                : crlf ? "CRLF" : cr ? "CR" : "LF";
        String text = "Mixed".equals(ending) ? raw : raw.replace("\r\n", "\n").replace('\r', '\n');
        return new TextDocument(rev, text, enc, ending, Arrays.copyOf(bytes, skip));
    }

    TextDocument convert(String charset, String lines, String content) throws IOException {
        if (!"LF".equals(lines) && !"CRLF".equals(lines)) {
            throw new IOException("Choose LF or CRLF.");
        }
        byte[] prefix = new byte[0];
        if ("UTF-16LE".equals(charset)) prefix = new byte[]{-1, -2};
        if ("UTF-16BE".equals(charset)) prefix = new byte[]{-2, -1};
        if ("UTF-8".equals(charset) && charset.equals(encoding)) prefix = bom;
        TextDocument converted = new TextDocument(revision, text, charset, lines, prefix);
        converted.encode(content);
        return converted;
    }

    byte[] encode(String content) throws IOException {
        if ("Mixed".equals(ending)) throw new IOException("Mixed line endings: read-only.");
        if (content.length() > SafeWrite.MAX || content.indexOf('\0') >= 0) {
            throw new IOException("Content is too large or contains binary data.");
        }
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        if ("CRLF".equals(ending)) normalized = normalized.replace("\n", "\r\n");
        if ("CR".equals(ending)) normalized = normalized.replace('\n', '\r');
        ByteBuffer encoded = Charset.forName(encoding).newEncoder().encode(CharBuffer.wrap(normalized));
        if (encoded.remaining() + bom.length > SafeWrite.MAX) throw new IOException("File is too large.");
        byte[] result = Arrays.copyOf(bom, encoded.remaining() + bom.length);
        encoded.get(result, bom.length, encoded.remaining());
        return result;
    }

    int cursorAtByte(String content, long offset) throws IOException {
        byte[] data = encode(content);
        if (offset < 0 || offset > data.length) throw new IOException("Offset outside file.");
        if (offset <= bom.length) return 0;
        int length = (int) offset - bom.length;
        ByteBuffer bytes = ByteBuffer.wrap(data, bom.length, length);
        CharBuffer chars = CharBuffer.allocate(length);
        java.nio.charset.CoderResult result = Charset.forName(encoding).newDecoder().decode(bytes, chars, false);
        if (result.isError()) result.throwException();
        int count = 0;
        for (int i = 0; i < chars.position(); i++) {
            if (chars.get(i) != '\n' || i == 0 || chars.get(i - 1) != '\r') count++;
        }
        return count;
    }

    static String indentation(CharSequence text, int offset) {
        int start = offset;
        while (start > 0 && text.charAt(start - 1) != '\n' && text.charAt(start - 1) != '\r') start--;
        int end = start;
        while (end < offset && end - start < 256
                && (text.charAt(end) == ' ' || text.charAt(end) == '\t')) end++;
        return text.subSequence(start, end).toString();
    }

    TextDocument saved(SafeWrite.Commit commit, String content) {
        return new TextDocument(commit.revision, content, encoding, ending, bom);
    }
}
