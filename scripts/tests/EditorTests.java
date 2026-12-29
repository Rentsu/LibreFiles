package io.librefiles.app;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;

public final class EditorTests {
    static int count;

    static void check(boolean passed) {
        if (!passed) throw new AssertionError("Check " + count);
        count++;
    }

    static void bad(byte[] input) {
        try {
            AndroidXml.read(input);
            throw new AssertionError("Malformed binary XML accepted");
        } catch (IOException expected) {
            count++;
        }
    }

    static void xml() throws IOException {
        for (String name : new String[]{"axml8.xml", "axml16.xml"}) {
            File file = new File("fixtures", name);
            byte[] input = Files.readAllBytes(file.toPath());
            String decoded = AndroidXml.read(input);
            check(decoded.startsWith("<manifest"));
            check(decoded.contains("xmlns:android=\"http://schemas.android.com/apk/res/android\""));
            check(decoded.contains("package=\"io.librefiles.sample\""));
            check(decoded.contains("android:versionCode=\"7\""));
            check(decoded.contains("android:label=\"A &amp; B\""));
            check(decoded.contains("android:debuggable=\"false\""));
            check(decoded.endsWith("</manifest>"));
            check(FileFormat.inspect(file, null).readOnly);
            check(FileFormat.inspect(file, null).viewer == FileFormat.Viewer.EDITOR);
            try {
                TextDocument.load(file, null);
                throw new AssertionError("Binary XML opened as editable");
            } catch (IOException expected) {
                count++;
            }
            for (int n : new int[]{0, 7, 8, 24, input.length - 1}) {
                byte[] damaged = Arrays.copyOf(input, n);
                if (n >= 8) {
                    damaged[4] = (byte)n;
                    damaged[5] = (byte)(n >> 8);
                }
                bad(damaged);
            }
            for (int n : new int[]{8, 12, 16, 28, 36}) {
                byte[] damaged = input.clone();
                Arrays.fill(damaged, n, n + 4, (byte)255);
                bad(damaged);
            }
        }
        SafeArchive a = SafeArchive.list(new File("fixtures/manifest.zip"), SafeArchive.QUIET);
        check(AndroidXml.read(a.preview("AndroidManifest.xml", SafeArchive.QUIET)).contains("android:label"));
        List<String> tokens = new ArrayList<>();
        String xml = "<manifest android:name=\"x>y\">\n<!--test-->\n<application enabled='true' /></manifest>";
        XmlSyntax.scan(xml, new XmlSyntax.Sink() {
            public void token(int start, int end, XmlSyntax.Kind kind) {
                tokens.add(kind + ":" + xml.substring(start, end));
            }
        });
        check(tokens.contains("TAG:manifest"));
        check(tokens.contains("PREFIX:android:"));
        check(tokens.contains("ATTRIBUTE:name"));
        check(tokens.contains("VALUE:\"x>y\""));
        check(tokens.contains("COMMENT:<!--test-->"));
        check(tokens.contains("VALUE:'true'"));
        XmlSyntax.scan("<a android:name=\"unfinished", new XmlSyntax.Sink() {
            public void token(int start, int end, XmlSyntax.Kind kind) {
                check(start < end && end <= 27);
            }
        });
    }

    static void lines() {
        LineIndex lines = new LineIndex();
        lines.reset("abcd\nxy\n");
        check(lines.count() == 3);
        check(lines.number(0) == 1 && lines.number(3) == 1);
        check(lines.isStart(0) && !lines.isStart(2));
        check(lines.start(2) == 5 && lines.isStart(5));
        check(lines.number(7) == 2 && lines.number(8) == 3);
        check(lines.start(99) == 8);
        lines.reset("");
        check(lines.count() == 1 && lines.start(1) == 0);
        lines.reset("\n".repeat(20000));
        check(lines.number(20000) == 20001);
    }

    static void search() {
        EditorSearch s = new EditorSearch("android Android ANDROID", "android", false, false);
        check(s.count == 3 && s.start(1) == 8 && s.end(1) == 15);
        check(s.nearest(11, false) == 2 && s.nearest(0, true) == 2);
        check(s.step(0, true) == 2 && s.step(2, false) == 0);
        check(s.replacement("$1", -1).equals("$1 $1 $1"));
        check(new EditorSearch("android Android", "android", false, true).count == 1);
        check(new EditorSearch("a.b axb", "a.b", false, true).count == 1);
        EditorSearch regex = new EditorSearch("a1 a2", "a(\\d)", true, true);
        check(regex.replacement("b$1", -1).equals("b1 b2"));
        check(regex.replacement("b$1", 1).equals("b2"));
        check(new EditorSearch("abc\nxyz", "^", true, true).count == 2);
        check(new EditorSearch("abc", "x", true, true).nearest(0, false) == -1);
        try {
            new EditorSearch("x", "[", true, false);
            throw new AssertionError("Invalid regex accepted");
        } catch (java.util.regex.PatternSyntaxException expected) {
            count++;
        }
        EditorSearch many = new EditorSearch("a".repeat(10001), "a", false, false);
        check(many.limited && many.count == 10000);
        try {
            many.replacement("b", -1);
            throw new AssertionError("Partial replace all");
        } catch (EditorSearch.Limit expected) {
            count++;
        }
    }

    static void history() {
        EditorHistory history = new EditorHistory();
        check(!history.dirty() && !history.canUndo());
        history.record(0, "abc", "def");
        check(history.canUndo() && history.dirty());
        history.saved(history.revision());
        check(!history.dirty());
        check(history.step(true).before.equals("abc") && history.dirty());
        check(history.canRedo() && history.step(false).after.equals("def"));
        check(!history.dirty());
        history.step(true);
        history.record(0, "abc", "ghi");
        check(!history.canRedo() && history.dirty());
        history.reset();
        check(!history.canUndo() && !history.dirty());
    }

    public static void main(String[] args) throws Exception {
        xml();
        lines();
        search();
        history();
        System.out.println(count + " editor checks passed.");
    }
}
