package io.librefiles.app;

import android.text.Editable;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.CharacterStyle;
import android.text.style.UpdateAppearance;

/** Paint only. Never replace document characters or clear spans owned by Find or the IME. */
final class EditorInk extends CharacterStyle implements UpdateAppearance {
    private static final int MAX_TOKENS = 12000;
    private final int foreground;
    private final int background;

    private EditorInk(int foreground, int background) {
        this.foreground = foreground;
        this.background = background;
    }

    @Override
    public void updateDrawState(TextPaint paint) {
        if (paint.bgColor != 0) return;
        paint.setColor(foreground);
        if (background != 0) paint.bgColor = background;
    }

    static void clear(Editable text) {
        for (EditorInk span : text.getSpans(0, text.length(), EditorInk.class)) {
            text.removeSpan(span);
        }
    }

    static void color(Editable text, int start, int end, int ink) {
        text.setSpan(new EditorInk(ink, 0), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    static void markup(Editable text, EditorPalette palette, boolean css, boolean html, boolean colors) {
        final String source = text.toString();
        final Painter painter = new Painter(text, source, palette, colors);
        if (css) CssSyntax.scan(source, 0, source.length(), false, palette.paper, painter);
        else XmlSyntax.scan(source, html, painter);
    }

    private static final class Painter implements XmlSyntax.Sink, CssSyntax.Sink {
        private final Editable text;
        private final String source;
        private final EditorPalette palette;
        private final boolean colors;
        private int tokens;

        Painter(Editable text, String source, EditorPalette palette, boolean colors) {
            this.text = text;
            this.source = source;
            this.palette = palette;
            this.colors = colors;
        }

        @Override
        public void token(int start, int end, XmlSyntax.Kind kind) {
            if (tokens >= MAX_TOKENS) return;
            int ink;
            switch (kind) {
                case CSS:
                case INLINE_CSS:
                    CssSyntax.scan(source, start, end, kind == XmlSyntax.Kind.INLINE_CSS, palette.paper, this);
                    return;
                case PREFIX: ink = palette.prefix; break;
                case ATTRIBUTE: ink = palette.attribute; break;
                case VALUE: ink = palette.value; break;
                case COMMENT: ink = palette.comment; break;
                default: ink = palette.tag;
            }
            paint(start, end, ink, 0);
        }

        @Override
        public void token(int start, int end, CssSyntax.Kind kind, int background) {
            if (tokens >= MAX_TOKENS) return;
            int ink;
            switch (kind) {
                case COLOR:
                    if (colors) {
                        paint(start, end, CssSyntax.ink(background), background);
                        return;
                    }
                    ink = palette.value;
                    break;
                case PROPERTY: ink = palette.attribute; break;
                case COMMENT: ink = palette.comment; break;
                case STRING: ink = palette.value; break;
                case NUMBER: ink = palette.number; break;
                case SELECTOR: ink = palette.tag; break;
                default: ink = palette.prefix;
            }
            paint(start, end, ink, 0);
        }

        private void paint(int start, int end, int ink, int fill) {
            text.setSpan(new EditorInk(ink, fill), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            tokens++;
        }
    }
}
