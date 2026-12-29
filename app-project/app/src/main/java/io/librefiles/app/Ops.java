package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import io.librefiles.app.engine.NativeEngine;

/**
 * Central operation runner: every long engine call goes through here so the
 * UI gets one consistent progress dialog, a working cancel button, and one
 * conflict-resolution dialog (with apply-to-all).
 */
public final class Ops {

    /** Long-running job with a cancel token; runs on a background thread. */
    public interface Job {
        void run(long cancelToken) throws Exception;
    }

    interface SafeJob {
        void run(SafeArchive.Progress progress) throws Exception;
    }

    /** Java jobs share the same UI, but cancellation is checked in their own stream loops. */
    static void runSafe(final Activity activity, String title, final SafeJob job,
            Runnable complete, Runnable incomplete) {
        runInternal(activity, title, null, job, complete, incomplete);
    }

    /** Format bytes for progress rows. */
    public static String human(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double v = bytes;
        String[] u = {"KB", "MB", "GB", "TB"};
        int i = -1;
        while (v >= 1024 && i < u.length - 1) {
            v /= 1024;
            i++;
        }
        return String.format(java.util.Locale.US, "%.1f %s", v, u[i]);
    }

    /** Run a job with progress UI; toasts the result. */
    public static void run(final Activity activity, final String title, final Job job,
            final Runnable onComplete) {
        run(activity, title, job, onComplete, null);
    }

    public static void run(final Activity activity, final String title, final Job job,
            final Runnable onComplete, final Runnable onIncomplete) {
        runInternal(activity, title, job, null, onComplete, onIncomplete);
    }

    private static void runInternal(final Activity activity, String title, final Job job,
            final SafeJob safeJob, final Runnable onComplete, final Runnable onIncomplete) {
        final View view = LayoutInflater.from(activity).inflate(R.layout.dialog_progress, null);
        final TextView titleView = view.findViewById(R.id.progress_title);
        final TextView detail = view.findViewById(R.id.progress_detail);
        final ProgressBar bar = view.findViewById(R.id.progress_bar);
        final TextView percent = view.findViewById(R.id.progress_percent);
        titleView.setText(title);
        bar.setIndeterminate(true);

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setView(view)
                .setCancelable(false)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        final long token = job == null ? -1 : NativeEngine.createCancelToken();
        final java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
        final SafeArchive.Progress progress = new SafeArchive.Progress() {
            @Override
            public void check() throws java.io.IOException {
                if (stop.get()) throw new java.io.InterruptedIOException();
            }

            @Override
            public void update(final long bytes, final String item) {
                detail.post(new Runnable() {
                    @Override
                    public void run() {
                        detail.setText(human(bytes) + " · " + item);
                    }
                });
            }
        };

        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (job == null) stop.set(true);
                else NativeEngine.cancelToken(token);
                v.setEnabled(false);
                detail.setText(R.string.cancelling);
            }
        });

        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                String error = null;
                boolean cancelled = false;
                try {
                    if (job != null) job.run(token);
                    else safeJob.run(progress);
                } catch (CancelException | java.io.InterruptedIOException e) {
                    cancelled = true;
                } catch (Throwable t) {
                    if (t instanceof java.nio.charset.CharacterCodingException) {
                        error = activity.getString(R.string.safe_invalid_encoding);
                    } else if (t instanceof java.io.FileNotFoundException) {
                        error = activity.getString(R.string.safe_unavailable);
                    } else if (t instanceof java.io.EOFException) {
                        error = activity.getString(R.string.safe_truncated);
                    } else if (t instanceof java.nio.file.AccessDeniedException || t instanceof SecurityException) {
                        error = activity.getString(R.string.safe_access);
                    } else if (t.getMessage() != null && t.getMessage().contains("ENOSPC")) {
                        error = activity.getString(R.string.safe_full);
                    } else error = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                } finally {
                    if (job != null) NativeEngine.destroyToken(token);
                }
                final String err = error;
                final boolean wasCancelled = cancelled;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            dialog.dismiss();
                        } catch (Exception ignored) {
                        }
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        if ((wasCancelled || err != null) && onIncomplete != null) {
                            onIncomplete.run();
                        }
                        if (wasCancelled) {
                            Toast.makeText(activity, R.string.cancelled, Toast.LENGTH_SHORT).show();
                        } else if (err != null) {
                            new AlertDialog.Builder(activity)
                                    .setTitle(R.string.operation_failed)
                                    .setMessage(err)
                                    .setPositiveButton(android.R.string.ok, null)
                                    .show();
                        } else if (onComplete != null) {
                            onComplete.run();
                        }
                    }
                });
            }
        }, "lf-op").start();
    }

    /** Thrown by progress sinks inside jobs to unwind on cancel. */
    public static class CancelException extends Exception {
    }

    /** ProgressListener that feeds the shared dialog widgets. */
    public static NativeEngine.ProgressListener dialogProgress(final TextView detail,
            final ProgressBar bar, final TextView percent) {
        return new NativeEngine.ProgressListener() {
            @Override
            public void onProgress(final long filesDone, final long filesTotal,
                    final long bytesDone, final long bytesTotal, final String item) {
                if (detail == null) {
                    return;
                }
                detail.post(new Runnable() {
                    @Override
                    public void run() {
                        StringBuilder sb = new StringBuilder();
                        if (filesTotal > 0) {
                            sb.append(filesDone).append('/').append(filesTotal).append(" · ");
                        }
                        if (bytesTotal > 0) {
                            sb.append(human(bytesDone)).append('/').append(human(bytesTotal));
                        }
                        if (sb.length() == 0) {
                            sb.append(human(bytesDone));
                        }
                        detail.setText(sb.toString());
                        if (bytesTotal > 0) {
                            bar.setIndeterminate(false);
                            bar.setMax(1000);
                            bar.setProgress((int) Math.min(1000, bytesDone * 1000 / bytesTotal));
                            percent.setText((bytesDone * 100 / bytesTotal) + "%");
                        } else {
                            bar.setIndeterminate(true);
                            percent.setText("");
                        }
                    }
                });
            }
        };
    }

    /**
     * ConflictListener showing the skip/replace/keep-both dialog on the UI
     * thread; the worker thread blocks until the user answers.
     */
    public static NativeEngine.ConflictListener conflictResolver(final Activity activity,
            final boolean archiveMode) {
        return new NativeEngine.ConflictListener() {
            private boolean replaceAll = false;
            private boolean skipAll = false;
            private boolean keepBothAll = false;

            @Override
            public int onConflict(final String src, final String dst) {
                if (replaceAll) {
                    return NativeEngine.CONFLICT_REPLACE;
                }
                if (skipAll) {
                    return NativeEngine.CONFLICT_SKIP;
                }
                if (keepBothAll) {
                    return NativeEngine.CONFLICT_KEEP_BOTH;
                }
                final int[] answer = new int[]{NativeEngine.CONFLICT_CANCEL};
                final boolean[] applyToAll = new boolean[]{false};
                final java.util.concurrent.CountDownLatch latch =
                        new java.util.concurrent.CountDownLatch(1);
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        AlertDialog.Builder b = new AlertDialog.Builder(activity)
                                .setTitle(R.string.file_exists)
                                .setMessage(dst);
                        b.setMultiChoiceItems(
                                new CharSequence[]{activity.getString(R.string.apply_to_all)},
                                new boolean[]{false},
                                new android.content.DialogInterface.OnMultiChoiceClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface d, int which, boolean checked) {
                                        applyToAll[0] = checked;
                                    }
                                });
                        b.setPositiveButton(R.string.replace, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                commit(NativeEngine.CONFLICT_REPLACE);
                            }
                        });
                        b.setNegativeButton(R.string.skip, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                commit(NativeEngine.CONFLICT_SKIP);
                            }
                        });
                        b.setNeutralButton(R.string.keep_both, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface dialog, int which) {
                                commit(NativeEngine.CONFLICT_KEEP_BOTH);
                            }
                        });
                        final AlertDialog dlg = b.create();
                        dlg.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                            @Override
                            public void onDismiss(android.content.DialogInterface d) {
                                latch.countDown();
                            }
                        });
                        dlg.show();
                    }

                    private void commit(int decision) {
                        if (applyToAll[0]) {
                            if (decision == NativeEngine.CONFLICT_REPLACE) {
                                replaceAll = true;
                            } else if (decision == NativeEngine.CONFLICT_SKIP) {
                                skipAll = true;
                            } else {
                                keepBothAll = true;
                            }
                        }
                        answer[0] = decision;
                    }
                });
                try {
                    latch.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return answer[0];
            }
        };
    }

    /** PasswordListener with a simple dialog. */
    public static NativeEngine.PasswordListener passwordProvider(final Activity activity) {
        return new NativeEngine.PasswordListener() {
            private String cached = null;

            @Override
            public String onPassword(String archive) {
                final String[] answer = new String[1];
                final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                final android.widget.EditText input = new android.widget.EditText(activity);
                if (cached != null) {
                    input.setText(cached);
                }
                input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
                activity.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        new AlertDialog.Builder(activity)
                                .setTitle(R.string.password_required)
                                .setMessage(archive)
                                .setView(input)
                                .setPositiveButton(android.R.string.ok, null)
                                .setNegativeButton(android.R.string.cancel, null)
                                .setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                                    @Override
                                    public void onDismiss(android.content.DialogInterface d) {
                                        latch.countDown();
                                    }
                                })
                                .show();
                    }
                });
                try {
                    latch.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                cached = answer[0];
                return answer[0];
            }
        };
    }

    private Ops() {
    }
}
