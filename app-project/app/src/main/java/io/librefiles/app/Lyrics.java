package io.librefiles.app;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bounded, local LRC sidecars only. Never fetch lyrics or interpret tags as markup. */
final class Lyrics {
    private static final Pattern TIME = Pattern.compile("\\[(\\d{1,3}):([0-5]\\d)(?:[.:](\\d{1,3}))?\\]");
    private final TreeMap<Integer, String> lines = new TreeMap<>();

    static Lyrics load(File audio) throws IOException {
        String name = audio.getName();
        int dot = name.lastIndexOf('.');
        if (dot < 1) return new Lyrics();
        File sidecar = new File(audio.getParentFile(), name.substring(0, dot) + ".lrc");
        if (!sidecar.isFile()) return new Lyrics();
        FileSafety.checked(sidecar);
        return parse(PreviewText.load(sidecar, "UTF-8"));
    }

    static Lyrics parse(String text) {
        Lyrics result = new Lyrics();
        for (String line : text.split("\n")) {
            Matcher time = TIME.matcher(line);
            int end = 0;
            while (time.find(end) && time.start() == end) end = time.end();
            if (end == 0) continue;
            String caption = line.substring(end).trim();
            if (caption.length() > 512) continue;
            time.region(0, end);
            while (time.find()) {
                String fraction = time.group(3);
                int millis = fraction == null ? 0 : Integer.parseInt((fraction + "00").substring(0, 3));
                int seconds = Integer.parseInt(time.group(1)) * 60 + Integer.parseInt(time.group(2));
                result.lines.put(seconds * 1000 + millis, caption);
                if (result.lines.size() >= 4000) return result;
            }
        }
        return result;
    }

    String at(int position) {
        Map.Entry<Integer, String> current = lines.floorEntry(position);
        return current == null ? "" : current.getValue();
    }
}
