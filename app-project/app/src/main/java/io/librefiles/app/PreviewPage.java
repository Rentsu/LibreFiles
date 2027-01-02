package io.librefiles.app;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Build a self-contained document without inserting user markup into the outer page. */
final class PreviewPage {
    private static final String POLICY = "default-src 'none'; base-uri 'none'; form-action 'none'; "
            + "connect-src 'none'; object-src 'none'; frame-src 'none'; "
            + "style-src 'unsafe-inline'; img-src data:; media-src data:; script-src ";

    private static final String CONSOLE =
            "<pre id='output' style='white-space:pre-wrap;overflow-wrap:anywhere'></pre><script>"
            + "(function(){const out=document.getElementById('output');let count=0;"
            + "function write(...args){if(count>=65536)return;"
            + "const line=(args.map(x=>{try{return typeof x==='object'?JSON.stringify(x):String(x)}"
            + "catch(e){return String(x)}}).join(' ')+'\\n').slice(0,65536-count);"
            + "count+=line.length;out.appendChild(document.createTextNode(line));}"
            + "for(const method of ['log','warn','info','error','debug'])console[method]=write;"
            + "window.addEventListener('error',e=>write(e.message));"
            + "window.addEventListener('unhandledrejection',e=>write(e.reason));})();</script>";

    private PreviewPage() {
    }

    static String render(SourceAction.Kind kind, String input, boolean scripts) {
        boolean javascript = kind == SourceAction.Kind.JAVASCRIPT;
        boolean active = scripts && (javascript || kind == SourceAction.Kind.HTML);
        String policy = POLICY + (active ? "'unsafe-inline'" : "'none'");
        if (active && javascript) policy += " data:";
        String body = "<!doctype html><meta charset='utf-8'>"
                + "<meta http-equiv=\"Content-Security-Policy\" content=\"" + policy + "\">";
        if (javascript) {
            if (active) {
                String source = Base64.getEncoder().encodeToString(input.getBytes(StandardCharsets.UTF_8));
                body += CONSOLE + "<script src='data:text/javascript;base64," + source + "'></script>";
            }
        } else if (kind == SourceAction.Kind.MARKDOWN) {
            body += "<style>body{overflow-wrap:anywhere}</style>" + PreviewText.markdown(input);
        } else if (kind == SourceAction.Kind.HTML) {
            body += input;
        }
        String escaped = body.replace("&", "&amp;").replace("\"", "&quot;")
                .replace("<", "&lt;").replace(">", "&gt;");
        return "<!doctype html><meta name='viewport' content='width=device-width, initial-scale=1'>"
                + "<style>html,body{width:100%;height:100%;margin:0;overflow:hidden}"
                + "iframe{position:fixed;top:0;left:0;width:100%;height:100%;border:0;display:block}</style>"
                + "<iframe sandbox=\"" + (active ? "allow-scripts" : "") + "\" srcdoc=\""
                + escaped + "\"></iframe>";
    }
}
