package io.librefiles.app;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class PatternDialog {
    private PatternDialog() {
    }

    static void show(final MainActivity host, final PaneView pane, final boolean rename) {
        View layout = host.getLayoutInflater().inflate(R.layout.dialog_pattern, null);
        final EditText find = layout.findViewById(R.id.pattern_query);
        final EditText replace = layout.findViewById(R.id.pattern_replace);
        final CheckBox regex = layout.findViewById(R.id.pattern_regex);
        regex.setChecked(rename);
        regex.setVisibility(rename ? View.GONE : View.VISIBLE);
        replace.setVisibility(rename ? View.VISIBLE : View.GONE);
        find.setHint(rename ? R.string.pattern_rename_hint : R.string.pattern_select_hint);
        final AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle(rename ? R.string.pattern_rename : R.string.pattern_select)
                .setView(layout)
                .setPositiveButton(rename ? R.string.pattern_preview : R.string.pattern_apply, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                try {
                    NamePattern pattern = new NamePattern(find.getText().toString(), regex.isChecked(), true);
                    if (rename) {
                        List<String> sources = new ArrayList<>(pane.selectedPaths());
                        if (sources.size() > 200) {
                            find.setError(host.getString(R.string.pattern_limit));
                            return;
                        }
                        preview(host, pattern, sources, replace.getText().toString());
                    } else {
                        select(host, pane, pattern);
                    }
                    dialog.dismiss();
                } catch (RuntimeException | IOException e) {
                    find.setError(e instanceof IOException ? e.getMessage() : host.getString(R.string.pattern_invalid));
                }
            }
        });
    }

    private static void select(final MainActivity host, final PaneView pane, final NamePattern pattern) {
        final int revision = pane.listingRevision();
        final List<io.librefiles.app.engine.FileEntry> entries = pane.snapshotVisible();
        final class Result {
            Set<String> paths;
        }
        final Result result = new Result();
        Ops.runSafe(host, host.getString(R.string.pattern_select), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                result.paths = pattern.select(entries, progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (pane.listingRevision() != revision) return;
                if (result.paths.isEmpty()) {
                    Toast.makeText(host, R.string.no_matches, Toast.LENGTH_SHORT).show();
                } else {
                    pane.replaceSelection(result.paths);
                }
            }
        }, null);
    }

    private static void preview(final MainActivity host, final NamePattern pattern,
            final List<String> paths, final String replacement) throws IOException {
        final List<File> targets = pattern.rename(paths, replacement);
        StringBuilder preview = new StringBuilder();
        for (int i = 0; i < paths.size(); i++) {
            File source = new File(paths.get(i));
            File target = targets.get(i);
            if (!source.equals(target)) {
                preview.append(source.getName()).append(" → ").append(target.getName()).append('\n');
            }
        }
        if (preview.length() == 0) throw new IOException(host.getString(R.string.no_matches));
        new AlertDialog.Builder(host)
                .setTitle(R.string.pattern_preview)
                .setMessage(preview.toString())
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.rename, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        host.finishSelection();
                        Runnable refresh = new Runnable() {
                            @Override public void run() { host.refreshPanes(); }
                        };
                        Ops.runSafe(host, host.getString(R.string.batch_rename), new Ops.SafeJob() {
                            @Override
                            public void run(SafeArchive.Progress progress) throws Exception {
                                FileSafety.trees(paths);
                                if (!targets.equals(pattern.rename(paths, replacement))) {
                                    throw new IOException("Targets changed.");
                                }
                                for (File target : targets) FileSafety.forWrite(target);
                                for (int i = 0; i < paths.size(); i++) {
                                    progress.check();
                                    File source = new File(paths.get(i));
                                    if (!source.equals(targets.get(i))) {
                                        Files.move(source.toPath(), targets.get(i).toPath());
                                    }
                                }
                            }
                        }, refresh, refresh);
                    }
                })
                .show();
    }
}
