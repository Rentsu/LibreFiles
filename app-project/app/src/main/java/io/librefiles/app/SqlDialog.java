package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;

final class SqlDialog implements View.OnClickListener {
    private final Activity host;
    private final File source;
    private final AlertDialog dialog;
    private final LinearLayout tabs;
    private final LinearLayout header;
    private final LinearLayout rows;
    private final TextView status;
    private final int cellWidth;
    private SqlGrid grid;

    static void open(Activity host, File file) {
        new SqlDialog(host, file).load(null);
    }

    private SqlDialog(Activity host, File file) {
        this.host = host;
        source = file;
        View layout = host.getLayoutInflater().inflate(R.layout.dialog_sql, null);
        dialog = LocalPreview.dialog(host, file, layout);
        tabs = layout.findViewById(R.id.sql_tabs);
        header = layout.findViewById(R.id.sql_header);
        rows = layout.findViewById(R.id.sql_rows);
        status = layout.findViewById(R.id.sql_status);
        cellWidth = Icons.dp(host, 152);
        layout.findViewById(R.id.sql_query).setOnClickListener(this);
        layout.findViewById(R.id.sql_schema).setOnClickListener(this);
        layout.findViewById(R.id.sql_insert).setOnClickListener(this);
    }

    private void load(final SqlQuery query) {
        final SqlGrid[] loaded = new SqlGrid[1];
        Ops.runSafe(host, host.getString(R.string.opening), new Ops.SafeJob() {
            @Override public void run(SafeArchive.Progress progress) throws IOException {
                loaded[0] = SqlGrid.load(source, query, progress);
            }
        }, new Runnable() {
            @Override public void run() {
                if (host.isFinishing() || host.isDestroyed() || (grid != null && !dialog.isShowing())) return;
                grid = loaded[0];
                if (grid.tables.isEmpty()) {
                    Toast.makeText(host, R.string.preview_empty, Toast.LENGTH_SHORT).show();
                    return;
                }
                render();
                if (!dialog.isShowing()) LocalPreview.show(dialog);
            }
        }, null);
    }

    private void render() {
        tabs.removeAllViews();
        header.removeAllViews();
        rows.removeAllViews();
        for (final String name : grid.tables) {
            Button tab = new Button(host);
            tab.setAllCaps(false);
            tab.setText(name);
            tab.setMinHeight(Icons.dp(host, 48));
            tab.setSelected(name.equals(grid.query.table));
            tab.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { load(new SqlQuery(name)); }
            });
            tabs.addView(tab);
        }
        status.setText(grid.query.table + " · " + grid.rows.size() + " · " + host.getString(R.string.preview_rows));
        int count = Math.min(grid.columns.size(), 12);
        for (int i = 0; i < count; i++) {
            TextView title = cell(grid.columns.get(i));
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            header.addView(title);
        }
        for (final SqlGrid.Row row : grid.rows) {
            LinearLayout line = new LinearLayout(host);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < count; i++) {
                final int index = i;
                TextView item = cell(row.values.get(i));
                if (row.editable.get(i)) {
                    item.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { edit(row, index); }
                    });
                }
                line.addView(item);
            }
            rows.addView(line);
        }
    }

    private TextView cell(String value) {
        TextView cell = new TextView(host);
        cell.setText(value);
        cell.setSingleLine(true);
        cell.setEllipsize(android.text.TextUtils.TruncateAt.END);
        cell.setGravity(android.view.Gravity.CENTER_VERTICAL);
        int pad = Icons.dp(host, 8);
        cell.setPadding(pad, 0, pad, 0);
        cell.setLayoutParams(new LinearLayout.LayoutParams(cellWidth, Icons.dp(host, 48)));
        return cell;
    }

    @Override public void onClick(View v) {
        if (v.getId() == R.id.sql_query) {
            final EditText input = new EditText(host);
            input.setText("SELECT * FROM " + grid.query.table + " LIMIT 50");
            input.setSingleLine(true);
            input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            final AlertDialog prompt = new AlertDialog.Builder(host)
                    .setTitle(R.string.sql_query).setMessage(R.string.sql_hint).setView(input)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok, null).show();
            prompt.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    try {
                        SqlQuery query = SqlQuery.parse(input.getText().toString(), grid.tables);
                        prompt.dismiss();
                        load(query);
                    } catch (IOException invalid) {
                        input.setError(invalid.getMessage());
                    }
                }
            });
        } else if (v.getId() == R.id.sql_schema) {
            new AlertDialog.Builder(host).setTitle(grid.query.table).setMessage(grid.schema)
                    .setPositiveButton(android.R.string.ok, null).show();
        } else if (v.getId() == R.id.sql_insert) {
            if (!grid.writable) {
                Toast.makeText(host, R.string.sql_readonly, Toast.LENGTH_LONG).show();
                return;
            }
            new AlertDialog.Builder(host).setTitle(R.string.sql_insert)
                    .setItems(grid.columns.toArray(new String[0]), new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int index) {
                            if (grid.keys.contains(grid.columns.get(index))) {
                                Toast.makeText(host, R.string.sql_readonly, Toast.LENGTH_SHORT).show();
                            } else edit(null, index);
                        }
                    }).setNegativeButton(android.R.string.cancel, null).show();
        }
    }

    private void edit(final SqlGrid.Row row, final int column) {
        final EditText value = new EditText(host);
        value.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(512)});
        if (row != null) value.setText(row.input.get(column));
        new AlertDialog.Builder(host).setTitle(grid.columns.get(column))
                .setMessage(host.getString(R.string.sql_copy, source.getName())).setView(value)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.sql_save, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        save(row, column, value.getText().toString());
                    }
                }).show();
    }

    private void save(final SqlGrid.Row row, final int column, final String value) {
        final SqlGrid snapshot = grid;
        final File[] copy = new File[1];
        Ops.runSafe(host, host.getString(R.string.saving), new Ops.SafeJob() {
            @Override public void run(SafeArchive.Progress progress) throws IOException {
                copy[0] = snapshot.saveCopy(host.getCacheDir(), row, column, value, progress);
            }
        }, new Runnable() {
            @Override public void run() {
                dialog.dismiss();
                if (host instanceof MainActivity) ((MainActivity) host).refreshPanes();
                Toast.makeText(host, copy[0].getName(), Toast.LENGTH_LONG).show();
                open(host, copy[0]);
            }
        }, null);
    }
}
