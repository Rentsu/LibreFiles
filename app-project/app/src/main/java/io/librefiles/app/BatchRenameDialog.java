package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import io.librefiles.app.engine.NativeEngine;
import android.view.ViewGroup;
import android.content.Intent;
import android.widget.Toast;

/**
 * Batch rename with live preview: find/replace (case-insensitive option),
 * prefix/suffix, {n} numbering, case ops, insert text. Targets that would
 * collide are shown and skipped.
 */
public final class BatchRenameDialog {

    public static void show(final Activity activity, final String dir, final ArrayList<String> paths,
            final Runnable onDone) {
        View v = LayoutInflater.from(activity).inflate(R.layout.dialog_batch_rename, null);
        final EditText find = v.findViewById(R.id.br_find);
        final EditText replace = v.findViewById(R.id.br_replace);
        final EditText prefix = v.findViewById(R.id.br_prefix);
        final EditText suffix = v.findViewById(R.id.br_suffix);
        final EditText pattern = v.findViewById(R.id.br_pattern);
        final EditText startAt = v.findViewById(R.id.br_start);
        final CheckBoxHolder lower = new CheckBoxHolder(v.findViewById(R.id.br_lower));
        final CheckBoxHolder upper = new CheckBoxHolder(v.findViewById(R.id.br_upper));
        final CheckBoxHolder caseInsensitive = new CheckBoxHolder(v.findViewById(R.id.br_case));
        final LinearLayout preview = v.findViewById(R.id.br_preview);
        android.util.TypedValue error = new android.util.TypedValue();
        activity.getTheme().resolveAttribute(android.R.attr.colorError, error, true);
        final int errorColor = error.data;
        final List<String> names = new ArrayList<>();
        for (String p : paths) {
            names.add(new File(p).getName());
        }

        final Runnable[] refresh = new Runnable[1];
        refresh[0] = new Runnable() {
            @Override
            public void run() {
                preview.removeAllViews();
                android.text.TextWatcher[] none = null;
                Object[][] rows = NativeEngine.renamePreview(
                        dir,
                        names.toArray(new String[0]),
                        text(find), text(replace),
                        !caseInsensitive.cb.isChecked(),
                        text(prefix), text(suffix),
                        text(pattern),
                        number(startAt, 1), 1, 3,
                        "", // extension kept
                        lower.cb.isChecked(), upper.cb.isChecked(),
                        0, "");
                int conflicts = 0;
                for (Object o : rows) {
                    String[] r = (String[]) o;
                    TextView line = new TextView(activity);
                    String problem = r[2];
                    if (problem == null || problem.isEmpty()) {
                        line.setText(r[0] + "  →  " + r[1]);
                    } else {
                        line.setText(r[0] + "  →  ⚠ " + problem);
                        line.setTextColor(errorColor);
                        conflicts++;
                    }
                    line.setTextSize(14);
                    line.setPadding(0, Icons.dp(activity, 2), 0, Icons.dp(activity, 2));
                    preview.addView(line);
                }
                if (conflicts > 0) {
                    TextView warn = new TextView(activity);
                    warn.setText(activity.getString(R.string.br_conflicts, conflicts));
                    warn.setTextColor(errorColor);
                    preview.addView(warn);
                }
            }
        };

        android.text.TextWatcher watcher = new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                refresh[0].run();
            }
        };
        find.addTextChangedListener(watcher);
        replace.addTextChangedListener(watcher);
        prefix.addTextChangedListener(watcher);
        suffix.addTextChangedListener(watcher);
        pattern.addTextChangedListener(watcher);
        startAt.addTextChangedListener(watcher);
        View.OnClickListener checkToggle = new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                refresh[0].run();
            }
        };
        lower.cb.setOnClickListener(checkToggle);
        upper.cb.setOnClickListener(checkToggle);
        caseInsensitive.cb.setOnClickListener(checkToggle);

        AlertDialog dlg = new AlertDialog.Builder(activity)
                .setTitle(R.string.batch_rename)
                .setView(v)
                .setPositiveButton(R.string.rename, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dlg.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
            @Override
            public void onShow(android.content.DialogInterface d) {
                refresh[0].run();
                dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View view) {
                        apply(activity, dir, names,
                                text(find), text(replace), !caseInsensitive.cb.isChecked(),
                                text(prefix), text(suffix), text(pattern), number(startAt, 1),
                                lower.cb.isChecked(), upper.cb.isChecked(), dlg, onDone);
                    }
                });
            }
        });
        dlg.show();
    }

    private static String text(EditText e) {
        return e.getText().toString();
    }

    private static int number(EditText e, int fallback) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static void apply(Activity activity, String dir, List<String> names, String find,
            String replace, boolean caseSensitive, String prefix, String suffix, String pattern,
            int start, boolean lower, boolean upper, AlertDialog dlg, Runnable onDone) {
        Object[][] rows = NativeEngine.renamePreview(
                dir, names.toArray(new String[0]), find, replace, caseSensitive,
                prefix, suffix, pattern, start, 1, 3, "", lower, upper, 0, "");
        final ArrayList<String> olds = new ArrayList<>();
        final ArrayList<String> news = new ArrayList<>();
        for (Object[] row : rows) {
            String[] r = (String[]) row;
            if (r[2] == null || r[2].isEmpty()) {
                olds.add(r[0]);
                news.add(r[1]);
            }
        }
        if (olds.isEmpty()) {
            return;
        }
        Ops.run(activity, activity.getString(R.string.batch_rename), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                FileSafety.trees(olds);
                for (String target : news) {
                    FileSafety.forWrite(new java.io.File(target));
                    if (FileSafety.sidecar(target)) throw new java.io.IOException("Reserved backup extension.");
                }
                NativeEngine.renameApply(olds.toArray(new String[0]), news.toArray(new String[0]),
                        token, Ops.dialogProgress(null, null, null));
            }
        }, new Runnable() {
            @Override
            public void run() {
                dlg.dismiss();
                onDone.run();
            }
        });
    }

    /** Tiny holder so the anonymous code stays readable. */
    private static final class CheckBoxHolder {
        final android.widget.CheckBox cb;

        CheckBoxHolder(android.widget.CheckBox cb) {
            this.cb = cb;
        }
    }

    private BatchRenameDialog() {
    }
}
