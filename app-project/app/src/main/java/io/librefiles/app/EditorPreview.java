package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/** In-memory preview. Never resolve relative URLs against the editor's directory. */
final class EditorPreview {
    private EditorPreview() {
    }

    static Dialog show(Activity host, String name, SourceAction.Kind kind, CharSequence text) {
        return show(host, name, kind, text, null);
    }

    static Dialog show(Activity host, String name, SourceAction.Kind kind, CharSequence text,
            DialogInterface.OnClickListener openSource) {
        if (host.isFinishing() || host.isDestroyed()) return null;
        int limit = PreviewText.limit(kind);
        String html = text.length() > limit ? null : text.toString();
        if (html == null || html.getBytes(StandardCharsets.UTF_8).length > limit) {
            int error = kind == SourceAction.Kind.HTML ? R.string.ed_html_too_large : R.string.ed_preview_too_large;
            Toast.makeText(host, error, Toast.LENGTH_LONG).show();
            return null;
        }
        final boolean javascript = kind == SourceAction.Kind.JAVASCRIPT;
        final boolean canRun = javascript || kind == SourceAction.Kind.HTML;
        final String content = html;
        final Dialog dialog = new Dialog(host);
        WebView page = null;
        try {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setContentView(R.layout.dialog_web_preview);
            Window window = dialog.getWindow();
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);

            TextView title = dialog.findViewById(R.id.web_title);
            title.setText(name);
            final TextView notice = dialog.findViewById(R.id.web_notice);
            notice.setText(javascript ? R.string.ed_js_console : R.string.ed_preview_static);
            page = dialog.findViewById(R.id.web_viewport);
            final WebView browser = page;
            final View run = dialog.findViewById(R.id.web_run);
            configure(browser, notice, run);

            dialog.findViewById(R.id.web_close).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View button) {
                    dialog.dismiss();
                }
            });
            if (openSource != null) {
                View source = dialog.findViewById(R.id.web_source);
                source.setVisibility(View.VISIBLE);
                source.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View button) {
                        dialog.dismiss();
                        openSource.onClick(dialog, DialogInterface.BUTTON_NEGATIVE);
                    }
                });
            }
            if (canRun) {
                run.setVisibility(View.VISIBLE);
                run.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View button) {
                        confirmScripts(host, dialog, notice, button, browser, kind, content);
                    }
                });
            }
            dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override
                public void onDismiss(DialogInterface dismissed) {
                    release(browser);
                }
            });
            dialog.show();
            // WebView can load before first draw. A zero-size first pass must not skip the request.
            load(browser, kind, content, false);
            return dialog;
        } catch (RuntimeException unavailable) {
            if (dialog.isShowing()) dialog.dismiss();
            else if (page != null) release(page);
            Toast.makeText(host, R.string.ed_preview_failed, Toast.LENGTH_LONG).show();
            return null;
        }
    }

    private static void confirmScripts(final Activity host, final Dialog preview,
            final TextView notice, final View run, final WebView page,
            final SourceAction.Kind kind, final String content) {
        new AlertDialog.Builder(host)
                .setTitle(R.string.ed_run_js)
                .setMessage(R.string.ed_js_warning)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.ed_run_js, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (host.isFinishing() || host.isDestroyed() || !preview.isShowing()) return;
                        run.setVisibility(View.GONE);
                        notice.setText(R.string.ed_js_running);
                        page.getSettings().setJavaScriptEnabled(true);
                        load(page, kind, content, true);
                    }
                })
                .show();
    }

    private static void load(WebView page, SourceAction.Kind kind, String content, boolean scripts) {
        String html = PreviewPage.render(kind, content, scripts);
        page.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
    }

    private static void configure(WebView page, final TextView notice, final View run) {
        WebSettings settings = page.getSettings();
        settings.setJavaScriptEnabled(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setDomStorageEnabled(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        settings.setBlockNetworkImage(true);
        settings.setSupportMultipleWindows(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        page.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (!request.isForMainFrame()) return;
                run.setVisibility(View.GONE);
                notice.setText(R.string.ed_preview_failed);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if ("about:blank".equals(url) || "about:srcdoc".equals(url) || url.startsWith("data:")) {
                    return null;
                }
                return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.isForMainFrame() || !"about:srcdoc".equals(request.getUrl().toString());
            }
        });
    }

    private static void release(WebView page) {
        page.stopLoading();
        if (page.getParent() instanceof ViewGroup) {
            ((ViewGroup) page.getParent()).removeView(page);
        }
        page.destroy();
    }
}
