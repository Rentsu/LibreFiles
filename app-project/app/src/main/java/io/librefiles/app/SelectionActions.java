package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.View;
import android.widget.TextView;

import java.util.Set;

/** A dismissible action dialog. Only the browser owns the selection. */
final class SelectionActions {
    interface Listener {
        void onAction(int id);
    }

    private SelectionActions() {
    }

    static void show(Activity host, PaneView pane, String copy, String move, String link,
            final Listener listener) {
        Set<String> paths = pane.selectedPaths();
        if (paths.isEmpty()) {
            return;
        }
        boolean single = paths.size() == 1;
        boolean filesOnly = pane.hasOnlyFilesSelected();
        boolean extract = single && filesOnly && ZipExtract.offered(paths.iterator().next());
        boolean bookmarked = single && Locations.isBookmarked(host, paths.iterator().next());
        View content = host.getLayoutInflater().inflate(R.layout.selection_actions, null);
        TextView summary = content.findViewById(R.id.selection_summary);
        summary.setText(host.getString(R.string.selection_details, pane.paneLabel(),
                host.getString(R.string.selection_count, paths.size())));
        setLabel(content, R.id.action_copy, copy);
        setLabel(content, R.id.action_move, move);
        setLabel(content, R.id.action_bookmark,
                host.getString(bookmarked ? R.string.remove_bookmark : R.string.add_bookmarks));
        if (link != null) {
            setLabel(content, R.id.action_link, link);
        }
        content.findViewById(R.id.action_extract).setVisibility(extract ? View.VISIBLE : View.GONE);
        enable(content, R.id.action_link, single && link != null);
        enable(content, R.id.action_open_with, single && filesOnly);
        enable(content, R.id.action_share, filesOnly);
        enable(content, R.id.action_rename, single || PaneTransfer.isLocal(pane.cwd()));

        final AlertDialog dialog = new AlertDialog.Builder(host).setView(content).create();
        View.OnClickListener commands = new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                dialog.dismiss();
                listener.onAction(view.getId());
            }
        };
        int[] ids = {
                R.id.action_copy, R.id.action_move, R.id.action_link, R.id.action_rename,
                R.id.action_delete, R.id.action_compress, R.id.action_properties, R.id.action_share,
                R.id.action_extract, R.id.action_open_with, R.id.action_bookmark
        };
        for (int id : ids) {
            content.findViewById(id).setOnClickListener(commands);
        }
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
    }

    private static void setLabel(View content, int id, String label) {
        TextView button = content.findViewById(id);
        button.setText(label);
    }

    private static void enable(View content, int id, boolean enabled) {
        View button = content.findViewById(id);
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.4f);
    }
}
