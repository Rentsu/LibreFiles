package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Rational;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.widget.ImageButton;
import android.widget.PopupMenu;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;

/** Local videos only. Audio and its optional lyrics stay in MediaDialog. */
public final class VideoActivity extends Activity implements View.OnClickListener,
        SeekBar.OnSeekBarChangeListener, Runnable {
    private static final int MENU_SPEED = 1;
    private static final int MENU_OPEN_WITH = 2;
    private static final String PLAYLIST = "video_files";
    private static final String INDEX = "video_index";
    private static final String OFFSET = "video_offset";
    private static final String PLAYING = "video_playing";
    private static final String ENDED = "video_ended";
    private static final String RATE = "video_rate";
    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideControls = new Runnable() {
        @Override
        public void run() {
            if (playing && !dragging && !locked) showControls(false);
        }
    };
    private ArrayList<String> files;
    private int index;
    private int position;
    private int generation;
    private int duration;
    private float speed = 1f;
    private boolean started;
    private boolean playing = true;
    private boolean ended;
    private boolean locked;
    private boolean controls = true;
    private boolean dragging;
    private boolean pipSupported;
    private String mime;
    private MediaPlayer player;
    private VideoView video;
    private SeekBar seek;
    private TextView title;
    private TextView elapsed;
    private TextView total;
    private ImageButton play;
    private ImageButton lock;
    private View tap;
    private View loading;
    private AlertDialog error;
    private int lastSecond = -1;

    static void open(MainActivity host, PaneView pane, File file) {
        ArrayList<String> paths = VideoPlayback.playlist(pane.snapshotVisible(), file.getPath());
        host.startActivity(new Intent(host, VideoActivity.class)
                .putStringArrayListExtra(PLAYLIST, paths)
                .putExtra(INDEX, paths.indexOf(file.getPath())));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        files = getIntent().getStringArrayListExtra(PLAYLIST);
        index = getIntent().getIntExtra(INDEX, -1);
        if (state != null) {
            index = state.getInt(INDEX, index);
            position = state.getInt(OFFSET);
            playing = state.getBoolean(PLAYING);
            ended = state.getBoolean(ENDED);
            speed = state.getFloat(RATE, 1f);
        }
        if (files == null || index < 0 || index >= files.size() || !PaneTransfer.isLocal(files.get(index))) {
            finish();
            return;
        }
        setContentView(R.layout.video_player);
        AppWindow.apply(this);
        AppWindow.registerBack(this);
        video = findViewById(R.id.video_surface);
        title = findViewById(R.id.video_title);
        seek = findViewById(R.id.video_seek);
        elapsed = findViewById(R.id.video_elapsed);
        total = findViewById(R.id.video_duration);
        play = findViewById(R.id.video_play);
        lock = findViewById(R.id.video_lock);
        tap = findViewById(R.id.video_tap);
        loading = findViewById(R.id.video_loading);
        adjustSideControls();
        pipSupported = getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
        findViewById(R.id.video_pip).setVisibility(pipSupported ? View.VISIBLE : View.GONE);
        for (int id : new int[]{R.id.video_tap, R.id.video_back, R.id.video_more, R.id.video_pip,
                R.id.video_cast, R.id.video_play, R.id.video_previous, R.id.video_next, R.id.video_lock,
                R.id.video_rotate, R.id.video_rewind, R.id.video_forward}) {
            View button = findViewById(id);
            button.setOnClickListener(this);
            if (button != tap) button.setTooltipText(button.getContentDescription());
        }
        seek.setOnSeekBarChangeListener(this);
    }

    private void adjustSideControls() {
        final View footer = findViewById(R.id.video_footer);
        final View rotate = findViewById(R.id.video_rotate);
        findViewById(R.id.video_root).addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View root, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                // Keep both buttons clear of the seek bar in short landscape windows.
                int height = bottom - top;
                int space = height - footer.getHeight() - (height + lock.getHeight()) / 2;
                int shift = Math.min(0, space);
                lock.setTranslationY(shift);
                rotate.setTranslationY(shift);
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (video == null || isFinishing()) return;
        started = true;
        if (error == null || !error.isShowing()) openCurrent();
    }

    @Override
    protected void onStop() {
        started = false;
        if (video != null) {
            position = currentPosition();
            stopVideo();
        }
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt(INDEX, index);
        state.putInt(OFFSET, currentPosition());
        state.putBoolean(PLAYING, playing);
        state.putBoolean(ENDED, ended);
        state.putFloat(RATE, speed);
    }

    private int currentPosition() {
        if (dragging) return seek.getProgress();
        if (player == null || ended) return position;
        return video.getCurrentPosition();
    }

    private void stopVideo() {
        generation++;
        handler.removeCallbacksAndMessages(null);
        dragging = false;
        player = null;
        video.setOnPreparedListener(null);
        video.setOnCompletionListener(null);
        video.setOnErrorListener(null);
        video.stopPlayback();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void openCurrent() {
        stopVideo();
        final int token = generation;
        final File file = new File(files.get(index));
        mime = null;
        duration = 0;
        title.setText(file.getName());
        total.setText(R.string.video_unknown_time);
        seek.setMax(0);
        showPosition(position);
        loading.setVisibility(View.VISIBLE);
        updateButtons();
        showControls(true);
        // Recheck every neighbor before playback; a filename extension is only a hint.
        new Thread(new Runnable() {
            @Override
            public void run() {
                String checked = null;
                try {
                    checked = VideoPlayback.verify(file);
                } catch (IOException | SecurityException ignored) {
                    // A missing, protected or non-video file must not reach the decoder.
                }
                final String format = checked;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!active(token)) return;
                        if (format == null) {
                            fail(R.string.video_invalid);
                            return;
                        }
                        mime = format;
                        prepare(file, token);
                    }
                });
            }
        }, "LibreFiles-video-check").start();
    }

    private boolean active(int token) {
        return started && token == generation && !isFinishing() && !isDestroyed();
    }

    private void prepare(File file, final int token) {
        video.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
            @Override
            public void onPrepared(MediaPlayer mp) {
                if (!active(token)) return;
                player = mp;
                duration = Math.max(0, mp.getDuration());
                seek.setMax(duration);
                if (duration > 0) total.setText(VideoPlayback.clock(duration));
                position = VideoPlayback.seek(position, 0, duration);
                if (position > 0) video.seekTo(position);
                loading.setVisibility(View.GONE);
                if (speed != 1f) setSpeed(speed);
                if (playing) video.start();
                updateButtons();
                showPosition(position);
                scheduleHide();
                runTick();
            }
        });
        video.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override
            public void onCompletion(MediaPlayer mp) {
                if (!active(token)) return;
                playing = false;
                ended = true;
                position = duration;
                showPosition(position);
                updateButtons();
                showControls(true);
            }
        });
        video.setOnErrorListener(new MediaPlayer.OnErrorListener() {
            @Override
            public boolean onError(MediaPlayer mp, int what, int extra) {
                if (active(token)) fail(R.string.video_failed);
                return true;
            }
        });
        video.setVideoURI(FileProviderCompat.uriFor(this, file));
    }

    private void runTick() {
        handler.removeCallbacks(this);
        if (playing && player != null) handler.postDelayed(this, 250);
    }

    @Override
    public void run() {
        if (!started || player == null || !playing) return;
        if (!dragging) {
            position = video.getCurrentPosition();
            if (controls && !locked && !isInPictureInPictureMode()) showPosition(position);
        }
        runTick();
    }

    private void showPosition(int value) {
        seek.setProgress(value);
        if (value / 1000 != lastSecond) {
            lastSecond = value / 1000;
            elapsed.setText(VideoPlayback.clock(value));
        }
    }

    private void updateButtons() {
        boolean ready = player != null;
        boolean canSeek = ready && duration > 0;
        seek.setEnabled(canSeek);
        enable(R.id.video_play, ready);
        enable(R.id.video_forward, canSeek);
        enable(R.id.video_rewind, canSeek);
        enable(R.id.video_previous, index > 0);
        enable(R.id.video_next, index + 1 < files.size());
        enable(R.id.video_pip, ready);
        int icon = ended ? R.drawable.ic_vid_replay : playing ? R.drawable.ic_vid_pause : R.drawable.ic_vid_play;
        int label = ended ? R.string.video_replay : playing ? R.string.media_pause : R.string.media_play;
        play.setImageResource(icon);
        describe(play, label);
        if (playing && ready) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void enable(int id, boolean enabled) {
        View button = findViewById(id);
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.42f);
    }

    private void describe(View view, int label) {
        view.setContentDescription(getString(label));
        view.setTooltipText(getString(label));
    }

    private void showControls(boolean visible) {
        controls = visible;
        boolean pip = isInPictureInPictureMode();
        boolean show = visible && !locked && !pip;
        int visibility = show ? View.VISIBLE : View.GONE;
        findViewById(R.id.video_header).setVisibility(visibility);
        findViewById(R.id.video_footer).setVisibility(visibility);
        findViewById(R.id.video_rotate).setVisibility(visibility);
        lock.setVisibility(!pip && (locked || show) ? View.VISIBLE : View.GONE);
        tap.setVisibility(locked || pip ? View.GONE : View.VISIBLE);
        describe(tap, show ? R.string.video_hide_controls : R.string.video_show_controls);
        if (show && !dragging) showPosition(currentPosition());
        scheduleHide();
    }

    private void scheduleHide() {
        handler.removeCallbacks(hideControls);
        if (!started || !playing || player == null || !controls || dragging || locked
                || isInPictureInPictureMode()) return;
        AccessibilityManager a11y = getSystemService(AccessibilityManager.class);
        if (a11y == null || !a11y.isTouchExplorationEnabled()) handler.postDelayed(hideControls, 3500);
    }

    private void toggleLock() {
        locked = !locked;
        lock.setImageResource(locked ? R.drawable.ic_vid_lock : R.drawable.ic_vid_unlock);
        describe(lock, locked ? R.string.video_unlock : R.string.video_lock);
        if (locked) toast(R.string.video_locked);
        showControls(true);
    }

    @Override
    public void onBackPressed() {
        if (locked) toggleLock();
        else finish();
    }

    @Override
    public void onClick(View button) {
        int id = button.getId();
        if (isInPictureInPictureMode()) return;
        if (id == R.id.video_lock) {
            toggleLock();
            return;
        }
        if (locked) return;
        if (id == R.id.video_back) finish();
        else if (id == R.id.video_tap) showControls(!controls);
        else if (id == R.id.video_play && player != null) togglePlayback();
        else if (id == R.id.video_rewind || id == R.id.video_forward) {
            int delta = id == R.id.video_rewind ? VideoPlayback.BACK_MS : VideoPlayback.FORWARD_MS;
            seekTo(VideoPlayback.seek(currentPosition(), delta, duration));
        } else if (id == R.id.video_previous || id == R.id.video_next) {
            int target = index + (id == R.id.video_previous ? -1 : 1);
            if (target >= 0 && target < files.size()) {
                index = target;
                position = 0;
                ended = false;
                playing = true;
                openCurrent();
            }
        } else if (id == R.id.video_rotate) {
            boolean portrait = getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
            setRequestedOrientation(portrait ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        } else if (id == R.id.video_pip) enterMiniPlayer();
        else if (id == R.id.video_cast) castSettings();
        else if (id == R.id.video_more) showOptions(button);
    }

    private void togglePlayback() {
        if (playing) {
            video.pause();
            position = currentPosition();
        } else {
            if (ended) seekTo(0);
            video.start();
        }
        playing = !playing;
        updateButtons();
        showControls(true);
        runTick();
    }

    private void seekTo(int value) {
        if (player == null || locked) return;
        position = VideoPlayback.seek(value, 0, duration);
        if (ended && (position < duration || value == 0)) {
            ended = false;
            updateButtons();
        }
        video.seekTo(position);
        showPosition(position);
        scheduleHide();
    }

    @Override
    public void onStartTrackingTouch(SeekBar bar) {
        dragging = true;
        handler.removeCallbacks(hideControls);
    }

    @Override
    public void onProgressChanged(SeekBar bar, int value, boolean user) {
        if (!user || locked) return;
        lastSecond = value / 1000;
        elapsed.setText(VideoPlayback.clock(value));
        if (!dragging) seekTo(value);
    }

    @Override
    public void onStopTrackingTouch(SeekBar bar) {
        dragging = false;
        seekTo(bar.getProgress());
    }

    private void enterMiniPlayer() {
        if (!pipSupported || player == null) return;
        PictureInPictureParams.Builder options = new PictureInPictureParams.Builder();
        int width = player.getVideoWidth();
        int height = player.getVideoHeight();
        if (width > 0 && height > 0) {
            float aspect = width / (float) height;
            if (aspect > 0.42f && aspect < 2.38f) options.setAspectRatio(new Rational(width, height));
        }
        Rect rect = new Rect();
        if (video.getGlobalVisibleRect(rect) && !rect.isEmpty()) options.setSourceRectHint(rect);
        try {
            if (!enterPictureInPictureMode(options.build())) toast(R.string.video_pip_unavailable);
        } catch (IllegalArgumentException | IllegalStateException | SecurityException unavailable) {
            toast(R.string.video_pip_unavailable);
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean pip, Configuration configuration) {
        super.onPictureInPictureModeChanged(pip, configuration);
        if (video != null) showControls(!pip);
    }

    private void castSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_CAST_SETTINGS));
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            toast(R.string.video_cast_unavailable);
        }
    }

    private void showOptions(View anchor) {
        handler.removeCallbacks(hideControls);
        PopupMenu menu = new PopupMenu(this, anchor);
        String label = getString(R.string.video_speed) + " · " + getString(R.string.video_rate, speed);
        menu.getMenu().add(0, MENU_SPEED, 0, label).setEnabled(player != null);
        menu.getMenu().add(0, MENU_OPEN_WITH, 1, R.string.open_with).setEnabled(mime != null);
        menu.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                if (item.getItemId() == MENU_SPEED) pickSpeed();
                else if (item.getItemId() == MENU_OPEN_WITH) openExternal();
                else return false;
                return true;
            }
        });
        menu.setOnDismissListener(new PopupMenu.OnDismissListener() {
            @Override
            public void onDismiss(PopupMenu popup) {
                scheduleHide();
            }
        });
        menu.show();
    }

    private void pickSpeed() {
        String[] names = new String[SPEEDS.length];
        int selected = 0;
        for (int i = 0; i < SPEEDS.length; i++) {
            names[i] = getString(R.string.video_rate, SPEEDS[i]);
            if (SPEEDS[i] == speed) selected = i;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.video_speed)
                .setSingleChoiceItems(names, selected, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        setSpeed(SPEEDS[which]);
                        dialog.dismiss();
                        scheduleHide();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void setSpeed(float value) {
        if (player == null) return;
        try {
            player.setPlaybackParams(player.getPlaybackParams().setSpeed(value));
            if (!playing) video.pause();
            speed = value;
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            toast(R.string.video_speed_error);
        }
    }

    private void fail(int message) {
        stopVideo();
        loading.setVisibility(View.GONE);
        if (isInPictureInPictureMode()) {
            toast(message);
            finish();
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(title.getText())
                .setMessage(message)
                .setNegativeButton(R.string.media_close, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        finish();
                    }
                })
                .setPositiveButton(R.string.video_retry, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        openCurrent();
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface dialog) {
                        finish();
                    }
                });
        if (mime != null) {
            builder.setNeutralButton(R.string.open_with, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    openExternal();
                }
            });
        }
        error = builder.show();
    }

    private void openExternal() {
        if (mime == null) return;
        Uri uri = FileProviderCompat.uriFor(this, new File(files.get(index)));
        Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(view, getString(R.string.open_with)));
            finish();
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            toast(R.string.no_app_for_file);
            if (player == null) finish();
        }
    }

    @Override
    protected void onDestroy() {
        if (error != null) error.dismiss();
        if (video != null) stopVideo();
        super.onDestroy();
    }

    private void toast(int message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
