package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;

import java.io.File;
import java.util.ArrayList;

import io.librefiles.app.engine.FileEntry;

/** File properties: type, sizes, timestamps, permissions (numeric). */
public final class PropertiesDialog {

    public static void show(final Activity activity, final ArrayList<String> paths) {
        StringBuilder sb = new StringBuilder();
        for (String p : paths) {
            File f = new File(p);
            sb.append(f.getName()).append('\n');
            sb.append(activity.getString(R.string.prop_path)).append(": ").append(p).append('\n');
            sb.append(activity.getString(R.string.prop_type)).append(": ")
                    .append(f.isDirectory() ? activity.getString(R.string.folder)
                            : activity.getString(R.string.file)).append('\n');
            if (f.isFile()) {
                sb.append(activity.getString(R.string.prop_size)).append(": ")
                        .append(Ops.human(f.length())).append(" (").append(f.length()).append(" B)\n");
            }
            sb.append(activity.getString(R.string.prop_modified)).append(": ")
                    .append(Util.fullDate(f.lastModified())).append('\n');
            sb.append(activity.getString(R.string.prop_readable)).append(": ")
                    .append(f.canRead() ? "✓" : "✗").append("  ")
                    .append(activity.getString(R.string.prop_writable)).append(": ")
                    .append(f.canWrite() ? "✓" : "✗").append("  ")
                    .append(activity.getString(R.string.prop_executable)).append(": ")
                    .append(f.canExecute() ? "✓" : "✗").append('\n');
            if (f.isFile()) {
                try {
                    FileFormat format = FileFormat.inspect(f, Util.mimeFor(f.getName()));
                    sb.append(format.label).append(" · ").append(activity.getString(
                            format.readOnly ? R.string.safe_read_only : R.string.safe_editable)).append('\n');
                    String mime = format.mime == null ? Util.mimeFor(f.getName()) : format.mime;
                    sb.append(activity.getString(R.string.prop_mime)).append(": ")
                            .append(mime == null ? "application/octet-stream" : mime).append('\n');
                    if (format.encoding != null) {
                        sb.append(activity.getString(R.string.prop_encoding)).append(": ")
                                .append(format.encoding).append(" · ").append(format.newline).append('\n');
                    }
                } catch (java.io.IOException ex) {
                    sb.append(activity.getString(R.string.safe_unavailable)).append('\n');
                }
            }
            sb.append('\n');
        }
        new AlertDialog.Builder(activity)
                .setTitle(R.string.properties)
                .setMessage(sb.toString())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    static String archiveDetails(Activity activity, FileEntry entry) {
        StringBuilder text = new StringBuilder(ArchiveFolder.displayPath(entry.path));
        text.append("\n").append(activity.getString(R.string.prop_type)).append(": ")
                .append(activity.getString(entry.isDir ? R.string.folder : R.string.file));
        if (!entry.isDir) {
            String mime = Util.mimeFor(entry.name);
            text.append("\n").append(activity.getString(R.string.prop_mime)).append(": ")
                    .append(mime == null ? "application/octet-stream" : mime);
            text.append("\n").append(activity.getString(R.string.prop_size)).append(": ")
                    .append(Ops.human(entry.size)).append(" (").append(entry.size).append(" B)");
        }
        if (entry.mtimeMs > 0) {
            text.append("\n").append(activity.getString(R.string.prop_modified)).append(": ")
                    .append(Util.fullDate(entry.mtimeMs));
        }
        return text.append("\n").append(activity.getString(R.string.read_only)).toString();
    }

    private PropertiesDialog() {
    }
}
