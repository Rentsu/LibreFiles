package io.librefiles.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.InputType;
import android.view.ActionMode;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import io.librefiles.app.engine.FileEntry;
import io.librefiles.app.engine.NativeEngine;

/**
 * Home screen: one or two independent browser panes, root screen, clipboard
 * (copy/move), search, and dispatch into the tool activities.
 */
public class MainActivity extends Activity implements PaneView.Listener {

    private PaneView paneA;
    private PaneView paneB;
    private LinearLayout paneContainer;
    private View divider;
    private TextView pasteBar;
    private PaneView activePane;

    // clipboard
    private ArrayList<String> clipboardPaths;
    private boolean clipboardMove;

    private ActionMode actionMode;
    private PaneView selectionPane;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        setActionBar(findViewById(R.id.browser_toolbar));
        paneA = findViewById(R.id.pane_a);
        paneB = findViewById(R.id.pane_b);
        paneContainer = findViewById(R.id.browser_panes);
        paneA.setPaneLabel(R.string.pane_a_label);
        paneB.setPaneLabel(R.string.pane_b_label);
        divider = findViewById(R.id.pane_divider);
        pasteBar = findViewById(R.id.paste_bar);
        paneA.setListener(this);
        paneB.setListener(this);
        applyPaneMode();

        pasteBar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pasteTo(focusedPane());
            }
        });

        // Ask for legacy storage permission on old Android; MANAGE_EXTERNAL on 11+.
        requestStorage();
        paneA.navigate(PaneView.LOCATION_ROOT);
        paneB.navigate(PaneView.LOCATION_ROOT);
        focusPane(paneA);
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        // Keep the existing views and their navigation, filters and selections.
        arrangePanes();
    }

    private void arrangePanes() {
        boolean horizontal = getResources().getBoolean(R.bool.panes_horizontal);
        paneContainer.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        int crossAxis = LinearLayout.LayoutParams.MATCH_PARENT;
        int thickness = getResources().getDimensionPixelSize(R.dimen.pane_divider_size);
        int paneWidth = horizontal ? 0 : crossAxis;
        int paneHeight = horizontal ? crossAxis : 0;
        paneA.setLayoutParams(new LinearLayout.LayoutParams(paneWidth, paneHeight, 1f));
        paneB.setLayoutParams(new LinearLayout.LayoutParams(paneWidth, paneHeight, 1f));
        divider.setLayoutParams(new LinearLayout.LayoutParams(
                horizontal ? thickness : crossAxis, horizontal ? crossAxis : thickness));
    }

    private void applyPaneMode() {
        boolean dual = Prefs.dualPane(this);
        paneB.setVisibility(dual ? View.VISIBLE : View.GONE);
        divider.setVisibility(dual ? View.VISIBLE : View.GONE);
        arrangePanes();
        focusPane(dual && activePane == paneB ? paneB : paneA);
    }

    private void focusPane(PaneView pane) {
        boolean dual = paneB.getVisibility() == View.VISIBLE;
        activePane = dual && pane == paneB ? paneB : paneA;
        paneA.setPaneState(dual, activePane == paneA);
        paneB.setPaneState(dual, activePane == paneB);
        updatePasteBar();
        invalidateOptionsMenu();
    }

    @Override
    public void onPaneFocused(PaneView pane) {
        if (pane != activePane && actionMode == null) {
            focusPane(pane);
        }
    }

    private void requestStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (!Environment.isExternalStorageManager()) {
                new AlertDialog.Builder(this)
                        .setTitle(R.string.storage_permission)
                        .setMessage(R.string.storage_permission_rationale)
                        .setPositiveButton(R.string.grant, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                try {
                                    startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                            Uri.parse("package:" + getPackageName())));
                                } catch (Exception e) {
                                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                                }
                            }
                        })
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            }
        } else {
            String perm = Build.VERSION.SDK_INT >= 29
                    ? Manifest.permission.WRITE_EXTERNAL_STORAGE
                    : Manifest.permission.READ_EXTERNAL_STORAGE;
            if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE}, 10);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        paneA.refreshData();
        paneB.refreshData();
    }

    @Override
    public void onBackPressed() {
        PaneView pane = focusedPane();
        if (actionMode != null) {
            actionMode.finish();
            return;
        }
        if (pane.closeFilter()) {
            invalidateOptionsMenu();
            return;
        }
        if (pane.navigateBack()) {
            return;
        }
        super.onBackPressed();
    }

    private PaneView focusedPane() {
        return activePane;
    }

    // ---------------- PaneView.Listener ----------------

    @Override
    public void onEntryActivated(PaneView pane, FileEntry e) {
        focusPane(pane);
        if (e.path.startsWith("app:")) {
            if ("app:analysis".equals(e.path)) {
                StorageAnalysisActivity.pickAndRun(this, pane.cwd().startsWith("/") ? pane.cwd() : "/storage/emulated/0");
            } else if ("app:duplicates".equals(e.path)) {
                DuplicatesActivity.pickAndRun(this, pane.cwd().startsWith("/") ? pane.cwd() : "/storage/emulated/0");
            }
            return;
        }
        if (e.isDir) {
            return; // handled by the pane itself
        }
        openFile(pane, e);
    }

    private void openFile(PaneView pane, FileEntry e) {
        String path = e.path;
        String ext = e.ext();
        if (path.startsWith("saf://")) {
            toast(R.string.saf_open_hint);
            return;
        }
        if ("apk".equals(ext)) {
            startActivity(new Intent(this, ApkInfoActivity.class).putExtra("path", path));
            return;
        }
        if ("zip".equals(ext) || "tar".equals(ext) || "gz".equals(ext) || "7z".equals(ext)
                || "tgz".equals(ext) || "jar".equals(ext)) {
            startActivity(new Intent(this, ArchiveActivity.class).putExtra("path", path));
            return;
        }
        if (looksTextual(e)) {
            startActivity(new Intent(this, TextEditorActivity.class).putExtra("path", path)
                    .putExtra("readonly", !new File(path).canWrite()));
            return;
        }
        if (isBinaryInspectable(e)) {
            startActivity(new Intent(this, HexEditorActivity.class).putExtra("path", path));
            return;
        }
        // Hand off to the system with Open With chooser.
        openExternally(path, true);
    }

    private boolean looksTextual(FileEntry e) {
        switch (e.ext()) {
            case "txt": case "md": case "log": case "json": case "xml": case "html": case "css":
            case "js": case "ts": case "java": case "kt": case "gradle": case "properties": case "ini":
            case "conf": case "sh": case "py": case "c": case "h": case "cpp": case "rs": case "go":
            case "toml": case "yaml": case "yml": case "csv": case "sql": case "gitignore":
            case "dockerfile": case "": // extensionless files: sniff via editor (it refuses binary)
                return true;
            default:
                return false;
        }
    }

    private boolean isBinaryInspectable(FileEntry e) {
        switch (e.ext()) {
            case "so": case "bin": case "dat": case "o": case "dex": case "class":
            case "png": case "jpg": case "jpeg": case "gif": case "webp": case "pdf": case "mp3":
            case "mp4": case "sqlite": case "db":
                return true;
            default:
                return false;
        }
    }

    private void openExternally(String path, boolean chooser) {
        try {
            File f = new File(path);
            Uri uri;
            if (Build.VERSION.SDK_INT >= 24) {
                uri = FileProviderCompat.uriFor(this, f);
            } else {
                uri = Uri.fromFile(f);
            }
            Intent i = new Intent(Intent.ACTION_VIEW);
            String mime = Util.mimeFor(f.getName());
            i.setDataAndType(uri, mime != null ? mime : "application/octet-stream");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(chooser ? Intent.createChooser(i, getString(R.string.open_with)) : i);
        } catch (Exception ex) {
            Toast.makeText(this, getString(R.string.no_app_for_file), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onSelectionChanged(PaneView pane, int count) {
        if (count == 0 && selectionPane != pane) {
            return;
        }
        if (actionMode != null && selectionPane != pane) {
            actionMode.finish();
        }
        if (pane != activePane) {
            focusPane(pane);
        }
        if (actionMode != null) {
            if (count == 0) {
                actionMode.finish();
            } else {
                actionMode.setTitle(String.valueOf(count));
                actionMode.invalidate();
            }
            return;
        }
        if (count > 0) {
            startSelection(pane);
        }
    }

    @Override
    public void onNavigate(PaneView pane, String location) {
        focusPane(pane);
    }

    private void startSelection(final PaneView pane) {
        selectionPane = pane;
        actionMode = startActionMode(new ActionMode.Callback() {
            @Override
            public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                getMenuInflater().inflate(R.menu.menu_selection, menu);
                return true;
            }

            @Override
            public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
                boolean local = allLocalPaths(pane.selectedPaths());
                menu.findItem(R.id.action_copy_paths).setVisible(local);
                menu.findItem(R.id.action_invert_selection).setVisible(local);
                menu.findItem(R.id.action_select_all).setVisible(local);
                return true;
            }

            @Override
            public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                handleSelectionAction(pane, item.getItemId());
                return true;
            }

            @Override
            public void onDestroyActionMode(ActionMode mode) {
                actionMode = null;
                selectionPane = null;
                pane.clearSelection();
            }
        }, ActionMode.TYPE_PRIMARY);
        if (actionMode != null) {
            actionMode.setTitle(String.valueOf(pane.selectedPaths().size()));
        } else {
            selectionPane = null;
            pane.clearSelection();
        }
    }

    private static boolean allLocalPaths(java.util.Collection<String> paths) {
        for (String path : paths) {
            if (!path.startsWith("/")) {
                return false;
            }
        }
        return !paths.isEmpty();
    }

    private void copyPaths(List<String> paths) {
        if (!allLocalPaths(paths)) {
            toast(R.string.unsupported_location);
            return;
        }
        String text = android.text.TextUtils.join("\n", paths);
        if (text.length() > 100_000) {
            toast(R.string.paths_too_long);
            return;
        }
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.copy_paths), text));
        if (Build.VERSION.SDK_INT < 33) {
            toast(R.string.paths_copied);
        }
        clearActionMode();
    }

    private void handleSelectionAction(PaneView pane, int id) {
        final ArrayList<String> sel = new ArrayList<>(pane.selectedPaths());
        if (id == R.id.action_copy) {
            clipboardPaths = sel;
            clipboardMove = false;
            clearActionMode();
            updatePasteBar();
            toast(R.string.copied_to_clipboard);
        } else if (id == R.id.action_move) {
            clipboardPaths = sel;
            clipboardMove = true;
            clearActionMode();
            updatePasteBar();
            toast(R.string.cut_to_clipboard);
        } else if (id == R.id.action_delete) {
            confirmDelete(sel);
        } else if (id == R.id.action_rename) {
            if (sel.size() == 1) {
                renameDialog(sel.get(0));
            } else {
                BatchRenameDialog.show(this, pane.cwd(), sel, new Runnable() {
                    @Override
                    public void run() {
                        pane.refreshData();
                    }
                });
                clearActionMode();
            }
        } else if (id == R.id.action_compress) {
            CreateArchiveDialog.show(this, sel, new Runnable() {
                @Override
                public void run() {
                    pane.refreshData();
                }
            });
            clearActionMode();
        } else if (id == R.id.action_hash) {
            HashDialog.show(this, sel);
            clearActionMode();
        } else if (id == R.id.action_properties) {
            PropertiesDialog.show(this, sel);
            clearActionMode();
        } else if (id == R.id.action_share) {
            share(sel);
            clearActionMode();
        } else if (id == R.id.action_select_all) {
            pane.selectVisible(false);
        } else if (id == R.id.action_invert_selection) {
            pane.selectVisible(true);
        } else if (id == R.id.action_copy_paths) {
            copyPaths(sel);
        } else if (id == R.id.action_bookmark) {
            if (sel.size() == 1) {
                Locations.toggleBookmark(this, sel.get(0));
                toast(R.string.bookmark_toggled);
            }
            clearActionMode();
        } else {
            clearActionMode();
        }
    }

    private void clearActionMode() {
        if (actionMode != null) {
            actionMode.finish();
        }
    }

    private void confirmDelete(final ArrayList<String> sel) {
        if (Prefs.confirmDelete(this)) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.delete_title)
                    .setMessage(getResources().getQuantityString(R.plurals.delete_confirm, sel.size(), sel.size()))
                    .setPositiveButton(R.string.delete, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int w) {
                            deleteNow(sel);
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } else {
            deleteNow(sel);
        }
    }

    private void deleteNow(final ArrayList<String> sel) {
        for (String path : sel) {
            if (!path.startsWith("/")) {
                toast(R.string.unsupported_location);
                return;
            }
        }
        clearActionMode();
        Ops.run(this, getString(R.string.deleting), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                int r = NativeEngine.deleteFiles(sel.toArray(new String[0]), token,
                        progressForCurrentPane());
                if (r == -2) {
                    throw new Ops.CancelException();
                }
                if (r < 0) {
                    throw new Exception("delete failed");
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                paneA.refreshData();
                paneB.refreshData();
            }
        });
    }

    /** ProgressListener bound to the currently visible pane context. */
    private NativeEngine.ProgressListener progressForCurrentPane() {
        return new NativeEngine.ProgressListener() {
            private final android.os.Handler h = new android.os.Handler(getMainLooper());
            private TextView detail = pasteBar; // reuse bar for cheap feedback

            @Override
            public void onProgress(long filesDone, long filesTotal, long bytesDone, long bytesTotal, String item) {
                // No-op outside the progress dialog; Ops.run drives the dialog.
            }
        };
    }

    private void renameDialog(final String path) {
        clearActionMode();
        final EditText input = new EditText(this);
        input.setText(new File(path).getName());
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle(R.string.rename)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        final String newName = input.getText().toString().trim();
                        if (newName.isEmpty()) {
                            return;
                        }
                        final File f = new File(path);
                        final String dst = new File(f.getParentFile(), newName).getAbsolutePath();
                        if (new File(dst).exists()) {
                            toast(R.string.file_exists);
                            return;
                        }
                        Ops.run(MainActivity.this, getString(R.string.rename), new Ops.Job() {
                            @Override
                            public void run(long token) throws Exception {
                                if (!NativeEngine.rename(path, dst, false, token)) {
                                    throw new Exception("rename failed");
                                }
                            }
                        }, new Runnable() {
                            @Override
                            public void run() {
                                paneA.refreshData();
                                paneB.refreshData();
                            }
                        });
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void share(ArrayList<String> sel) {
        ArrayList<Uri> uris = new ArrayList<>();
        for (String p : sel) {
            File f = new File(p);
            if (f.exists()) {
                uris.add(FileProviderCompat.uriFor(this, f));
            }
        }
        if (uris.isEmpty()) {
            return;
        }
        Intent i;
        if (uris.size() == 1) {
            i = new Intent(Intent.ACTION_SEND);
            i.setType(Util.mimeFor(sel.get(0)) != null ? Util.mimeFor(sel.get(0)) : "application/octet-stream");
            i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        } else {
            i = new Intent(Intent.ACTION_SEND_MULTIPLE);
            i.setType("*/*");
            i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, getString(R.string.share)));
    }

    // ---------------- paste / clipboard ----------------

    private void updatePasteBar() {
        boolean active = clipboardPaths != null && !clipboardPaths.isEmpty();
        pasteBar.setVisibility(active ? View.VISIBLE : View.GONE);
        if (active) {
            String location = activePane.cwd();
            if (!location.startsWith("/")) {
                pasteBar.setText(getString(R.string.paste_choose_target, clipboardPaths.size()));
                return;
            }
            String folder = new File(location).getName();
            if (folder.isEmpty()) {
                folder = location;
            }
            if (paneB.getVisibility() == View.VISIBLE) {
                folder = getString(R.string.pane_destination, activePane.paneLabel(), folder);
            }
            String action = getString(clipboardMove ? R.string.paste_move_here : R.string.paste_copy_here);
            pasteBar.setText(getString(R.string.paste_target, action, clipboardPaths.size(), folder));
        }
    }

    private void pasteTo(final PaneView target) {
        if (clipboardPaths == null || clipboardPaths.isEmpty()) {
            return;
        }
        String dest;
        if (target.cwd().startsWith("/") && new File(target.cwd()).isDirectory()) {
            dest = target.cwd();
        } else {
            promptDestination(new DestinationCallback() {
                @Override
                public void onDestination(String dir) {
                    doCopyMove(dir);
                }
            });
            return;
        }
        doCopyMove(dest);
    }

    private void doCopyMove(final String dest) {
        final ArrayList<String> srcs = clipboardPaths;
        for (String path : srcs) {
            if (!path.startsWith("/")) {
                toast(R.string.unsupported_location);
                return;
            }
        }
        final boolean move = clipboardMove;
        final boolean verify = Prefs.verifyCopies(this);
        Ops.run(this, getString(move ? R.string.moving : R.string.copying), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                int result = NativeEngine.copyFiles(srcs.toArray(new String[0]), dest, move,
                        verify, token, Ops.dialogProgress(null, null, null),
                        Ops.conflictResolver(MainActivity.this, false));
                if (result == NativeEngine.TRANSFER_CANCELLED) {
                    throw new Ops.CancelException();
                }
                if (result == NativeEngine.TRANSFER_SKIPPED) {
                    throw new java.io.IOException(getString(R.string.transfer_skipped));
                }
                if (result < 0) {
                    throw new java.io.IOException(getString(R.string.transfer_failed));
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                clipboardPaths = null;
                updatePasteBar();
                paneA.refreshData();
                paneB.refreshData();
                toast(R.string.done);
            }
        }, new Runnable() {
            @Override
            public void run() {
                paneA.refreshData();
                paneB.refreshData();
                updatePasteBar();
            }
        });
    }

    private interface DestinationCallback {
        void onDestination(String dir);
    }

    private void promptDestination(final DestinationCallback cb) {
        final EditText input = new EditText(this);
        input.setText(Environment.getExternalStorageDirectory().getAbsolutePath());
        input.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        new AlertDialog.Builder(this)
                .setTitle(R.string.choose_destination)
                .setMessage(R.string.choose_destination_hint)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        cb.onDestination(input.getText().toString().trim());
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ---------------- options menu ----------------

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_main, menu);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        PaneView pane = focusedPane();
        menu.findItem(R.id.menu_up).setEnabled(pane.cwd().startsWith("/") && !"/".equals(pane.cwd()));
        menu.findItem(R.id.menu_forward).setEnabled(pane.canGoForward());
        menu.findItem(R.id.menu_filter).setEnabled(pane.canFilter())
                .setTitle(pane.isFilterOpen() ? R.string.close_folder_filter : R.string.folder_filter);
        menu.findItem(R.id.menu_dual).setChecked(Prefs.dualPane(this));
        menu.findItem(R.id.menu_grid).setChecked(Prefs.gridMode(this));
        menu.findItem(R.id.menu_hidden).setChecked(Prefs.showHidden(this));
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.menu_sort) {
            showSortDialog();
            return true;
        } else if (id == R.id.menu_go_to_folder) {
            showFolderDialog(focusedPane());
            return true;
        } else if (id == R.id.menu_filter) {
            PaneView pane = focusedPane();
            if (!pane.closeFilter()) {
                pane.showFilter();
            }
            invalidateOptionsMenu();
            return true;
        } else if (id == R.id.menu_forward) {
            return focusedPane().navigateForward();
        } else if (id == R.id.menu_dual) {
            Prefs.setDualPane(this, !Prefs.dualPane(this));
            applyPaneMode();
            invalidateOptionsMenu();
            return true;
        } else if (id == R.id.menu_grid) {
            boolean grid = !Prefs.gridMode(this);
            Prefs.setGridMode(this, grid);
            paneA.setViewMode(grid, true);
            paneB.setViewMode(grid, true);
            return true;
        } else if (id == R.id.menu_hidden) {
            Prefs.setShowHidden(this, !Prefs.showHidden(this));
            paneA.refreshData();
            paneB.refreshData();
            return true;
        } else if (id == R.id.menu_search) {
            showSearchDialog(focusedPane());
            return true;
        } else if (id == R.id.menu_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        } else if (id == R.id.menu_refresh) {
            paneA.refreshData();
            paneB.refreshData();
            return true;
        } else if (id == R.id.menu_up) {
            PaneView pane = focusedPane();
            if (pane.cwd().startsWith("/") && !"/".equals(pane.cwd())) {
                File f = new File(pane.cwd());
                File parent = f.getParentFile();
                if (parent != null) {
                    pane.navigate(parent.getAbsolutePath());
                }
            }
            return true;
        } else if (id == R.id.menu_new_folder) {
            newFolderDialog(focusedPane());
            return true;
        } else if (id == R.id.menu_add_storage) {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 20);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 20 && resultCode == RESULT_OK && data != null && data.getData() != null) {
            SafAccess.registerTree(this, data.getData());
            paneA.navigate(PaneView.LOCATION_ROOT);
            toast(R.string.storage_added);
        }
    }

    private void showSortDialog() {
        int current = SortOrder.choice(Prefs.sortKey(this), Prefs.sortReverse(this));
        new AlertDialog.Builder(this)
                .setTitle(R.string.sort_by)
                .setSingleChoiceItems(R.array.folder_sort_orders, current,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int choice) {
                                dialog.dismiss();
                                if (choice != current) {
                                    Prefs.setSortOrder(MainActivity.this, SortOrder.key(choice),
                                            SortOrder.reversed(choice));
                                    paneA.refreshSort();
                                    paneB.refreshSort();
                                }
                            }
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showFolderDialog(final PaneView pane) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_go_to_folder, null);
        final EditText path = view.findViewById(R.id.folder_path);
        String initial = pane.isShowingSearch() ? pane.searchRoot() : pane.cwd();
        if (!initial.startsWith("/")) {
            initial = Environment.getExternalStorageDirectory().getAbsolutePath();
        }
        path.setText(initial);
        path.selectAll();

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.go_to_folder)
                .setView(view)
                .setPositiveButton(R.string.open_folder, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.show();
        final View open = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        open.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                File directory = FolderPath.readableDirectory(path.getText().toString());
                if (directory == null) {
                    path.setError(getString(R.string.folder_path_invalid));
                    path.requestFocus();
                    return;
                }
                dialog.dismiss();
                if (!directory.getPath().equals(pane.cwd())) {
                    pane.navigate(directory.getPath());
                }
            }
        });
        path.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView view, int action, android.view.KeyEvent event) {
                if (action != android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                    return false;
                }
                open.performClick();
                return true;
            }
        });
    }

    private void newFolderDialog(final PaneView pane) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        new AlertDialog.Builder(this)
                .setTitle(R.string.new_folder)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        final String name = input.getText().toString().trim();
                        if (name.isEmpty()) {
                            return;
                        }
                        if (pane.cwd().startsWith("saf://")) {
                            try {
                                SafAccess.createDirectory(MainActivity.this, pane.cwd(), name);
                                pane.refreshData();
                            } catch (Exception e) {
                                toast(e.getMessage());
                            }
                            return;
                        }
                        final String dir = pane.cwd() + "/" + name;
                        Ops.run(MainActivity.this, getString(R.string.new_folder), new Ops.Job() {
                            @Override
                            public void run(long token) throws Exception {
                                if (!NativeEngine.mkdirs(dir, token)) {
                                    throw new Exception("mkdirs failed");
                                }
                            }
                        }, new Runnable() {
                            @Override
                            public void run() {
                                pane.refreshData();
                            }
                        });
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ---------------- search ----------------

    private void showSearchDialog(final PaneView pane) {
        final View v = LayoutInflater.from(this).inflate(R.layout.dialog_search, null);
        final EditText query = v.findViewById(R.id.search_query);
        final android.widget.Spinner mode = v.findViewById(R.id.search_mode);
        final android.widget.CheckBox hidden = v.findViewById(R.id.search_hidden);
        new AlertDialog.Builder(this)
                .setTitle(R.string.search)
                .setView(v)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String q = query.getText().toString().trim();
                        if (q.isEmpty()) {
                            return;
                        }
                        String root = pane.isShowingSearch() ? pane.searchRoot() : pane.cwd();
                        if (!root.startsWith("/")) {
                            root = Environment.getExternalStorageDirectory().getAbsolutePath();
                        }
                        runSearch(pane, root, q, mode.getSelectedItemPosition(), hidden.isChecked());
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void runSearch(final PaneView pane, final String root, final String query,
            final int mode, final boolean hidden) {
        Ops.run(this, getString(R.string.searching), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                final ArrayList<FileEntry> results = new ArrayList<>();
                final long[] scanned = new long[1];
                NativeEngine.searchFiles(root, query, mode, hidden, 5000, token,
                        new NativeEngine.SearchListener() {
                            @Override
                            public boolean onResult(String path, boolean isDir, long size, long mtime) {
                                results.add(new FileEntry(new File(path).getName(), path, isDir,
                                        size, mtime, path.contains("/."), false, 0));
                                scanned[0]++;
                                return true;
                            }
                        });
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        pane.showSearchResults(root, results, scanned[0]);
                        invalidateOptionsMenu();
                    }
                });
            }
        }, null);
    }

    private void toast(int res) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
