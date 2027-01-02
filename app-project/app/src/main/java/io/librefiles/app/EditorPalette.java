package io.librefiles.app;

import android.content.Context;
import android.content.res.Resources;
import android.content.res.TypedArray;

/** Editor-only colors. Persist the resource name, not a position in the list. */
final class EditorPalette {
    final String key;
    final String label;
    final int paper;
    final int ink;
    final int tag;
    final int attribute;
    final int prefix;
    final int value;
    final int comment;
    final int number;
    final int line;
    final int search;
    final int selection;

    private EditorPalette(Context context) {
        key = "system";
        label = context.getString(R.string.ed_palette_system);
        boolean dark = Prefs.darkTheme(context);
        TypedArray theme = context.obtainStyledAttributes(new int[]{
                android.R.attr.colorBackground, android.R.attr.textColorPrimary});
        try {
            paper = theme.getColor(0, context.getColor(dark
                    ? R.color.lf_background_dark : R.color.lf_background_light));
            ink = theme.getColor(1, context.getColor(dark ? R.color.lf_text_dark : R.color.lf_text_light));
        } finally {
            theme.recycle();
        }
        tag = context.getColor(dark ? R.color.ed_tag_dark : R.color.ed_tag_light);
        attribute = context.getColor(dark ? R.color.ed_attr_dark : R.color.ed_attr_light);
        prefix = context.getColor(dark ? R.color.ed_prefix_dark : R.color.ed_prefix_light);
        value = context.getColor(dark ? R.color.ed_value_dark : R.color.ed_value_light);
        comment = context.getColor(dark ? R.color.ed_comment_dark : R.color.ed_comment_light);
        number = context.getColor(dark ? R.color.ed_number_dark : R.color.ed_number_light);
        line = context.getColor(dark ? R.color.ed_current_dark : R.color.ed_current_light);
        search = context.getColor(dark ? R.color.ed_hit_dark : R.color.ed_hit_light);
        selection = context.getColor(R.color.lf_selection_background);
    }

    private EditorPalette(Resources resources, int id) {
        key = resources.getResourceEntryName(id);
        TypedArray colors = resources.obtainTypedArray(id);
        try {
            label = colors.getString(0);
            paper = colors.getColor(1, 0);
            ink = colors.getColor(2, 0);
            tag = colors.getColor(3, ink);
            attribute = colors.getColor(4, ink);
            prefix = colors.getColor(5, ink);
            value = colors.getColor(6, ink);
            comment = colors.getColor(7, ink);
            number = colors.getColor(8, ink);
            line = colors.getColor(9, paper);
            search = colors.getColor(10, paper);
            selection = colors.getColor(11, paper);
        } finally {
            colors.recycle();
        }
    }

    static EditorPalette[] load(Context context) {
        Resources resources = context.getResources();
        TypedArray list = resources.obtainTypedArray(R.array.ed_palette_list);
        try {
            EditorPalette[] choices = new EditorPalette[list.length() + 1];
            choices[0] = new EditorPalette(context);
            for (int i = 0; i < list.length(); i++) {
                choices[i + 1] = new EditorPalette(resources, list.getResourceId(i, 0));
            }
            return choices;
        } finally {
            list.recycle();
        }
    }

    static int indexOf(EditorPalette[] choices, String key) {
        for (int i = 0; i < choices.length; i++) {
            if (choices[i].key.equals(key)) return i;
        }
        return 0;
    }
}
