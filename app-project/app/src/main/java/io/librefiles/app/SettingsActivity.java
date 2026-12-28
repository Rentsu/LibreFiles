package io.librefiles.app;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import io.librefiles.app.engine.NativeEngine;

/** Settings: theme, accent, file preferences and app information. */
public class SettingsActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        bindThemes();
        bindAccents();
        bindToggle(R.id.confirm_delete, Prefs.confirmDelete(this));
        bindToggle(R.id.verify_copies, Prefs.verifyCopies(this));
        bindToggle(R.id.show_hidden, Prefs.showHidden(this));

        TextView about = findViewById(R.id.about);
        about.setText(getString(R.string.about_text, NativeEngine.engineVersion()));
        about.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View view) {
                Toast.makeText(SettingsActivity.this, R.string.license_summary, Toast.LENGTH_SHORT).show();
                return true;
            }
        });
    }

    private void bindThemes() {
        LinearLayout options = findViewById(R.id.theme_options);
        int[] labels = {R.string.theme_light, R.string.theme_dark, R.string.theme_oled, R.string.theme_system};
        String[] values = {Prefs.THEME_LIGHT, Prefs.THEME_DARK, Prefs.THEME_OLED, Prefs.THEME_SYSTEM};
        for (int i = 0; i < labels.length; i++) {
            final String value = values[i];
            Button option = (Button) getLayoutInflater().inflate(R.layout.item_theme_option, options, false);
            boolean selected = value.equals(Prefs.getTheme(this));
            option.setText(getString(labels[i]));
            option.setActivated(selected);
            if (selected) {
                option.setTypeface(null, Typeface.BOLD);
                option.setContentDescription(getString(R.string.option_selected, option.getText()));
            }
            option.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (!value.equals(Prefs.getTheme(SettingsActivity.this))) {
                        Prefs.setTheme(SettingsActivity.this, value);
                        recreate();
                    }
                }
            });
            options.addView(option);
        }
    }

    private void bindAccents() {
        LinearLayout options = findViewById(R.id.accent_options);
        String[] names = getResources().getStringArray(R.array.accent_names);
        for (int i = 0; i < Prefs.ACCENTS.length; i++) {
            final int index = i;
            Button option = (Button) getLayoutInflater().inflate(R.layout.item_accent_option, options, false);
            int color = Prefs.ACCENTS[i];
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(color);
            option.setBackground(new InsetDrawable(dot, Icons.dp(this, 8)));
            boolean selected = Prefs.getAccent(this) == index;
            option.setText(selected ? "✓" : "");
            option.setTextColor(Color.luminance(color) > 0.18f ? Color.BLACK : Color.WHITE);
            option.setContentDescription(selected ? getString(R.string.option_selected, names[i]) : names[i]);
            option.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (index != Prefs.getAccent(SettingsActivity.this)) {
                        Prefs.setAccent(SettingsActivity.this, index);
                        recreate();
                    }
                }
            });
            options.addView(option);
        }
    }

    private void bindToggle(int id, boolean checked) {
        Switch option = findViewById(id);
        option.setChecked(checked);
        option.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton button, boolean enabled) {
                if (button.getId() == R.id.confirm_delete) {
                    Prefs.setConfirmDelete(SettingsActivity.this, enabled);
                } else if (button.getId() == R.id.verify_copies) {
                    Prefs.setVerifyCopies(SettingsActivity.this, enabled);
                } else if (button.getId() == R.id.show_hidden) {
                    Prefs.setShowHidden(SettingsActivity.this, enabled);
                }
            }
        });
    }
}
