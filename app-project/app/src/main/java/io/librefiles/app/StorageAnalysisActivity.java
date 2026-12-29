package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Map;

import io.librefiles.app.engine.NativeEngine;
import android.content.Intent;
import java.io.File;
import android.widget.Toast;

/** Storage analysis: totals, per-extension breakdown with bars, largest files. */
public class StorageAnalysisActivity extends Activity {

    public static void pickAndRun(Activity host, String root) {
        Intent i = new Intent(host, StorageAnalysisActivity.class);
        i.putExtra("path", root);
        host.startActivity(i);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        final String root = getIntent().getStringExtra("path");
        setTitle(getString(R.string.storage_analysis));
        LinearLayout root0 = new LinearLayout(this);
        root0.setOrientation(LinearLayout.VERTICAL);
        final TextView body = new TextView(this);
        body.setTextSize(13);
        body.setPadding(Icons.dp(this, 12), Icons.dp(this, 12), Icons.dp(this, 12), Icons.dp(this, 12));
        root0.addView(body);
        ScrollView sc = new ScrollView(this);
        sc.addView(root0);
        setContentView(sc);
        AppWindow.apply(this);
        body.setText(getString(R.string.analyzing, root));
        Ops.run(this, getString(R.string.storage_analysis), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                final Object[] r = NativeEngine.analyzeStorage(root, token,
                        Ops.dialogProgress(null, null, null));
                if (r == null) {
                    throw new Ops.CancelException();
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        render(body, root, r);
                    }
                });
            }
        }, null);
    }

    @SuppressWarnings("unchecked")
    private void render(TextView body, String root, Object[] r) {
        if (r == null) {
            body.setText(R.string.cannot_read);
            return;
        }
        long totalFiles = ((Number) r[0]).longValue();
        long totalDirs = ((Number) r[1]).longValue();
        long totalBytes = ((Number) r[2]).longValue();
        String[] extNames = (String[]) r[3];
        long[] extCounts = (long[]) r[4];
        long[] extSizes = (long[]) r[5];
        String[] largestPaths = (String[]) r[6];
        long[] largestSizes = (long[]) r[7];
        String[] childPaths = (String[]) r[8];
        long[] childBytes = (long[]) r[9];

        StringBuilder sb = new StringBuilder();
        sb.append(root).append('\n');
        sb.append(getString(R.string.analysis_summary, totalFiles, totalDirs, Ops.human(totalBytes)))
                .append("\n\n");
        // Top-level breakdown bars
        sb.append("— ").append(getString(R.string.top_level)).append(" —\n");
        int shown = Math.min(childPaths.length, 8);
        long maxChild = shown > 0 ? Math.max(1, childBytes[0]) : 1;
        for (int i = 0; i < shown; i++) {
            sb.append(new java.io.File(childPaths[i]).getName()).append('\n');
            sb.append(bar(childBytes[i], maxChild)).append(' ').append(Ops.human(childBytes[i])).append('\n');
        }
        sb.append("\n— ").append(getString(R.string.by_extension)).append(" —\n");
        int extShown = Math.min(extNames.length, 15);
        long maxExt = extShown > 0 ? Math.max(1, extSizes[0]) : 1;
        for (int i = 0; i < extShown; i++) {
            String label = extNames[i].isEmpty() ? getString(R.string.no_extension) : extNames[i];
            sb.append(label).append(" (").append(extCounts[i]).append(")\n");
            sb.append(bar(extSizes[i], maxExt)).append(' ').append(Ops.human(extSizes[i])).append('\n');
        }
        sb.append("\n— ").append(getString(R.string.largest_files)).append(" —\n");
        for (int i = 0; i < Math.min(largestPaths.length, 10); i++) {
            sb.append(Ops.human(largestSizes[i])).append("  ")
                    .append(Util.clip(largestPaths[i], 80)).append('\n');
        }
        body.setText(sb.toString());
    }

    private String bar(long value, long max) {
        int width = 24;
        int filled = (int) Math.max(1, Math.round((double) value / max * width));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < width; i++) {
            sb.append(i < filled ? '█' : '░');
        }
        return sb.toString();
    }
}
