package io.librefiles.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.media.ExifInterface;
import android.os.Build;

import java.io.File;
import java.io.IOException;

final class PictureFrame {
    final File file;
    final String label;
    final String details;
    final Bitmap bitmap;
    final Drawable animated;
    private static final int EDGE = 1440;

    private PictureFrame(File file, String label, String details, Bitmap bitmap, Drawable animated) {
        this.file = file;
        this.label = label;
        this.details = details;
        this.bitmap = bitmap;
        this.animated = animated;
    }

    static PictureFrame load(String path, SafeArchive.Progress progress) throws IOException {
        boolean archived = ArchiveFolder.isLocation(path);
        File source = new File(archived ? ArchiveFolder.filePath(path) : path);
        FileSafety.checked(source);
        String name = archived ? ArchiveFolder.inside(path) : source.getName();
        byte[] bytes = null;
        if (archived) {
            SafeArchive archive = SafeArchive.list(source, progress);
            bytes = archive.preview(name, progress);
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        if (archived) BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        else BitmapFactory.decodeFile(path, bounds);
        int w = bounds.outWidth;
        int h = bounds.outHeight;
        if (w < 1 || h < 1 || w > 32768 || h > 32768) throw new IOException("Invalid or unsupported image.");
        progress.check();
        String info = w + " × " + h + " px · " + bounds.outMimeType;
        Bitmap bitmap;
        if (Build.VERSION.SDK_INT >= 28) {
            Drawable drawable = decode(source, bytes);
            if (drawable instanceof AnimatedImageDrawable) {
                return new PictureFrame(archived ? null : source, name, info, null, drawable);
            }
            if (!(drawable instanceof BitmapDrawable)) throw new IOException("Unsupported image.");
            bitmap = ((BitmapDrawable) drawable).getBitmap();
        } else {
            bounds.inJustDecodeBounds = false;
            bounds.inSampleSize = 1;
            while (Math.max(w, h) / bounds.inSampleSize > EDGE) bounds.inSampleSize *= 2;
            bitmap = archived ? BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds)
                    : BitmapFactory.decodeFile(path, bounds);
        }
        if (bitmap == null) throw new IOException("Image unavailable.");
        if (!archived) {
            try {
                ExifInterface exif = new ExifInterface(path);
                for (String key : new String[]{ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
                        ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_ORIENTATION}) {
                    String value = exif.getAttribute(key);
                    if (value != null && value.length() <= 128) info += "\n" + key + ": " + value;
                }
            } catch (IOException | IllegalArgumentException ignored) {
                // Metadata is optional.
            }
        }
        return new PictureFrame(archived ? null : source, name, info, bitmap, null);
    }

    private static Drawable decode(File file, byte[] data) throws IOException {
        ImageDecoder.Source input = data == null ? ImageDecoder.createSource(file)
                : ImageDecoder.createSource(java.nio.ByteBuffer.wrap(data));
        return ImageDecoder.decodeDrawable(input, new ImageDecoder.OnHeaderDecodedListener() {
            @Override
            public void onHeaderDecoded(ImageDecoder decoder, ImageDecoder.ImageInfo info,
                    ImageDecoder.Source source) {
                int width = info.getSize().getWidth();
                int height = info.getSize().getHeight();
                int max = Math.max(width, height);
                if (max > EDGE) {
                    decoder.setTargetSize(Math.max(1, width * EDGE / max), Math.max(1, height * EDGE / max));
                }
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            }
        });
    }
}
