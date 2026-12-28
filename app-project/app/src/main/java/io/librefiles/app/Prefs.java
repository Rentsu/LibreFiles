package io.librefiles.app;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;

/** Settings + theme application. All UI state persists in one SharedPreferences file. */
public final class Prefs {
    public static final String FILE = "librefiles";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";
    public static final String THEME_OLED = "oled";
    public static final String THEME_SYSTEM = "system";

    public static final int[] ACCENTS = {
            0xFF2962FF, // blue
            0xFF00897B, // teal
            0xFF6A1B9A, // purple
            0xFFEF6C00, // orange
            0xFFC62828, // red
            0xFF2E7D32, // green
    };
    public static final String[] ACCENT_NAMES = {"blue", "teal", "purple", "orange", "red", "green"};

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static String getTheme(Context c) {
        return prefs(c).getString("theme", THEME_SYSTEM);
    }

    public static void setTheme(Context c, String v) {
        prefs(c).edit().putString("theme", v).apply();
    }

    public static int getAccent(Context c) {
        return prefs(c).getInt("accent", 0);
    }

    public static void setAccent(Context c, int idx) {
        prefs(c).edit().putInt("accent", idx).apply();
    }

    public static boolean showHidden(Context c) {
        return prefs(c).getBoolean("show_hidden", false);
    }

    public static void setShowHidden(Context c, boolean v) {
        prefs(c).edit().putBoolean("show_hidden", v).apply();
    }

    public static boolean dualPane(Context c) {
        return prefs(c).getBoolean("dual_pane", c.getResources().getBoolean(R.bool.dual_pane_default));
    }

    public static void setDualPane(Context c, boolean v) {
        prefs(c).edit().putBoolean("dual_pane", v).apply();
    }

    public static boolean confirmDelete(Context c) {
        return prefs(c).getBoolean("confirm_delete", true);
    }

    public static void setConfirmDelete(Context c, boolean v) {
        prefs(c).edit().putBoolean("confirm_delete", v).apply();
    }

    public static boolean verifyCopies(Context c) {
        return prefs(c).getBoolean("verify_copies", true);
    }

    public static void setVerifyCopies(Context c, boolean v) {
        prefs(c).edit().putBoolean("verify_copies", v).apply();
    }

    public static int sortKey(Context c) {
        return prefs(c).getInt("sort_key", 0);
    }

    public static boolean sortReverse(Context c) {
        return prefs(c).getBoolean("sort_reverse", false);
    }

    public static void setSortOrder(Context c, int key, boolean reverse) {
        prefs(c).edit().putInt("sort_key", key).putBoolean("sort_reverse", reverse).apply();
    }

    public static boolean gridMode(Context c) {
        return prefs(c).getBoolean("grid_mode", false);
    }

    public static void setGridMode(Context c, boolean v) {
        prefs(c).edit().putBoolean("grid_mode", v).apply();
    }

    public static int editorFontSize(Context c) {
        return prefs(c).getInt("editor_font_size", 14);
    }

    public static void setEditorFontSize(Context c, int v) {
        prefs(c).edit().putInt("editor_font_size", v).apply();
    }

    public static boolean editorWrap(Context c) {
        return prefs(c).getBoolean("editor_wrap", true);
    }

    public static void setEditorWrap(Context c, boolean v) {
        prefs(c).edit().putBoolean("editor_wrap", v).apply();
    }

    /** Apply the persisted theme + accent to an activity (call before setContentView). */
    public static void applyTheme(Activity a) {
        String t = getTheme(a);
        boolean night = (a.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int base;
        switch (t) {
            case THEME_LIGHT:
                base = R.style.Theme_LibreFiles_Light;
                break;
            case THEME_DARK:
                base = R.style.Theme_LibreFiles_Dark;
                break;
            case THEME_OLED:
                base = R.style.Theme_LibreFiles_Oled;
                break;
            default:
                if (night) {
                    // OLED preference honours pure black even under system dark.
                    base = getTheme(a).equals(THEME_SYSTEM) && isTrueOled(a)
                            ? R.style.Theme_LibreFiles_Oled
                            : R.style.Theme_LibreFiles_Dark;
                } else {
                    base = R.style.Theme_LibreFiles_Light;
                }
        }
        a.setTheme(base);
        a.getTheme().applyStyle(accentStyle(getAccent(a)), true);
    }

    private static boolean isTrueOled(Context c) {
        return false; // system mode maps to the regular dark theme
    }

    public static int accentStyle(int idx) {
        switch (idx) {
            case 1:
                return R.style.Accent_Teal;
            case 2:
                return R.style.Accent_Purple;
            case 3:
                return R.style.Accent_Orange;
            case 4:
                return R.style.Accent_Red;
            case 5:
                return R.style.Accent_Green;
            default:
                return R.style.Accent_Blue;
        }
    }

    private Prefs() {
    }
}
