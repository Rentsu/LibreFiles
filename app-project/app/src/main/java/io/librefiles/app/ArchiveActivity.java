package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;

import io.librefiles.app.engine.ArchiveEntry;
import io.librefiles.app.engine.NativeEngine;

/** Archive browser: list entries, extract all/selected, integrity check. */
public class ArchiveActivity extends Activity {

    private String path;
    private String requestedEntry;
    private boolean canExtractSelected;
    private SafeArchive archive;
    private ArrayList<ArchiveEntry> entries = new ArrayList<>();
    private ListView list;
    private RowAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        path = getIntent().getStringExtra("path");
        if (!PaneTransfer.isLocal(path)) {
            finish();
            return;
        }
        requestedEntry = getIntent().getStringExtra("entry");
        setContentView(R.layout.archive_tools);
        AppWindow.apply(this);
        android.widget.Toolbar toolbar = findViewById(R.id.archive_toolbar);
        setActionBar(toolbar);
        if (getActionBar() != null) {
            getActionBar().setTitle(R.string.archive_tools);
            getActionBar().setDisplayHomeAsUpEnabled(true);
            getActionBar().setHomeAsUpIndicator(R.drawable.ic_back);
            getActionBar().setHomeActionContentDescription(R.string.back);
        }
        File file = new File(path);
        TextView header = findViewById(R.id.archive_header);
        header.setText(file.getName() + " · " + Ops.human(file.length()));
        list = findViewById(R.id.archive_list);
        adapter = new RowAdapter();
        list.setAdapter(adapter);

        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (!canExtractSelected) return;
                ArchiveEntry item = entries.get(position);
                item.selected = !item.selected;
                adapter.notifyDataSetChanged();
            }
        });
        list.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                if (archive != null && !entries.get(position).isDir) preview(entries.get(position));
                return true;
            }
        });
        reload();
    }

    private void reload() {
        final File file = new File(path);
        final SafeArchive[] loaded = new SafeArchive[1];
        final ArchiveEntry[][] rows = new ArchiveEntry[1][];
        Ops.runSafe(this, getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                if ("7Z".equals(FileFormat.inspect(file, null).label)) {
                    rows[0] = NativeEngine.listArchive(path, Ops.passwordProvider(ArchiveActivity.this));
                    if (rows[0] == null) throw new java.io.IOException(getString(R.string.archive_unreadable));
                } else {
                    loaded[0] = SafeArchive.list(file, progress);
                    rows[0] = loaded[0].rows();
                }
                progress.check();
            }
        }, new Runnable() {
            @Override
            public void run() {
                archive = loaded[0];
                canExtractSelected = archive != null;
                entries.clear();
                ArchiveEntry selected = null;
                for (ArchiveEntry e : rows[0]) {
                    if (e == null || e.isSymlink || ArchiveFolder.safeName(e.name) == null) continue;
                    e.selected = canExtractSelected && requestedEntry != null
                            && !requestedEntry.isEmpty() && ArchiveFolder.matches(e, requestedEntry);
                    if (e.selected && !e.isDir && ArchiveFolder.safeName(e.name).equals(requestedEntry)) {
                        selected = e;
                    }
                    entries.add(e);
                }
                TextView header = findViewById(R.id.archive_header);
                String type = archive == null ? getString(R.string.safe_7z)
                        : archive.format + " · " + getString(R.string.safe_read_only);
                header.setText(file.getName() + " · " + Ops.human(file.length()) + "\n" + type);
                requestedEntry = null;
                adapter.notifyDataSetChanged();
                invalidateOptionsMenu();
                if (selected != null && getIntent().getBooleanExtra("preview", false)) preview(selected);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (entries.isEmpty()) finish();
            }
        });
    }

    private void extract(final boolean onlySelected) {
        if (archive == null) return;
        final java.util.Set<String> only = onlySelected ? new java.util.HashSet<>(selectedNames()) : null;
        if (only != null && only.isEmpty()) {
            Toast.makeText(this, R.string.nothing_selected, Toast.LENGTH_SHORT).show();
            return;
        }
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setText(new File(path).getParent());
        new AlertDialog.Builder(this)
                .setTitle(R.string.safe_destination)
                .setView(input)
                .setMessage(new File(path).getName() + "_x")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.extracting, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        runExtract(new File(input.getText().toString()), only);
                    }
                })
                .show();
    }

    private void runExtract(final File parent, final java.util.Set<String> only) {
        final File[] result = new File[1];
        Ops.runSafe(this, getString(R.string.extracting), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                result[0] = archive.extract(parent, only, progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                new AlertDialog.Builder(ArchiveActivity.this)
                        .setMessage(getString(R.string.extracted_to, result[0].getPath()))
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            }
        }, null);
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
        if (archive == null) return;
        Ops.runSafe(this, getString(R.string.verifying), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                archive.check(progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                Toast.makeText(ArchiveActivity.this, getString(R.string.safe_verified, entries.size()),
                        Toast.LENGTH_SHORT).show();
            }
        }, null);
    }

    private void preview(final ArchiveEntry entry) {
        if (entry.name.toLowerCase(java.util.Locale.ROOT).endsWith(".xml")) {
            openText(entry.name);
            return;
        }
        final ArchivePreview[] result = new ArchivePreview[1];
        Ops.runSafe(this, getString(R.string.safe_preview), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                byte[] bytes = archive.preview(entry.name, progress);
                result[0] = ArchivePreview.read(entry.name, bytes, "APK".equals(archive.format));
                progress.check();
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (result[0].isText()) {
                    openText(entry.name);
                } else {
                    result[0].show(ArchiveActivity.this, entry.name);
                }
            }
        }, null);
    }

    private void openText(String entry) {
        startActivity(new android.content.Intent(this, TextEditorActivity.class)
                .putExtra("path", path).putExtra("archive_entry", entry).putExtra("readonly", true));
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_archive, menu);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.findItem(R.id.arc_edit_copy).setVisible(ZipEdit.supported(new File(path), archive));
        menu.findItem(R.id.arc_extract_selected).setVisible(canExtractSelected);
        menu.findItem(R.id.arc_extract_all).setVisible(archive != null);
        menu.findItem(R.id.arc_verify).setVisible(archive != null);
        menu.findItem(R.id.arc_apk_info).setVisible(archive != null && "APK".equals(archive.format));
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == android.R.id.home) {
            finish();
            return true;
        } else if (id == R.id.arc_edit_copy && ZipEdit.supported(new File(path), archive)) {
            ZipDialog.show(this, new File(path), entries);
            return true;
        } else if (id == R.id.arc_apk_info) {
            startActivity(new android.content.Intent(this, ApkInfoActivity.class).putExtra("path", path));
            return true;
        } else if (id == R.id.arc_extract_all) {
            extract(false);
            return true;
        } else if (id == R.id.arc_extract_selected && canExtractSelected) {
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
                row.setTextSize(14);
                row.setMinHeight(Icons.dp(ArchiveActivity.this, 48));
                row.setPadding(Icons.dp(ArchiveActivity.this, 12), Icons.dp(ArchiveActivity.this, 6),
                        Icons.dp(ArchiveActivity.this, 12), Icons.dp(ArchiveActivity.this, 6));
            } else {
                row = (TextView) convertView;
            }
            String meta = e.isDir ? getString(R.string.folder)
                    : Ops.human(e.size) + (e.encrypted ? " · 🔒" : "");
            String marker = !canExtractSelected ? "" : e.selected ? "☑ " : "☐ ";
            row.setText(marker + e.name + "\n" + meta);
            row.setActivated(e.selected);
            row.setBackgroundColor(e.selected ? getColor(R.color.lf_selection_background) : 0);
            if (canExtractSelected) {
                row.setContentDescription(e.name + " · " + meta + " · "
                        + getString(e.selected ? R.string.safe_deselect : R.string.safe_selection));
            }
            return row;
        }
    }
}
