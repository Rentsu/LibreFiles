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
import java.util.HashSet;
import java.util.Set;

import io.librefiles.app.engine.NativeEngine;
import android.content.Intent;

/** Duplicate finder: pick a root, group identical files, delete all but one. */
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
        layout.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(layout);
        scan();
    }

    private void scan() {
        final long token = NativeEngine.createCancelToken();
        Ops.run(this, getString(R.string.searching_duplicates), new Ops.Job() {
            @Override
            public void run(long t) throws Exception {
                final Object[] r = NativeEngine.findDuplicates(new String[]{root}, token,
                        Ops.dialogProgress(null, null, null));
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        groups = new ArrayList<>();
                        if (r != null) {
                            for (Object o : r) {
                                String[] parts = String.valueOf(o).split("\u0001");
                                groups.add(parts);
                            }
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
        final String[] g = groups.get(position);
        ArrayList<String> paths = new ArrayList<>();
        for (int i = 2; i < g.length; i++) {
            paths.add(g[i]);
        }
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.dup_group_header, Ops.human(Long.parseLong(g[0])), paths.size()));
        for (int i = 0; i < paths.size(); i++) {
            sb.append('\n').append(i + 1).append(". ").append(paths.get(i));
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.duplicate_group)
                .setMessage(sb.toString())
                .setPositiveButton(R.string.delete_all_but_first, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        ArrayList<String> victims = new ArrayList<>();
                        for (int i = 1; i < paths.size(); i++) {
                            victims.add(paths.get(i));
                        }
                        deleteList(victims);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void deleteList(final ArrayList<String> victims) {
        Ops.run(this, getString(R.string.deleting), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                NativeEngine.deleteFiles(victims.toArray(new String[0]), token,
                        Ops.dialogProgress(null, null, null));
            }
        }, new Runnable() {
            @Override
            public void run() {
                scan();
            }
        });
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
                row.setTextSize(13);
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
