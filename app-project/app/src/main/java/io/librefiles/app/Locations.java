package io.librefiles.app;

import android.content.Context;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Persisted navigation state: bookmarks, recent locations, and per-pane
 * back/forward history. The preference format uses one path per line.
 */
public final class Locations {
    private static final String BOOKMARKS = "bookmarks";
    private static final String RECENTS = "recents";
    static final int MAX = 30;

    private static List<String> load(Context c, String key) {
        String raw = prefs(c).getString(key, "");
        List<String> out = new ArrayList<>();
        for (String s : raw.split("\n")) {
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    private static void save(Context c, String key, List<String> v) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(v.size(), MAX); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(v.get(i));
        }
        prefs(c).edit().putString(key, sb.toString()).apply();
    }

    private static android.content.SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
    }

    public static List<String> bookmarks(Context c) {
        return load(c, BOOKMARKS);
    }

    public static boolean isBookmarked(Context c, String path) {
        return bookmarks(c).contains(path);
    }

    public static void toggleBookmark(Context c, String path) {
        LinkedHashSet<String> set = new LinkedHashSet<>(bookmarks(c));
        if (!set.remove(path)) {
            set.add(path);
        }
        save(c, BOOKMARKS, new ArrayList<>(set));
    }

    static boolean addBookmarks(Context c, List<String> paths) {
        LinkedHashSet<String> set = new LinkedHashSet<>(bookmarks(c));
        for (String path : paths) {
            if (path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0) {
                return false;
            }
            set.add(path);
            if (set.size() > MAX) {
                return false;
            }
        }
        save(c, BOOKMARKS, new ArrayList<>(set));
        return true;
    }

    public static List<String> recents(Context c) {
        return load(c, RECENTS);
    }

    public static void pushRecent(Context c, String path) {
        if (path.startsWith("/") && path.indexOf('\n') < 0) {
            List<String> list = recents(c);
            list.remove(path);
            list.add(0, path);
            save(c, RECENTS, list);
        }
    }

    /** Storage roots available for browsing (file API side). */
    public static List<String> storageRoots(Context c) {
        List<String> out = new ArrayList<>();
        java.io.File ext = android.os.Environment.getExternalStorageDirectory();
        if (ext != null) {
            out.add(ext.getAbsolutePath());
        }
        java.io.File[] secondaries = c.getExternalFilesDirs(null);
        if (secondaries != null) {
            for (java.io.File f : secondaries) {
                if (f != null) {
                    // /storage/emulated/0/Android/data/io.librefiles.app/files → root of that volume
                    String path = f.getAbsolutePath();
                    int idx = path.indexOf("/Android/data/");
                    if (idx > 0) {
                        out.add(path.substring(0, idx));
                    }
                }
            }
        }
        return out;
    }

    private Locations() {
    }
}
