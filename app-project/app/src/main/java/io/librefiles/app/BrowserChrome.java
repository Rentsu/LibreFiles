package io.librefiles.app;

import android.app.ActionBar;
import android.app.Activity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The browser header, command bar, and in-window drawer share the active pane. */
final class BrowserChrome {
    private final Activity host;
    private boolean dualPane;
    private final View surface;
    private final View drawer;
    private final ScrollView panel;
    private final TextView path;
    private final TextView status;

    BrowserChrome(Activity host, View.OnClickListener commands, Runnable switchPane) {
        this.host = host;
        surface = host.findViewById(R.id.browser_surface);
        drawer = host.findViewById(R.id.browser_drawer);
        panel = host.findViewById(R.id.drawer_panel);
        path = host.findViewById(R.id.browser_path);
        status = host.findViewById(R.id.browser_status);
        android.widget.Toolbar toolbar = host.findViewById(R.id.browser_toolbar);
        host.setActionBar(toolbar);
        ActionBar bar = host.getActionBar();
        if (bar != null) {
            bar.setDisplayShowTitleEnabled(false);
            bar.setDisplayHomeAsUpEnabled(true);
            bar.setHomeAsUpIndicator(R.drawable.ic_drawer);
            bar.setHomeActionContentDescription(R.string.open_drawer);
        }
        int[] controls = {
                R.id.workspace_mode, R.id.browser_location, R.id.browser_back, R.id.browser_forward,
                R.id.browser_create, R.id.browser_switch, R.id.browser_up,
                R.id.action_select_all, R.id.action_invert_selection,
                R.id.selection_clear, R.id.selection_actions, R.id.selection_more,
                R.id.quick_copy, R.id.quick_move, R.id.quick_rename, R.id.quick_compress,
                R.id.quick_trash, R.id.quick_more,
                R.id.drawer_dashboard, R.id.drawer_internal, R.id.drawer_locations, R.id.drawer_add_storage,
                R.id.drawer_access, R.id.drawer_analysis, R.id.drawer_duplicates,
                R.id.drawer_editor, R.id.drawer_trash, R.id.drawer_tasks, R.id.drawer_settings
        };
        for (int id : controls) {
            host.findViewById(id).setOnClickListener(commands);
        }
        bindSwipe(host.findViewById(R.id.browser_location), switchPane);
        View.OnClickListener close = new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                closeDrawer();
            }
        };
        drawer.setOnClickListener(close);
        host.findViewById(R.id.drawer_close).setOnClickListener(close);
        drawer.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                    int oldLeft, int oldTop, int oldRight, int oldBottom) {
                int width = Math.min(Icons.dp(v.getContext(), 320), (right - left) * 82 / 100);
                if (width > 0 && width != panel.getLayoutParams().width) {
                    panel.getLayoutParams().width = width;
                    panel.requestLayout();
                }
            }
        });
    }

    private void bindSwipe(View header, final Runnable switchPane) {
        final float minimum = Icons.dp(host, 64);
        header.setOnTouchListener(new View.OnTouchListener() {
            private float x;
            private float y;
            private boolean tracking;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (!v.isEnabled()) return false;
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    x = event.getX();
                    y = event.getY();
                    tracking = true;
                } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL
                        || event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
                    tracking = false;
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP && tracking) {
                    tracking = false;
                    float dx = Math.abs(event.getX() - x);
                    float dy = Math.abs(event.getY() - y);
                    if (dx >= minimum && dx > 2 * dy
                            && dualPane) {
                        v.setPressed(false);
                        switchPane.run();
                        return true;
                    }
                }
                return false;
            }
        });
    }

    boolean hasWideHeader() {
        return host.getResources().getConfiguration().screenWidthDp >= 600;
    }

    void render(PaneView pane, boolean dual, boolean selecting, boolean dashboard) {
        android.widget.ImageButton mode = host.findViewById(R.id.workspace_mode);
        int action = dashboard ? R.string.workspace_panes : R.string.workspace_dashboard;
        mode.setImageResource(dashboard ? R.drawable.ic_dual : R.drawable.ic_dashboard);
        mode.setContentDescription(host.getString(action));
        mode.setTooltipText(host.getString(action));
        mode.setVisibility(!selecting && (dashboard || hasWideHeader()) ? View.VISIBLE : View.GONE);
        host.findViewById(R.id.browser_panes).setVisibility(dashboard ? View.GONE : View.VISIBLE);
        host.findViewById(R.id.dashboard).setVisibility(dashboard ? View.VISIBLE : View.GONE);
        String label = dashboard ? host.getString(R.string.storage_dashboard) : pane.displayPath();
        path.setText(dual && !dashboard ? host.getString(R.string.browser_path, pane.paneLabel(), label) : label);
        status.setVisibility(dashboard ? View.GONE : View.VISIBLE);
        status.setText(selecting
                ? host.getString(R.string.selection_count, pane.selectedPaths().size())
                : pane.summary());
        host.findViewById(R.id.browser_controls).setVisibility(selecting || dashboard ? View.GONE : View.VISIBLE);
        boolean quick = selecting && pane.selectedPaths().size() > 1;
        host.findViewById(R.id.selection_quick).setVisibility(quick ? View.VISIBLE : View.GONE);
        host.findViewById(R.id.selection_controls).setVisibility(selecting && !quick ? View.VISIBLE : View.GONE);
        if (quick) {
            enable(R.id.quick_rename, pane.canCompare());
            enable(R.id.quick_compress, pane.canCompare());
        }
        boolean local = PaneTransfer.isLocal(pane.cwd());
        boolean editable = local || pane.cwd().startsWith("saf://");
        enable(R.id.browser_back, !selecting && (pane.canGoBack() || pane.isFilterOpen()));
        enable(R.id.browser_forward, !selecting && pane.canGoForward());
        enable(R.id.browser_create, !selecting && editable);
        enable(R.id.browser_up, !selecting && (pane.isShowingSearch() || pane.isArchive()
                || (local && !"/".equals(pane.cwd()))));
        dualPane = dual && !dashboard;
        int mask = Prefs.toolbarMask(host);
        host.findViewById(R.id.browser_forward).setVisibility((mask & 2) != 0 ? View.VISIBLE : View.GONE);
        host.findViewById(R.id.browser_create).setVisibility((mask & 4) != 0 ? View.VISIBLE : View.GONE);
        host.findViewById(R.id.browser_switch).setVisibility(dual && (mask & 8) != 0 ? View.VISIBLE : View.GONE);
        host.findViewById(R.id.browser_up).setVisibility((mask & 16) != 0 ? View.VISIBLE : View.GONE);
        enable(R.id.browser_switch, !selecting);
        host.findViewById(R.id.browser_location).setEnabled(!selecting && !dashboard);
    }

    private void enable(int id, boolean enabled) {
        View v = host.findViewById(id);
        v.setEnabled(enabled);
        v.setAlpha(enabled ? 1f : 0.4f);
    }

    void openDrawer(PaneView pane, boolean hasAccess) {
        TextView title = host.findViewById(R.id.drawer_title);
        title.setText(host.getString(R.string.drawer_title, pane.paneLabel()));
        TextView scanPath = host.findViewById(R.id.drawer_scan_path);
        scanPath.setText(pane.displayPath());
        host.findViewById(R.id.drawer_access).setVisibility(hasAccess ? View.GONE : View.VISIBLE);
        surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        drawer.setVisibility(View.VISIBLE);
        showBookmarks(pane);
        int count = CopyQueue.INSTANCE.active();
        TextView tasks = host.findViewById(R.id.drawer_tasks);
        tasks.setText(count == 0 ? host.getString(R.string.queue_tasks) : host.getString(R.string.queue_busy, count));
        panel.scrollTo(0, 0);
        host.findViewById(R.id.drawer_close).requestFocus();
    }

    private void showBookmarks(final PaneView pane) {
        LinearLayout favorites = host.findViewById(R.id.drawer_favorites);
        favorites.removeAllViews();
        for (final String location : Locations.bookmarks(host)) {
            if (!PaneTransfer.isLocal(location) || FileSafety.inTrash(location)) continue;
            TextView item = (TextView) host.getLayoutInflater().inflate(
                    R.layout.item_bookmark, favorites, false);
            item.setText(location);
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (FolderPath.readableDirectory(location) == null) {
                        android.widget.Toast.makeText(host, R.string.safe_unavailable,
                                android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    closeDrawer();
                    pane.navigate(location);
                }
            });
            favorites.addView(item);
        }
        favorites.setVisibility(favorites.getChildCount() == 0 ? View.GONE : View.VISIBLE);
    }

    boolean closeDrawer() {
        if (drawer.getVisibility() != View.VISIBLE) {
            return false;
        }
        drawer.setVisibility(View.GONE);
        surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        host.findViewById(R.id.browser_location).requestFocus();
        return true;
    }
}
