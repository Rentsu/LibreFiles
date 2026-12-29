package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CoderResult;
import java.nio.CharBuffer;
import java.util.Arrays;

/** Decode from memory on the worker, never write a preview into shared storage. */
final class ArchivePreview {
    private String text;
    private Bitmap image;
    private String badge;
    private boolean truncated;

    static ArchivePreview read(String name, byte[] data, boolean apk) throws IOException {
        int count = Math.min(FileFormat.SAMPLE, data.length);
        FileFormat type = FileFormat.detect(name, Util.mimeFor(name), Arrays.copyOf(data, count),
                data.length > count, true);
        ArchivePreview preview = new ArchivePreview();
        if (AndroidXml.matches(data)) {
            if (apk) throw new IOException("Binary XML preview is disabled inside APK files.");
            preview.text = AndroidXml.read(data);
            preview.badge = "Android XML";
        } else if (type.viewer == FileFormat.Viewer.EDITOR) {
            if (type.encoding == null) throw new java.nio.charset.CharacterCodingException();
            int limit = Math.min(data.length, 256 * 1024);
            CharBuffer output = CharBuffer.allocate(limit);
            CoderResult decoded = Charset.forName(type.encoding).newDecoder().decode(
                    ByteBuffer.wrap(data, 0, limit), output, limit == data.length);
            if (decoded.isError()) decoded.throwException();
            preview.text = output.flip().toString();
            if (preview.text.startsWith("\ufeff")) preview.text = preview.text.substring(1);
            preview.truncated = data.length > limit;
            preview.badge = type.encoding;
        } else if (type.mime != null && type.mime.startsWith("image/")) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, options);
            int width = options.outWidth;
            int height = options.outHeight;
            if (width < 1 || height < 1 || width > 32768 || height > 32768) {
                throw new IOException("Invalid or oversized image.");
            }
            options.inSampleSize = 1;
            while (width / options.inSampleSize > 1280 || height / options.inSampleSize > 1280) {
                options.inSampleSize *= 2;
            }
            options.inJustDecodeBounds = false;
            preview.image = BitmapFactory.decodeByteArray(data, 0, data.length, options);
            if (preview.image == null) throw new IOException("Unsupported or damaged image.");
            preview.badge = type.label;
        } else {
            throw new IOException("Only text and images can be previewed here.");
        }
        return preview;
    }

    boolean isText() {
        return text != null;
    }

    String content() {
        return text;
    }

    String format() {
        return badge;
    }

    boolean isTruncated() {
        return truncated;
    }

    void show(Activity activity, String name) {
        AlertDialog.Builder dialog = new AlertDialog.Builder(activity)
                .setTitle(name + " · " + badge + " · " + activity.getString(R.string.safe_read_only))
                .setPositiveButton(android.R.string.ok, null);
        if (image != null) {
            ImageView view = new ImageView(activity);
            view.setAdjustViewBounds(true);
            view.setImageBitmap(image);
            view.setContentDescription(name);
            dialog.setView(view);
        } else {
            TextView body = new TextView(activity);
            body.setTextIsSelectable(true);
            body.setTypeface(android.graphics.Typeface.MONOSPACE);
            body.setText(text + (truncated ? "\n\n" + activity.getString(R.string.safe_truncated_preview) : ""));
            int padding = Icons.dp(activity, 16);
            body.setPadding(padding, padding, padding, padding);
            ScrollView scroll = new ScrollView(activity);
            scroll.addView(body);
            dialog.setView(scroll);
        }
        dialog.show();
    }
}
