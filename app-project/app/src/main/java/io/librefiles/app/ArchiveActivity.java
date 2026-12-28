package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;

import io.librefiles.app.engine.ArchiveEntry;
import io.librefiles.app.engine.NativeEngine;
import android.content.Intent;

/** Archive browser: list entries, extract all/selected, integrity check. */
public class ArchiveActivity extends Activity {

    private String path;
    private ArrayList<ArchiveEntry> entries = new ArrayList<>();
    private ListView list;
    private RowAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        path = getIntent().getStringExtra("path");
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        TextView header = new TextView(this);
        header.setText(new File(path).getName() + " · " + Ops.human(new File(path).length()));
        header.setTextSize(12);
        header.setPadding(Icons.dp(this, 12), Icons.dp(this, 8), Icons.dp(this, 12), Icons.dp(this, 4));
        root.addView(header);
        list = new ListView(this);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                entries.get(position).selected = !entries.get(position).selected;
                adapter.notifyDataSetChanged();
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        setTitle(new File(path).getName());
        reload();
    }

    private void reload() {
        Ops.run(this, getString(R.string.opening), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                final ArchiveEntry[] r = NativeEngine.listArchive(path,
                        Ops.passwordProvider(ArchiveActivity.this));
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        entries = new ArrayList<>();
                        if (r != null) {
                            for (ArchiveEntry e : r) {
                                entries.add(e);
                            }
                        }
                        adapter.notifyDataSetChanged();
                    }
                });
            }
        }, null);
    }

    private void extract(final boolean onlySelected) {
        File parent = new File(path).getParentFile();
        final String dest = new File(parent,
                new File(path).getName().replaceAll("(?i)\\.(zip|tar|gz|tgz|7z|jar)$", "_x")).getAbsolutePath();
        new File(dest).mkdirs();
        final String[] only = onlySelected
                ? selectedNames().toArray(new String[0])
                : null;
        if (onlySelected && only.length == 0) {
            Toast.makeText(this, R.string.nothing_selected, Toast.LENGTH_SHORT).show();
            return;
        }
        Ops.run(this, getString(R.string.extracting), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                NativeEngine.extractArchive(path, dest, only, token,
                        Ops.dialogProgress(null, null, null),
                        Ops.conflictResolver(ArchiveActivity.this, true),
                        Ops.passwordProvider(ArchiveActivity.this));
            }
        }, new Runnable() {
            @Override
            public void run() {
                new AlertDialog.Builder(ArchiveActivity.this)
                        .setMessage(getString(R.string.extracted_to, dest))
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            }
        });
    }

    private ArrayList<String> selectedNames() {
        ArrayList<String> out = new ArrayList<>();
        for (ArchiveEntry e : entries) {
            if (e.selected) {
                out.add(e.name);
            }
        }
        return out;
    }

    private void integrity() {
        Ops.run(this, getString(R.string.verifying), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                final int[] r = NativeEngine.verifyArchive(path, null);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        new AlertDialog.Builder(ArchiveActivity.this)
                                .setTitle(R.string.integrity)
                                .setMessage(r[1] == 0
                                        ? getString(R.string.integrity_ok, r[0])
                                        : getString(R.string.integrity_bad, r[0], r[1]))
                                .setPositiveButton(android.R.string.ok, null)
                                .show();
                    }
                });
            }
        }, null);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_archive, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.arc_extract_all) {
            extract(false);
            return true;
        } else if (id == R.id.arc_extract_selected) {
            extract(true);
            return true;
        } else if (id == R.id.arc_verify) {
            integrity();
            return true;
        } else if (id == R.id.arc_reload) {
            reload();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private class RowAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return entries.size();
        }

        @Override
        public Object getItem(int position) {
            return entries.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ArchiveEntry e = entries.get(position);
            TextView row;
            if (convertView == null) {
                row = new TextView(ArchiveActivity.this);
                row.setTextSize(13);
                row.setPadding(Icons.dp(ArchiveActivity.this, 12), Icons.dp(ArchiveActivity.this, 6),
                        Icons.dp(ArchiveActivity.this, 12), Icons.dp(ArchiveActivity.this, 6));
            } else {
                row = (TextView) convertView;
            }
            String meta = e.isDir ? getString(R.string.folder)
                    : Ops.human(e.size) + (e.encrypted ? " · 🔒" : "");
            row.setText((e.selected ? "☑ " : e.isDir ? "▸ " : "☑  ") + e.name + "\n" + meta);
            row.setTextColor(e.encrypted ? 0xFFE0A23C : 0xFFB0BEC5);
            return row;
        }
    }
}
