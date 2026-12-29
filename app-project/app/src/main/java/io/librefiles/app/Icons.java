package io.librefiles.app;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.widget.ImageView;

import io.librefiles.app.engine.FileEntry;

/** Category tints sit behind a high-contrast icon in both browser layouts. */
public final class Icons {
    static void bindFile(ImageView view, FileEntry entry) {
        int icon;
        int tint;
        if (entry.path.startsWith("app:")) {
            icon = R.drawable.ic_tool;
            tint = R.color.lf_tile_tool;
        } else if (entry.isDir) {
            icon = R.drawable.ic_folder;
            tint = R.color.lf_tile_folder;
        } else {
            switch (entry.ext()) {
                case "jpg": case "jpeg": case "png": case "gif": case "webp": case "bmp": case "svg":
                    icon = R.drawable.ic_picture;
                    tint = R.color.lf_tile_picture;
                    break;
                case "mp4": case "mkv": case "avi": case "mov": case "webm": case "3gp":
                    icon = R.drawable.ic_video;
                    tint = R.color.lf_tile_video;
                    break;
                case "mp3": case "wav": case "flac": case "ogg": case "m4a": case "aac":
                    icon = R.drawable.ic_audio;
                    tint = R.color.lf_tile_audio;
                    break;
                case "zip": case "tar": case "gz": case "tgz": case "7z": case "rar": case "apk": case "jar":
                    icon = R.drawable.ic_archive;
                    tint = R.color.lf_tile_archive;
                    break;
                case "pdf": case "doc": case "docx": case "xls": case "xlsx": case "ppt": case "pptx":
                case "odt": case "ods":
                    icon = R.drawable.ic_file;
                    tint = R.color.lf_tile_document;
                    break;
                default:
                    icon = R.drawable.ic_file;
                    tint = R.color.lf_tile_file;
            }
        }

        view.setImageResource(icon);
        GradientDrawable background = (GradientDrawable) view.getBackground();
        if (background == null) {
            background = new GradientDrawable();
            background.setCornerRadius(dp(view.getContext(), 10));
            view.setBackground(background);
        }
        background.setColor(view.getContext().getColor(tint));
    }

    public static int dp(Context c, int d) {
        return Math.round(d * c.getResources().getDisplayMetrics().density);
    }

    private Icons() {
    }
}
