package io.librefiles.app;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Small shared helpers. */
public final class Util {
    private static final DateTimeFormatter LIST_DATE = DateTimeFormatter.ofPattern("MM-dd", Locale.US);
    private static final DateTimeFormatter FULL_DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US);

    static String listDate(long epochMs) {
        return formatDate(LIST_DATE, epochMs);
    }

    static String fullDate(long epochMs) {
        return formatDate(FULL_DATE, epochMs);
    }

    private static String formatDate(DateTimeFormatter format, long epochMs) {
        return format.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()));
    }

    /** File size string (already in engine row metadata). */
    public static String size(long bytes) {
        return Ops.human(bytes);
    }

    public static String human(long bytes) {
        return Ops.human(bytes);
    }

    /** Truncate text for dialogs. */
    public static String clip(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max) + "…";
    }

    /** Guess an openable MIME type from a filename (framework-safe subset). */
    public static String mimeFor(String name) {
        String e = "";
        int i = name.lastIndexOf('.');
        if (i > 0) {
            e = name.substring(i + 1).toLowerCase(Locale.ROOT);
        }
        switch (e) {
            case "txt": case "md": case "log": case "csv": case "ini": case "conf": case "properties":
                return "text/plain";
            case "html": case "htm":
                return "text/html";
            case "css":
                return "text/css";
            case "js": case "mjs": case "cjs":
                return "text/javascript";
            case "json":
                return "application/json";
            case "xml":
                return "text/xml";
            case "java": case "kt": case "c": case "h": case "cpp": case "rs": case "py": case "sh":
                return "text/plain";
            case "png":
                return "image/png";
            case "jpg": case "jpeg":
                return "image/jpeg";
            case "gif":
                return "image/gif";
            case "webp":
                return "image/webp";
            case "svg":
                return "image/svg+xml";
            case "pdf":
                return "application/pdf";
            case "zip":
                return "application/zip";
            case "apk":
                return "application/vnd.android.package-archive";
            case "mp3":
                return "audio/mpeg";
            case "mp4":
                return "video/mp4";
            case "mkv":
                return "video/x-matroska";
            default:
                return null;
        }
    }

    private Util() {
    }
}
