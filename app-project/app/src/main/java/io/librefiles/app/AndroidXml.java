package io.librefiles.app;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Read-only Android binary XML preview. Never loads APK code or resolves external resources. */
final class AndroidXml {
    static final int MAX_INPUT = 2 * 1024 * 1024;
    private static final int MAX_OUTPUT = 512 * 1024;
    private static final int MAX_STRINGS = 32768;
    private static final int MAX_DEPTH = 96;
    private final ByteBuffer data;
    private final StringBuilder output = new StringBuilder();
    private final ArrayDeque<String> elements = new ArrayDeque<>();
    private final Map<Integer, String> prefixes = new HashMap<>();
    private final Map<Integer, String> declarations = new LinkedHashMap<>();
    private String[] strings;
    private boolean root;

    private AndroidXml(byte[] bytes) {
        data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    static boolean matches(byte[] bytes) {
        return bytes.length >= 8 && bytes[0] == 3 && bytes[1] == 0 && bytes[2] == 8 && bytes[3] == 0;
    }

    static String read(byte[] bytes) throws IOException {
        if (!matches(bytes) || bytes.length > MAX_INPUT) throw invalid();
        return new AndroidXml(bytes).decode();
    }

    private static IOException invalid() {
        return new IOException("Invalid or unsupported Android binary XML.");
    }

    private int u16(int at) {
        return data.getShort(at) & 65535;
    }

    private String decode() throws IOException {
        if (data.getInt(4) != data.limit()) throw invalid();
        int pos = 8;
        while (pos < data.limit()) {
            if (data.limit() - pos < 8) throw invalid();
            int type = u16(pos);
            int header = u16(pos + 2);
            int size = data.getInt(pos + 4);
            if (header < 8 || size < header || size > data.limit() - pos) throw invalid();
            int end = pos + size;
            if (type == 1) {
                if (strings != null || header < 28) throw invalid();
                pool(pos, header, end);
            } else if (type != 0x180) {
                if (strings == null || header != 16 || size < 24) throw invalid();
                node(type, pos + header, end);
            }
            pos = end;
        }
        if (!root || !elements.isEmpty() || !declarations.isEmpty() || !prefixes.isEmpty()) throw invalid();
        return output.toString();
    }

    private void pool(int pos, int header, int end) throws IOException {
        int count = data.getInt(pos + 8);
        int start = data.getInt(pos + 20);
        boolean utf8 = (data.getInt(pos + 16) & 256) != 0;
        if (count < 1 || count > MAX_STRINGS || start < header + count * 4 || start >= end - pos) {
            throw invalid();
        }
        strings = new String[count];
        int budget = MAX_INPUT;
        for (int i = 0; i < count; i++) {
            int offset = data.getInt(pos + header + i * 4);
            if (offset < 0 || offset >= end - pos - start) throw invalid();
            int p = pos + start + offset;
            int length;
            if (utf8) {
                if (p + 2 > end) throw invalid();
                p += (data.get(p) & 128) == 0 ? 1 : 2;
                if (p >= end) throw invalid();
                length = data.get(p++) & 255;
                if (length > 127) {
                    if (p >= end) throw invalid();
                    length = (length & 127) * 256 + (data.get(p++) & 255);
                }
            } else {
                if (p + 2 > end) throw invalid();
                length = u16(p);
                p += 2;
                if (length > 32767) throw invalid();
                length *= 2;
            }
            int tail = utf8 ? 1 : 2;
            if (length > end - p - tail || (budget -= length) < 0
                    || data.get(p + length) != 0 || (!utf8 && data.get(p + length + 1) != 0)) {
                throw invalid();
            }
            strings[i] = (utf8 ? StandardCharsets.UTF_8 : StandardCharsets.UTF_16LE).newDecoder()
                    .decode(ByteBuffer.wrap(data.array(), p, length)).toString();
        }
    }

    private String string(int index) throws IOException {
        if (index < 0 || index >= strings.length) throw invalid();
        return strings[index];
    }

    private String name(int ns, int id) throws IOException {
        String local = string(id);
        String prefix = ns == -1 ? "" : prefixes.get(ns);
        if (prefix == null || local.isEmpty() || local.length() > 512) throw invalid();
        return prefix.isEmpty() ? local : prefix + ":" + local;
    }

    private void add(String text) throws IOException {
        if (text.length() > MAX_OUTPUT - output.length()) throw invalid();
        output.append(text);
    }

    private void indent(int depth) throws IOException {
        add("\n");
        for (int i = 0; i < depth; i++) add("    ");
    }

    private void node(int type, int p, int end) throws IOException {
        int first = data.getInt(p);
        int second = data.getInt(p + 4);
        switch (type) {
            case 0x100:
                String prefix = first == -1 ? "" : string(first);
                if (prefix.length() > 256 || prefixes.size() > 256 || prefixes.containsKey(second)) {
                    throw invalid();
                }
                prefixes.put(second, prefix);
                declarations.put(second, prefix);
                break;
            case 0x101:
                if (prefixes.remove(second) == null) throw invalid();
                break;
            case 0x102:
                if (end - p < 20 || elements.size() >= MAX_DEPTH) throw invalid();
                if (elements.isEmpty()) {
                    if (root) throw invalid();
                    root = true;
                } else {
                    indent(elements.size());
                }
                String tag = name(first, second);
                add("<" + tag);
                elements.push(tag);
                for (Map.Entry<Integer, String> e : declarations.entrySet()) {
                    indent(elements.size());
                    String key = e.getValue().isEmpty() ? "xmlns" : "xmlns:" + e.getValue();
                    add(key + "=\"" + escape(string(e.getKey())) + "\"");
                }
                declarations.clear();
                int start = u16(p + 8);
                int stride = u16(p + 10);
                int count = u16(p + 12);
                if (start < 20 || stride < 20 || count > 2048 || start + (long) count * stride > end - p) {
                    throw invalid();
                }
                for (int i = 0; i < count; i++) {
                    int a = p + start + i * stride;
                    if (u16(a + 12) != 8) throw invalid();
                    indent(elements.size());
                    add(name(data.getInt(a), data.getInt(a + 4)) + "=\"" + escape(value(a)) + "\"");
                }
                add(">");
                break;
            case 0x103:
                if (elements.isEmpty() || !elements.pop().equals(name(first, second))) throw invalid();
                indent(elements.size());
                add("</" + name(first, second) + ">");
                break;
            case 0x104:
                if (elements.isEmpty()) throw invalid();
                add(escape(string(first)));
                break;
            default:
                throw invalid();
        }
    }

    private String value(int a) throws IOException {
        int raw = data.getInt(a + 8);
        if (raw != -1) return string(raw);
        int type = data.get(a + 15) & 255;
        int bits = data.getInt(a + 16);
        switch (type) {
            case 0: return "";
            case 1: return String.format(Locale.US, "@0x%08X", bits);
            case 2: return String.format(Locale.US, "?0x%08X", bits);
            case 3: return string(bits);
            case 4: return Float.toString(Float.intBitsToFloat(bits));
            case 16: return Integer.toString(bits);
            case 18: return bits == 0 ? "false" : "true";
            case 28: case 29: case 30: case 31: return String.format(Locale.US, "#%08X", bits);
            default: return String.format(Locale.US, "0x%08X", bits);
        }
    }

    private static String escape(String value) throws IOException {
        if (value.length() > MAX_OUTPUT) throw invalid();
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
