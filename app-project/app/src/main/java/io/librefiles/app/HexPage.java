package io.librefiles.app;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Locale;

/** Fixed window. The list size never depends on total file size. */
final class HexPage {
    static final int WINDOW = 16384;
    static final int ROW = 16;
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
    final long size;
    final long start;
    final byte[] data;

    private HexPage(long size, long start, byte[] data) {
        this.size = size;
        this.start = start;
        this.data = data;
    }

    static long parseOffset(String input) {
        String value = input.trim();
        boolean hex = value.startsWith("0x") || value.startsWith("0X");
        String digits = hex ? value.substring(2) : value;
        if (!digits.matches(hex ? "[0-9a-fA-F]+" : "[0-9]+")) {
            throw new NumberFormatException("Invalid offset.");
        }
        return Long.parseLong(digits, hex ? 16 : 10);
    }

    static HexPage read(File file, long offset) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            long size = in.length();
            if (offset < 0 || (offset != 0 && offset >= size)) {
                throw new IOException("Offset outside file.");
            }
            long start = offset / WINDOW * WINDOW;
            byte[] bytes = new byte[(int) Math.min(size - start, WINDOW)];
            in.seek(start);
            in.readFully(bytes);
            return new HexPage(size, start, bytes);
        }
    }

    int rows() {
        return (data.length + ROW - 1) / ROW;
    }

    int hexStart(int position) {
        return Math.max(8, Long.toHexString(start + (long) position * ROW).length()) + 2;
    }

    int asciiStart(int position) {
        return hexStart(position) + ROW * 3 + 1;
    }

    int byteAt(int position, int column) {
        int hex = column - hexStart(position);
        int index = hex >= 0 && hex < ROW * 3 ? hex / 3 : column - asciiStart(position);
        if (index < 0 || index >= ROW || position * ROW + index >= data.length) return -1;
        return index;
    }

    String row(int position) {
        int index = position * ROW;
        StringBuilder line = new StringBuilder(String.format(Locale.US, "%08X  ", start + index));
        StringBuilder ascii = new StringBuilder();
        for (int i = 0; i < ROW; i++) {
            if (index + i >= data.length) {
                line.append("   ");
                continue;
            }
            int value = data[index + i] & 255;
            line.append(HEX[value >>> 4]).append(HEX[value & 15]).append(' ');
            ascii.append(value >= 32 && value < 127 ? (char) value : '.');
        }
        return line.append(' ').append(ascii).toString();
    }
}
