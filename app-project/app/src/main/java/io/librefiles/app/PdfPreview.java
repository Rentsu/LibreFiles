package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.view.View;
import android.widget.SeekBar;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;

/** One page at a time. Do not keep the file descriptor open between page turns. */
final class PdfPreview {
    private final Activity host;
    private final File file;
    private final ImageView image;
    private final TextView counter;
    private final Button previous;
    private final Button next;
    private final AlertDialog dialog;
    private int index;
    private final SeekBar scrub;

    PdfPreview(Activity host, File file) {
        this.host = host;
        this.file = file;
        View layout = host.getLayoutInflater().inflate(R.layout.dialog_pdf, null);
        counter = layout.findViewById(R.id.pdf_counter);
        image = layout.findViewById(R.id.pdf_image);
        previous = layout.findViewById(R.id.pdf_previous);
        next = layout.findViewById(R.id.pdf_next);
        scrub = layout.findViewById(R.id.pdf_scrub);
        scrub.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser) counter.setText(host.getString(R.string.preview_page, value + 1, bar.getMax() + 1));
            }

            @Override public void onStartTrackingTouch(SeekBar bar) {}

            @Override public void onStopTrackingTouch(SeekBar bar) {
                int page = bar.getProgress();
                bar.setProgress(index);
                counter.setText(host.getString(R.string.preview_page, index + 1, bar.getMax() + 1));
                if (page != index) load(page);
            }
        });
        dialog = LocalPreview.dialog(host, file, layout);
        previous.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { load(index - 1); }
        });
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { load(index + 1); }
        });
    }

    void load(final int pageIndex) {
        final Bitmap[] result = new Bitmap[1];
        final int[] count = new int[1];
        final boolean first = !dialog.isShowing();
        Ops.runSafe(host, host.getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                FileSafety.checked(file);
                try (ParcelFileDescriptor fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                     PdfRenderer renderer = new PdfRenderer(fd)) {
                    count[0] = renderer.getPageCount();
                    if (pageIndex < 0 || pageIndex >= count[0]) throw new IOException("Page unavailable.");
                    try (PdfRenderer.Page page = renderer.openPage(pageIndex)) {
                        int w = page.getWidth();
                        int h = page.getHeight();
                        if (w < 1 || h < 1) throw new IOException("Invalid page size.");
                        double scale = 1440.0 / Math.max(w, h);
                        result[0] = Bitmap.createBitmap(Math.max(1, (int) (w * scale)),
                                Math.max(1, (int) (h * scale)), Bitmap.Config.ARGB_8888);
                        result[0].eraseColor(Color.WHITE);
                        page.render(result[0], null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        progress.check();
                    }
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (!first && !dialog.isShowing()) return;
                index = pageIndex;
                image.setImageBitmap(result[0]);
                counter.setText(host.getString(R.string.preview_page, index + 1, count[0]));
                scrub.setMax(count[0] - 1);
                scrub.setProgress(index);
                scrub.setEnabled(count[0] > 1);
                previous.setEnabled(index > 0);
                next.setEnabled(index + 1 < count[0]);
                if (first) LocalPreview.show(dialog);
            }
        }, null);
    }
}
