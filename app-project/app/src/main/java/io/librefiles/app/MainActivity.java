package io.librefiles.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.librefiles.app.engine.ArchiveEntry;
import io.librefiles.app.engine.FileEntry;
import io.librefiles.app.engine.NativeEngine;

/**
 * Home screen: one or two independent browser panes, root screen, clipboard
 * (copy/move), search, and dispatch into the tool activities.
 */
public class MainActivity extends Activity implements PaneView.Listener {

    private PaneView paneA;
    private PaneView paneB;
    private View divider;
    private TextView pasteBar;
    private PaneView activePane;
    private BrowserChrome chrome;
    private FileThumbnails thumbnails;
    private boolean storageAccess;
    private String activeTheme;
    private int activeAccent;
    private boolean refreshAfterTool;
    private static final int STORAGE_PERMISSION = 10;
    private static final int ADD_STORAGE = 20;

    // clipboard
    private ArrayList<String> clipboardPaths;
    private boolean clipboardMove;

    private PaneView selectionPane;
    private TrashDialog trash;
    private boolean dashboard;
    private StorageDashboard storageDashboard;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        activeTheme = Prefs.getTheme(this);
        activeAccent = Prefs.getAccent(this);
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);
        trash = new TrashDialog(this);
        storageDashboard = new StorageDashboard(this);
        AppWindow.apply(this);
        AppWindow.registerBack(this);
        chrome = new BrowserChrome(this, new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                handleBrowserCommand(view.getId());
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (selectionPane == null && paneB.getVisibility() == View.VISIBLE) {
                    focusPane(otherPane(focusedPane()));
                }
            }
        });
        findViewById(R.id.browser_switch).setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View view) {
                toggleFolderFilter();
                return true;
            }
        });
        findViewById(R.id.browser_up).setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View view) {
                showFolderDialog(focusedPane());
                return true;
            }
        });
        paneA = findViewById(R.id.pane_a);
        paneB = findViewById(R.id.pane_b);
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

        String storage = internalStorage();
        paneA.openInitialFolder(initialPath(savedInstanceState, "pane_path_a", storage));
        paneB.openInitialFolder(initialPath(savedInstanceState, "pane_path_b", storage));
        focusPane(savedInstanceState != null && savedInstanceState.getBoolean("pane_active_b")
                ? paneB : paneA);
        storageAccess = hasStorageAccess();
        if (storageAccess && savedInstanceState == null) {
            openPinnedFolder(getIntent());
        }
        if (!storageAccess && savedInstanceState == null) {
            requestStorage();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openPinnedFolder(intent);
    }

    private void openPinnedFolder(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        String path = intent.getStringExtra("pinned_folder");
        if (!hasStorageAccess() || FolderPath.readableDirectory(path) == null) {
            toast(R.string.shortcut_unavailable);
            return;
        }
        try {
            FileSafety.checked(new File(path));
            finishSelection();
            paneA.navigate(path);
        } catch (java.io.IOException e) {
            toast(R.string.shortcut_unavailable);
        }
    }

    private void applyPaneMode() {
        boolean dual = Prefs.dualPane(this);
        paneB.setVisibility(dual ? View.VISIBLE : View.GONE);
        divider.setVisibility(dual ? View.VISIBLE : View.GONE);
        focusPane(dual && activePane == paneB ? paneB : paneA);
    }

    private void focusPane(PaneView pane) {
        boolean dual = paneB.getVisibility() == View.VISIBLE;
        activePane = dual && pane == paneB ? paneB : paneA;
        paneA.setPaneState(dual, activePane == paneA);
        paneB.setPaneState(dual, activePane == paneB);
        updateBrowserChrome();
        invalidateOptionsMenu();
    }

    @Override
    public void onPaneFocused(PaneView pane) {
        if (pane != activePane) {
            finishSelection();
            focusPane(pane);
        }
    }

    private String internalStorage() {
        return Environment.getExternalStorageDirectory().getAbsolutePath();
    }

    private boolean hasStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.storage_permission)
                    .setMessage(R.string.storage_permission_rationale)
                    .setNeutralButton(R.string.add_storage, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface dialog, int which) {
                            handleBrowserCommand(R.id.drawer_add_storage);
                        }
                    })
                    .setPositiveButton(R.string.grant, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface dialog, int which) {
                            try {
                                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (android.content.ActivityNotFoundException e) {
                                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                            }
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, STORAGE_PERMISSION);
        }
    }

    private String initialPath(Bundle state, String key, String fallback) {
        if (state == null) return fallback;
        String path = state.getString(key);
        return PaneTransfer.isLocal(path) && !FileSafety.inTrash(path) ? path : fallback;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("pane_path_a", paneA.cwd());
        out.putString("pane_path_b", paneB.cwd());
        out.putBoolean("pane_active_b", activePane == paneB);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!activeTheme.equals(Prefs.getTheme(this)) || activeAccent != Prefs.getAccent(this)) {
            recreate();
            return;
        }
        refreshFileDisplay();
        updateBrowserChrome();
        boolean granted = hasStorageAccess();
        if (storageAccess != granted || refreshAfterTool) {
            storageAccess = granted;
            refreshAfterTool = false;
            refreshPanes();
        }
    }

    private void refreshFileDisplay() {
        if (Prefs.showThumbnails(this)) {
            if (thumbnails == null) thumbnails = new FileThumbnails(getApplicationContext());
        } else {
            stopThumbnails();
        }
        paneA.refreshDisplay(thumbnails);
        paneB.refreshDisplay(thumbnails);
    }

    @Override
    protected void onStop() {
        stopThumbnails();
        super.onStop();
    }

    private void stopThumbnails() {
        if (thumbnails == null) return;
        thumbnails.close();
        thumbnails = null;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == STORAGE_PERMISSION) {
            storageAccess = hasStorageAccess();
            refreshPanes();
        }
    }

    void refreshPanes() {
        paneA.refreshData();
        paneB.refreshData();
        updateBrowserChrome();
    }

    private void updateBrowserChrome() {
        if (activePane != null) {
            chrome.render(activePane, paneB.getVisibility() == View.VISIBLE, selectionPane != null, dashboard);
            updatePasteBar();
        }
    }

    private PaneView otherPane(PaneView pane) {
        return pane == paneA ? paneB : paneA;
    }

    private void syncOtherPane(PaneView source) {
        PaneView target = otherPane(source);
        if (target.getVisibility() != View.VISIBLE) return;
        String path = source.isShowingSearch() ? source.searchRoot() : source.cwd();
        String destination = ArchiveFolder.syncPath(path);
        if (FolderPath.readableDirectory(destination) == null) {
            toast(R.string.sync_unavailable);
        } else if (destination.equals(target.cwd())) {
            toast(R.string.sync_already);
        } else {
            target.navigate(destination);
            focusPane(source);
            toast(getString(R.string.sync_done, target.paneLabel(), destination));
        }
    }

    private void swapFolders() {
        if (!paneA.canSwap() || !paneB.canSwap()) return;
        String left = paneA.cwd();
        String right = paneB.cwd();
        if (left.equals(right)) {
            toast(R.string.sync_already);
            return;
        }
        PaneView source = activePane;
        paneA.navigate(right);
        paneB.navigate(left);
        focusPane(source);
    }

    private void clearComparison() {
        if (paneA.hasComparison()) {
            paneA.showComparison(null);
            paneB.showComparison(null);
        }
    }

    private void compareFolders() {
        if (paneA.hasComparison()) {
            clearComparison();
            return;
        }
        if (!paneA.canCompare() || !paneB.canCompare()) return;
        final List<FileEntry> left = paneA.snapshotVisible();
        final List<FileEntry> right = paneB.snapshotVisible();
        final int revisionA = paneA.listingRevision();
        final int revisionB = paneB.listingRevision();
        final class Result {
            Map<String, FolderComparison.State> states;
        }
        final Result result = new Result();
        Ops.runSafe(this, getString(R.string.compare_checking), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                result.states = FolderComparison.compare(left, right, progress);
                progress.check();
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (revisionA != paneA.listingRevision() || revisionB != paneB.listingRevision()
                        || paneB.getVisibility() != View.VISIBLE) {
                    toast(R.string.compare_changed);
                } else if (result.states.isEmpty()) {
                    toast(R.string.compare_empty);
                } else {
                    paneA.showComparison(result.states);
                    paneB.showComparison(result.states);
                }
            }
        }, null);
    }

    void showDashboard(boolean visible) {
        finishSelection();
        dashboard = visible;
        if (visible) {
            focusedPane().clearFocus();
            storageDashboard.refresh(focusedPane());
        }
        updateBrowserChrome();
        invalidateOptionsMenu();
    }

    void trashImage(String path) {
        ArrayList<String> paths = new ArrayList<>();
        paths.add(path);
        trash.stage(paths);
    }

    void openTrash() {
        handleBrowserCommand(R.id.drawer_trash);
    }

    private void toggleFolderFilter() {
        PaneView pane = focusedPane();
        if (!pane.canFilter()) {
            toast(R.string.unsupported_location);
            return;
        }
        if (!pane.closeFilter()) {
            pane.showFilter();
        }
        updateBrowserChrome();
        invalidateOptionsMenu();
    }

    private void handleBrowserCommand(int id) {
        PaneView pane = focusedPane();
        if (selectionPane != null) {
            if (id == R.id.quick_copy) handleSelectionAction(selectionPane, R.id.action_copy);
            else if (id == R.id.quick_move) handleSelectionAction(selectionPane, R.id.action_move);
            else if (id == R.id.quick_rename) handleSelectionAction(selectionPane, R.id.action_rename);
            else if (id == R.id.quick_compress) handleSelectionAction(selectionPane, R.id.action_compress);
            else if (id == R.id.quick_trash) handleSelectionAction(selectionPane, R.id.action_delete);
            else if (id == R.id.quick_more) showMoreActions(selectionPane);
            else if (id == R.id.selection_clear) {
                finishSelection();
            } else if (id == R.id.selection_actions) {
                onSelectionActions(selectionPane);
            } else if (id == R.id.selection_more) {
                showMoreActions(selectionPane);
            } else if (id == R.id.action_select_all || id == R.id.action_invert_selection) {
                handleSelectionAction(selectionPane, id);
            }
            return;
        }
        chrome.closeDrawer();
        if (id == R.id.workspace_mode || id == R.id.drawer_dashboard) {
            if (id == R.id.workspace_mode && dashboard && !Prefs.dualPane(this)) {
                Prefs.setDualPane(this, true);
                applyPaneMode();
            }
            showDashboard(id == R.id.drawer_dashboard || !dashboard);
            return;
        }
        if (dashboard) showDashboard(false);
        if (id == R.id.browser_back) {
            if (!pane.closeFilter()) {
                pane.navigateBack();
            }
        } else if (id == R.id.browser_forward) {
            pane.navigateForward();
        } else if (id == R.id.browser_switch) {
            syncOtherPane(pane);
        } else if (id == R.id.browser_up) {
            if (pane.isShowingSearch()) {
                pane.navigateBack();
            } else if (pane.isArchive()) {
                pane.navigate(ArchiveFolder.parent(pane.cwd()));
            } else if (PaneTransfer.isLocal(pane.cwd())) {
                File parent = new File(pane.cwd()).getParentFile();
                if (parent != null) {
                    pane.navigate(parent.getAbsolutePath());
                }
            }
        } else if (id == R.id.browser_location) {
            showFolderDialog(pane);
        } else if (id == R.id.browser_create) {
            showCreateDialog(pane);
        } else if (id == R.id.drawer_internal) {
            pane.navigate(internalStorage());
        } else if (id == R.id.drawer_locations) {
            pane.navigate(PaneView.LOCATION_ROOT);
        } else if (id == R.id.drawer_access) {
            requestStorage();
        } else if (id == R.id.drawer_add_storage) {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), ADD_STORAGE);
        } else if (id == R.id.drawer_editor) {
            refreshAfterTool = true;
            String directory = pane.isShowingSearch() ? pane.searchRoot() : pane.cwd();
            startActivity(new Intent(this, TextEditorActivity.class)
                    .putExtra("untitled", true).putExtra("directory", directory));
        } else if (id == R.id.drawer_trash) {
            trash.show();
        } else if (id == R.id.drawer_tasks) {
            TasksDialog.show(this);
        } else if (id == R.id.drawer_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
        } else if (id == R.id.drawer_analysis || id == R.id.drawer_duplicates) {
            String path = pane.isShowingSearch() ? pane.searchRoot() : pane.cwd();
            if (FolderPath.readableDirectory(path) == null) {
                toast(R.string.scan_local_only);
                return;
            }
            if (id == R.id.drawer_analysis) {
                StorageAnalysisActivity.pickAndRun(this, path);
            } else {
                refreshAfterTool = true;
                DuplicatesActivity.pickAndRun(this, path);
            }
        }
        updateBrowserChrome();
        invalidateOptionsMenu();
    }

    @Override
    public void onBackPressed() {
        if (chrome.closeDrawer()) {
            return;
        }
        if (dashboard) {
            showDashboard(false);
            return;
        }
        PaneView pane = focusedPane();
        if (selectionPane != null) {
            finishSelection();
            return;
        }
        if (pane.closeFilter()) {
            updateBrowserChrome();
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
        if (ArchiveFolder.isLocation(e.path)) {
            if (e.isDir) showArchiveItem(e);
            else if (GalleryDialog.imageName(e.name)) GalleryDialog.open(this, pane, e.path);
            else openArchiveTools(e.path, true);
        } else if (!e.isDir) {
            refreshAfterTool = true;
            openFile(pane, e);
        }
    }

    @Override
    public ArchiveEntry[] readArchive(String path) {
        try {
            File file = new File(path);
            if ("7Z".equals(FileFormat.inspect(file, null).label)) {
                return NativeEngine.listArchive(path, Ops.passwordProvider(this));
            }
            return SafeArchive.list(file, SafeArchive.QUIET).rows();
        } catch (java.io.IOException e) {
            return null;
        }
    }

    private void showArchiveItem(final FileEntry entry) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.properties)
                .setMessage(PropertiesDialog.archiveDetails(this, entry))
                .setPositiveButton(R.string.archive_tools, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        openArchiveTools(entry.path);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void openArchiveTools(String location) {
        openArchiveTools(location, false);
    }

    private void openArchiveTools(String location, boolean preview) {
        Intent intent = new Intent(this, ArchiveActivity.class);
        intent.putExtra("path", ArchiveFolder.filePath(location));
        intent.putExtra("entry", ArchiveFolder.inside(location));
        intent.putExtra("preview", preview);
        refreshAfterTool = true;
        startActivity(intent);
    }

    private void openFile(PaneView pane, FileEntry e) {
        FileOpen.start(this, pane, e.path, false);
    }

    @Override
    public void onSelectionChanged(PaneView pane, int count) {
        if (count == 0) {
            if (selectionPane == pane) {
                selectionPane = null;
                updateBrowserChrome();
            }
            return;
        }
        if (selectionPane != pane) {
            finishSelection();
            selectionPane = pane;
        }
        if (pane != activePane) {
            focusPane(pane);
        } else {
            if (count > 1) {
                findViewById(R.id.quick_copy).setContentDescription(hasOppositeFolder(pane)
                        ? transferLabel(pane, false) : getString(R.string.copy_to_clipboard));
                findViewById(R.id.quick_move).setContentDescription(hasOppositeFolder(pane)
                        ? transferLabel(pane, true) : getString(R.string.cut_clipboard_short));
            }
            updateBrowserChrome();
        }
    }

    @Override
    public void onSelectionActions(final PaneView pane) {
        if (pane != selectionPane || isFinishing()) {
            return;
        }
        pane.clearFocus();
        boolean direct = hasOppositeFolder(pane);
        String copy = direct ? transferLabel(pane, false) : getString(R.string.copy_to_clipboard);
        String move = direct ? transferLabel(pane, true) : getString(R.string.cut_clipboard_short);
        String link = direct ? directionLabel(pane, R.string.create_link) : null;
        SelectionActions.show(this, pane, copy, move, link, new SelectionActions.Listener() {
            @Override
            public void onAction(int id) {
                if (selectionPane == pane) {
                    handleSelectionAction(pane, id);
                }
            }
        });
    }

    private void showMoreActions(final PaneView pane) {
        boolean quick = pane.selectedPaths().size() > 1;
        PopupMenu popup = new PopupMenu(this, findViewById(quick ? R.id.quick_more : R.id.selection_more));
        popup.inflate(R.menu.menu_selection);
        if (quick) {
            popup.getMenu().add(0, R.id.selection_actions, 0, R.string.file_actions);
            popup.getMenu().add(0, R.id.action_select_all, 1, R.string.select_visible);
            popup.getMenu().add(0, R.id.action_invert_selection, 2, R.string.invert_selection);
            popup.getMenu().add(0, R.id.selection_clear, 3, R.string.clear_selection);
        }
        boolean direct = hasOppositeFolder(pane);
        String type = pane.selectedType();
        popup.getMenu().findItem(R.id.action_select_type).setVisible(!type.isEmpty())
                .setTitle(getString(R.string.select_same_type, type));
        popup.getMenu().findItem(R.id.action_open_as).setVisible(
                pane.selectedPaths().size() == 1 && pane.hasOnlyFilesSelected());
        boolean encrypt = pane.hasOnlyFilesSelected() && pane.canCompare();
        boolean decrypt = encrypt;
        for (String path : pane.selectedPaths()) {
            encrypt &= !FileCipher.encrypted(path) && !FileSafety.sidecar(path);
            decrypt &= FileCipher.encrypted(path);
        }
        popup.getMenu().findItem(R.id.action_encrypt).setVisible(encrypt);
        popup.getMenu().findItem(R.id.action_decrypt).setVisible(decrypt);
        popup.getMenu().findItem(R.id.action_queue_copy).setVisible(direct
                && pane.canCompare() && pane.hasOnlyFilesSelected());
        popup.getMenu().findItem(R.id.action_diff).setVisible(pane.hasOnlyFilesSelected()
                && pane.canCompare() && (pane.selectedPaths().size() == 2
                || (pane.selectedPaths().size() == 1 && hasOppositeFolder(pane))));
        popup.getMenu().findItem(R.id.action_hash).setVisible(pane.hasOnlyFilesSelected());
        popup.getMenu().findItem(R.id.action_regex_rename).setVisible(pane.selectedPaths().size() > 1
                && pane.hasOnlyFilesSelected() && pane.canCompare());
        popup.getMenu().findItem(R.id.action_copy_clipboard).setVisible(direct);
        popup.getMenu().findItem(R.id.action_cut_clipboard).setVisible(direct);
        popup.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                if (selectionPane == pane) {
                    int id = item.getItemId();
                    if (id == R.id.selection_actions || id == R.id.selection_clear) handleBrowserCommand(id);
                    else handleSelectionAction(pane, id);
                }
                return true;
            }
        });
        popup.show();
    }

    @Override
    public void onNavigate(PaneView pane, String location) {
        focusPane(pane);
    }

    @Override
    public void onListingChanged(PaneView pane) {
        clearComparison();
        if (pane == activePane) {
            updateBrowserChrome();
        }
    }

    private static boolean allLocalPaths(java.util.Collection<String> paths) {
        for (String path : paths) {
            if (!PaneTransfer.isLocal(path)) {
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
        finishSelection();
    }

    private boolean hasOppositeFolder(PaneView pane) {
        return paneB.getVisibility() == View.VISIBLE && PaneTransfer.isLocal(otherPane(pane).cwd());
    }

    private String transferLabel(PaneView source, boolean move) {
        return directionLabel(source, move ? R.string.move : R.string.copy);
    }

    private String directionLabel(PaneView source, int command) {
        return getString(R.string.transfer_direction, getString(command),
                PaneTransfer.direction(source == paneA));
    }

    private void confirmTransfer(PaneView source, final ArrayList<String> paths, final boolean move) {
        final String destination = otherPane(source).cwd();
        final String label = transferLabel(source, move);
        new AlertDialog.Builder(this)
                .setTitle(label)
                .setMessage(getString(R.string.transfer_confirmation, paths.size(), destination))
                .setPositiveButton(move ? R.string.move : R.string.copy,
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                finishSelection();
                                doCopyMove(paths, destination, move, false, label);
                            }
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmLink(PaneView source, final String path) {
        final String destination = otherPane(source).cwd();
        final String title = directionLabel(source, R.string.create_link);
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(getString(R.string.link_confirmation, path, destination))
                .setPositiveButton(R.string.create_link, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        Ops.run(MainActivity.this, title, new Ops.Job() {
                            @Override
                            public void run(long token) throws Exception {
                                FileSafety.checked(new File(path));
                                FileSafety.checked(new File(destination));
                                if (FileSafety.sidecar(path)) throw new java.io.IOException("Backup links are not allowed.");
                                switch (PaneTransfer.createLink(path, destination)) {
                                    case CONFLICT:
                                        throw new java.io.IOException(getString(R.string.link_exists));
                                    case UNAVAILABLE:
                                        throw new java.io.IOException(getString(R.string.link_unsupported));
                                    case CREATED:
                                        break;
                                }
                            }
                        }, new Runnable() {
                            @Override
                            public void run() {
                                finishSelection();
                                refreshPanes();
                                toast(R.string.link_created);
                            }
                        });
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void handleSelectionAction(PaneView pane, int id) {
        final ArrayList<String> sel = new ArrayList<>(pane.selectedPaths());
        if (sel.isEmpty()) {
            return;
        }
        if (id == R.id.action_extract) {
            if (sel.size() != 1 || !pane.hasOnlyFilesSelected() || !ZipExtract.offered(sel.get(0))) return;
            File source = new File(sel.get(0));
            PaneView other = otherPane(pane);
            boolean opposite = hasOppositeFolder(pane) && other.canCompare();
            File destination = opposite ? new File(other.cwd()) : null;
            finishSelection();
            ExtractDialog.open(this, source, destination, other.paneLabel());
            return;
        }
        if (id == R.id.action_queue_copy) {
            final String destination = otherPane(pane).cwd();
            finishSelection();
            Ops.runSafe(this, getString(R.string.queue_copy), new Ops.SafeJob() {
                @Override public void run(SafeArchive.Progress progress) throws Exception {
                    progress.check();
                    CopyQueue.INSTANCE.add(sel, destination);
                }
            }, new Runnable() {
                @Override public void run() {
                    toast(getString(R.string.queue_added, sel.size()));
                    TasksDialog.show(MainActivity.this);
                }
            }, null);
            return;
        }
        if (id == R.id.action_encrypt || id == R.id.action_decrypt) {
            finishSelection();
            CipherDialog.show(this, sel, id == R.id.action_decrypt);
            return;
        }
        if (id == R.id.action_diff) {
            File left = new File(sel.get(0));
            File right = sel.size() == 2 ? new File(sel.get(1))
                    : new File(otherPane(pane).cwd(), left.getName());
            if (!right.isFile() || left.equals(right)) {
                toast(R.string.diff_missing);
                return;
            }
            finishSelection();
            if (sel.size() == 1 && pane == paneB) DiffDialog.open(this, right, left);
            else DiffDialog.open(this, left, right);
            return;
        }
        if (id == R.id.action_select_pattern || id == R.id.action_regex_rename) {
            PatternDialog.show(this, pane, id == R.id.action_regex_rename);
            return;
        }
        if (id == R.id.action_select_type) {
            pane.selectSameType();
            return;
        }
        if (id == R.id.action_open_as && sel.size() == 1 && pane.hasOnlyFilesSelected()) {
            refreshAfterTool = true;
            finishSelection();
            FileOpen.start(this, pane, sel.get(0), true);
            return;
        }
        if (id == R.id.action_copy || id == R.id.action_move
                || id == R.id.action_copy_clipboard || id == R.id.action_cut_clipboard) {
            boolean move = id == R.id.action_move || id == R.id.action_cut_clipboard;
            if ((id == R.id.action_copy || id == R.id.action_move) && hasOppositeFolder(pane)) {
                confirmTransfer(pane, sel, move);
                return;
            }
            clipboardPaths = sel;
            clipboardMove = move;
            finishSelection();
            updatePasteBar();
            toast(move ? R.string.cut_to_clipboard : R.string.copied_to_clipboard);
        } else if (id == R.id.action_link) {
            if (sel.size() == 1 && hasOppositeFolder(pane)) {
                confirmLink(pane, sel.get(0));
            }
        } else if (id == R.id.action_open_with) {
            if (sel.size() == 1 && pane.hasOnlyFilesSelected()) {
                refreshAfterTool = true;
                FileOpen.start(this, pane, sel.get(0), true);
                finishSelection();
            }
        } else if (id == R.id.action_delete) {
            trash.confirmDelete(sel);
        } else if (id == R.id.action_delete_permanent) {
            confirmPermanentDelete(sel, null);
        } else if (id == R.id.action_rename) {
            if (sel.size() == 1) {
                renameDialog(sel.get(0));
            } else if (PaneTransfer.isLocal(pane.cwd())) {
                BatchRenameDialog.show(this, pane.cwd(), sel, new Runnable() {
                    @Override
                    public void run() {
                        pane.refreshData();
                    }
                });
                finishSelection();
            }
        } else if (id == R.id.action_compress) {
            CreateArchiveDialog.show(this, sel, new Runnable() {
                @Override
                public void run() {
                    pane.refreshData();
                }
            });
            finishSelection();
        } else if (id == R.id.action_hash && pane.hasOnlyFilesSelected()) {
            HashDialog.show(this, sel);
            finishSelection();
        } else if (id == R.id.action_properties) {
            PropertiesDialog.show(this, sel);
            finishSelection();
        } else if (id == R.id.action_share) {
            share(sel);
            finishSelection();
        } else if (id == R.id.action_select_all) {
            pane.selectVisible(false);
        } else if (id == R.id.action_invert_selection) {
            pane.selectVisible(true);
        } else if (id == R.id.action_copy_paths) {
            copyPaths(sel);
        } else if (id == R.id.action_bookmark) {
            if (sel.size() == 1 && Locations.isBookmarked(this, sel.get(0))) {
                Locations.toggleBookmark(this, sel.get(0));
                toast(R.string.bookmark_toggled);
            } else if (Locations.addBookmarks(this, sel)) {
                toast(R.string.bookmarks_added);
            } else {
                Toast.makeText(this, getString(R.string.bookmark_limit, Locations.MAX), Toast.LENGTH_LONG).show();
                return;
            }
            finishSelection();
        }
    }

    void finishSelection() {
        if (selectionPane != null) {
            selectionPane.clearSelection();
        }
    }

    void confirmPermanentDelete(final List<String> sel, final DeletePlan plan) {
        boolean backup = sel.size() == 1 && FileSafety.sidecar(sel.get(0));
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_title)
                .setMessage(backup ? getString(R.string.safe_delete_backup, new File(sel.get(0)).getName())
                        : getResources().getQuantityString(R.plurals.delete_confirm, sel.size(), sel.size()))
                .setPositiveButton(R.string.delete_final, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        deleteNow(sel, plan);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void deleteNow(final List<String> sel, final DeletePlan plan) {
        for (String path : sel) {
            if (!path.startsWith("/")) {
                toast(R.string.unsupported_location);
                return;
            }
        }
        finishSelection();
        Ops.run(this, getString(R.string.deleting), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                if (sel.size() == 1 && FileSafety.sidecar(sel.get(0))) {
                    File backup = FileSafety.checked(new File(sel.get(0)));
                    if (!backup.isFile()) throw new java.io.IOException("Not a backup file.");
                    java.nio.file.Files.delete(backup.toPath());
                    return;
                }
                if (plan == null) FileSafety.trees(sel);
                else plan.verify(SafeArchive.QUIET);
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
                refreshPanes();
            }
        }, new Runnable() {
            @Override
            public void run() {
                refreshPanes();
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
        finishSelection();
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
                                FileSafety.tree(new File(path), 0);
                                FileSafety.forWrite(new File(dst));
                                if (FileSafety.sidecar(dst)) throw new java.io.IOException("Reserved backup extension.");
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

    void share(ArrayList<String> sel) {
        ArrayList<Uri> uris = new ArrayList<>();
        for (String p : sel) {
            File f = new File(p);
            if (!f.isFile()) {
                toast(R.string.transfer_unavailable);
                return;
            }
            uris.add(FileProviderCompat.uriFor(this, f));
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
        boolean active = !dashboard && selectionPane == null && clipboardPaths != null && !clipboardPaths.isEmpty();
        pasteBar.setVisibility(active ? View.VISIBLE : View.GONE);
        if (active) {
            String location = activePane.cwd();
            if (!PaneTransfer.isLocal(location)) {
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

    private void pasteTo(PaneView target) {
        if (clipboardPaths == null || clipboardPaths.isEmpty()) {
            return;
        }
        final ArrayList<String> paths = new ArrayList<>(clipboardPaths);
        final boolean move = clipboardMove;
        final String title = getString(move ? R.string.moving : R.string.copying);
        if (PaneTransfer.isLocal(target.cwd())) {
            doCopyMove(paths, target.cwd(), move, true, title);
        } else {
            promptDestination(new DestinationCallback() {
                @Override
                public void onDestination(String dir) {
                    doCopyMove(paths, dir, move, true, title);
                }
            });
        }
    }

    private void doCopyMove(final ArrayList<String> srcs, final String dest, final boolean move,
            final boolean fromClipboard, String title) {
        final boolean verify = Prefs.verifyCopies(this);
        Ops.run(this, title, new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                switch (PaneTransfer.validate(srcs, dest)) {
                    case SAME_FOLDER:
                        throw new java.io.IOException(getString(R.string.transfer_same_folder));
                    case INSIDE_SOURCE:
                        throw new java.io.IOException(getString(R.string.transfer_inside_source));
                    case UNSUPPORTED:
                        throw new java.io.IOException(getString(R.string.local_transfer_only));
                    case UNAVAILABLE:
                        throw new java.io.IOException(getString(R.string.transfer_unavailable));
                    case READY:
                        break;
                }
                FileSafety.trees(srcs);
                FileSafety.checked(new File(dest));
                for (String src : srcs) {
                    File target = new File(dest, new File(src).getName());
                    FileSafety.forWrite(target);
                    if (target.exists()) FileSafety.tree(target, 0);
                }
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
                if (fromClipboard) {
                    clipboardPaths = null;
                }
                refreshPanes();
                toast(R.string.done);
            }
        }, new Runnable() {
            @Override
            public void run() {
                refreshPanes();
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

    @Override
    public void onConfigurationChanged(android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        updateBrowserChrome();
        invalidateOptionsMenu();
    }

    // ---------------- options menu ----------------

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_main, menu);
        if (chrome == null || !chrome.hasWideHeader()) {
            menu.findItem(R.id.menu_filter).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
            menu.findItem(R.id.menu_sort).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        }
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.setGroupVisible(0, !dashboard);
        if (dashboard) return true;
        PaneView pane = focusedPane();
        menu.findItem(R.id.menu_export).setEnabled(pane.canCompare() || pane.isArchive());
        menu.findItem(R.id.menu_pin).setVisible(pane.canCompare());
        menu.findItem(R.id.menu_bookmark).setVisible(pane.canCompare())
                .setTitle(Locations.isBookmarked(this, pane.cwd())
                        ? R.string.remove_bookmark : R.string.workspace_bookmark);
        menu.findItem(R.id.menu_select_pattern).setEnabled(pane.canCompare() || pane.isShowingSearch());
        menu.findItem(R.id.menu_create).setEnabled(pane.canFilter() && !pane.isArchive());
        menu.findItem(R.id.menu_archive).setVisible(pane.isArchive());
        menu.findItem(R.id.menu_search).setEnabled(PaneTransfer.isLocal(pane.cwd()) || pane.isShowingSearch());
        menu.findItem(R.id.menu_filter).setEnabled(pane.canFilter())
                .setTitle(pane.isFilterOpen() ? R.string.close_folder_filter : R.string.folder_filter);
        boolean dual = paneB.getVisibility() == View.VISIBLE;
        menu.findItem(R.id.menu_switch_pane).setVisible(dual);
        menu.findItem(R.id.menu_sync).setVisible(dual).setEnabled(pane.canSwap());
        menu.findItem(R.id.menu_swap).setVisible(dual).setEnabled(paneA.canSwap() && paneB.canSwap());
        menu.findItem(R.id.menu_compare).setVisible(dual).setEnabled(paneA.canCompare() && paneB.canCompare())
                .setTitle(paneA.hasComparison() ? R.string.compare_clear : R.string.compare_folders);
        menu.findItem(R.id.menu_dual).setChecked(Prefs.dualPane(this));
        menu.findItem(R.id.menu_grid).setChecked(Prefs.gridMode(this));
        menu.findItem(R.id.menu_thumbnails).setChecked(Prefs.showThumbnails(this));
        menu.findItem(R.id.menu_hidden).setChecked(Prefs.showHidden(this));
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.menu_thumbnails) {
            Prefs.setShowThumbnails(this, !Prefs.showThumbnails(this));
            refreshFileDisplay();
            invalidateOptionsMenu();
            return true;
        }
        finishSelection();
        if (id == android.R.id.home) {
            focusedPane().clearFocus();
            chrome.openDrawer(focusedPane(), hasStorageAccess());
            return true;
        } else if (id == R.id.menu_archive && focusedPane().isArchive()) {
            openArchiveTools(focusedPane().cwd());
            return true;
        } else if (id == R.id.menu_sort) {
            showSortDialog();
            return true;
        } else if (id == R.id.menu_go_to_folder) {
            showFolderDialog(focusedPane());
            return true;
        } else if (id == R.id.menu_bookmark) {
            PaneView pane = focusedPane();
            if (!pane.canCompare()) return true;
            if (Locations.isBookmarked(this, pane.cwd())) {
                Locations.toggleBookmark(this, pane.cwd());
                toast(R.string.bookmark_toggled);
            } else if (Locations.addBookmarks(this, java.util.Collections.singletonList(pane.cwd()))) {
                toast(R.string.bookmarks_added);
            } else {
                Toast.makeText(this, getString(R.string.bookmark_limit, Locations.MAX), Toast.LENGTH_LONG).show();
            }
            invalidateOptionsMenu();
            return true;
        } else if (id == R.id.menu_themes) {
            SettingsActivity.pickTheme(this);
            return true;
        } else if (id == R.id.menu_sync) {
            syncOtherPane(focusedPane());
            return true;
        } else if (id == R.id.menu_switch_pane) {
            focusPane(otherPane(focusedPane()));
            return true;
        } else if (id == R.id.menu_filter) {
            toggleFolderFilter();
            return true;
        } else if (id == R.id.menu_export) {
            exportListing(focusedPane());
            return true;
        } else if (id == R.id.menu_pin) {
            pinFolder(focusedPane());
            return true;
        } else if (id == R.id.menu_select_pattern) {
            PatternDialog.show(this, focusedPane(), false);
            return true;
        } else if (id == R.id.menu_swap) {
            swapFolders();
            return true;
        } else if (id == R.id.menu_compare) {
            compareFolders();
            return true;
        } else if (id == R.id.menu_dual) {
            clearComparison();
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
            refreshPanes();
            return true;
        } else if (id == R.id.menu_search) {
            showSearchDialog(focusedPane());
            return true;
        } else if (id == R.id.menu_refresh) {
            paneA.reload();
            paneB.reload();
            return true;
        } else if (id == R.id.menu_create) {
            showCreateDialog(focusedPane());
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == ADD_STORAGE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            try {
                SafAccess.registerTree(this, data.getData());
                focusedPane().navigate("saf://" + SafAccess.tokenFor(data.getData()));
                toast(R.string.storage_added);
            } catch (SecurityException error) {
                toast(R.string.unsupported_location);
            }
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
        if (pane.isArchive()) {
            initial = new File(ArchiveFolder.filePath(pane.cwd())).getParent();
        }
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

    private void showCreateDialog(final PaneView pane) {
        final String directory = pane.cwd();
        if (!pane.canFilter() || pane.isArchive()) {
            toast(R.string.unsupported_location);
            return;
        }
        View content = LayoutInflater.from(this).inflate(R.layout.dialog_create_item, null);
        final android.widget.RadioGroup type = content.findViewById(R.id.create_type);
        final EditText nameField = content.findViewById(R.id.create_name);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.create)
                .setView(content)
                .setPositiveButton(R.string.create, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        final View create = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        create.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final String name = nameField.getText().toString().trim();
                if (!FolderPath.validName(name)) {
                    nameField.setError(getString(R.string.invalid_item_name));
                    nameField.requestFocus();
                    return;
                }
                final boolean folder = type.getCheckedRadioButtonId() == R.id.create_folder;
                dialog.dismiss();
                Ops.run(MainActivity.this, getString(folder ? R.string.new_folder : R.string.new_file),
                        new Ops.Job() {
                            @Override
                            public void run(long token) throws Exception {
                                if (directory.startsWith("saf://")) {
                                    if (folder) {
                                        SafAccess.createDirectory(MainActivity.this, directory, name);
                                    } else {
                                        String mime = Util.mimeFor(name);
                                        SafAccess.createFile(MainActivity.this, directory, name,
                                                mime == null ? "application/octet-stream" : mime);
                                    }
                                } else if (!FolderPath.createChild(directory, name, folder)) {
                                    throw new java.io.IOException(getString(new File(directory, name).exists()
                                            ? R.string.file_exists : R.string.transfer_unavailable));
                                }
                            }
                        }, new Runnable() {
                            @Override
                            public void run() {
                                refreshPanes();
                            }
                        });
            }
        });
        nameField.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView view, int action, android.view.KeyEvent event) {
                if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                    return false;
                }
                create.performClick();
                return true;
            }
        });
    }

    private void exportListing(final PaneView pane) {
        final String location = pane.cwd();
        View layout = getLayoutInflater().inflate(R.layout.dialog_export, null);
        final EditText name = layout.findViewById(R.id.export_name);
        final android.widget.CheckBox tree = layout.findViewById(R.id.export_tree);
        name.setText("listing.txt");
        name.setSelectAllOnFocus(true);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.export_listing)
                .setView(layout)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                final String file = name.getText().toString();
                if (!FolderPath.validName(file) || !file.toLowerCase(java.util.Locale.ROOT).endsWith(".txt")) {
                    name.setError(getString(R.string.export_invalid));
                    return;
                }
                final File[] result = new File[1];
                final boolean asTree = tree.isChecked();
                final boolean showHidden = Prefs.showHidden(MainActivity.this);
                dialog.dismiss();
                Ops.runSafe(MainActivity.this, getString(R.string.export_listing), new Ops.SafeJob() {
                    @Override
                    public void run(SafeArchive.Progress progress) throws Exception {
                        result[0] = ListingExport.save(location, file, asTree, showHidden, progress);
                    }
                }, new Runnable() {
                    @Override
                    public void run() {
                        refreshPanes();
                        toast(result[0].getPath());
                    }
                }, null);
            }
        });
    }

    private void pinFolder(PaneView pane) {
        android.content.pm.ShortcutManager manager = getSystemService(android.content.pm.ShortcutManager.class);
        File dir = FolderPath.readableDirectory(pane.cwd());
        if (dir == null || manager == null || !manager.isRequestPinShortcutSupported()) {
            toast(R.string.shortcut_unavailable);
            return;
        }
        try {
            FileSafety.checked(dir);
            String path = dir.getPath();
            Intent open = new Intent(this, MainActivity.class).setAction(Intent.ACTION_VIEW)
                    .putExtra("pinned_folder", path);
            String id = java.util.UUID.nameUUIDFromBytes(path.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .toString();
            String title = dir.getName().isEmpty() ? getString(R.string.internal_storage) : dir.getName();
            android.content.pm.ShortcutInfo info = new android.content.pm.ShortcutInfo.Builder(this, id)
                    .setShortLabel(title)
                    .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_folder))
                    .setIntent(open)
                    .build();
            if (!manager.requestPinShortcut(info, null)) toast(R.string.shortcut_unavailable);
        } catch (java.io.IOException | RuntimeException e) {
            toast(R.string.shortcut_unavailable);
        }
    }

    private void showSearchDialog(final PaneView pane) {
        final View layout = LayoutInflater.from(this).inflate(R.layout.dialog_search, null);
        final EditText query = layout.findViewById(R.id.search_query);
        final EditText min = layout.findViewById(R.id.search_min);
        final EditText max = layout.findViewById(R.id.search_max);
        final EditText date = layout.findViewById(R.id.search_date);
        final EditText content = layout.findViewById(R.id.search_content);
        final android.widget.Spinner mode = layout.findViewById(R.id.search_mode);
        final android.widget.CheckBox hidden = layout.findViewById(R.id.search_hidden);
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.search)
                .setView(layout)
                .setPositiveButton(R.string.search, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                String root = pane.isShowingSearch() ? pane.searchRoot() : pane.cwd();
                if (FolderPath.readableDirectory(root) == null) {
                    toast(R.string.scan_local_only);
                    return;
                }
                String name = query.getText().toString();
                try {
                    if (min.length() == 0 && max.length() == 0 && date.length() == 0 && content.length() == 0) {
                        if (name.isEmpty()) {
                            query.setError(getString(R.string.search_query_hint));
                            return;
                        }
                        runSearch(pane, root, name, mode.getSelectedItemPosition(), hidden.isChecked());
                    } else {
                        SearchOptions options = new SearchOptions(name, mode.getSelectedItemPosition(),
                                hidden.isChecked(), min.getText().toString(), max.getText().toString(),
                                date.getText().toString().trim(), content.getText().toString());
                        runAdvanced(pane, root, options);
                    }
                    dialog.dismiss();
                } catch (RuntimeException e) {
                    date.setError(getString(R.string.search_input_error));
                }
            }
        });
    }

    void runAdvanced(final PaneView pane, final String root, final SearchOptions options) {
        final int revision = pane.listingRevision();
        final SearchOptions.Result[] data = new SearchOptions.Result[1];
        Ops.runSafe(this, getString(R.string.searching), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                data[0] = options.scan(new File(root), progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (revision != pane.listingRevision()) return;
                SearchOptions.Result result = data[0];
                pane.showSearchResults(root, result.rows, result.scanned);
                if (result.limited || result.skipped > 0) {
                    Toast.makeText(MainActivity.this, getString(R.string.search_partial, result.skipped),
                            Toast.LENGTH_LONG).show();
                }
            }
        }, null);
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
                                if (FileSafety.sidecar(path) || FileSafety.inTrash(path)) return true;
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
