package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.List;

final class DiffDialog extends BaseAdapter {
    private final Activity host;
    private List<LineDiff.Row> rows;
    private boolean sideBySide;
    private int current = -1;

    private DiffDialog(Activity host) {
        this.host = host;
    }

    static void open(final Activity host, final File left, final File right) {
        final DiffDialog diff = new DiffDialog(host);
        Ops.runSafe(host, host.getString(R.string.compare_text), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                diff.rows = LineDiff.compare(left, right, progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                diff.show(left, right);
            }
        }, null);
    }

    private void show(File a, File b) {
        View view = host.getLayoutInflater().inflate(R.layout.dialog_diff, null);
        TextView names = view.findViewById(R.id.diff_names);
        names.setText("− " + a.getName() + "\n+ " + b.getName());
        final ListView list = view.findViewById(R.id.diff_rows);
        list.setAdapter(this);
        final Button mode = view.findViewById(R.id.diff_mode);
        Button next = view.findViewById(R.id.diff_jump);
        int changes = 0;
        for (LineDiff.Row row : rows) if (row.changed()) changes++;
        mode.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sideBySide = !sideBySide;
                mode.setText(sideBySide ? R.string.diff_unified : R.string.diff_side);
                notifyDataSetChanged();
            }
        });
        Button prev = view.findViewById(R.id.diff_prev);
        prev.setEnabled(changes != 0);
        next.setEnabled(changes != 0);
        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { jump(list, -1); }
        });
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { jump(list, 1); }
        });
        String title = changes == 0 ? host.getString(R.string.diff_same)
                : host.getString(R.string.diff_count, changes);
        AlertDialog dialog = new AlertDialog.Builder(host).setTitle(title).setView(view)
                .setPositiveButton(android.R.string.ok, null).show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    private void jump(ListView list, int direction) {
        if (current < 0 && direction < 0) current = 0;
        for (int i = 0; i < rows.size(); i++) {
            current = (current + direction + rows.size()) % rows.size();
            if (rows.get(current).changed()) {
                list.setSelection(current);
                return;
            }
        }
    }

    @Override public int getCount() { return rows.size(); }
    @Override public LineDiff.Row getItem(int index) { return rows.get(index); }
    @Override public long getItemId(int index) { return index; }

    private CharSequence render(String text, String other, int number, boolean change, boolean added) {
        if (text == null) return "";
        String label = (change ? (added ? "+ " : "− ") : "  ") + number + "  " + text;
        if (!change) return label;
        boolean dark = Prefs.darkTheme(host);
        int color = host.getColor(added
                ? (dark ? R.color.ed_value_dark : R.color.ed_value_light)
                : (dark ? R.color.ed_attr_dark : R.color.ed_attr_light));
        SpannableString marked = new SpannableString(label);
        marked.setSpan(new ForegroundColorSpan(color), 0, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int[] range = LineDiff.changedRange(text, other);
        if (range[0] < range[1]) {
            int base = label.length() - text.length();
            marked.setSpan(new android.text.style.BackgroundColorSpan(host.getColor(
                    dark ? R.color.ed_hit_dark : R.color.ed_hit_light)),
                    base + range[0], base + range[1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return marked;
    }

    @Override
    public View getView(int position, View recycled, ViewGroup parent) {
        View item = recycled == null
                ? host.getLayoutInflater().inflate(R.layout.item_diff, parent, false) : recycled;
        TextView left = item.findViewById(R.id.diff_left);
        TextView right = item.findViewById(R.id.diff_right);
        LineDiff.Row row = getItem(position);
        CharSequence a = render(row.left, row.right, row.leftNumber, row.changed(), false);
        CharSequence b = render(row.right, row.left, row.rightNumber, row.changed(), true);
        right.setVisibility(sideBySide ? View.VISIBLE : View.GONE);
        if (sideBySide) {
            left.setText(a);
            right.setText(b);
        } else if (row.left == null) {
            left.setText(b);
        } else if (row.right == null || !row.changed()) {
            left.setText(a);
        } else {
            left.setText(android.text.TextUtils.concat(a, "\n", b));
        }
        return item;
    }
}
