package io.librefiles.app;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

final class TasksDialog extends BaseAdapter implements Runnable {
    private final MainActivity host;
    private final AlertDialog dialog;
    private final View body;
    private final List<CopyQueue.Job> rows = new ArrayList<>();
    private boolean completed;

    private TasksDialog(MainActivity host) {
        this.host = host;
        body = host.getLayoutInflater().inflate(R.layout.dialog_tasks, null);
        dialog = new AlertDialog.Builder(host).setTitle(R.string.queue_tasks)
                .setView(body).setPositiveButton(android.R.string.ok, null).create();
        ListView list = body.findViewById(R.id.tasks_list);
        list.setAdapter(this);
        View.OnClickListener select = new View.OnClickListener() {
            @Override public void onClick(View view) {
                completed = view.getId() == R.id.tasks_done;
                body.removeCallbacks(TasksDialog.this);
                run();
                list.setSelection(0);
            }
        };
        body.findViewById(R.id.tasks_active).setOnClickListener(select);
        body.findViewById(R.id.tasks_done).setOnClickListener(select);
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override public void onDismiss(DialogInterface d) {
                body.removeCallbacks(TasksDialog.this);
                if (!host.isFinishing() && !host.isDestroyed()) host.refreshPanes();
            }
        });
    }

    static void show(MainActivity host) {
        TasksDialog screen = new TasksDialog(host);
        LocalPreview.show(screen.dialog);
        screen.run();
    }

    @Override public void run() {
        if (!dialog.isShowing()) return;
        rows.clear();
        List<CopyQueue.Job> all = CopyQueue.INSTANCE.snapshot();
        for (int i = all.size() - 1; i >= 0; i--) {
            if (completed == all.get(i).finished()) rows.add(all.get(i));
        }
        body.findViewById(R.id.tasks_empty).setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        body.findViewById(R.id.tasks_active).setEnabled(completed);
        body.findViewById(R.id.tasks_done).setEnabled(!completed);
        notifyDataSetChanged();
        body.postDelayed(this, 500);
    }

    @Override public int getCount() { return rows.size(); }
    @Override public CopyQueue.Job getItem(int index) { return rows.get(index); }
    @Override public long getItemId(int index) { return index; }

    private int label(CopyQueue.State state) {
        switch (state) {
            case COPYING: return R.string.queue_copying;
            case PAUSED: return R.string.queue_paused;
            case VERIFYING: return R.string.queue_verifying;
            case DONE: return R.string.queue_complete;
            case CANCELLED: return R.string.queue_cancelled;
            case FAILED: return R.string.queue_failed;
            default: return R.string.queue_waiting;
        }
    }

    @Override
    public View getView(int index, View recycled, ViewGroup parent) {
        View row = recycled == null ? host.getLayoutInflater().inflate(R.layout.item_task, parent, false)
                : recycled;
        final CopyQueue.Job job = getItem(index);
        TextView path = row.findViewById(R.id.task_path);
        TextView status = row.findViewById(R.id.task_status);
        ProgressBar bar = row.findViewById(R.id.task_progress);
        Button pause = row.findViewById(R.id.task_pause);
        path.setText(host.getString(R.string.queue_path, job.source.getPath(), job.target.getPath()));
        long transferred = job.transferred;
        long rate = job.speed;
        String details = host.getString(label(job.state)) + " · "
                + host.getString(R.string.queue_progress, Ops.human(transferred), Ops.human(job.total));
        if (rate > 0 && job.state == CopyQueue.State.COPYING) {
            details += "\n" + host.getString(R.string.queue_eta, Ops.human(rate),
                    Math.max(0, Math.round((job.total - transferred) / (double) rate)));
        }
        if (job.error != null) details += "\n" + job.error;
        status.setText(details);
        bar.setProgress(job.total == 0 ? (job.state == CopyQueue.State.DONE ? 100 : 0)
                : (int) (transferred * 100.0 / job.total));
        row.findViewById(R.id.task_actions).setVisibility(job.finished() ? View.GONE : View.VISIBLE);
        pause.setEnabled(job.state != CopyQueue.State.VERIFYING);
        pause.setText(job.state == CopyQueue.State.PAUSED ? R.string.queue_resume : R.string.queue_pause);
        pause.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { job.pause(); }
        });
        row.findViewById(R.id.task_cancel).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { job.cancel(); }
        });
        return row;
    }
}
