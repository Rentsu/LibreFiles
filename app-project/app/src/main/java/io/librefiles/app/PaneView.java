package io.librefiles.app;

import android.content.Context;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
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
import java.util.Set;

import io.librefiles.app.engine.FileEntry;
import io.librefiles.app.engine.NativeEngine;

/**
 * One browser pane: breadcrumbs, compact file list/grid, selection, history.
 * Independent from any other pane instance (own cwd, history, selection).
 */
public class PaneView extends LinearLayout {

    public interface Listener {
        void onPaneFocused(PaneView pane);

        void onEntryActivated(PaneView pane, FileEntry entry);

        void onSelectionChanged(PaneView pane, int count);

        void onNavigate(PaneView pane, String location);
    }

    public static final String LOCATION_ROOT = "root://";

    private final HorizontalScrollView breadcrumbScroll;
    private final LinearLayout breadcrumbRow;
    private final ListView listView;
    private final GridView gridView;
    private final SearchView filterView;
    private final TextView footer;
    private final TextView empty;
    private final TextView paneSwitch;

    private static final java.util.concurrent.ExecutorService LISTING_POOL =
            java.util.concurrent.Executors.newFixedThreadPool(2);
    private int listingGeneration;
    private Listener listener;
    private String cwd = LOCATION_ROOT;
    private final ArrayList<String> backStack = new ArrayList<>();
    private final ArrayList<String> forwardStack = new ArrayList<>();
    private List<FileEntry> entries = new ArrayList<>();
    private List<FileEntry> visible = entries;
    private final Set<String> selected = new LinkedHashSet<>();
    private boolean listingReady;
    private boolean useGrid;
    private String searchRoot = null; // when set, shows search results

    private final FileAdapter adapter = new FileAdapter();

    public PaneView(Context c) {
        this(c, null);
    }

    public PaneView(Context c, AttributeSet attrs) {
        super(c, attrs);
        setOrientation(VERTICAL);
        LayoutInflater.from(c).inflate(R.layout.pane_content, this, true);
        breadcrumbScroll = findViewById(R.id.breadcrumb_scroll);
        breadcrumbRow = findViewById(R.id.breadcrumb_row);
        listView = findViewById(R.id.file_list);
        gridView = findViewById(R.id.file_grid);
        footer = findViewById(R.id.pane_footer);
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
        paneSwitch = findViewById(R.id.pane_switch);
        paneSwitch.setOnClickListener(new OnClickListener() {
            @Override
            public void onClick(View v) {
                if (listener != null) {
                    listener.onPaneFocused(PaneView.this);
                }
            }
        });

        listView.setAdapter(adapter);
        gridView.setAdapter(adapter);
        AdapterView.OnItemClickListener tap = new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                activate(position);
            }
        };
        listView.setOnItemClickListener(tap);
        gridView.setOnItemClickListener(tap);
        AdapterView.OnItemLongClickListener hold = new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                toggleSelect(position);
                return true;
            }
        };
        listView.setOnItemLongClickListener(hold);
        gridView.setOnItemLongClickListener(hold);
        setViewMode(Prefs.gridMode(getContext()), false);
    }

    public void setListener(Listener l) {
        listener = l;
    }

    void setPaneLabel(int label) {
        paneSwitch.setText(label);
    }

    CharSequence paneLabel() {
        return paneSwitch.getText();
    }

    void setPaneState(boolean dual, boolean active) {
        paneSwitch.setVisibility(dual ? VISIBLE : GONE);
        paneSwitch.setActivated(active);
        paneSwitch.setContentDescription(getContext().getString(
                active ? R.string.pane_active : R.string.pane_activate, paneLabel()));
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN && listener != null) {
            listener.onPaneFocused(this);
        }
        return super.dispatchTouchEvent(event);
    }

    // ---------------- navigation ----------------

    public String cwd() {
        return cwd;
    }

    public Set<String> selectedPaths() {
        return selected;
    }

    public void clearSelection() {
        selected.clear();
        adapter.notifyDataSetChanged();
        if (listener != null) {
            listener.onSelectionChanged(this, 0);
        }
    }

    public void selectVisible(boolean invert) {
        Set<String> next = FolderFilter.selectVisible(visible, selected, invert);
        selected.clear();
        selected.addAll(next);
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

    public boolean canFilter() {
        return cwd.startsWith("/") || cwd.startsWith("saf://");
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

    private void updateVisible() {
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
        adapter.notifyDataSetChanged();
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

    public void refresh() {
        load(cwd, false);
    }

    public void showSearchResults(String root, List<FileEntry> results, long scanned) {
        listingGeneration++;
        closeFilter();
        listingReady = false;
        searchRoot = root;
        forwardStack.clear();
        entries = results;
        visible = entries;
        selected.clear();
        cwd = LOCATION_ROOT + "search";
        renderBreadcrumbs();
        adapter.notifyDataSetChanged();
        footer.setText(getContext().getString(R.string.search_results_footer, results.size(), scanned));
        showEmptyMessage(results.isEmpty(), true);
    }

    public boolean isShowingSearch() {
        return searchRoot != null;
    }

    public String searchRoot() {
        return searchRoot;
    }

    private void load(String location, boolean recordHistory) {
        if (recordHistory) {
            backStack.add(isShowingSearch() ? searchRoot : cwd);
            forwardStack.clear();
        }
        closeFilter();
        searchRoot = null;
        cwd = location;
        selected.clear();
        if (listener != null) {
            listener.onSelectionChanged(this, 0);
        }
        refreshData();
        renderBreadcrumbs();
        if (!location.equals(LOCATION_ROOT) && location.startsWith("/")) {
            Locations.pushRecent(getContext(), location);
        }
        if (listener != null) {
            listener.onNavigate(this, location);
        }
    }

    /** Re-reads the current directory without touching history. */
    public void refreshData() {
        final int generation = ++listingGeneration;
        listingReady = false;
        if (!selected.isEmpty()) {
            clearSelection();
        }
        String location = cwd.equals(LOCATION_ROOT + "search") ? LOCATION_ROOT : cwd;
        try {
            if (location.equals(LOCATION_ROOT)) {
                buildRootScreen();
                listingReady = true;
            } else if (location.startsWith("saf://")) {
                loadSaf(location);
                listingReady = true;
            } else {
                loadDirectory(location, generation);
            }
        } catch (Exception e) {
            entries = new ArrayList<>();
            footer.setText(getContext().getString(R.string.cannot_read) + " — " + e.getMessage());
        }
        updateVisible();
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
                try {
                    File directory = new File(location);
                    if (directory.isDirectory() && directory.canRead()) {
                        result = NativeEngine.listDir(location, hidden, sortKey, reverse, true, "");
                    }
                } catch (Exception | LinkageError e) {
                    android.util.Log.e("LibreFiles", "Directory listing failed", e);
                }
                final FileEntry[] rows = result;
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (generation != listingGeneration) {
                            return;
                        }
                        if (rows == null) {
                            footer.setText(R.string.cannot_read);
                        } else {
                            entries = new ArrayList<>(java.util.Arrays.asList(rows));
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
        // Tools
        entries.add(placeholder("app:analysis", getContext().getString(R.string.storage_analysis), true));
        entries.add(placeholder("app:duplicates", getContext().getString(R.string.duplicate_finder), true));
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

    private FileEntry placeholder(String path, String label, boolean dir) {
        return new FileEntry(label, path, dir, 0, 0, false, false, 0);
    }

    private void activate(int position) {
        if (position < 0 || position >= visible.size()) {
            return;
        }
        FileEntry e = visible.get(position);
        if (e.path.startsWith("app:")) {
            if (listener != null) {
                listener.onEntryActivated(this, e);
            }
            return;
        }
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
        if (selected.contains(e.path)) {
            selected.remove(e.path);
        } else {
            selected.add(e.path);
        }
        adapter.notifyDataSetChanged();
        if (listener != null) {
            listener.onSelectionChanged(this, selected.size());
        }
    }

    // ---------------- breadcrumbs ----------------

    private void renderBreadcrumbs() {
        breadcrumbRow.removeAllViews();
        addCrumb(getContext().getString(R.string.root), LOCATION_ROOT);
        if (isShowingSearch()) {
            addCrumb(getContext().getString(R.string.search_results), null);
        } else if (cwd.startsWith("saf://")) {
            addDocumentCrumbs();
        } else if (cwd.startsWith("/")) {
            String path = "";
            for (String segment : new File(cwd).getAbsolutePath().split("/")) {
                if (!segment.isEmpty()) {
                    path += "/" + segment;
                    addCrumb(segment, path);
                }
            }
        }

        TextView current = (TextView) breadcrumbRow.getChildAt(breadcrumbRow.getChildCount() - 1);
        current.setTypeface(null, android.graphics.Typeface.BOLD);
        current.setBackgroundResource(R.drawable.crumb_bg);
        scrollToCurrentCrumb();
    }

    private void addDocumentCrumbs() {
        String token = SafAccess.tokenOf(cwd);
        String tree = "saf://" + token;
        addCrumb(SafAccess.displayName(getContext(), token), tree);
        String docId = SafAccess.docIdOf(cwd);
        int colon = docId.indexOf(':');
        if (colon < 0) {
            return;
        }
        String path = tree + "/" + docId.substring(0, colon + 1);
        for (String segment : docId.substring(colon + 1).split("/")) {
            if (!segment.isEmpty()) {
                path += segment;
                addCrumb(segment, path);
                path += "/";
            }
        }
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (width != oldWidth) {
            scrollToCurrentCrumb();
        }
    }

    private void scrollToCurrentCrumb() {
        breadcrumbScroll.post(new Runnable() {
            @Override
            public void run() {
                boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
                breadcrumbScroll.scrollTo(rtl ? 0 : breadcrumbRow.getWidth(), 0);
            }
        });
    }

    private void addCrumb(String label, String location) {
        if (breadcrumbRow.getChildCount() > 0) {
            TextView separator = new TextView(getContext());
            separator.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            separator.setText(getLayoutDirection() == LAYOUT_DIRECTION_RTL ? "‹" : "›");
            separator.setTextSize(18);
            breadcrumbRow.addView(separator);
        }
        TextView crumb = new TextView(getContext(), null, 0, R.style.PaneBreadcrumb);
        crumb.setText(label);
        crumb.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        if (location != null) {
            crumb.setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    navigate(location);
                }
            });
        }
        breadcrumbRow.addView(crumb);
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
            Icons.bindFile(icon, e);
            name.setText(e.name);
            StringBuilder m = new StringBuilder();
            if (e.path.startsWith("app:")) {
                m.append(getContext().getString(R.string.tool));
            } else if (e.isDir) {
                m.append(getContext().getString(R.string.folder));
            } else {
                m.append(Ops.human(e.size));
            }
            if (e.mtimeMs > 0 && parent != gridView) {
                m.append(" · ").append(Util.fmtTime(e.mtimeMs));
            }
            if (e.isSymlink) {
                m.append(" · ").append(getContext().getString(R.string.symlink));
            }
            meta.setText(m.toString());
            boolean isSel = selected.contains(e.path);
            check.setVisibility(isSel ? VISIBLE : INVISIBLE);
            row.setActivated(isSel);
            row.setSelected(isSel);
            return row;
        }
    }
}
