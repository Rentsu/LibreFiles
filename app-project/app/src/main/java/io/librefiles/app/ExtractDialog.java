package io.librefiles.app;

import android.app.AlertDialog;
import android.os.Environment;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;

/** The destination pane and the choice of a subfolder are independent. */
final class ExtractDialog {
    private final MainActivity host;
    private final AlertDialog dialog;
    private final ZipExtract zip;
    private final File here;
    private final File opposite;
    private final TrashStore trash;
    private final RadioGroup options;
    private final CheckBox other;
    private final CheckBox moveToTrash;
    private final EditText path;
    private final TextView preview;

    static void open(final MainActivity host, final File source, final File opposite,
            final CharSequence otherLabel) {
        final ZipExtract[] result = new ZipExtract[1];
        final File[] folders = new File[2];
        final TrashStore store = new TrashStore(Environment.getExternalStorageDirectory(), host.getFilesDir());
        final boolean[] canTrash = new boolean[1];
        Ops.runSafe(host, host.getString(R.string.opening), new Ops.SafeJob() {
            @Override public void run(SafeArchive.Progress progress) throws IOException {
                result[0] = ZipExtract.inspect(source, progress);
                File parent = source.getParentFile();
                if (ZipExtract.available(parent)) folders[0] = parent;
                if (!parent.equals(opposite) && ZipExtract.available(opposite)) folders[1] = opposite;
                canTrash[0] = result[0].canTrash(store);
                progress.check();
            }
        }, new Runnable() {
            @Override public void run() {
                new ExtractDialog(host, result[0], folders[0], folders[1], otherLabel,
                        canTrash[0] ? store : null).show();
            }
        }, null);
    }

    private ExtractDialog(MainActivity host, ZipExtract zip, File here, File opposite,
            CharSequence otherLabel, TrashStore trash) {
        this.host = host;
        this.zip = zip;
        this.here = here;
        this.opposite = opposite;
        this.trash = trash;
        View panel = host.getLayoutInflater().inflate(R.layout.dialog_extract, null);
        TextView source = panel.findViewById(R.id.extract_source);
        source.setText(host.getString(R.string.extract_summary, zip.source.getName(), zip.entries));
        options = panel.findViewById(R.id.extract_options);
        other = panel.findViewById(R.id.extract_other);
        moveToTrash = panel.findViewById(R.id.extract_trash);
        path = panel.findViewById(R.id.extract_custom);
        preview = panel.findViewById(R.id.extract_preview);
        boolean hasPane = here != null || opposite != null;
        options.findViewById(R.id.extract_here).setVisibility(hasPane ? View.VISIBLE : View.GONE);
        options.check(R.id.extract_manual);
        other.setText(host.getString(R.string.extract_other, otherLabel));
        other.setChecked(here == null && opposite != null);
        other.setEnabled(here != null);
        moveToTrash.setVisibility(trash == null ? View.GONE : View.VISIBLE);
        moveToTrash.setChecked(false);
        path.setText(hasPane ? zip.suggestedName() + "/" : "");
        path.setSelection(path.length());
        path.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void afterTextChanged(Editable text) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                updatePreview();
            }
        });
        options.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup group, int id) {
                path.setVisibility(direct() ? View.GONE : View.VISIBLE);
                updatePreview();
            }
        });
        other.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton button, boolean checked) {
                updatePreview();
            }
        });
        updatePreview();
        dialog = new AlertDialog.Builder(host)
                .setTitle(R.string.extract_to)
                .setView(panel)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.extract_confirm, null)
                .create();
    }

    private boolean direct() {
        return options.getCheckedRadioButtonId() == R.id.extract_here;
    }

    private File target() {
        File base = other.isChecked() ? opposite : here;
        return direct() ? base : ZipExtract.resolve(base, path.getText().toString());
    }

    private void updatePreview() {
        boolean absolute = !direct() && path.getText().toString().startsWith("/");
        other.setVisibility(opposite != null && !absolute ? View.VISIBLE : View.GONE);
        File target = target();
        preview.setText(target == null ? "" : host.getString(R.string.extract_preview, target.getPath()));
        path.setError(null);
    }

    private void show() {
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                File destination = target();
                if (destination == null) {
                    path.setError(host.getString(R.string.extract_path_error));
                    path.requestFocus();
                    return;
                }
                boolean remove = moveToTrash.isChecked();
                if (direct()) {
                    dialog.dismiss();
                    extract(destination, true, remove);
                } else {
                    view.setEnabled(false);
                    checkFolder(destination, remove);
                }
            }
        });
    }

    private void checkFolder(final File destination, final boolean remove) {
        final boolean[] exists = new boolean[1];
        Ops.runSafe(host, host.getString(R.string.opening), new Ops.SafeJob() {
            @Override public void run(SafeArchive.Progress progress) throws IOException {
                FileSafety.forWrite(destination);
                exists[0] = Files.exists(destination.toPath(), LinkOption.NOFOLLOW_LINKS);
                progress.check();
            }
        }, new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing()) return;
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                if (exists[0]) {
                    path.setError(host.getString(R.string.extract_exists));
                    path.requestFocus();
                    return;
                }
                dialog.dismiss();
                extract(destination, false, remove);
            }
        }, new Runnable() {
            @Override public void run() {
                if (dialog.isShowing()) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
            }
        });
    }

    private void extract(final File destination, final boolean direct, final boolean remove) {
        final ZipExtract.Result[] result = new ZipExtract.Result[1];
        Ops.runSafe(host, host.getString(R.string.extracting), new Ops.SafeJob() {
            @Override public void run(SafeArchive.Progress progress) throws IOException {
                result[0] = zip.run(destination, direct, remove ? trash : null, progress);
            }
        }, new Runnable() {
            @Override public void run() {
                host.refreshPanes();
                String message = host.getString(R.string.extracted_to, destination.getPath());
                if (result[0] == ZipExtract.Result.TRASHED) {
                    message += "\n\n" + host.getString(R.string.extract_trash_done);
                } else if (result[0] == ZipExtract.Result.TRASH_FAILED) {
                    message += "\n\n" + host.getString(R.string.extract_trash_failed);
                }
                new AlertDialog.Builder(host)
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            }
        }, new Runnable() {
            @Override public void run() {
                host.refreshPanes();
            }
        });
    }
}
