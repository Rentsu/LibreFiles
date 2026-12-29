package io.librefiles.app;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

final class StorageDashboard {
    private final MainActivity host;
    private final LinearLayout volumes;
    private final TextView scope;
    private PaneView pane;
    private File root;

    StorageDashboard(MainActivity host) {
        this.host = host;
        volumes = host.findViewById(R.id.storage_volumes);
        scope = host.findViewById(R.id.dashboard_scope);
        int[] ids = {R.id.dashboard_images, R.id.dashboard_video, R.id.dashboard_audio,
                R.id.dashboard_docs, R.id.dashboard_archives, R.id.dashboard_recent};
        for (int i = 0; i < ids.length; i++) {
            final int category = i + 1;
            host.findViewById(ids[i]).setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!readable(root)) return;
                    host.showDashboard(false);
                    host.runAdvanced(pane, root.getPath(), SearchOptions.category(category));
                }
            });
        }
        host.findViewById(R.id.dashboard_pins).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { bookmarks(); }
        });
        host.findViewById(R.id.dashboard_trash).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { host.openTrash(); }
        });
    }

    void refresh(PaneView focused) {
        pane = focused;
        volumes.removeAllViews();
        root = Environment.getExternalStorageDirectory();
        add(root, host.getString(R.string.internal_storage));
        StorageManager manager = host.getSystemService(StorageManager.class);
        if (manager == null || Build.VERSION.SDK_INT < 30) return;
        for (StorageVolume volume : manager.getStorageVolumes()) {
            String state = volume.getState();
            if (volume.isPrimary() || !(Environment.MEDIA_MOUNTED.equals(state)
                    || Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))) continue;
            File directory = volume.getDirectory();
            if (directory != null) add(directory, volume.getDescription(host));
        }
    }

    private boolean readable(File directory) {
        if (directory != null && FolderPath.readableDirectory(directory.getPath()) != null) return true;
        Toast.makeText(host, R.string.cannot_read, Toast.LENGTH_SHORT).show();
        return false;
    }

    private void open(File directory) {
        if (!readable(directory)) return;
        host.showDashboard(false);
        pane.navigate(directory.getPath());
    }

    private void add(final File path, final String label) {
        View row = host.getLayoutInflater().inflate(R.layout.item_volume, volumes, false);
        TextView name = row.findViewById(R.id.volume_label);
        TextView detail = row.findViewById(R.id.volume_detail);
        ProgressBar bar = row.findViewById(R.id.volume_used);
        name.setText(label);
        long total = path.getTotalSpace();
        long free = path.getUsableSpace();
        if (total > 0) {
            detail.setText(host.getString(R.string.storage_bytes, Ops.human(free), Ops.human(total)));
            bar.setProgress((int) Math.max(0, Math.min(100, (total - free) * 100.0 / total)));
        } else {
            detail.setText(R.string.cannot_read);
            bar.setVisibility(View.GONE);
        }
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) {
                root = path;
                scope.setText(host.getString(R.string.dashboard_scope, label));
            }
        });
        row.findViewById(R.id.volume_open).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { open(path); }
        });
        volumes.addView(row);
        if (path.equals(root)) scope.setText(host.getString(R.string.dashboard_scope, label));
    }

    private void bookmarks() {
        final List<String> paths = new ArrayList<>();
        for (String path : Locations.bookmarks(host)) {
            if (PaneTransfer.isLocal(path) && !FileSafety.inTrash(path)) paths.add(path);
        }
        if (paths.isEmpty()) {
            Toast.makeText(host, R.string.dashboard_no_pins, Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(host)
                .setTitle(R.string.workspace_pinned)
                .setItems(paths.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int index) {
                        open(new File(paths.get(index)));
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
