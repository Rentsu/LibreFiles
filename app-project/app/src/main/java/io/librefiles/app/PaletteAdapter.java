package io.librefiles.app;

import android.content.Context;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckedTextView;

/** One accessible choice per palette. The short sample is not read as part of the name. */
final class PaletteAdapter extends ArrayAdapter<EditorPalette> {
    PaletteAdapter(Context context, EditorPalette[] choices) {
        super(context, R.layout.item_editor_palette, choices);
    }

    @Override
    public View getView(int position, View recycled, ViewGroup parent) {
        CheckedTextView row = recycled == null
                ? (CheckedTextView) android.view.LayoutInflater.from(getContext())
                        .inflate(R.layout.item_editor_palette, parent, false)
                : (CheckedTextView) recycled;
        EditorPalette item = getItem(position);
        SpannableString sample = new SpannableString("  Aa    " + item.label);
        int flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;
        sample.setSpan(new BackgroundColorSpan(item.paper), 0, 6, flags);
        sample.setSpan(new ForegroundColorSpan(item.tag), 2, 3, flags);
        sample.setSpan(new ForegroundColorSpan(item.value), 3, 4, flags);
        row.setText(sample);
        row.setContentDescription(item.label);
        return row;
    }
}
