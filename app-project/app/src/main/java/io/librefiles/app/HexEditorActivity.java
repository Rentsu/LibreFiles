package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.widget.AdapterView;
import android.widget.CompoundButton;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;

import io.librefiles.app.engine.NativeEngine;

/** Paged hex viewer with explicit, guarded replacement for raw files only. */
public class HexEditorActivity extends Activity {
    private String path;
    private HexPage page;
    private long selected;
    private int cursorColor;
    private TextView status;
    private View previous;
    private View next;
    private ListView list;
    private RowAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        path = getIntent().getStringExtra("path");
        if (!PaneTransfer.isLocal(path)) {
            finish();
            return;
        }
        status = ViewerChrome.attach(this, getLayoutInflater().inflate(R.layout.hex_page, null));
        setTitle(new java.io.File(path).getName());
        list = findViewById(R.id.hex_rows);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        TypedValue accent = new TypedValue();
        cursorColor = getTheme().resolveAttribute(android.R.attr.colorAccent, accent, true)
                ? accent.data : 0xff00796b;
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View row, int position, long id) {
                Object tag = row.getTag();
                int index = tag instanceof Integer ? (Integer) tag : 0;
                selected = id + Math.max(0, index);
                updateStatus();
                adapter.notifyDataSetChanged();
            }
        });
        previous = findViewById(R.id.hex_previous);
        next = findViewById(R.id.hex_next);
        previous.setEnabled(false);
        next.setEnabled(false);
        previous.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                load(page.start - HexPage.WINDOW);
            }
        });
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                load(page.start + HexPage.WINDOW);
            }
        });
        load(0);
    }

    private void load(final long offset) {
        final HexPage[] result = new HexPage[1];
        Ops.runSafe(this, getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                result[0] = HexPage.read(new java.io.File(path), offset);
                progress.check();
            }
        }, new Runnable() {
            @Override
            public void run() {
                page = result[0];
                selected = offset;
                updateStatus();
                previous.setEnabled(page.start > 0);
                next.setEnabled(page.start + page.data.length < page.size);
                adapter.notifyDataSetChanged();
                list.setSelection((int) ((offset - page.start) / HexPage.ROW));
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (page == null) finish();
            }
        });
    }

    private void updateStatus() {
        String type = getIntent().getStringExtra("format");
        boolean editable = "BIN".equals(type) && BinaryEdit.eligible(new java.io.File(path));
        status.setText((type == null ? "" : type + " · ") + getString(R.string.safe_hex_viewer)
                + " · " + getString(editable ? R.string.safe_editable : R.string.safe_read_only) + "\n"
                + Ops.human(page.size) + " · 0x" + Long.toHexString(selected).toUpperCase(java.util.Locale.ROOT));
    }

    private void searchDialog() {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_hex_search, null);
        final EditText hex = v.findViewById(R.id.hex_search_input);
        final android.widget.RadioGroup mode = v.findViewById(R.id.hex_search_mode);
        new AlertDialog.Builder(this)
                .setTitle(R.string.search_bytes)
                .setView(v)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        final byte[] pattern;
                        if (mode.getCheckedRadioButtonId() == R.id.hex_search_ascii) {
                            pattern = hex.getText().toString().getBytes(StandardCharsets.UTF_8);
                        } else {
                            try {
                                pattern = parseHex(hex.getText().toString());
                            } catch (Exception e) {
                                Toast.makeText(HexEditorActivity.this, R.string.bad_hex, Toast.LENGTH_SHORT).show();
                                return;
                            }
                        }
                        if (pattern.length == 0) {
                            return;
                        }
                        Ops.run(HexEditorActivity.this, getString(R.string.searching), new Ops.Job() {
                            @Override
                            public void run(long token) throws Exception {
                                byte[] res = NativeEngine.hexSearch(path, pattern, 100, token);
                                if (res == null) {
                                    throw new Exception("search failed");
                                }
                                java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(res);
                                final StringBuilder sb = new StringBuilder();
                                while (buf.remaining() >= 8) {
                                    sb.append(buf.getLong()).append('\n');
                                }
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        showHits(sb.toString());
                                    }
                                });
                            }
                        }, null);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showHits(String offsets) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.search_results)
                .setMessage(offsets.isEmpty() ? getString(R.string.not_found) : offsets)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    static byte[] parseHex(String text) {
        return BinaryEdit.parse(text, false);
    }

    // ---------------- row rendering ----------------

    private void highlight(SpannableString text, int from, int length) {
        int color = android.graphics.Color.luminance(cursorColor) > 0.18f
                ? android.graphics.Color.BLACK : android.graphics.Color.WHITE;
        text.setSpan(new BackgroundColorSpan(cursorColor), from, from + length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new ForegroundColorSpan(color), from, from + length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private class RowAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return page == null ? 0 : page.rows();
        }

        @Override
        public Object getItem(int position) {
            return page.row(position);
        }

        @Override
        public long getItemId(int position) {
            return page.start + (long) position * HexPage.ROW;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView row = (TextView) convertView;
            if (row == null) {
                row = new TextView(HexEditorActivity.this);
                row.setTypeface(Typeface.MONOSPACE);
                row.setTextSize(13);
                row.setSingleLine(true);
                row.setTextDirection(View.TEXT_DIRECTION_LTR);
                row.setMinHeight(Icons.dp(HexEditorActivity.this, 40));
                row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                row.setOnTouchListener(new View.OnTouchListener() {
                    @Override public boolean onTouch(View view, MotionEvent event) {
                        if (event.getActionMasked() != MotionEvent.ACTION_UP) return false;
                        TextView target = (TextView) view;
                        int pos = list.getPositionForView(target);
                        if (pos >= 0 && page != null) {
                            float x = event.getX() - target.getTotalPaddingLeft();
                            int column = (int) (x / target.getPaint().measureText("0"));
                            target.setTag(page.byteAt(pos, column));
                        }
                        return false;
                    }
                });
                row.setPadding(Icons.dp(HexEditorActivity.this, 8), Icons.dp(HexEditorActivity.this, 3),
                        Icons.dp(HexEditorActivity.this, 8), Icons.dp(HexEditorActivity.this, 3));
            }
            row.setTag(null);
            String bytes = page.row(position);
            long index = selected - getItemId(position);
            if (index >= 0 && index < HexPage.ROW && selected < page.size) {
                SpannableString marked = new SpannableString(bytes);
                highlight(marked, page.hexStart(position) + (int) index * 3, 2);
                highlight(marked, page.asciiStart(position) + (int) index, 1);
                row.setText(marked);
            } else {
                row.setText(bytes);
            }
            return row;
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_hex, menu);
        menu.findItem(R.id.hex_edit).setVisible("BIN".equals(getIntent().getStringExtra("format"))
                && BinaryEdit.eligible(new java.io.File(path)));
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == android.R.id.home) {
            finish();
            return true;
        }
        if (id == R.id.hex_edit) {
            editBytes();
            return true;
        }
        if (id == R.id.hex_search) {
            searchDialog();
            return true;
        } else if (id == R.id.hex_goto) {
            gotoOffset();
            return true;
        } else if (id == R.id.hex_refresh) {
            load(0);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void bindKeypad(View panel, final EditText value, android.widget.CheckBox text) {
        final ViewGroup keys = panel.findViewById(R.id.byte_keys);
        value.setShowSoftInputOnFocus(false);
        text.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton button, boolean keyboard) {
                keys.setVisibility(keyboard ? View.GONE : View.VISIBLE);
                value.setShowSoftInputOnFocus(keyboard);
                value.requestFocus();
                android.view.inputmethod.InputMethodManager ime = (android.view.inputmethod.InputMethodManager)
                        getSystemService(INPUT_METHOD_SERVICE);
                if (ime != null) {
                    if (keyboard) ime.showSoftInput(value, 0);
                    else ime.hideSoftInputFromWindow(value.getWindowToken(), 0);
                }
            }
        });
        for (int i = 0; i < keys.getChildCount(); i++) {
            final int digit = i;
            keys.getChildAt(i).setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    int from = Math.max(0, Math.min(value.getSelectionStart(), value.getSelectionEnd()));
                    int to = Math.max(0, Math.max(value.getSelectionStart(), value.getSelectionEnd()));
                    if (digit == 17) {
                        if (from == to && from > 0) from = Character.offsetByCodePoints(value.getText(), from, -1);
                        value.getText().delete(from, to);
                    } else {
                        value.getText().replace(from, to, digit == 16 ? " " : "0123456789ABCDEF".substring(digit, digit + 1));
                    }
                }
            });
        }
    }

    private void editBytes() {
        if (page == null) return;
        View view = getLayoutInflater().inflate(R.layout.dialog_binary_edit, null);
        final EditText offset = view.findViewById(R.id.byte_offset);
        final EditText value = view.findViewById(R.id.byte_value);
        final android.widget.CheckBox text = view.findViewById(R.id.byte_text);
        offset.setText(String.valueOf(selected));
        bindKeypad(view, value, text);
        new AlertDialog.Builder(this)
                .setTitle(R.string.hex_edit)
                .setView(view)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        try {
                            long start = HexPage.parseOffset(offset.getText().toString());
                            byte[] bytes = BinaryEdit.parse(value.getText().toString(), text.isChecked());
                            previewEdit(start, bytes);
                        } catch (IllegalArgumentException invalid) {
                            Toast.makeText(HexEditorActivity.this, R.string.bad_hex, Toast.LENGTH_SHORT).show();
                        }
                    }
                }).show();
    }

    private void previewEdit(final long offset, final byte[] bytes) {
        final BinaryEdit[] result = new BinaryEdit[1];
        Ops.runSafe(this, getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                result[0] = BinaryEdit.prepare(new java.io.File(path), offset, bytes);
            }
        }, new Runnable() {
            @Override
            public void run() {
                final BinaryEdit edit = result[0];
                new AlertDialog.Builder(HexEditorActivity.this)
                        .setTitle(R.string.hex_edit)
                        .setMessage(getString(R.string.hex_edit_confirm, edit.offset,
                                BinaryEdit.hex(edit.before), BinaryEdit.hex(edit.after)))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.save, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                saveEdit(edit);
                            }
                        }).show();
            }
        }, null);
    }

    private void saveEdit(final BinaryEdit edit) {
        final SafeWrite.Commit[] result = new SafeWrite.Commit[1];
        Ops.runSafe(this, getString(R.string.saving), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                result[0] = edit.save(progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                Toast.makeText(HexEditorActivity.this,
                        getString(R.string.safe_created, result[0].backup.getName()), Toast.LENGTH_LONG).show();
                load(edit.offset);
            }
        }, null);
    }

    private void gotoOffset() {
        final EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint(R.string.hex_offset_hint);
        new AlertDialog.Builder(this)
                .setTitle(R.string.goto_offset)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        try {
                            long off = HexPage.parseOffset(input.getText().toString());
                            load(off);
                        } catch (NumberFormatException e) {
                            Toast.makeText(HexEditorActivity.this, R.string.bad_offset, Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
