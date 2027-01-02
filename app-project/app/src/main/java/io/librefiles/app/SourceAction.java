package io.librefiles.app;

import java.util.Locale;

/** Editor hints only. A file name must never override binary detection. */
final class SourceAction {
    enum Kind { NONE, HTML, MARKDOWN, JAVASCRIPT, CODE }

    private static final String CODE_EXTENSIONS =
            " java kt kts groovy scala clj cljs cljc dart go rs zig swift objc cs fs fsx vb "
            + "c cc cpp cxx c++ h hh hpp hxx m mm asm s nasm cu cl glsl hlsl shader "
            + "mjs cjs jsx ts mts cts tsx vue svelte astro coffee elm wat "
            + "py pyw pyx pyi ipynb rb ru php phtml pl pm raku lua luau tcl r rmd jl "
            + "sh bash zsh fish ksh bat cmd ps1 ps1xml vbs ahk awk sed ex exs erl hrl "
            + "hs lhs ml mli sml lisp lsp el scm rkt nim n pas pp d v vhd vhdl sv "
            + "f f90 f95 f03 for cob cbl ada adb ads abap apex cr hx gd haxe pro "
            + "sql psql plsql gql graphql sol move cairo idr agda lean coq "
            + "sass scss less css styl tex typ gradle cmake mk bzl bazel dockerfile ";

    private static final String BLOCKED_EXTENSIONS =
            " apk apks xapk aab dex so dll exe elf class bin jar zip rar 7z tar gz tgz "
            + "xz bz2 zst iso rbs db sqlite sqlite3 pdf png jpg jpeg gif bmp webp mp3 mp4 "
            + "ttf otf wasm keystore jks pem key p12 pfx ";

    private SourceAction() {
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static boolean canOpen(String name) {
        String ext = extension(name);
        return !name.isEmpty() && (ext.isEmpty() || !BLOCKED_EXTENSIONS.contains(" " + ext + " "));
    }

    static Kind detect(String name, CharSequence contents) {
        if (!canOpen(name)) return Kind.NONE;
        String ext = extension(name);
        if ("html".equals(ext) || "htm".equals(ext) || "xhtml".equals(ext)) return Kind.HTML;
        if ("js".equals(ext)) return Kind.JAVASCRIPT;
        if ("md".equals(ext) || "markdown".equals(ext)) return Kind.MARKDOWN;
        if ((!ext.isEmpty() && CODE_EXTENSIONS.contains(" " + ext + " ")) || "Makefile".equalsIgnoreCase(name)
                || "Dockerfile".equalsIgnoreCase(name) || "Rakefile".equalsIgnoreCase(name)) {
            return Kind.CODE;
        }
        if (contents.length() > 2 && contents.charAt(0) == '#' && contents.charAt(1) == '!') {
            return Kind.CODE;
        }
        return Kind.NONE;
    }
}
