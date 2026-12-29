package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;

import io.librefiles.app.engine.NativeEngine;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.content.Intent;

/**
 * "Create archive" dialog: format (ZIP / TAR.GZ / 7z), compression level,
 * optional password (ZIP traditional encryption / 7z AES-256).
 */
public final class CreateArchiveDialog {

    public static void show(final Activity activity, final ArrayList<String> sources,
            final Runnable onDone) {
        View v = LayoutInflater.from(activity).inflate(R.layout.dialog_create_archive, null);
        final EditText name = v.findViewById(R.id.archive_name);
        final SeekBar level = v.findViewById(R.id.archive_level);
        final TextView levelLabel = v.findViewById(R.id.archive_level_label);
        final EditText password = v.findViewById(R.id.archive_password);
        final CheckBox encrypted = v.findViewById(R.id.archive_encrypted);
        final int[] format = new int[]{0}; // 0 zip, 1 tar.gz, 2 7z
        final android.widget.RadioGroup formats = v.findViewById(R.id.archive_format);

        String base = sources.size() == 1
                ? new File(sources.get(0)).getName()
                : new File(sources.get(0)).getParentFile().getName();
        name.setText(base + ".zip");
        level.setMax(9);
        level.setProgress(6);
        level.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                levelLabel.setText(activity.getString(R.string.compression_level, value));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
            }
        });
        levelLabel.setText(activity.getString(R.string.compression_level, 6));

        formats.setOnCheckedChangeListener(new android.widget.RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.RadioGroup group, int checkedId) {
                if (checkedId == R.id.format_zip) {
                    format[0] = 0;
                } else if (checkedId == R.id.format_targz) {
                    format[0] = 1;
                } else {
                    format[0] = 2;
                }
                String n = name.getText().toString();
                n = n.replaceAll("\\.(zip|tar\\.gz|tgz|7z|tar)$", "");
                name.setText(n + (format[0] == 0 ? ".zip" : format[0] == 1 ? ".tar.gz" : ".7z"));
            }
        });

        new AlertDialog.Builder(activity)
                .setTitle(R.string.compress)
                .setView(v)
                .setPositiveButton(R.string.create, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        final String dest = new File(new File(sources.get(0)).getParentFile(),
                                name.getText().toString().trim()).getAbsolutePath();
                        final boolean pw = encrypted.isChecked();
                        final String pwd = pw ? password.getText().toString() : null;
                        final int fmt = format[0];
                        final int lvl = level.getProgress();
                        if (new File(dest).exists()) {
                            Toast.makeText(activity, R.string.file_exists, Toast.LENGTH_SHORT).show();
                            return;
                        }
                        Ops.run(activity, activity.getString(R.string.compressing), new Ops.Job() {
                            @Override
                            public void run(long token) throws Exception {
                                String outputName = new File(dest).getName().toLowerCase(java.util.Locale.ROOT);
                                if (!(outputName.endsWith(".zip") || outputName.endsWith(".tar.gz")
                                        || outputName.endsWith(".tgz") || outputName.endsWith(".7z"))) {
                                    throw new java.io.IOException("Use a ZIP, TAR.GZ or 7Z filename.");
                                }
                                FileSafety.trees(sources);
                                FileSafety.forWrite(new File(dest));
                                if (!FolderPath.validName(new File(dest).getName()) || FileSafety.sidecar(dest)
                                        || new File(dest).exists()) {
                                    throw new java.io.IOException("Choose a new archive name.");
                                }
                                String[] srcs = sources.toArray(new String[0]);
                                int[] r;
                                if (fmt == 0) {
                                    r = NativeEngine.createZip(srcs, dest, lvl, pwd, token,
                                            Ops.dialogProgress(null, null, null),
                                            Ops.conflictResolver(activity, false));
                                } else if (fmt == 1) {
                                    r = NativeEngine.createTarGz(srcs, dest, lvl, pwd, token,
                                            Ops.dialogProgress(null, null, null),
                                            Ops.conflictResolver(activity, false));
                                } else {
                                    r = NativeEngine.create7z(srcs, dest, lvl, pwd, token,
                                            Ops.dialogProgress(null, null, null),
                                            Ops.conflictResolver(activity, false));
                                }
                                if (r == null) {
                                    throw new Exception("archive creation failed");
                                }
                            }
                        }, onDone);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private CreateArchiveDialog() {
    }
}
