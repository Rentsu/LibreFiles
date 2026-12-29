package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import io.librefiles.app.engine.ArchiveEntry;

import java.io.File;
import java.util.List;

final class ZipDialog {
    static void show(final Activity host, final File source, List<ArchiveEntry> entries) {
        String name = null;
        for (ArchiveEntry item : entries) {
            if (!item.selected) continue;
            if (item.isDir || name != null) {
                name = null;
                break;
            }
            name = item.name;
        }
        final String selected = name;
        final int[] actions = selected == null ? new int[]{R.string.zip_add}
                : new int[]{R.string.zip_add, R.string.zip_rename, R.string.zip_replace, R.string.zip_remove};
        String[] labels = new String[actions.length];
        for (int i = 0; i < actions.length; i++) labels[i] = host.getString(actions[i]);
        if (selected == null) Toast.makeText(host, R.string.zip_select, Toast.LENGTH_SHORT).show();
        new AlertDialog.Builder(host).setTitle(R.string.zip_edit)
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int index) {
                        prompt(host, source, actions[index], index == 0 ? null : selected);
                    }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private static void prompt(final Activity host, final File source, final int action, final String selected) {
        View panel = host.getLayoutInflater().inflate(R.layout.dialog_zip_edit, null);
        final EditText path = panel.findViewById(R.id.zip_input);
        final EditText entry = panel.findViewById(R.id.zip_entry);
        boolean remove = action == R.string.zip_remove;
        if (action == R.string.zip_rename || remove) path.setVisibility(View.GONE);
        if (action == R.string.zip_replace || remove) entry.setVisibility(View.GONE);
        if (selected != null) entry.setText(selected);
        AlertDialog.Builder dialog = new AlertDialog.Builder(host)
                .setTitle(action)
                .setMessage(host.getString(R.string.zip_notice, selected == null ? source.getName() : selected,
                        source.getName() + ".edited.zip"))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.zip_save, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        final File data = path.getVisibility() == View.VISIBLE
                                ? new File(path.getText().toString()) : null;
                        final String target = action == R.string.zip_remove ? null : entry.getText().toString();
                        final File[] saved = new File[1];
                        Ops.runSafe(host, host.getString(R.string.saving), new Ops.SafeJob() {
                            @Override public void run(SafeArchive.Progress progress) throws Exception {
                                saved[0] = ZipEdit.save(source, host.getCacheDir(), selected, target, data, progress);
                            }
                        }, new Runnable() {
                            @Override public void run() {
                                Toast.makeText(host, host.getString(R.string.zip_created, saved[0].getName()),
                                        Toast.LENGTH_LONG).show();
                            }
                        }, null);
                    }
                });
        if (!remove) dialog.setView(panel);
        dialog.show();
    }
}
