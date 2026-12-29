package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.graphics.Color;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.SeekBar;

import java.util.Locale;

final class EditorColor implements SeekBar.OnSeekBarChangeListener {
    private final View swatch;
    private final EditText hex;
    private final SeekBar hue;
    private final SeekBar saturation;
    private final SeekBar brightness;
    private final View view;

    private EditorColor(Activity host) {
        view = host.getLayoutInflater().inflate(R.layout.dialog_color, null);
        swatch = view.findViewById(R.id.color_swatch);
        hex = view.findViewById(R.id.color_hex);
        hue = view.findViewById(R.id.color_hue);
        saturation = view.findViewById(R.id.color_saturation);
        brightness = view.findViewById(R.id.color_brightness);
        hue.setOnSeekBarChangeListener(this);
        saturation.setOnSeekBarChangeListener(this);
        brightness.setOnSeekBarChangeListener(this);
        hex.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String value = s.toString();
                if (!value.matches("#[0-9a-fA-F]{6}")) return;
                int color = Color.parseColor(value);
                float[] hsv = new float[3];
                Color.colorToHSV(color, hsv);
                hue.setProgress(Math.round(hsv[0]));
                saturation.setProgress(Math.round(hsv[1] * 100));
                brightness.setProgress(Math.round(hsv[2] * 100));
                swatch.setBackgroundColor(color);
            }
        });
        hex.setText("#2962FF");
    }

    static void show(final Activity host, final EditText editor) {
        final EditorColor picker = new EditorColor(host);
        final AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle(R.string.ed_color_label)
                .setView(picker.view)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null)
                .show();
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String value = picker.hex.getText().toString();
                if (!value.matches("#[0-9a-fA-F]{6}")) {
                    picker.hex.setError(host.getString(R.string.ed_color_error));
                    return;
                }
                int a = Math.max(0, editor.getSelectionStart());
                int b = Math.max(0, editor.getSelectionEnd());
                int start = Math.min(a, b);
                editor.getText().replace(start, Math.max(a, b), value.toUpperCase(Locale.ROOT));
                editor.setSelection(start + value.length());
                dialog.dismiss();
            }
        });
    }

    @Override
    public void onProgressChanged(SeekBar bar, int value, boolean user) {
        if (!user) return;
        float[] hsv = {hue.getProgress(), saturation.getProgress() / 100f, brightness.getProgress() / 100f};
        int color = Color.HSVToColor(hsv);
        hex.setText(String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF));
        hex.setSelection(hex.length());
    }

    @Override public void onStartTrackingTouch(SeekBar bar) {}
    @Override public void onStopTrackingTouch(SeekBar bar) {}
}
