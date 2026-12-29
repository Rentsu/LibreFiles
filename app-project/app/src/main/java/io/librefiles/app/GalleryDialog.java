package io.librefiles.app;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.drawable.Animatable;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import io.librefiles.app.engine.FileEntry;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;

final class GalleryDialog implements View.OnClickListener {
    private final MainActivity host;
    private final ArrayList<String> paths = new ArrayList<>();
    private final Dialog dialog;
    private final View content;
    private final ImageView image;
    private final TextView title;
    private PictureFrame frame;
    private Bitmap edited;
    private int current;
    private float scale = 1f;

    static boolean imageName(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*\\.(jpg|jpeg|png|gif|webp|bmp|heic|heif|avif)");
    }

    static void open(MainActivity host, PaneView pane, String path) {
        GalleryDialog gallery = new GalleryDialog(host);
        boolean archive = ArchiveFolder.isLocation(path);
        for (FileEntry row : pane.snapshotVisible()) {
            if (!row.isDir && !row.isSymlink && imageName(row.name)
                    && ArchiveFolder.isLocation(row.path) == archive) gallery.paths.add(row.path);
        }
        int index = gallery.paths.indexOf(path);
        if (index < 0) {
            index = gallery.paths.size();
            gallery.paths.add(path);
        }
        gallery.load(index);
    }

    private GalleryDialog(MainActivity host) {
        this.host = host;
        dialog = new Dialog(host);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        content = host.getLayoutInflater().inflate(R.layout.dialog_gallery, null);
        dialog.setContentView(content);
        image = content.findViewById(R.id.gallery_image);
        title = content.findViewById(R.id.gallery_title);
        for (int id : new int[]{R.id.gallery_close, R.id.gallery_info, R.id.gallery_share,
                R.id.gallery_rotate, R.id.gallery_flip, R.id.gallery_crop, R.id.gallery_resize,
                R.id.gallery_reset, R.id.gallery_save, R.id.gallery_trash}) {
            content.findViewById(id).setOnClickListener(this);
        }
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) { stopAnimation(); }
        });
        bindGestures();
    }

    private void load(final int index) {
        if (index < 0 || index >= paths.size()) return;
        final PictureFrame[] result = new PictureFrame[1];
        Ops.runSafe(host, host.getString(R.string.opening), new Ops.SafeJob() {
            @Override public void run(SafeArchive.Progress progress) throws Exception {
                result[0] = PictureFrame.load(paths.get(index), progress);
            }
        }, new Runnable() {
            @Override public void run() {
                stopAnimation();
                current = index;
                frame = result[0];
                edited = frame.bitmap;
                boolean local = frame.file != null;
                boolean canEdit = local && edited != null;
                content.findViewById(R.id.gallery_share).setVisibility(local ? View.VISIBLE : View.GONE);
                content.findViewById(R.id.gallery_trash).setVisibility(local ? View.VISIBLE : View.GONE);
                for (int id : new int[]{R.id.gallery_rotate, R.id.gallery_flip, R.id.gallery_crop,
                        R.id.gallery_resize, R.id.gallery_reset, R.id.gallery_save}) {
                    content.findViewById(id).setVisibility(canEdit ? View.VISIBLE : View.GONE);
                }
                if (!dialog.isShowing()) {
                    dialog.show();
                    Window window = dialog.getWindow();
                    if (window != null) {
                        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                    }
                }
                render();
                if (frame.animated instanceof Animatable) ((Animatable) frame.animated).start();
            }
        }, null);
    }

    private void stopAnimation() {
        if (frame != null && frame.animated instanceof Animatable) ((Animatable) frame.animated).stop();
    }

    private void render() {
        scale = 1f;
        image.setScaleX(1f);
        image.setScaleY(1f);
        image.setTranslationX(0f);
        image.setTranslationY(0f);
        if (edited != null) image.setImageBitmap(edited);
        else image.setImageDrawable(frame.animated);
        title.setText(frame.label + (edited != frame.bitmap ? " •" : "") + "\n"
                + host.getString(R.string.gallery_position, current + 1, paths.size()));
        content.findViewById(R.id.gallery_save).setEnabled(edited != frame.bitmap);
        content.findViewById(R.id.gallery_reset).setEnabled(edited != frame.bitmap);
    }

    private void bindGestures() {
        final ScaleGestureDetector detector = new ScaleGestureDetector(host,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override public boolean onScale(ScaleGestureDetector gesture) {
                        scale = Math.max(1f, Math.min(5f, scale * gesture.getScaleFactor()));
                        image.setScaleX(scale);
                        image.setScaleY(scale);
                        if (scale == 1f) {
                            image.setTranslationX(0f);
                            image.setTranslationY(0f);
                        }
                        return true;
                    }
                });
        image.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                View top = content.findViewById(R.id.gallery_top);
                int state = top.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE;
                top.setVisibility(state);
                content.findViewById(R.id.gallery_bottom).setVisibility(state);
            }
        });
        image.setOnTouchListener(new View.OnTouchListener() {
            private float startX;
            private float startY;
            private float x;
            private float y;
            private boolean pinched;

            @Override public boolean onTouch(View v, MotionEvent event) {
                detector.onTouchEvent(event);
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    startX = x = event.getRawX();
                    startY = y = event.getRawY();
                    pinched = false;
                } else if (event.getPointerCount() > 1) {
                    pinched = true;
                } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && !detector.isInProgress()
                        && scale > 1f) {
                    float dx = event.getRawX() - x;
                    float dy = event.getRawY() - y;
                    float maxX = (scale - 1) * image.getWidth() / 2;
                    float maxY = (scale - 1) * image.getHeight() / 2;
                    image.setTranslationX(Math.max(-maxX, Math.min(maxX, image.getTranslationX() + dx)));
                    image.setTranslationY(Math.max(-maxY, Math.min(maxY, image.getTranslationY() + dy)));
                    x = event.getRawX();
                    y = event.getRawY();
                } else if (event.getActionMasked() == MotionEvent.ACTION_UP && !pinched) {
                    float dx = event.getRawX() - startX;
                    float dy = event.getRawY() - startY;
                    if (scale == 1f && Math.abs(dx) > Icons.dp(host, 64) && Math.abs(dx) > 2 * Math.abs(dy)) {
                        change(current + (dx < 0 ? 1 : -1));
                    } else if (Math.abs(dx) < Icons.dp(host, 12) && Math.abs(dy) < Icons.dp(host, 12)) {
                        v.performClick();
                    }
                }
                return true;
            }
        });
    }

    private void change(final int index) {
        if (index < 0 || index >= paths.size()) return;
        if (edited == frame.bitmap) load(index);
        else new AlertDialog.Builder(host).setMessage(R.string.gallery_discard)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { load(index); }
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    @Override public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.gallery_close) dialog.dismiss();
        else if (id == R.id.gallery_info) {
            String info = frame.details;
            if (edited != null) info += "\n" + host.getString(R.string.gallery_preview) + ": "
                    + host.getString(R.string.gallery_size, edited.getWidth(), edited.getHeight());
            new AlertDialog.Builder(host).setTitle(frame.label).setMessage(info)
                    .setPositiveButton(android.R.string.ok, null).show();
        } else if (id == R.id.gallery_share) {
            ArrayList<String> selected = new ArrayList<>();
            selected.add(frame.file.getPath());
            host.share(selected);
        } else if (id == R.id.gallery_trash) {
            new AlertDialog.Builder(host).setTitle(R.string.gallery_take_trash).setMessage(frame.file.getName())
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.trash_move, new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) {
                            dialog.dismiss();
                            host.trashImage(frame.file.getPath());
                        }
                    }).show();
        } else if (id == R.id.gallery_reset) {
            edited = frame.bitmap;
            render();
        } else if (id == R.id.gallery_save) save();
        else if (id == R.id.gallery_crop || id == R.id.gallery_resize) chooseSize(id == R.id.gallery_crop);
        else transform(id == R.id.gallery_rotate ? 0 : 1, 0);
    }

    private void chooseSize(final boolean crop) {
        int[] labels = crop ? new int[]{R.string.gallery_crop_square, R.string.gallery_crop_wide,
                R.string.gallery_crop_portrait} : new int[]{R.string.gallery_resize_half,
                R.string.gallery_resize_quarter, R.string.gallery_resize_max};
        String[] options = new String[labels.length];
        for (int i = 0; i < labels.length; i++) options[i] = host.getString(labels[i]);
        new AlertDialog.Builder(host).setTitle(crop ? R.string.gallery_crop : R.string.gallery_resize)
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int index) {
                        transform(crop ? 2 : 3, index);
                    }
                }).show();
    }

    private void transform(final int action, final int option) {
        final Bitmap source = edited;
        final Bitmap[] result = new Bitmap[1];
        Ops.runSafe(host, host.getString(R.string.gallery_preview), new Ops.SafeJob() {
            @Override public void run(SafeArchive.Progress progress) throws Exception {
                int w = source.getWidth();
                int h = source.getHeight();
                if (action < 2) {
                    Matrix matrix = new Matrix();
                    if (action == 0) matrix.setRotate(90);
                    else matrix.setScale(-1, 1);
                    result[0] = Bitmap.createBitmap(source, 0, 0, w, h, matrix, true);
                } else if (action == 2) {
                    float ratio = option == 0 ? 1f : option == 1 ? 16f / 9 : 4f / 5;
                    int width = Math.max(1, Math.min(w, Math.round(h * ratio)));
                    int height = Math.max(1, Math.min(h, Math.round(w / ratio)));
                    result[0] = Bitmap.createBitmap(source, (w - width) / 2, (h - height) / 2, width, height);
                } else {
                    float factor = option == 0 ? 0.5f : option == 1 ? 0.25f : Math.min(1f, 720f / Math.max(w, h));
                    result[0] = Bitmap.createScaledBitmap(source, Math.max(1, Math.round(w * factor)),
                            Math.max(1, Math.round(h * factor)), true);
                }
            }
        }, new Runnable() {
            @Override public void run() {
                if (dialog.isShowing()) {
                    edited = result[0];
                    render();
                }
            }
        }, null);
    }

    private void save() {
        final File destination = new File(frame.file.getParentFile(), frame.file.getName() + ".edited.png");
        final Bitmap source = edited;
        new AlertDialog.Builder(host).setTitle(R.string.gallery_save)
                .setMessage(host.getString(R.string.gallery_copy_notice, source.getWidth(), source.getHeight()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.save, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        Ops.runSafe(host, host.getString(R.string.saving), new Ops.SafeJob() {
                            @Override public void run(SafeArchive.Progress progress) throws Exception {
                                ByteArrayOutputStream data = new ByteArrayOutputStream();
                                if (!source.compress(Bitmap.CompressFormat.PNG, 100, data)) {
                                    throw new IOException("PNG encoding failed.");
                                }
                                SafeWrite.saveAs(destination, data.toByteArray(), progress);
                            }
                        }, new Runnable() {
                            @Override public void run() {
                                host.refreshPanes();
                                Toast.makeText(host, host.getString(R.string.gallery_saved, destination.getName()),
                                        Toast.LENGTH_SHORT).show();
                            }
                        }, null);
                    }
                }).show();
    }
}
