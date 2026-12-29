package io.librefiles.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Local file copies only. Jobs never retain an Activity or silently overwrite a destination. */
final class CopyQueue {
    static final CopyQueue INSTANCE = new CopyQueue();
    enum State { QUEUED, COPYING, PAUSED, VERIFYING, DONE, FAILED, CANCELLED }

    static final class Job implements Runnable {
        final File source;
        final File target;
        final long total;
        final long modified;
        volatile long transferred;
        volatile long speed;
        volatile String error;
        volatile State state = State.QUEUED;
        private boolean cancelled;
        private boolean paused;
        private boolean started;

        Job(File source, File target) {
            this.source = source;
            this.target = target;
            total = source.length();
            modified = source.lastModified();
        }

        boolean finished() {
            return state == State.DONE || state == State.CANCELLED || state == State.FAILED;
        }

        synchronized void pause() {
            if (finished() || state == State.VERIFYING || cancelled) return;
            paused = !paused;
            state = paused ? State.PAUSED : started ? State.COPYING : State.QUEUED;
            if (paused) speed = 0;
            notifyAll();
        }

        synchronized void cancel() {
            if (finished()) return;
            cancelled = true;
            paused = false;
            if (!started) state = State.CANCELLED;
            notifyAll();
        }

        private synchronized void check() throws IOException {
            while (paused && !cancelled) {
                try {
                    wait();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException();
                }
            }
            if (cancelled) throw new InterruptedIOException();
        }

        private void checkSource() throws IOException {
            FileSafety.checked(source);
            if (!source.isFile() || source.length() != total || source.lastModified() != modified) {
                throw new IOException("Source file changed.");
            }
        }

        private synchronized void commit(File temp) throws IOException {
            check();
            checkSource();
            FileSafety.forWrite(target);
            Files.move(temp.toPath(), target.toPath());
            state = State.DONE;
        }

        @Override
        public void run() {
            File temp = null;
            try {
                synchronized (this) {
                    if (started || finished()) return;
                    started = true;
                    check();
                    state = State.COPYING;
                }
                checkSource();
                FileSafety.forWrite(target);
                if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Destination exists.");
                }
                temp = File.createTempFile(".lf-copy-", ".tmp", target.getParentFile());
                MessageDigest sourceHash = MessageDigest.getInstance("SHA-256");
                MessageDigest copyHash = MessageDigest.getInstance("SHA-256");
                byte[] buffer = new byte[64 * 1024];
                long tick = System.nanoTime();
                long previous = 0;
                try (InputStream in = Files.newInputStream(source.toPath(), LinkOption.NOFOLLOW_LINKS);
                     FileOutputStream out = new FileOutputStream(temp)) {
                    int count;
                    while ((count = in.read(buffer)) >= 0) {
                        check();
                        if (transferred + count > total) throw new IOException("Source grew during copying.");
                        out.write(buffer, 0, count);
                        sourceHash.update(buffer, 0, count);
                        transferred += count;
                        long now = System.nanoTime();
                        long delta = now - tick;
                        if (delta >= 250000000L) {
                            speed = (long) ((transferred - previous) * 1e9 / delta);
                            tick = now;
                            previous = transferred;
                        }
                    }
                    out.getFD().sync();
                }
                synchronized (this) {
                    check();
                    state = State.VERIFYING;
                    speed = 0;
                }
                try (InputStream in = Files.newInputStream(temp.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    int count;
                    while ((count = in.read(buffer)) >= 0) {
                        check();
                        copyHash.update(buffer, 0, count);
                    }
                }
                if (transferred != total || !MessageDigest.isEqual(sourceHash.digest(), copyHash.digest())) {
                    throw new IOException("Verification failed.");
                }
                commit(temp);
            } catch (InterruptedIOException ex) {
                state = State.CANCELLED;
            } catch (Exception ex) {
                error = ex.getMessage();
                state = State.FAILED;
            } finally {
                if (temp != null && temp.exists()) temp.delete();
                speed = 0;
            }
        }
    }

    private final List<Job> jobs = new ArrayList<>();
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS,
            new LinkedBlockingQueue<Runnable>(32));

    private CopyQueue() {
        executor.allowCoreThreadTimeOut(true);
    }

    synchronized List<Job> snapshot() {
        return new ArrayList<>(jobs);
    }

    synchronized int active() {
        int count = 0;
        for (Job job : jobs) if (!job.finished()) count++;
        return count;
    }

    synchronized void add(List<String> paths, String directory) throws IOException {
        for (Job job : jobs) if (job.state == State.CANCELLED) executor.remove(job);
        if (paths.size() + active() > 32 || PaneTransfer.validate(paths, directory) != PaneTransfer.Status.READY) {
            throw new IOException("Select up to 32 local files and a different writable folder.");
        }
        List<Job> pending = new ArrayList<>();
        Set<File> targets = new HashSet<>();
        for (Job job : jobs) if (!job.finished()) targets.add(job.target);
        for (String path : paths) {
            File src = FileSafety.checked(new File(path));
            File target = new File(directory, src.getName());
            FileSafety.forWrite(target);
            if (!src.isFile() || FileSafety.sidecar(src.getName()) || !targets.add(target)
                    || Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Invalid or duplicate destination: " + src.getName());
            }
            pending.add(new Job(src, target));
        }
        while (jobs.size() >= 64) {
            for (int i = 0; i < jobs.size(); i++) {
                if (jobs.get(i).finished()) {
                    jobs.remove(i);
                    break;
                }
            }
        }
        for (Job job : pending) {
            jobs.add(job);
            executor.execute(job);
        }
    }
}
