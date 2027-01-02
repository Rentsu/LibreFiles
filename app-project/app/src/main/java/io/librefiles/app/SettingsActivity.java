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
        setContentView(R.layout.settings);
        AppWindow.apply(this);
        bindThemes();
        bindAccents();
        bindListOption(R.id.list_density, false);
        bindListOption(R.id.list_font, true);
        findViewById(R.id.toolbar_options).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toolbarOptions(); }
        });
        bindToggle(R.id.verify_copies, Prefs.verifyCopies(this));
        bindToggle(R.id.show_hidden, Prefs.showHidden(this));
        bindToggle(R.id.show_thumbnails, Prefs.showThumbnails(this));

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

    private static final int[] THEME_LABELS = {R.string.theme_light, R.string.theme_dark, R.string.theme_oled, R.string.theme_system,
                R.string.theme_paper, R.string.theme_mist, R.string.theme_mint, R.string.theme_slate, R.string.theme_forest, R.string.theme_plum};
    private static final String[] THEME_KEYS = {Prefs.THEME_LIGHT, Prefs.THEME_DARK, Prefs.THEME_OLED, Prefs.THEME_SYSTEM,
                "paper", "mist", "mint", "slate", "forest", "plum"};

    static void pickTheme(final Activity host) {
        String[] labels = new String[THEME_LABELS.length];
        int selected = 0;
        for (int i = 0; i < labels.length; i++) {
            labels[i] = host.getString(THEME_LABELS[i]);
            if (THEME_KEYS[i].equals(Prefs.getTheme(host))) selected = i;
        }
        new android.app.AlertDialog.Builder(host)
                .setTitle(R.string.workspace_theme)
                .setSingleChoiceItems(labels, selected, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int index) {
                        dialog.dismiss();
                        if (THEME_KEYS[index].equals(Prefs.getTheme(host))) return;
                        Prefs.setTheme(host, THEME_KEYS[index]);
                        host.recreate();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void bindThemes() {
        LinearLayout options = findViewById(R.id.theme_options);
        int[] labels = THEME_LABELS;
        String[] values = THEME_KEYS;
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

    private void bindListOption(int id, final boolean font) {
        android.widget.Spinner choice = findViewById(id);
        choice.setSelection(font ? Prefs.listFont(this) : Prefs.listDensity(this));
        choice.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int index, long id) {
                Prefs.setListOption(SettingsActivity.this, font, index);
            }

            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
    }

    private void toolbarOptions() {
        int mask = Prefs.toolbarMask(this);
        final boolean[] selected = new boolean[4];
        for (int i = 0; i < selected.length; i++) selected[i] = (mask & (2 << i)) != 0;
        String[] labels = {getString(R.string.forward), getString(R.string.create),
                getString(R.string.sync_pane), getString(R.string.up_or_path)};
        new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.toolbar_label)
                .setMultiChoiceItems(labels, selected, new android.content.DialogInterface.OnMultiChoiceClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int index, boolean checked) {
                        selected[index] = checked;
                    }
                })
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        int mask = 1;
                        for (int i = 0; i < selected.length; i++) if (selected[i]) mask |= 2 << i;
                        Prefs.setToolbarMask(SettingsActivity.this, mask);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void bindToggle(int id, boolean checked) {
        Switch option = findViewById(id);
        option.setChecked(checked);
        option.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton button, boolean enabled) {
                if (button.getId() == R.id.verify_copies) {
                    Prefs.setVerifyCopies(SettingsActivity.this, enabled);
                } else if (button.getId() == R.id.show_hidden) {
                    Prefs.setShowHidden(SettingsActivity.this, enabled);
                } else if (button.getId() == R.id.show_thumbnails) {
                    Prefs.setShowThumbnails(SettingsActivity.this, enabled);
                }
            }
        });
    }
}
