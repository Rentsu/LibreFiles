package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.Html;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;

final class LocalPreview {
    private final Activity host;
    private final File file;
    private final FileFormat type;
    private Typeface font;
    private CharSequence text;
    private boolean html;

    private LocalPreview(Activity host, File file, FileFormat type) {
        this.host = host;
        this.file = file;
        this.type = type;
    }

    static boolean supports(File file, FileFormat type) {
        return PreviewText.supported(file, type);
    }

    static void open(Activity host, File file, FileFormat type) {
        if ("PDF".equals(type.label)) new PdfPreview(host, file).load(0);
        else if ("SQLite".equals(type.label)) SqlDialog.open(host, file);
        else new LocalPreview(host, file, type).load();
    }

    static AlertDialog dialog(Activity host, File file, View view) {
        return new AlertDialog.Builder(host)
                .setTitle(file.getName() + " · " + host.getString(R.string.read_only))
                .setView(view)
                .setPositiveButton(android.R.string.ok, null)
                .create();
    }

    static void show(AlertDialog dialog) {
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    private void load() {
        Ops.runSafe(host, host.getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                FileSafety.checked(file);
                if ("Font".equals(type.label)) {
                    if (file.length() > 16 * 1024 * 1024) throw new IOException("Font exceeds 16 MiB.");
                    font = Typeface.createFromFile(file);
                } else {
                    SourceAction.Kind kind = SourceAction.detect(file.getName(), "");
                    String content = PreviewText.load(file, type.encoding, kind);
                    html = kind == SourceAction.Kind.HTML;
                    text = html ? content : Html.fromHtml(PreviewText.markdown(content),
                            Html.FROM_HTML_MODE_LEGACY, null, null);
                }
                progress.check();
            }
        }, new Runnable() {
            @Override
            public void run() {
                showContent();
            }
        }, null);
    }

    private void showContent() {
        if (html) {
            EditorPreview.show(host, file.getName(), SourceAction.Kind.HTML, text,
                    new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            openSource();
                        }
                    });
            return;
        }
        View view = host.getLayoutInflater().inflate(R.layout.dialog_local_preview, null);
        TextView status = view.findViewById(R.id.preview_status);
        TextView body = view.findViewById(R.id.preview_text);
        final AlertDialog preview = dialog(host, file, view);
        body.setText(text);
        if (font != null) {
            setupFont(view, body);
        } else {
            status.setVisibility(View.GONE);
            body.setMovementMethod(null);
            View source = view.findViewById(R.id.preview_source);
            source.setVisibility(View.VISIBLE);
            source.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    preview.dismiss();
                    openSource();
                }
            });
        }
        show(preview);
    }

    private void openSource() {
        host.startActivity(new Intent(host, TextEditorActivity.class)
                .putExtra("path", file.getPath()).putExtra("format", type.label)
                .putExtra("readonly", type.readOnly));
    }

    private void setupFont(View view, final TextView body) {
        final EditText sample = view.findViewById(R.id.preview_sample_entry);
        SeekBar size = view.findViewById(R.id.preview_size);
        sample.setVisibility(View.VISIBLE);
        size.setVisibility(View.VISIBLE);
        body.setTypeface(font);
        body.setTextSize(30);
        body.setText("Aa Bb Cc Dd\nABCDEFGHIJKLMNOPQRSTUVWXYZ\nabcdefghijklmnopqrstuvwxyz\n0123456789");
        sample.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                body.setText(s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        View presets = view.findViewById(R.id.preview_presets);
        presets.setVisibility(View.VISIBLE);
        int[] buttons = {R.id.preview_pangram, R.id.preview_numbers, R.id.preview_paragraph};
        final String[] entries = {
                "The quick brown fox jumps over the lazy dog.",
                "0123456789   + − × ÷ = %   1,234.56",
                "Bawat letra ay may sariling hugis. Subukan ang mga salita, bantas at numero sa iba’t ibang laki."
        };
        for (int i = 0; i < buttons.length; i++) {
            final int index = i;
            view.findViewById(buttons[i]).setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    sample.setText(entries[index]);
                    sample.setSelection(sample.length());
                }
            });
        }
        size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                body.setTextSize(12 + value);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
    }
}
