package io.librefiles.app;

/** Encodings offered in the editor (matches lf-core encoding.rs SUPPORTED). */
final class SUPPORTED_ENCODINGS {
    static final CharSequence[] list = {
            "UTF-8", "UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE",
            "Shift_JIS", "GB18030", "Big5", "EUC-JP", "EUC-KR",
            "windows-1251", "windows-1252",
    };

    private SUPPORTED_ENCODINGS() {
    }
}
