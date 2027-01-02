package io.librefiles.app;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** The only entry point for opening local pane files. */
final class FileOpen {
    private final MainActivity activity;
    private final PaneView pane;
    private final File file;
    private FileFormat type;

    private FileOpen(MainActivity activity, PaneView pane, File file) {
        this.activity = activity;
        this.pane = pane;
        this.file = file;
    }

    static void start(MainActivity activity, PaneView pane, String path, final boolean choose) {
        if (!PaneTransfer.isLocal(path)) {
            Toast.makeText(activity, R.string.saf_open_hint, Toast.LENGTH_SHORT).show();
            return;
        }
        final FileOpen router = new FileOpen(activity, pane, new File(path));
        Ops.runSafe(activity, activity.getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                String name = router.file.getName();
                int dot = name.lastIndexOf('.');
                String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
                String mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                router.type = FileFormat.inspect(router.file, mime == null ? Util.mimeFor(name) : mime);
                progress.check();
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (choose) router.options();
                else if ("SQLite".equals(router.type.label) || "Font".equals(router.type.label)
                        || "PDF".equals(router.type.label)) LocalPreview.open(activity, router.file, router.type);
                else router.open(router.type.viewer);
            }
        }, null);
    }

    private void options() {
        final List<String> labels = new ArrayList<>();
        final List<FileFormat.Viewer> actions = new ArrayList<>();
        if (type.category == FileFormat.Category.TEXT) {
            labels.add(activity.getString(R.string.safe_text));
            actions.add(FileFormat.Viewer.EDITOR);
        }
        labels.add(activity.getString(R.string.safe_hex));
        actions.add(FileFormat.Viewer.HEX);
        if (type.category == FileFormat.Category.ARCHIVE) {
            labels.add(activity.getString(R.string.safe_archive));
            actions.add(FileFormat.Viewer.ARCHIVE);
        }
        if (type.category == FileFormat.Category.MEDIA) {
            labels.add(activity.getString(R.string.safe_media));
            actions.add(FileFormat.Viewer.MEDIA);
        }
        if (type.category == FileFormat.Category.SNAPSHOT) {
            labels.add(activity.getString(R.string.safe_restore));
            actions.add(FileFormat.Viewer.RESTORE);
        }
        final boolean preview = LocalPreview.supports(file, type);
        if (preview) labels.add(activity.getString(R.string.local_preview));
        labels.add(activity.getString(R.string.properties));
        labels.add(activity.getString(R.string.open_with));
        String state = activity.getString(type.readOnly ? R.string.read_only : R.string.safe_editable);
        String badge = type.label + (type.encoding == null ? "" : " · " + type.encoding);
        new AlertDialog.Builder(activity)
                .setTitle(badge + " · " + state)
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int index) {
                        if (index < actions.size()) {
                            open(actions.get(index));
                        } else if (preview && index == actions.size()) {
                            LocalPreview.open(activity, file, type);
                        } else if (index == actions.size() + (preview ? 1 : 0)) {
                            ArrayList<String> paths = new ArrayList<>();
                            paths.add(file.getPath());
                            PropertiesDialog.show(activity, paths);
                        } else {
                            external(true);
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void open(FileFormat.Viewer viewer) {
        switch (viewer) {
            case EDITOR:
                launch(TextEditorActivity.class);
                break;
            case HEX:
                launch(HexEditorActivity.class);
                break;
            case ARCHIVE:
                pane.navigate(ArchiveFolder.root(file.getPath()));
                break;
            case MEDIA:
                if (type.mime != null && type.mime.startsWith("image/")) {
                    GalleryDialog.open(activity, pane, file.getPath());
                } else if (type.mime != null && type.mime.startsWith("video/")) {
                    VideoActivity.open(activity, pane, file);
                } else if (type.mime != null && type.mime.startsWith("audio/")) {
                    MediaDialog.open(activity, file, true, new Runnable() {
                        @Override public void run() { external(true); }
                    });
                } else external(false);
                break;
            case RESTORE:
                restore();
                break;
        }
    }

    private void launch(Class<?> target) {
        activity.startActivity(new Intent(activity, target).putExtra("path", file.getPath())
                .putExtra("format", type.label).putExtra("readonly", type.readOnly));
    }

    private void external(boolean choose) {
        Uri uri = FileProviderCompat.uriFor(activity, file);
        String mime = type.mime != null ? type.mime : "application/octet-stream";
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivity(choose ? Intent.createChooser(view, activity.getString(R.string.open_with)) : view);
        } catch (android.content.ActivityNotFoundException | SecurityException e) {
            if (!choose) external(true);
            else Toast.makeText(activity, R.string.no_app_for_file, Toast.LENGTH_SHORT).show();
        }
    }

    private SafeWrite.Snapshot snapshot;
    private SafeWrite.Revision revision;

    private void restore() {
        Ops.runSafe(activity, activity.getString(R.string.verifying), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                snapshot = SafeWrite.verify(file);
                FileSafety.forWrite(snapshot.target);
                revision = SafeWrite.revision(snapshot.target);
                progress.check();
            }
        }, new Runnable() {
            @Override
            public void run() {
                new AlertDialog.Builder(activity)
                        .setTitle(R.string.safe_restore)
                        .setMessage(activity.getString(R.string.safe_confirm, snapshot.target.getPath(),
                                Util.fullDate(snapshot.time), Ops.human(snapshot.size)))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.safe_restore, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                commitRestore();
                            }
                        })
                        .show();
            }
        }, null);
    }

    private void commitRestore() {
        Ops.runSafe(activity, activity.getString(R.string.safe_restore), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                SafeWrite.restore(snapshot, revision, progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                activity.refreshPanes();
                Toast.makeText(activity, R.string.safe_restored, Toast.LENGTH_LONG).show();
            }
        }, null);
    }
}
