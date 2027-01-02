package io.librefiles.app;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.os.Environment;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.List;

final class TrashDialog {
    private final MainActivity host;
    private final TrashStore store;
    private final SharedPreferences settings;

    TrashDialog(MainActivity host) {
        this.host = host;
        store = new TrashStore(Environment.getExternalStorageDirectory(), host.getFilesDir());
        settings = host.getSharedPreferences("trash", 0);
    }

    void confirmDelete(final List<String> paths) {
        final class Preview {
            DeletePlan plan;
        }
        final Preview preview = new Preview();
        Ops.runSafe(host, host.getString(R.string.delete_checking), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                preview.plan = store.inspect(paths, progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                showDelete(preview.plan);
            }
        }, null);
    }

    private void showDelete(final DeletePlan plan) {
        View content = host.getLayoutInflater().inflate(R.layout.dialog_delete, null);
        String target = plan.paths.size() == 1
                ? host.getString(R.string.delete_target, new File(plan.paths.get(0)).getName())
                : host.getString(R.string.delete_targets, plan.paths.size());
        ((TextView) content.findViewById(R.id.delete_target)).setText(target);
        ((TextView) content.findViewById(R.id.delete_bytes)).setText(Ops.human(plan.bytes));
        ((TextView) content.findViewById(R.id.delete_files)).setText(Long.toString(plan.files));
        ((TextView) content.findViewById(R.id.delete_folders)).setText(Long.toString(plan.folders));
        final CheckBox recycle = content.findViewById(R.id.delete_recycle);
        final View warning = content.findViewById(R.id.delete_warning);
        AlertDialog dialog = new AlertDialog.Builder(host)
                .setTitle(R.string.delete)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.move, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (recycle.isChecked()) {
                            host.finishSelection();
                            stage(plan.paths, plan);
                        } else {
                            host.confirmPermanentDelete(plan.paths, plan);
                        }
                    }
                })
                .show();
        final Button action = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        recycle.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton button, boolean checked) {
                warning.setVisibility(checked ? View.GONE : View.VISIBLE);
                action.setText(checked ? R.string.move : R.string.delete_continue);
            }
        });
    }

    void stage(List<String> paths) {
        stage(paths, null);
    }

    private void stage(final List<String> paths, final DeletePlan plan) {
        Ops.runSafe(host, host.getString(R.string.trash_moving), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                if (plan == null) store.stage(paths, progress);
                else store.stage(plan, progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                host.refreshPanes();
                Toast.makeText(host, R.string.trash_moved, Toast.LENGTH_SHORT).show();
            }
        }, refresh());
    }

    private Runnable refresh() {
        return new Runnable() {
            @Override
            public void run() {
                host.refreshPanes();
            }
        };
    }

    void show() {
        final class Listing {
            List<TrashStore.Item> items;
        }
        final Listing listing = new Listing();
        Ops.runSafe(host, host.getString(R.string.trash), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                listing.items = store.clean(settings.getInt("days", 0), System.currentTimeMillis(), progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                showItems(listing.items);
            }
        }, null);
    }

    private void showItems(final List<TrashStore.Item> items) {
        AlertDialog.Builder builder = new AlertDialog.Builder(host)
                .setTitle(R.string.trash)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.trash_policy, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        retention();
                    }
                });
        if (items.isEmpty()) {
            builder.setMessage(R.string.trash_empty);
        } else {
            String[] labels = new String[items.size()];
            for (int i = 0; i < labels.length; i++) {
                TrashStore.Item item = items.get(i);
                labels[i] = item.original + "\n" + Util.fullDate(item.time);
            }
            builder.setItems(labels, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    restore(items.get(which));
                }
            });
            builder.setPositiveButton(R.string.trash_clear, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    confirmEmpty(items);
                }
            });
        }
        builder.show();
    }

    private void restore(final TrashStore.Item item) {
        Ops.runSafe(host, host.getString(R.string.trash_restore), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                store.restore(item, progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                host.refreshPanes();
                Toast.makeText(host, R.string.trash_restored, Toast.LENGTH_SHORT).show();
            }
        }, null);
    }

    private void confirmEmpty(final List<TrashStore.Item> items) {
        new AlertDialog.Builder(host)
                .setTitle(R.string.trash_clear)
                .setMessage(host.getString(R.string.trash_clear_message, items.size()))
                .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Ops.runSafe(host, host.getString(R.string.deleting), new Ops.SafeJob() {
                            @Override
                            public void run(SafeArchive.Progress progress) throws Exception {
                                store.purge(items, progress);
                            }
                        }, refresh(), refresh());
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void retention() {
        final int[] options = {0, 7, 30, 90};
        int selected = 0;
        for (int i = 0; i < options.length; i++) {
            if (options[i] == settings.getInt("days", 0)) selected = i;
        }
        new AlertDialog.Builder(host)
                .setTitle(R.string.trash_retention)
                .setSingleChoiceItems(R.array.trash_retention, selected, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        settings.edit().putInt("days", options[which]).apply();
                        dialog.dismiss();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
