package io.librefiles.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** Foreground-only playback. A closed dialog never leaves a player running. */
final class MediaDialog implements Runnable, View.OnClickListener, SeekBar.OnSeekBarChangeListener {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Dialog dialog;
    private final VideoView video;
    private final SeekBar seek;
    private final Button pause;
    private final Button speed;
    private final TextView time;
    private final TextView caption;
    private final Lyrics lyrics;
    private final Runnable fallback;
    private MediaPlayer player;
    private boolean dragging;
    private int rate = 4;

    static void open(final Activity host, final File file, final boolean audio, final Runnable fallback) {
        final Lyrics[] local = {new Lyrics()};
        Ops.runSafe(host, host.getString(R.string.opening), new Ops.SafeJob() {
            @Override public void run(SafeArchive.Progress progress) throws Exception {
                FileSafety.checked(file);
                if (audio) {
                    try {
                        local[0] = Lyrics.load(file);
                    } catch (IOException ignored) {
                        // An invalid optional sidecar must not prevent audio playback.
                    }
                }
                progress.check();
            }
        }, new Runnable() {
            @Override public void run() {
                if (!host.isFinishing() && !host.isDestroyed()) {
                    new MediaDialog(host, file, audio, local[0], fallback);
                }
            }
        }, null);
    }

    private MediaDialog(Activity host, File file, boolean audio, Lyrics lines, Runnable external) {
        lyrics = lines;
        fallback = external;
        dialog = new Dialog(host);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_media);
        video = dialog.findViewById(R.id.media_video);
        pause = dialog.findViewById(R.id.media_play);
        speed = dialog.findViewById(R.id.media_speed);
        seek = dialog.findViewById(R.id.media_seek);
        time = dialog.findViewById(R.id.media_time);
        caption = dialog.findViewById(R.id.media_caption);
        TextView name = dialog.findViewById(R.id.media_name);
        name.setText(file.getName());
        caption.setVisibility(audio ? View.VISIBLE : View.GONE);
        pause.setOnClickListener(this);
        speed.setOnClickListener(this);
        dialog.findViewById(R.id.media_external).setOnClickListener(this);
        dialog.findViewById(R.id.media_close).setOnClickListener(this);
        seek.setOnSeekBarChangeListener(this);
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) {
                handler.removeCallbacksAndMessages(null);
                player = null;
                video.stopPlayback();
            }
        });
        video.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override public void onPrepared(MediaPlayer mp) {
                if (!dialog.isShowing()) return;
                player = mp;
                seek.setMax(Math.max(0, mp.getDuration()));
                seek.setEnabled(mp.getDuration() > 0);
                pause.setEnabled(true);
                speed.setEnabled(true);
                video.start();
                run();
            }
        });
        video.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override public boolean onError(MediaPlayer mp, int what, int extra) {
                if (dialog.isShowing()) openExternal();
                return true;
            }
        });
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        video.setVideoURI(FileProviderCompat.uriFor(host, file));
    }

    private void openExternal() {
        dialog.dismiss();
        fallback.run();
    }

    @Override public void onClick(View v) {
        if (v.getId() == R.id.media_close) dialog.dismiss();
        else if (v.getId() == R.id.media_external) openExternal();
        else if (player != null) {
            if (v == pause) {
                if (video.isPlaying()) video.pause();
                else video.start();
            } else if (v == speed) {
                boolean playing = video.isPlaying();
                int next = rate == 8 ? 4 : rate + 1;
                try {
                    player.setPlaybackParams(player.getPlaybackParams().setSpeed(next / 4f));
                    if (!playing) video.pause();
                    rate = next;
                    speed.setText(String.format(Locale.ROOT, "%.2f×", rate / 4f));
                } catch (IllegalStateException | IllegalArgumentException unavailable) {
                    speed.setEnabled(false);
                }
            }
        }
    }

    @Override public void run() {
        if (!dialog.isShowing() || player == null) return;
        int position = video.getCurrentPosition();
        if (!dragging) {
            seek.setProgress(position);
            time.setText(clock(position) + " / " + clock(seek.getMax()));
        }
        String line = lyrics.at(position);
        if (!line.contentEquals(caption.getText())) caption.setText(line);
        int label = video.isPlaying() ? R.string.media_pause : R.string.media_play;
        if (!pause.getText().equals(dialog.getContext().getString(label))) pause.setText(label);
        handler.removeCallbacks(this);
        handler.postDelayed(this, 250);
    }

    private static String clock(int millis) {
        int seconds = Math.max(0, millis) / 1000;
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }

    @Override public void onStopTrackingTouch(SeekBar bar) {
        dragging = false;
        if (player != null) video.seekTo(bar.getProgress());
    }

    @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
        if (user) {
            time.setText(clock(value) + " / " + clock(bar.getMax()));
            if (!dragging && player != null) video.seekTo(value);
        }
    }
}
