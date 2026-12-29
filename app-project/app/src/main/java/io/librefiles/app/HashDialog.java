package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Toast;

import java.nio.file.Paths;
import java.util.ArrayList;

final class HashDialog {
    private HashDialog() {
    }

    static void show(final Activity activity, final ArrayList<String> paths) {
        View content = activity.getLayoutInflater().inflate(R.layout.dialog_hash, null);
        final Spinner picker = content.findViewById(R.id.hash_algo);
        final EditText input = content.findViewById(R.id.hash_expected);
        final FileChecksum.Algorithm[] algorithms = FileChecksum.Algorithm.values();
        String[] labels = new String[algorithms.length];
        for (int i = 0; i < algorithms.length; i++) {
            labels[i] = algorithms[i].name;
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity,
                android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        picker.setAdapter(adapter);
        input.setVisibility(paths.size() == 1 ? View.VISIBLE : View.GONE);
        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.checksums)
                .setView(content)
                .setPositiveButton(R.string.compute, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                FileChecksum.Algorithm algorithm = algorithms[picker.getSelectedItemPosition()];
                String expected = input.getText().toString().trim();
                if (!expected.isEmpty() && !algorithm.accepts(expected)) {
                    input.setError(activity.getString(R.string.hash_invalid, algorithm.digits));
                    return;
                }
                dialog.dismiss();
                compute(activity, paths, algorithm, expected);
            }
        });
    }

    private static void compute(final Activity activity, final ArrayList<String> paths,
            final FileChecksum.Algorithm algorithm, final String expected) {
        final StringBuilder output = new StringBuilder();
        Ops.runSafe(activity, activity.getString(R.string.computing), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                for (String path : paths) {
                    progress.check();
                    String hex = FileChecksum.compute(Paths.get(path), algorithm, progress);
                    if (output.length() > 0) output.append("\n\n");
                    output.append(Paths.get(path).getFileName()).append('\n').append(hex);
                    if (!expected.isEmpty()) {
                        output.append("\n\n").append(activity.getString(expected.equalsIgnoreCase(hex)
                                ? R.string.hash_match : R.string.hash_mismatch));
                    }
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                final String result = output.toString();
                new AlertDialog.Builder(activity)
                        .setTitle(algorithm.name)
                        .setMessage(result)
                        .setPositiveButton(R.string.copy, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
                                if (clipboard != null) {
                                    clipboard.setPrimaryClip(ClipData.newPlainText(algorithm.name, result));
                                    Toast.makeText(activity, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show();
                                }
                            }
                        })
                        .setNegativeButton(android.R.string.ok, null)
                        .show();
            }
        }, null);
    }
}
