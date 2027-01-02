package io.librefiles.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.media.ThumbnailUtils;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import io.librefiles.app.engine.FileEntry;

/** One bounded worker and memory cache shared by both panes. No disk cache. */
final class FileThumbnails {
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(96),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(4 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap bitmap) {
            return bitmap.getAllocationByteCount();
        }
    };
    private volatile boolean closed;

    FileThumbnails(Context app) {
        this.app = app;
    }

    void close() {
        closed = true;
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        cache.evictAll();
    }

    /** Recycled rows must never keep an old preview, even when the switch is off. */
    static void reset(ImageView preview) {
        Request old = (Request) preview.getTag();
        if (old != null) old.cancelled = true;
        preview.setTag(null);
        preview.setImageDrawable(null);
        preview.setVisibility(ImageView.INVISIBLE);
    }

    void bind(ImageView icon, ImageView preview, FileEntry entry, boolean grid) {
        if (closed || entry.isDir || entry.isSymlink || entry.size == 0) return;
        boolean local = PaneTransfer.isLocal(entry.path);
        if (!local && !(Build.VERSION.SDK_INT >= 29 && entry.path.startsWith("saf://"))) return;
        boolean video;
        switch (entry.ext()) {
            case "jpg": case "jpeg": case "png": case "gif": case "webp": case "bmp":
            case "heic": case "heif": case "avif":
                video = false;
                break;
            case "mp4": case "mkv": case "avi": case "mov": case "webm": case "3gp": case "m4v":
                if (Build.VERSION.SDK_INT < 27) return;
                video = true;
                break;
            default:
                return;
        }
        int size = grid ? R.dimen.file_grid_icon_size : R.dimen.file_icon_size;
        int edge = Math.min(192, app.getResources().getDimensionPixelSize(size));
        String key = entry.path + '\0' + entry.size + ':' + entry.mtimeMs + ':' + edge;
        Bitmap cached = cache.get(key);
        if (cached != null) {
            show(icon, preview, cached);
            return;
        }
        Request request = new Request(icon, preview, entry.path, key, video, edge);
        preview.setTag(request);
        worker.execute(request);
    }

    private static void show(ImageView icon, ImageView preview, Bitmap bitmap) {
        icon.setImageDrawable(null);
        preview.setImageBitmap(bitmap);
        preview.setVisibility(ImageView.VISIBLE);
    }

    private final class Request implements Runnable {
        private final WeakReference<ImageView> icon;
        private final WeakReference<ImageView> preview;
        private final String path;
        private final String key;
        private final boolean video;
        private final int edge;
        private volatile boolean cancelled;

        Request(ImageView icon, ImageView preview, String path, String key, boolean video, int edge) {
            this.icon = new WeakReference<>(icon);
            this.preview = new WeakReference<>(preview);
            this.path = path;
            this.key = key;
            this.video = video;
            this.edge = edge;
        }

        @Override
        public void run() {
            if (closed || cancelled || preview.get() == null) return;
            Bitmap result = cache.get(key);
            if (result == null) {
                try {
                    result = decode(path, video, edge);
                } catch (IOException | RuntimeException ignored) {
                    // An unreadable file or unsupported codec keeps its original icon.
                    return;
                }
            }
            if (result == null || closed || cancelled) return;
            final Bitmap bitmap = result;
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (closed || cancelled) return;
                    ImageView target = preview.get();
                    ImageView placeholder = icon.get();
                    if (target == null || placeholder == null || target.getTag() != Request.this) return;
                    cache.put(key, bitmap);
                    show(placeholder, target, bitmap);
                    target.setTag(null);
                }
            });
        }
    }

    private Bitmap decode(String path, boolean video, int edge) throws IOException {
        Size target = new Size(edge, edge);
        if (Build.VERSION.SDK_INT >= 29 && path.startsWith("saf://")) {
            return app.getContentResolver().loadThumbnail(SafAccess.documentUri(path), target, null);
        }
        File file = FileSafety.checked(new File(path));
        FileFormat type = FileFormat.inspect(file, null);
        if (type.category != FileFormat.Category.MEDIA || type.mime == null
                || !type.mime.startsWith(video ? "video/" : "image/")) return null;
        if (Build.VERSION.SDK_INT >= 29) {
            return video ? ThumbnailUtils.createVideoThumbnail(file, target, null)
                    : ThumbnailUtils.createImageThumbnail(file, target, null);
        }
        if (video) {
            if (Build.VERSION.SDK_INT < 27) return null;
            MediaMetadataRetriever reader = new MediaMetadataRetriever();
            try {
                reader.setDataSource(path);
                return reader.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, edge, edge);
            } finally {
                reader.release();
            }
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, options);
        if (options.outWidth <= 0 || options.outHeight <= 0) return null;
        int longest = Math.max(options.outWidth, options.outHeight);
        int sample = 1;
        while (longest / sample > edge * 2) sample *= 2;
        options.inSampleSize = sample;
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(path, options);
    }
}
