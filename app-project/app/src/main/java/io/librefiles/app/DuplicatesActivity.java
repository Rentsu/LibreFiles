package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;

import io.librefiles.app.engine.NativeEngine;
import android.content.Intent;

/** Recheck the contents before staging duplicate copies in Trash. */
public class DuplicatesActivity extends Activity {

    public static void pickAndRun(Activity host, String root) {
        android.content.Intent i = new android.content.Intent(host, DuplicatesActivity.class);
        i.putExtra("path", root);
        host.startActivity(i);
    }

    private ArrayList<String[]> groups = new ArrayList<>(); // [0]=size, [1..]=paths
    private ListView list;
    private RowAdapter adapter;
    private String root;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        root = getIntent().getStringExtra("path");
        setTitle(getString(R.string.duplicate_finder));
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        list = new ListView(this);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                showGroup(position);
            }
        });
        View tabs = getLayoutInflater().inflate(R.layout.duplicate_tabs, layout, false);
        tabs.findViewById(R.id.dup_large_tab).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                StorageAnalysisActivity.pickAndRun(DuplicatesActivity.this, root);
            }
        });
        layout.addView(tabs);
        layout.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(layout);
        AppWindow.apply(this);
        scan();
    }

    private void scan() {
        Ops.run(this, getString(R.string.searching_duplicates), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                final Object[] r = NativeEngine.findDuplicates(new String[]{root}, token,
                        Ops.dialogProgress(null, null, null));
                if (r == null) {
                    throw new Ops.CancelException();
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        groups = new ArrayList<>();
                        for (Object o : r) {
                            String[] parts = String.valueOf(o).split("\u0001");
                            groups.add(parts);
                        }
                        adapter.notifyDataSetChanged();
                        Toast.makeText(DuplicatesActivity.this,
                                getString(R.string.dup_groups_found, groups.size()), Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }, null);
    }

    private void showGroup(int position) {
        final String[] row = groups.get(position);
        final String[] paths = java.util.Arrays.copyOfRange(row, 2, row.length);
        if (paths.length < 2) return;
        new AlertDialog.Builder(this)
                .setTitle(R.string.dup_choose_keep)
                .setItems(paths, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int index) {
                        confirm(paths, index);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirm(final String[] paths, final int keep) {
        new AlertDialog.Builder(this)
                .setMessage(getString(R.string.dup_keep_review, paths[keep], paths.length - 1))
                .setPositiveButton(R.string.trash_move, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        stage(paths, keep);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void stage(final String[] paths, final int keep) {
        final Runnable refresh = new Runnable() {
            @Override public void run() { scan(); }
        };
        Ops.runSafe(this, getString(R.string.trash_moving), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                File retained = FileSafety.checked(new File(paths[keep]));
                String expected = FileChecksum.compute(retained.toPath(), FileChecksum.Algorithm.SHA256, progress);
                ArrayList<String> victims = new ArrayList<>();
                for (int i = 0; i < paths.length; i++) {
                    if (i == keep) continue;
                    File copy = FileSafety.checked(new File(paths[i]));
                    if (retained.equals(copy) || !expected.equals(FileChecksum.compute(
                            copy.toPath(), FileChecksum.Algorithm.SHA256, progress))) {
                        throw new java.io.IOException(getString(R.string.dup_stale));
                    }
                    victims.add(copy.getPath());
                }
                TrashStore store = new TrashStore(android.os.Environment.getExternalStorageDirectory(), getFilesDir());
                store.stage(victims, progress);
            }
        }, refresh, refresh);
    }

    private class RowAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return groups.size();
        }

        @Override
        public Object getItem(int position) {
            return groups.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView row;
            if (convertView == null) {
                row = new TextView(DuplicatesActivity.this);
                row.setTextSize(14);
                row.setMinHeight(Icons.dp(DuplicatesActivity.this, 48));
                row.setPadding(Icons.dp(DuplicatesActivity.this, 12), Icons.dp(DuplicatesActivity.this, 6),
                        Icons.dp(DuplicatesActivity.this, 12), Icons.dp(DuplicatesActivity.this, 6));
            } else {
                row = (TextView) convertView;
            }
            String[] g = groups.get(position);
            row.setText(getString(R.string.dup_row, g.length - 2, Ops.human(Long.parseLong(g[0])),
                    new File(g[2]).getName()));
            return row;
        }
    }
}
