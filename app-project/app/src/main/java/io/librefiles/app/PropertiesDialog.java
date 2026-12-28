package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import android.view.ViewGroup;
import android.content.Intent;
import android.widget.Toast;
import io.librefiles.app.engine.NativeEngine;

/** File properties: type, sizes, timestamps, permissions (numeric). */
public final class PropertiesDialog {

    public static void show(final Activity activity, final ArrayList<String> paths) {
        StringBuilder sb = new StringBuilder();
        for (String p : paths) {
            File f = new File(p);
            java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                    java.util.Locale.US);
            sb.append(f.getName()).append('\n');
            sb.append(activity.getString(R.string.prop_type)).append(": ")
                    .append(f.isDirectory() ? activity.getString(R.string.folder)
                            : activity.getString(R.string.file)).append('\n');
            if (f.isFile()) {
                sb.append(activity.getString(R.string.prop_size)).append(": ")
                        .append(Ops.human(f.length())).append(" (").append(f.length()).append(" B)\n");
            }
            sb.append(activity.getString(R.string.prop_modified)).append(": ")
                    .append(df.format(new java.util.Date(f.lastModified()))).append('\n');
            sb.append(activity.getString(R.string.prop_readable)).append(": ")
                    .append(f.canRead() ? "✓" : "✗").append("  ")
                    .append(activity.getString(R.string.prop_writable)).append(": ")
                    .append(f.canWrite() ? "✓" : "✗").append("  ")
                    .append(activity.getString(R.string.prop_executable)).append(": ")
                    .append(f.canExecute() ? "✓" : "✗").append('\n');
            if (f.isFile() && f.length() <= 8 * 1024 * 1024) {
                try {
                    String enc = NativeEngine.detectEncoding(p);
                    sb.append(activity.getString(R.string.prop_encoding)).append(": ").append(enc).append('\n');
                } catch (Exception ignored) {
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

    private PropertiesDialog() {
    }
}
