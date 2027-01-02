package io.librefiles.app;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;

/** Local file navigation and bounded, read-only access to a system-picked document. */
final class EditorFiles {
    private final TextEditorActivity host;

    EditorFiles(TextEditorActivity host) {
        this.host = host;
    }

    void browse(final File folder) {
        final ArrayList<File> entries = new ArrayList<>();
        final ArrayList<String> names = new ArrayList<>();
        Ops.runSafe(host, host.getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                FileSafety.checked(folder);
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder.toPath())) {
                    for (Path path : stream) {
                        progress.check();
                        File entry = path.toFile();
                        if (FileSafety.inTrash(entry.getPath()) || Files.isSymbolicLink(path)
                                || "Android".equalsIgnoreCase(entry.getName())) continue;
                        entries.add(entry);
                    }
                }
                Collections.sort(entries, new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        return a.getName().compareToIgnoreCase(b.getName());
                    }
                });
                for (File entry : entries) {
                    progress.check();
                    names.add(entry.getName() + (entry.isDirectory() ? "/" : ""));
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                show(folder, entries, names.toArray(new CharSequence[0]));
            }
        }, null);
    }

    private void show(final File folder, final ArrayList<File> entries, CharSequence[] names) {
        final File parent = folder.getParentFile();
        AlertDialog.Builder picker = new AlertDialog.Builder(host)
                .setTitle(folder.getPath())
                .setNegativeButton(android.R.string.cancel, null);
        if (names.length == 0) picker.setMessage(R.string.ed_folder_empty);
        else picker.setItems(names, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int position) {
                File item = entries.get(position);
                if (names[position].toString().endsWith("/")) browse(item);
                else host.openLocal(item);
            }
        });
        if (parent != null && !folder.equals(android.os.Environment.getExternalStorageDirectory())) {
            picker.setNeutralButton(R.string.ed_up, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    browse(parent);
                }
            });
        }
        picker.show();
    }

    void openShared(final Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme())) return;
        final TextDocument[] data = new TextDocument[1];
        final String[] title = {host.getString(R.string.ed_saf_name)};
        Ops.runSafe(host, host.getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                try (Cursor cursor = host.getContentResolver().query(uri,
                        new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                        title[0] = cursor.getString(0);
                    }
                }
                try (InputStream stream = host.getContentResolver().openInputStream(uri)) {
                    if (stream == null) throw new IOException("Cannot read this document.");
                    data[0] = TextDocument.readShared(stream, title[0], progress);
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                host.showShared(title[0], data[0]);
            }
        }, null);
    }
}
