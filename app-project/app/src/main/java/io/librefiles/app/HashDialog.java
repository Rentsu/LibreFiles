package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;

import io.librefiles.app.engine.NativeEngine;
import android.view.ViewGroup;
import android.content.Intent;
import java.io.File;
import android.widget.Toast;

/** Hash files (SHA-256 / SHA-512 / CRC-32) with live per-file results. */
public final class HashDialog {

    public static void show(final Activity activity, final ArrayList<String> paths) {
        View v = LayoutInflater.from(activity).inflate(R.layout.dialog_hash, null);
        final TextView pick = v.findViewById(R.id.hash_algo);
        final CharSequence[] algos = {"SHA-256", "SHA-512", "CRC-32"};
        final String[] chosen = new String[]{"SHA-256"};
        pick.setText(algos[0]);
        pick.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                new AlertDialog.Builder(activity)
                        .setItems(algos, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                chosen[0] = String.valueOf(algos[w]);
                                pick.setText(algos[w]);
                            }
                        })
                        .show();
            }
        });
        final LinearLayout results = v.findViewById(R.id.hash_results);

        new AlertDialog.Builder(activity)
                .setTitle(R.string.checksums)
                .setView(v)
                .setPositiveButton(R.string.compute, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        compute(activity, paths, chosen[0], results);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static void compute(final Activity activity, final ArrayList<String> paths,
            final String algo, final LinearLayout results) {
        final AlertDialog dlg = new AlertDialog.Builder(activity)
                .setTitle(R.string.computing)
                .setMessage(R.string.please_wait)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final StringBuilder sb = new StringBuilder();
                NativeEngine.hashFiles(paths.toArray(new String[0]), algo, 0,
                        new NativeEngine.HashListener() {
                            @Override
                            public void onHashed(String path, String hex) {
                                sb.append(new File(path).getName()).append("\n").append(hex).append("\n\n");
                            }

                            @Override
                            public void onError(String path, String message) {
                                sb.append(new File(path).getName()).append(" — ").append(message).append("\n\n");
                            }
                        });
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        dlg.dismiss();
                        AlertDialog out = new AlertDialog.Builder(activity)
                                .setTitle(algo)
                                .setMessage(sb.length() == 0 ? activity.getString(R.string.nothing_hashed) : sb.toString())
                                .setPositiveButton(R.string.copy, new android.content.DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface d, int w) {
                                        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                                activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                                        cm.setPrimaryClip(android.content.ClipData.newPlainText("hash", sb.toString()));
                                        Toast.makeText(activity, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show();
                                    }
                                })
                                .setNegativeButton(android.R.string.ok, null)
                                .create();
                        out.show();
                    }
                });
            }
        }, "lf-hash").start();
    }

    private HashDialog() {
    }
}
