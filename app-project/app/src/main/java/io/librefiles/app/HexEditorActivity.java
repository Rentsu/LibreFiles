package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import io.librefiles.app.engine.NativeEngine;

/**
 * Hex editor: 16-byte rows (offset | hex | ascii), paged reads via the engine,
 * overwrite-only byte editing with one-time .hexbak backup, hex/ascii search,
 * go-to offset. Page cache keeps memory bounded for huge files.
 */
public class HexEditorActivity extends Activity {

    private static final int PAGE_BYTES = 64 * 1024;
    private static final int ROW = 16;

    private String path;
    private long size;
    private final Map<Long, byte[]> cache = new LinkedHashMap<Long, byte[]>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, byte[]> eldest) {
            return size() > 16; // ~1 MiB window
        }
    };
    private ListView list;
    private long cursorOffset = -1;
    private boolean dirty;
    private RowAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        path = getIntent().getStringExtra("path");
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        list = new ListView(this);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                cursorOffset = (long) position * ROW;
                adapter.notifyDataSetChanged();
            }
        });
        list.setOnItemLongClickListener(new android.widget.AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(android.widget.AdapterView<?> parent, View view,
                    int position, long id) {
                cursorOffset = (long) position * ROW;
                editByteDialog();
                return true;
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        try {
            size = new java.io.File(path).length();
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        setTitle(new java.io.File(path).getName());
    }

    private byte[] page(long offset) {
        byte[] hit = cache.get(offset);
        if (hit != null) {
            return hit;
        }
        byte[] data = NativeEngine.readHexPage(path, offset, PAGE_BYTES, -1L);
        if (data != null && data.length > 0) {
            cache.put(offset, data);
        }
        return data == null ? new byte[0] : data;
    }

    private byte byteAt(long offset) {
        if (offset < 0 || offset >= size) {
            return 0;
        }
        long pageStart = offset / PAGE_BYTES * PAGE_BYTES;
        byte[] p = page(pageStart);
        int idx = (int) (offset - pageStart);
        return idx < p.length ? p[idx] : 0;
    }

    private void editByteDialog() {
        if (cursorOffset < 0 || cursorOffset >= size) {
            return;
        }
        final EditText input = new EditText(this);
        input.setTypeface(Typeface.MONOSPACE);
        input.setText(String.format(java.util.Locale.US, "%02X", byteAt(cursorOffset)));
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.edit_byte_at, cursorOffset))
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        try {
                            final byte[] data = new byte[1];
                            data[0] = (byte) Integer.parseInt(input.getText().toString().trim(), 16);
                            Ops.run(HexEditorActivity.this, getString(R.string.saving), new Ops.Job() {
                                @Override
                                public void run(long token) throws Exception {
                                    long r = NativeEngine.writeHexBytes(path, cursorOffset, data,
                                            true, token);
                                    if (r < 0) {
                                        throw new Exception("write failed (overwrite only)");
                                    }
                                }
                            }, new Runnable() {
                                @Override
                                public void run() {
                                    cache.clear();
                                    dirty = true;
                                    adapter.notifyDataSetChanged();
                                }
                            });
                        } catch (NumberFormatException e) {
                            Toast.makeText(HexEditorActivity.this, R.string.bad_hex, Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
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
        String cleaned = text.replaceAll("\\s", "");
        if (cleaned.length() % 2 != 0) {
            throw new IllegalArgumentException("odd hex length");
        }
        byte[] out = new byte[cleaned.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(cleaned.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    // ---------------- row rendering ----------------

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private static String hex(byte b) {
        return String.valueOf(HEX[(b >> 4) & 0xF]) + HEX[b & 0xF];
    }

    private class RowAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return (int) ((size + ROW - 1) / ROW);
        }

        @Override
        public Object getItem(int position) {
            return null;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView row;
            if (convertView == null) {
                row = new TextView(HexEditorActivity.this);
                row.setTypeface(Typeface.MONOSPACE);
                row.setTextSize(12);
                row.setPadding(Icons.dp(HexEditorActivity.this, 8), Icons.dp(HexEditorActivity.this, 2),
                        Icons.dp(HexEditorActivity.this, 8), Icons.dp(HexEditorActivity.this, 2));
            } else {
                row = (TextView) convertView;
            }
            long offset = (long) position * ROW;
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("%08X  ", offset));
            StringBuilder ascii = new StringBuilder();
            for (int i = 0; i < ROW; i++) {
                long o = offset + i;
                if (o >= size) {
                    sb.append("   ");
                    ascii.append(' ');
                    continue;
                }
                byte b = byteAt(o);
                sb.append(hex(b)).append(' ');
                ascii.append(b >= 0x20 && b < 0x7F ? (char) b : '.');
            }
            sb.append(' ').append(ascii);
            if (cursorOffset >= offset && cursorOffset < offset + ROW) {
                row.setTextColor(0xFFFFB74D);
            } else {
                row.setTextColor(dirty ? 0xFFE0CDA0 : 0xFFCFD8DC);
            }
            row.setText(sb.toString());
            return row;
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_hex, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.hex_search) {
            searchDialog();
            return true;
        } else if (id == R.id.hex_goto) {
            gotoOffset();
            return true;
        } else if (id == R.id.hex_refresh) {
            cache.clear();
            adapter.notifyDataSetChanged();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void gotoOffset() {
        final EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(this)
                .setTitle(R.string.goto_offset)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        try {
                            long off = Long.parseLong(input.getText().toString().trim());
                            if (off < size) {
                                cursorOffset = off;
                                list.setSelection((int) (off / ROW));
                                adapter.notifyDataSetChanged();
                            }
                        } catch (Exception ignored) {
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }
}
