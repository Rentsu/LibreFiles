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
            0xFF3949AB, // indigo
            0xFF007D93, // cyan
            0xFF0277BD, // sky
            0xFFAD1457, // rose
            0xFF5E35B1, // violet
            0xFFB76B00, // amber
            0xFF5E7E12, // lime
            0xFF6B7214, // olive
            0xFF795548, // brown
            0xFFBF4A3B, // coral
            0xFF455A64, // graphite
            0xFF00695C, // ocean
            0xFF9C2765, // berry
            0xFFA64C18, // copper
    };
    public static final String[] ACCENT_NAMES = {"blue", "teal", "purple", "orange", "red", "green",
            "indigo", "cyan", "sky", "rose", "violet", "amber", "lime",
            "olive", "brown", "coral", "graphite", "ocean", "berry", "copper"};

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

    static boolean showThumbnails(Context c) {
        return prefs(c).getBoolean("show_thumbnails", false);
    }

    static void setShowThumbnails(Context c, boolean enabled) {
        prefs(c).edit().putBoolean("show_thumbnails", enabled).apply();
    }

    public static boolean dualPane(Context c) {
        return prefs(c).getBoolean("dual_pane", c.getResources().getBoolean(R.bool.dual_pane_default));
    }

    public static void setDualPane(Context c, boolean v) {
        prefs(c).edit().putBoolean("dual_pane", v).apply();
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
        return prefs(c).getBoolean("editor_wrap", false);
    }

    public static void setEditorWrap(Context c, boolean v) {
        prefs(c).edit().putBoolean("editor_wrap", v).apply();
    }

    static boolean autoIndent(Context c) {
        return prefs(c).getBoolean("auto_indent", false);
    }

    static void setAutoIndent(Context c, boolean enabled) {
        prefs(c).edit().putBoolean("auto_indent", enabled).apply();
    }

    static int listDensity(Context c) {
        return Math.max(0, Math.min(2, prefs(c).getInt("list_density", 0)));
    }

    static int listFont(Context c) {
        return Math.max(0, Math.min(3, prefs(c).getInt("list_font", 0)));
    }

    static void setListOption(Context c, boolean font, int value) {
        prefs(c).edit().putInt(font ? "list_font" : "list_density", value).apply();
    }

    static int toolbarMask(Context c) {
        return prefs(c).getInt("toolbar", 31) | 1;
    }

    static void setToolbarMask(Context c, int mask) {
        prefs(c).edit().putInt("toolbar", mask | 1).apply();
    }

    static boolean darkTheme(Context c) {
        String theme = getTheme(c);
        return THEME_DARK.equals(theme) || THEME_OLED.equals(theme)
                || "slate".equals(theme) || "forest".equals(theme) || "plum".equals(theme)
                || (THEME_SYSTEM.equals(theme) && (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
    }

    /** Apply the persisted theme + accent to an activity (call before setContentView). */
    public static void applyTheme(Activity a) {
        String t = getTheme(a);
        boolean night = (a.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int base;
        switch (t) {
            case "paper":
                base = R.style.Theme_LibreFiles_Paper;
                break;
            case "mist":
                base = R.style.Theme_LibreFiles_Mist;
                break;
            case "mint":
                base = R.style.Theme_LibreFiles_Mint;
                break;
            case "slate":
                base = R.style.Theme_LibreFiles_Slate;
                break;
            case "forest":
                base = R.style.Theme_LibreFiles_Forest;
                break;
            case "plum":
                base = R.style.Theme_LibreFiles_Plum;
                break;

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
            case 6:
                return R.style.Accent_Indigo;
            case 7:
                return R.style.Accent_Cyan;
            case 8:
                return R.style.Accent_Sky;
            case 9:
                return R.style.Accent_Rose;
            case 10:
                return R.style.Accent_Violet;
            case 11:
                return R.style.Accent_Amber;
            case 12:
                return R.style.Accent_Lime;
            case 13:
                return R.style.Accent_Olive;
            case 14:
                return R.style.Accent_Brown;
            case 15:
                return R.style.Accent_Coral;
            case 16:
                return R.style.Accent_Graphite;
            case 17:
                return R.style.Accent_Ocean;
            case 18:
                return R.style.Accent_Berry;
            case 19:
                return R.style.Accent_Copper;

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
