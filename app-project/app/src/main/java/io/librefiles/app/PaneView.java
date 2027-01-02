package io.librefiles.app;

import android.content.Context;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SearchView;
import android.widget.TextView;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.librefiles.app.engine.ArchiveEntry;
import io.librefiles.app.engine.FileEntry;
import io.librefiles.app.engine.NativeEngine;

/**
 * One browser pane: compact file list/grid, selection, history.
 * Independent from any other pane instance (own cwd, history, selection).
 */
public class PaneView extends LinearLayout {

    public interface Listener {
        void onPaneFocused(PaneView pane);

        void onEntryActivated(PaneView pane, FileEntry entry);

        ArchiveEntry[] readArchive(String path);

        void onSelectionChanged(PaneView pane, int count);

        void onSelectionActions(PaneView pane);

        void onNavigate(PaneView pane, String location);

        void onListingChanged(PaneView pane);
    }

    public static final String LOCATION_ROOT = "root://";

    private final ListView listView;
    private final GridView gridView;
    private final SearchView filterView;
    private final TextView footer;
    private final View indicator;
    private final TextView empty;
    private CharSequence paneLabel;

    private static final java.util.concurrent.ExecutorService LISTING_POOL =
            java.util.concurrent.Executors.newFixedThreadPool(2);
    private int listingGeneration;
    private ArchiveFolder archive;
    private Listener listener;
    private String cwd = LOCATION_ROOT;
    private final ArrayList<String> backStack = new ArrayList<>();
    private final ArrayList<String> forwardStack = new ArrayList<>();
    private List<FileEntry> entries = new ArrayList<>();
    private List<FileEntry> visible = entries;
    private final Set<String> selected = new LinkedHashSet<>();
    private int swipeAnchor = -1;
    private final SelectionSwipe swipe = new SelectionSwipe();
    private boolean listingReady;
    private int listingRevision;
    private Map<String, FolderComparison.State> comparison;
    private int folderCount;
    private long availableSpace = -1;
    private boolean writable;
    private boolean useGrid;
    private String searchRoot = null; // when set, shows search results

    private final FileAdapter adapter = new FileAdapter();
    private FileThumbnails thumbnails;
    private boolean compact;
    private int rowHeight;
    private int nameSize;

    void refreshDisplay(FileThumbnails thumbnails) {
        this.thumbnails = thumbnails;
        int[] heights = {48, 56, 68};
        int[] sizes = {14, 15, 16, 18};
        int density = Prefs.listDensity(getContext());
        compact = density == 0;
        rowHeight = Icons.dp(getContext(), heights[density]);
        nameSize = sizes[Prefs.listFont(getContext())];
        updateFooterVisibility();
        adapter.notifyDataSetChanged();
    }

    public PaneView(Context c) {
        this(c, null);
    }

    public PaneView(Context c, AttributeSet attrs) {
        super(c, attrs);
        setOrientation(VERTICAL);
        LayoutInflater.from(c).inflate(R.layout.pane_content, this, true);
        listView = findViewById(R.id.file_list);
        gridView = findViewById(R.id.file_grid);
        footer = findViewById(R.id.pane_footer);
        indicator = findViewById(R.id.pane_indicator);
        filterView = findViewById(R.id.folder_filter);
        filterView.setSaveFromParentEnabled(false);
        filterView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextChange(String query) {
                if (!selected.isEmpty()) {
                    clearSelection();
                }
                updateVisible();
                return true;
            }

            @Override
            public boolean onQueryTextSubmit(String query) {
                filterView.clearFocus();
                return true;
            }
        });
        empty = findViewById(R.id.pane_empty);
        listView.setOnTouchListener(swipe);
        gridView.setOnTouchListener(swipe);
        listView.setAdapter(adapter);
        gridView.setAdapter(adapter);
        AdapterView.OnItemClickListener tap = new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (selected.isEmpty()) {
                    activate(position);
                } else {
                    toggleSelect(position);
                }
            }
        };
        listView.setOnItemClickListener(tap);
        gridView.setOnItemClickListener(tap);
        AdapterView.OnItemLongClickListener hold = new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                swipe.reset();
                swipeAnchor = -1;
                if (position >= 0 && position < visible.size()) {
                    String path = visible.get(position).path;
                    if (ArchiveFolder.isLocation(path)) {
                        if (listener != null) {
                            listener.onEntryActivated(PaneView.this, visible.get(position));
                        }
                        return true;
                    }
                    if (!selected.contains(path)) {
                        toggleSelect(position);
                    }
                    if (selected.contains(path) && listener != null) {
                        listener.onSelectionActions(PaneView.this);
                    }
                }
                return true;
            }
        };
        listView.setOnItemLongClickListener(hold);
        gridView.setOnItemLongClickListener(hold);
        refreshDisplay(null);
        setViewMode(Prefs.gridMode(getContext()), false);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    void setPaneLabel(int label) {
        paneLabel = getContext().getText(label);
    }

    CharSequence paneLabel() {
        return paneLabel;
    }

    void setPaneState(boolean dual, boolean active) {
        boolean focused = dual && active;
        indicator.setVisibility(focused ? VISIBLE : INVISIBLE);
        footer.setActivated(focused);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN && listener != null) {
            listener.onPaneFocused(this);
        }
        return super.dispatchTouchEvent(event);
    }

    // ---------------- navigation ----------------

    void openInitialFolder(String directory) {
        load(directory, false);
    }

    String displayPath() {
        if (isShowingSearch()) {
            return searchRoot;
        }
        if (isArchive()) {
            return ArchiveFolder.displayPath(cwd);
        }
        if (LOCATION_ROOT.equals(cwd)) {
            return getContext().getString(R.string.locations);
        }
        if (cwd.startsWith("saf://")) {
            return SafAccess.displayName(getContext(), SafAccess.tokenOf(cwd));
        }
        return cwd;
    }

    CharSequence summary() {
        if (isArchive() && listingReady) {
            String info = getContext().getString(R.string.archive_summary, footer.getText());
            return archive == null ? info : archive.format + " · " + info;
        }
        if (!listingReady || isShowingSearch() || !cwd.startsWith("/") || isFilterOpen()) {
            return footer.getText();
        }
        String counts = getContext().getString(R.string.browser_counts, folderCount, entries.size() - folderCount);
        if (availableSpace < 0) {
            return counts;
        }
        return getContext().getString(R.string.browser_status, counts, Ops.human(availableSpace),
                getContext().getString(writable ? R.string.access_rw : R.string.access_ro));
    }

    boolean canSwap() {
        return listingReady && !isShowingSearch();
    }

    boolean canCompare() {
        return canSwap() && PaneTransfer.isLocal(cwd);
    }

    int listingRevision() {
        return listingRevision;
    }

    List<FileEntry> snapshotVisible() {
        return new ArrayList<>(visible);
    }

    boolean hasComparison() {
        return comparison != null;
    }

    void showComparison(Map<String, FolderComparison.State> states) {
        comparison = states;
        adapter.notifyDataSetChanged();
    }

    private int comparisonLabel(FolderComparison.State state) {
        switch (state) {
            case SAME: return R.string.compare_same;
            case NEWER: return R.string.compare_newer;
            case OLDER: return R.string.compare_older;
            case DIFFERENT: return R.string.compare_different;
            case ONLY_HERE: return R.string.compare_only_here;
            default: return R.string.compare_unavailable;
        }
    }

    public String cwd() {
        return cwd;
    }

    public Set<String> selectedPaths() {
        return selected;
    }

    boolean hasOnlyFilesSelected() {
        return FolderFilter.hasOnlyFiles(visible, selected);
    }

    public void clearSelection() {
        selected.clear();
        selectionChanged();
    }

    public void selectVisible(boolean invert) {
        replaceSelection(FolderFilter.selectVisible(visible, selected, invert));
    }

    String selectedType() {
        return FolderFilter.selectedType(visible, selected);
    }

    void selectSameType() {
        String type = selectedType();
        if (!type.isEmpty()) replaceSelection(FolderFilter.selectType(visible, type));
    }

    void replaceSelection(Set<String> next) {
        selected.clear();
        selected.addAll(next);
        selectionChanged();
    }

    private void selectionChanged() {
        swipeAnchor = -1;
        adapter.notifyDataSetChanged();
        if (listener != null) {
            listener.onSelectionChanged(this, selected.size());
        }
    }

    public void refreshSort() {
        if (canFilter()) {
            refreshData();
        }
    }

    boolean isArchive() {
        return ArchiveFolder.isLocation(cwd);
    }

    public boolean canFilter() {
        return cwd.startsWith("/") || cwd.startsWith("saf://") || isArchive();
    }

    public boolean isFilterOpen() {
        return filterView.getVisibility() == VISIBLE;
    }

    public void showFilter() {
        if (canFilter()) {
            filterView.setVisibility(VISIBLE);
            filterView.requestFocus();
        }
    }

    public boolean closeFilter() {
        if (!isFilterOpen()) {
            return false;
        }
        filterView.clearFocus();
        filterView.setVisibility(GONE);
        filterView.setQuery("", false);
        return true;
    }

    private void updateFooterVisibility() {
        // Keep transient messages and non-local counts that are not in the browser header.
        boolean redundant = compact && listingReady && !isShowingSearch()
                && !isFilterOpen() && !isArchive() && PaneTransfer.isLocal(cwd);
        footer.setVisibility(redundant ? GONE : VISIBLE);
    }

    private void updateVisible() {
        listingRevision++;
        swipe.reset();
        swipeAnchor = -1;
        String query = filterView.getQuery().toString().trim();
        visible = FolderFilter.match(entries, query);
        showEmptyMessage(listingReady && visible.isEmpty(), !query.isEmpty());
        if (listingReady) {
            if (query.isEmpty()) {
                footer.setText(getResources().getQuantityString(
                        R.plurals.items, visible.size(), visible.size()));
            } else {
                footer.setText(getContext().getString(
                        R.string.filtered_count, visible.size(), entries.size()));
            }
        }
        updateFooterVisibility();
        adapter.notifyDataSetChanged();
        if (listener != null) {
            listener.onListingChanged(this);
        }
    }

    private void showEmptyMessage(boolean show, boolean filtered) {
        empty.setVisibility(show ? VISIBLE : GONE);
        if (show) {
            empty.setText(filtered ? R.string.no_matches : R.string.empty_folder);
        }
    }

    public boolean navigateBack() {
        if (isShowingSearch()) {
            load(searchRoot, false);
            return true;
        }
        if (backStack.isEmpty()) {
            return false;
        }
        String target = backStack.remove(backStack.size() - 1);
        forwardStack.add(cwd);
        load(target, false);
        return true;
    }

    public boolean navigateForward() {
        if (forwardStack.isEmpty()) {
            return false;
        }
        String target = forwardStack.remove(forwardStack.size() - 1);
        backStack.add(cwd);
        load(target, false);
        return true;
    }

    public boolean canGoBack() {
        return isShowingSearch() || !backStack.isEmpty();
    }

    public boolean canGoForward() {
        return !forwardStack.isEmpty();
    }

    public void navigate(String location) {
        load(location, true);
    }

    void reload() {
        archive = null;
        refreshData();
    }

    public void refresh() {
        archive = null;
        load(cwd, false);
    }

    public void showSearchResults(String root, List<FileEntry> results, long scanned) {
        swipe.reset();
        swipeAnchor = -1;
        listingGeneration++;
        listingRevision++;
        closeFilter();
        listingReady = false;
        searchRoot = root;
        forwardStack.clear();
        entries = results;
        visible = entries;
        if (!selected.isEmpty()) {
            clearSelection();
        }
        cwd = LOCATION_ROOT + "search";
        adapter.notifyDataSetChanged();
        footer.setText(getContext().getString(R.string.search_results_footer, results.size(), scanned));
        updateFooterVisibility();
        showEmptyMessage(results.isEmpty(), true);
        if (listener != null) {
            listener.onListingChanged(this);
        }
    }

    public boolean isShowingSearch() {
        return searchRoot != null;
    }

    public String searchRoot() {
        return searchRoot;
    }

    private void load(String location, boolean recordHistory) {
        if (recordHistory && !isShowingSearch() && location.equals(cwd)) {
            refreshData();
            return;
        }
        if (recordHistory) {
            backStack.add(isShowingSearch() ? searchRoot : cwd);
            forwardStack.clear();
        }
        closeFilter();
        searchRoot = null;
        cwd = location;
        if (!isArchive()) {
            archive = null;
        }
        selected.clear();
        if (listener != null) {
            listener.onSelectionChanged(this, 0);
        }
        refreshData();
        if (!location.equals(LOCATION_ROOT) && location.startsWith("/")) {
            Locations.pushRecent(getContext(), location);
        }
        if (listener != null) {
            listener.onNavigate(this, location);
        }
    }

    /** Re-reads the current directory without touching history. */
    public void refreshData() {
        swipe.reset();
        swipeAnchor = -1;
        final int generation = ++listingGeneration;
        listingReady = false;
        if (!selected.isEmpty()) {
            clearSelection();
        }
        if (isShowingSearch()) {
            updateVisible();
            return;
        }
        String location = cwd;
        try {
            if (location.equals(LOCATION_ROOT)) {
                buildRootScreen();
                listingReady = true;
            } else if (location.startsWith("saf://")) {
                loadSaf(location);
                listingReady = true;
            } else if (isArchive()) {
                loadArchive(location, generation);
            } else {
                loadDirectory(location, generation);
            }
        } catch (Exception e) {
            entries = new ArrayList<>();
            footer.setText(getContext().getString(R.string.cannot_read) + " — " + e.getMessage());
        }
        updateVisible();
    }

    private void loadArchive(final String location, final int generation) {
        entries = new ArrayList<>();
        footer.setText(R.string.opening);
        final ArchiveFolder cached = archive;
        final Listener reader = listener;
        final boolean hidden = Prefs.showHidden(getContext());
        final int sortKey = Prefs.sortKey(getContext());
        final boolean reverse = Prefs.sortReverse(getContext());
        LISTING_POOL.execute(new Runnable() {
            @Override
            public void run() {
                ArchiveFolder folder = null;
                List<FileEntry> result = null;
                try {
                    File source = new File(ArchiveFolder.filePath(location));
                    if (cached != null && cached.isCurrent(source)) {
                        folder = cached;
                    } else if (reader != null && source.isFile() && source.canRead()) {
                        ArchiveEntry[] items = reader.readArchive(source.getAbsolutePath());
                        if (items != null) {
                            folder = new ArchiveFolder(source, items);
                        }
                    }
                    if (folder != null) {
                        result = folder.children(location, hidden, sortKey, reverse);
                    }
                } catch (Exception | LinkageError e) {
                    android.util.Log.e("LibreFiles", "Archive listing failed", e);
                }
                final ArchiveFolder snapshot = folder;
                final List<FileEntry> rows = result;
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (generation != listingGeneration) {
                            return;
                        }
                        if (rows == null) {
                            archive = null;
                            footer.setText(R.string.archive_unreadable);
                        } else {
                            archive = snapshot;
                            entries = rows;
                            listingReady = true;
                        }
                        updateVisible();
                    }
                });
            }
        });
    }

    private void loadDirectory(final String location, final int generation) {
        entries = new ArrayList<>();
        footer.setText(R.string.reloading);
        final boolean hidden = Prefs.showHidden(getContext());
        final int sortKey = Prefs.sortKey(getContext());
        final boolean reverse = Prefs.sortReverse(getContext());
        LISTING_POOL.execute(new Runnable() {
            @Override
            public void run() {
                FileEntry[] result = null;
                int directories = 0;
                long free = -1;
                boolean canWrite = false;
                try {
                    File directory = new File(location);
                    if (directory.isDirectory() && directory.canRead()) {
                        result = NativeEngine.listDir(location, hidden, sortKey, reverse, true, "");
                        if (result != null) {
                            SortOrder.correctNativeOrder(result, sortKey, reverse);
                            for (FileEntry entry : result) {
                                if (entry.isDir) {
                                    directories++;
                                }
                            }
                            free = directory.getUsableSpace();
                            canWrite = directory.canWrite();
                        }
                    }
                } catch (Exception | LinkageError e) {
                    android.util.Log.e("LibreFiles", "Directory listing failed", e);
                }
                final FileEntry[] rows = result;
                final int folders = directories;
                final long usable = free;
                final boolean writeAccess = canWrite;
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (generation != listingGeneration) {
                            return;
                        }
                        if (rows == null) {
                            footer.setText(R.string.cannot_read);
                        } else {
                            entries = new ArrayList<>();
                            for (FileEntry row : rows) {
                                if (!FileSafety.inTrash(row.path)) entries.add(row);
                            }
                            folderCount = folders;
                            availableSpace = usable;
                            writable = writeAccess;
                            listingReady = true;
                        }
                        updateVisible();
                    }
                });
            }
        });
    }

    private void loadSaf(String location) throws FileNotFoundException {
        List<SafAccess.SafEntry> children = SafAccess.listChildren(getContext(), location);
        List<FileEntry> files = new ArrayList<>();
        for (SafAccess.SafEntry item : children) {
            String name = item.name != null ? item.name : item.location;
            files.add(new FileEntry(name, item.location, item.isDir, item.size,
                    item.mtime, name.startsWith("."), false, 0));
        }
        SortOrder.sortDocuments(files, Prefs.sortKey(getContext()), Prefs.sortReverse(getContext()));
        entries = files;
    }

    private void buildRootScreen() {
        entries = new ArrayList<>();
        // Storage roots
        for (String root : Locations.storageRoots(getContext())) {
            File f = new File(root);
            entries.add(new FileEntry(f.getName() == null || f.getName().isEmpty() ? root : f.getName(),
                    root, true, 0, f.lastModified(), false, false, 0));
        }
        // SAF trees
        for (String token : SafAccess.restoreTrees(getContext())) {
            String label = SafAccess.displayName(getContext(), token);
            entries.add(new FileEntry(label, "saf://" + token, true, 0, 0, false, false, 0));
        }
        // Bookmarks
        for (String b : Locations.bookmarks(getContext())) {
            File f = new File(b);
            entries.add(new FileEntry("★ " + f.getName(), b, f.isDirectory(), f.length(),
                    f.lastModified(), false, false, 0));
        }
        // Recents
        for (String r : Locations.recents(getContext())) {
            File f = new File(r);
            entries.add(new FileEntry("⏱ " + f.getName(), r, f.isDirectory(), f.length(),
                    f.lastModified(), false, false, 0));
        }
    }

    private void activate(int position) {
        if (position < 0 || position >= visible.size()) {
            return;
        }
        FileEntry e = visible.get(position);
        if (e.isDir) {
            navigate(e.path);
        } else if (listener != null) {
            listener.onEntryActivated(this, e);
        }
    }

    private void toggleSelect(int position) {
        if (position < 0 || position >= visible.size()) {
            return;
        }
        FileEntry e = visible.get(position);
        if (!PaneTransfer.isLocal(e.path)) {
            android.widget.Toast.makeText(getContext(), R.string.local_transfer_only,
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        if (selected.contains(e.path)) {
            selected.remove(e.path);
        } else {
            selected.add(e.path);
        }
        selectionChanged();
    }

    private void selectBySwipe(int position) {
        if (swipeAnchor >= 0 && swipeAnchor != position) {
            FolderFilter.selectRange(visible, selected, swipeAnchor, position);
            selectionChanged();
        } else {
            toggleSelect(position);
            if (selected.contains(visible.get(position).path)) swipeAnchor = position;
        }
    }

    // ---------------- view mode ----------------

    public void setViewMode(boolean grid, boolean persist) {
        useGrid = grid;
        listView.setVisibility(grid ? GONE : VISIBLE);
        gridView.setVisibility(grid ? VISIBLE : GONE);
        if (persist) {
            Prefs.setGridMode(getContext(), grid);
        }
        adapter.notifyDataSetChanged();
    }

    public boolean isGrid() {
        return useGrid;
    }

    // ---------------- adapter ----------------

    /** Keep normal scrolling, taps and long presses until a horizontal swipe is clear. */
    private final class SelectionSwipe implements View.OnTouchListener {
        private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private final int threshold = Math.max(2 * slop, Icons.dp(getContext(), 32));
        private int position = -1;
        private float x;
        private float y;
        private boolean swiping;

        void reset() {
            position = -1;
            swiping = false;
        }

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                reset();
                x = event.getX();
                y = event.getY();
                int row = ((AbsListView) view).pointToPosition((int) x, (int) y);
                if (row >= 0 && row < visible.size() && PaneTransfer.isLocal(visible.get(row).path)) {
                    position = row;
                }
                return false;
            }
            if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() > 1) {
                boolean handled = swiping;
                reset();
                return handled;
            }
            if (position < 0) return false;
            float dx = Math.abs(event.getX() - x);
            float dy = Math.abs(event.getY() - y);
            if (action == MotionEvent.ACTION_MOVE && !swiping) {
                if (dy > slop && dy >= dx) {
                    reset();
                } else if (dx >= threshold && dx > 1.5f * dy) {
                    // Cancel the pending row click and long press before taking over the gesture.
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    view.onTouchEvent(cancel);
                    cancel.recycle();
                    swiping = true;
                }
            } else if (action == MotionEvent.ACTION_UP) {
                boolean handled = swiping;
                int row = position;
                reset();
                if (handled && dx >= threshold && dx > 1.5f * dy && row < visible.size()) {
                    selectBySwipe(row);
                }
                return handled;
            }
            return swiping;
        }
    }

    private class FileAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return visible.size();
        }

        @Override
        public Object getItem(int position) {
            return visible.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            FileEntry e = visible.get(position);
            View row = convertView;
            if (row == null) {
                int layout = parent == gridView ? R.layout.item_file_grid : R.layout.item_file_row;
                row = LayoutInflater.from(getContext()).inflate(layout, parent, false);
            }
            ImageView icon = row.findViewById(R.id.row_tile);
            TextView name = row.findViewById(R.id.row_name);
            TextView meta = row.findViewById(R.id.row_meta);
            View check = row.findViewById(R.id.row_check);
            if (parent != gridView) {
                row.setMinimumHeight(rowHeight);
                name.setMaxLines(compact ? 1 : 2);
                name.setEllipsize(compact ? TextUtils.TruncateAt.MIDDLE : TextUtils.TruncateAt.END);
            }
            name.setTextSize(nameSize);
            Icons.bindFile(icon, e);
            ImageView preview = row.findViewById(R.id.row_preview);
            FileThumbnails.reset(preview);
            if (thumbnails != null && getVisibility() == VISIBLE) {
                thumbnails.bind(icon, preview, e, parent == gridView);
            }
            name.setText(isShowingSearch() && ArchiveFolder.isLocation(e.path)
                    ? ArchiveFolder.displayPath(e.path) : e.name);
            StringBuilder m = new StringBuilder();
            if (e.mtimeMs > 0 && parent != gridView) {
                m.append(Util.listDate(e.mtimeMs));
                if (!e.isDir) m.append(" · ");
            }
            if (e.isDir) {
                if (m.length() == 0) m.append(getContext().getString(R.string.folder));
            } else {
                m.append(Ops.human(e.size));
            }
            if (e.isSymlink) {
                m.append(" · ").append(getContext().getString(R.string.symlink));
            }
            FolderComparison.State state = comparison == null ? null : comparison.get(e.path);
            if (state != null) {
                m.insert(0, getContext().getString(comparisonLabel(state)) + " · ");
            }
            meta.setText(m.toString());
            row.setContentDescription(name.getText() + ", " + (e.isDir
                    ? getContext().getString(R.string.folder) + ", " : "") + m);
            boolean isSel = selected.contains(e.path);
            check.setVisibility(isSel ? VISIBLE : INVISIBLE);
            row.setActivated(isSel);
            row.setSelected(isSel);
            return row;
        }
    }
}
