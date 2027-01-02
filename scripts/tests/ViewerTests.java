package io.librefiles.app;

import io.librefiles.app.engine.FileEntry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Host checks for editor rendering inputs and local video navigation. */
public final class ViewerTests {
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }

    private static void styles() {
        final String html = "<style>#abc {color:#fff;/* #f00 */ background:url(#bad)}</style>"
                + "<p style='color:#1234; border:#ff000080'>#999</p>";
        final List<Integer> colors = new ArrayList<>();
        XmlSyntax.scan(html, true, new XmlSyntax.Sink() {
            @Override
            public void token(int start, int end, XmlSyntax.Kind kind) {
                if (kind != XmlSyntax.Kind.CSS && kind != XmlSyntax.Kind.INLINE_CSS) return;
                CssSyntax.scan(html, start, end, kind == XmlSyntax.Kind.INLINE_CSS,
                        0xff000000, new CssSyntax.Sink() {
                            @Override
                            public void token(int from, int to, CssSyntax.Kind type, int background) {
                                if (type == CssSyntax.Kind.COLOR) colors.add(background);
                            }
                        });
            }
        });
        check(colors.equals(Arrays.asList(0xffffffff, 0xff05090e, 0xff800000)),
                "only CSS values should be swatches; alpha is last");
        check(CssSyntax.ink(0xff000000) == 0xffffffff, "dark swatch");
        check(CssSyntax.ink(0xffffffff) == 0xff000000, "light swatch");
    }

    private static void preview() {
        SourceAction.Kind kind = SourceAction.detect("index.HTML", "");
        check(kind == SourceAction.Kind.HTML, "HTML selection");
        check(SourceAction.detect("archive.zip", "#!/bin/sh") == SourceAction.Kind.NONE, "archive guard");
        String input = "<h1>Test & data</h1>";
        String page = PreviewPage.render(kind, input, false);
        check(page.contains("sandbox=\"\"") && page.contains("script-src 'none'"), "static by default");
        check(page.contains("&lt;h1&gt;Test &amp; data&lt;/h1&gt;"), "escaped srcdoc");
        check(page.contains("width:100%;height:100%"), "sized preview");
        page = PreviewPage.render(kind, input, true);
        check(page.contains("sandbox=\"allow-scripts\"") && !page.contains("allow-same-origin"),
                "isolated scripts");
        check(page.contains("connect-src 'none'") && page.contains("form-action 'none'"), "offline policy");
        check(EditorScroll.limit(40, 100) == 0, "short line");
        check(EditorScroll.bound(100, EditorScroll.limit(160, 80)) == 80, "horizontal scroll limit");
        check(EditorScroll.bound(-10, 100) == 0, "negative scroll");
    }

    private static FileEntry video(String path) {
        return new FileEntry(path.substring(path.lastIndexOf('/') + 1), path, false, 1, 0, false, false, 0);
    }

    private static void playback() {
        check(VideoPlayback.clock(3723000).equals("1:02:03"), "long playback");
        check(VideoPlayback.seek(9000, VideoPlayback.BACK_MS, 12000) == 0, "backward clamp");
        check(VideoPlayback.seek(9000, VideoPlayback.FORWARD_MS, 12000) == 12000, "forward clamp");
        List<FileEntry> rows = Arrays.asList(video("/a/one.mp4"), video("/a/song.mp3"),
                video("/a/two.mp4"), video("/b/other.mov"), video("/a/three.webm"));
        check(VideoPlayback.playlist(rows, "/a/two.mp4").equals(
                Arrays.asList("/a/one.mp4", "/a/two.mp4", "/a/three.webm")), "same folder, pane order");
    }

    public static void main(String[] args) {
        styles();
        preview();
        playback();
        System.out.println(checks + " viewer checks passed.");
    }
}
