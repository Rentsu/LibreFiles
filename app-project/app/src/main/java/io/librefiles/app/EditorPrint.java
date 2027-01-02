package io.librefiles.app;

import android.app.Activity;
import android.print.PrintManager;
import android.text.Html;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

/** Android's print adapter receives escaped text only, with external resources disabled. */
final class EditorPrint {
    private static final int MAX_CHARS = 200000;

    private EditorPrint() {
    }

    static void start(final Activity host, final String title, CharSequence text) {
        if (text.length() > MAX_CHARS) {
            Toast.makeText(host, R.string.ed_print_large, Toast.LENGTH_SHORT).show();
            return;
        }
        final PrintManager manager = host.getSystemService(PrintManager.class);
        if (manager == null) {
            Toast.makeText(host, R.string.ed_print_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            final WebView page = new WebView(host);
            WebSettings settings = page.getSettings();
            settings.setJavaScriptEnabled(false);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setBlockNetworkLoads(true);
            page.setWebViewClient(new WebViewClient() {
                private boolean submitted;

                @Override
                public void onPageFinished(WebView view, String url) {
                    if (submitted) return;
                    submitted = true;
                    if (host.isFinishing() || host.isDestroyed()) {
                        view.destroy();
                        return;
                    }
                    try {
                        manager.print(title, view.createPrintDocumentAdapter(title), null);
                    } catch (RuntimeException e) {
                        view.destroy();
                        Toast.makeText(host, R.string.ed_print_failed, Toast.LENGTH_SHORT).show();
                    }
                }
            });
            String html = "<!doctype html><meta charset='utf-8'><style>body{font:11pt monospace;"
                    + "white-space:pre-wrap;overflow-wrap:anywhere}</style><body>"
                    + Html.escapeHtml(text.toString()) + "</body>";
            page.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
        } catch (RuntimeException e) {
            Toast.makeText(host, R.string.ed_print_failed, Toast.LENGTH_SHORT).show();
        }
    }
}
