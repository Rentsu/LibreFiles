package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Map;

import io.librefiles.app.engine.NativeEngine;

/**
 * APK inspector: manifest facts (package, version, SDKs), permissions,
 * components, native ABIs, signature entries, CRC integrity, whole-file hash.
 * Certificates are parsed by Android's CertificateFactory (see the code).
 */
public class ApkInfoActivity extends Activity {

    private String path;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        path = getIntent().getStringExtra("path");
        setTitle(new File(path).getName());
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        final TextView body = new TextView(this);
        body.setTextSize(13);
        body.setTypeface(android.graphics.Typeface.MONOSPACE);
        body.setPadding(Icons.dp(this, 12), Icons.dp(this, 12), Icons.dp(this, 12), Icons.dp(this, 12));
        body.setTextIsSelectable(true);
        root.addView(body);
        ScrollView sc = new ScrollView(this);
        sc.addView(root);
        ViewerChrome.attach(this, sc).setText("APK · " + getString(R.string.safe_read_only));
        inspect(body);
    }

    @Override
    public boolean onOptionsItemSelected(android.view.MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @SuppressWarnings("unchecked")
    private void inspect(final TextView body) {
        Ops.run(this, getString(R.string.inspecting), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                SafeArchive apk = SafeArchive.list(new File(path), SafeArchive.QUIET);
                if (!"APK".equals(apk.format)) throw new java.io.IOException("Not an APK archive.");
                final Object[] r = NativeEngine.apkInspect(path);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (r == null) {
                            Toast.makeText(ApkInfoActivity.this, R.string.operation_failed, Toast.LENGTH_SHORT).show();
                            return;
                        }
                        Map<String, String> basics = (Map<String, String>) r[0];
                        String[] perms = (String[]) r[1];
                        String[] comps = (String[]) r[2];
                        String[] abis = (String[]) r[3];
                        String[] sigs = (String[]) r[4];
                        long[] crc = (long[]) r[5];
                        body.setText(render(basics, perms, comps, abis, sigs, crc));
                        addCertSection(body);
                    }
                });
            }
        }, null);
    }

    private String render(Map<String, String> basics, String[] perms, String[] comps,
            String[] abis, String[] sigs, long[] crc) {
        StringBuilder sb = new StringBuilder();
        sb.append("— ").append(getString(R.string.manifest)).append(" —\n");
        for (String k : new String[]{"package", "versionName", "versionCode", "minSdk",
                "targetSdk", "compileSdk", "label", "debuggable", "allowBackup"}) {
            String v = basics.get(k);
            if (v != null && !v.isEmpty()) {
                sb.append(k).append(": ").append(v).append('\n');
            }
        }
        sb.append("\n— ").append(getString(R.string.native_abis)).append(" —\n");
        sb.append(abis.length == 0 ? getString(R.string.none) : join(abis, ", ")).append('\n');
        sb.append("\n— ").append(getString(R.string.signature_entries)).append(" —\n");
        sb.append(sigs.length == 0 ? getString(R.string.none) : join(sigs, "\n")).append('\n');
        sb.append("\n— ").append(getString(R.string.integrity)).append(" —\n");
        sb.append(getString(R.string.crc_summary, crc[0], crc[1])).append('\n');
        sb.append("\n— ").append(getString(R.string.file_hash)).append(" —\n");
        try {
            sb.append(NativeEngine.hashFile(path, "SHA-256", -1)).append('\n');
        } catch (Exception e) {
            sb.append(e.getMessage()).append('\n');
        }
        sb.append("\n— ").append(getString(R.string.permissions)).append(" (")
                .append(perms.length).append(") —\n");
        sb.append(perms.length == 0 ? getString(R.string.none) : join(perms, "\n")).append('\n');
        sb.append("\n— ").append(getString(R.string.components)).append(" (")
                .append(comps.length).append(") —\n");
        sb.append(comps.length == 0 ? getString(R.string.none) : join(comps, "\n"));
        return sb.toString();
    }

    /** v1 (JAR) certificates via the platform security stack. */
    private void addCertSection(final TextView body) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final StringBuilder sb = new StringBuilder();
                try {
                    java.util.jar.JarFile jar = new java.util.jar.JarFile(path, true);
                    try {
                        java.util.Enumeration<java.util.jar.JarEntry> en = jar.entries();
                        java.util.Set<java.security.cert.Certificate> seen =
                                new java.util.LinkedHashSet<>();
                        while (en.hasMoreElements()) {
                            java.util.jar.JarEntry je = en.nextElement();
                            if (je.isDirectory()) {
                                continue;
                            }
                            java.io.InputStream in = jar.getInputStream(je);
                            try {
                                byte[] buf = new byte[4096];
                                while (in.read(buf) >= 0) {
                                    // read to verify + load certs
                                }
                            } finally {
                                in.close();
                            }
                            java.security.cert.Certificate[] c = je.getCertificates();
                            if (c != null) {
                                for (java.security.cert.Certificate cert : c) {
                                    seen.add(cert);
                                }
                            }
                        }
                        int i = 1;
                        for (java.security.cert.Certificate cert : seen) {
                            if (cert instanceof java.security.cert.X509Certificate) {
                                java.security.cert.X509Certificate x = (java.security.cert.X509Certificate) cert;
                                sb.append('#').append(i++).append(' ')
                                        .append(x.getSubjectX500Principal().getName()).append('\n')
                                        .append("  SHA-256: ").append(hexOf(x.getEncoded())).append('\n')
                                        .append("  ").append(x.getNotBefore()).append(" → ")
                                        .append(x.getNotAfter()).append('\n');
                            }
                        }
                        if (i == 1) {
                            sb.append(getString(R.string.no_v1_certs));
                        }
                    } finally {
                        jar.close();
                    }
                } catch (Exception e) {
                    sb.append(getString(R.string.cert_error)).append(e.getMessage()).append('\n');
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        body.append("\n— " + getString(R.string.certificates_v1) + " —\n");
                        body.append(sb.toString());
                    }
                });
            }
        }, "lf-certs").start();
    }

    private static String hexOf(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static String join(String[] arr, String sep) {
        return String.join(sep, arr);
    }
}
