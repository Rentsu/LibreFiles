package io.librefiles.app;

import io.librefiles.app.engine.FileEntry;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Stateless playback calculations and a bounded playlist in the active pane's order. */
final class VideoPlayback {
    static final int BACK_MS = -10000;
    static final int FORWARD_MS = 15000;
    static final int MAX_PATH_CHARS = 32768;
    private static final int NEIGHBORS = 250;

    private VideoPlayback() {
    }

    static String clock(int millis) {
        int seconds = Math.max(0, millis) / 1000;
        if (seconds >= 3600) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    static int seek(int position, int delta, int duration) {
        return (int) Math.max(0L, Math.min((long) duration, (long) position + delta));
    }

    static ArrayList<String> playlist(List<FileEntry> rows, String selected) {
        ArrayList<String> result = new ArrayList<>();
        result.add(selected);
        int current = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (selected.equals(rows.get(i).path)) {
                current = i;
                break;
            }
        }
        String parent = new File(selected).getParent();
        if (current < 0 || parent == null) return result;
        // Bound the intent payload even when the active folder contains thousands of videos.
        int remaining = MAX_PATH_CHARS - selected.length();
        for (int direction : new int[]{-1, 1}) {
            int budget = remaining / 2;
            int count = 0;
            for (int i = current + direction; i >= 0 && i < rows.size(); i += direction) {
                FileEntry row = rows.get(i);
                if (row.isDir || row.isSymlink || !PaneTransfer.isLocal(row.path)
                        || !videoName(row.ext()) || !parent.equals(new File(row.path).getParent())) continue;
                if (row.path.length() > budget || count == NEIGHBORS) break;
                if (direction < 0) result.add(0, row.path);
                else result.add(row.path);
                budget -= row.path.length();
                count++;
            }
        }
        return result;
    }

    private static boolean videoName(String ext) {
        switch (ext) {
            case "mp4": case "m4v": case "mov": case "mkv": case "webm":
            case "3gp": case "3g2": case "avi": case "mpg": case "mpeg":
                return true;
            default:
                return false;
        }
    }

    static String verify(File file) throws IOException {
        FileSafety.checked(file);
        FileFormat info = FileFormat.inspect(file, Util.mimeFor(file.getName()));
        if (info.category != FileFormat.Category.MEDIA || info.mime == null
                || !info.mime.startsWith("video/")) throw new IOException("Not a video");
        return info.mime;
    }
}
