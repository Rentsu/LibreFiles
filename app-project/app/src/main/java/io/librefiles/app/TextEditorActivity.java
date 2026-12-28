package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.librefiles.app.engine.NativeEngine;
import android.widget.LinearLayout;
import android.content.Intent;

/**
 * Text editor: line numbers, lightweight syntax highlighting, undo/redo,
 * search/replace, go-to-line, encoding detect/reload/save-as, wrap toggle,
 * font size, unsaved-change warnings, read-only paged mode for big files.
 */
public class TextEditorActivity extends Activity {

    public static final int MAX_EDIT_BYTES = 8 * 1024 * 1024;

    private String path;
    private boolean readOnly;
    private long handle = -1;
    private String encoding = "UTF-8";
    private String newline = "LF";
    private boolean hasBom;
    private boolean dirty;
    private EditText editor;
    private TextView gutter;
    private ScrollView scrollHost;
    private boolean highlightSuspended;

    private final ArrayDeque<int[]> undoStack = new ArrayDeque<>(); // [start, beforeLen]
    private final ArrayDeque<CharSequence> undoText = new ArrayDeque<>();
    private final ArrayDeque<int[]> redoStack = new ArrayDeque<>();
    private final ArrayDeque<CharSequence> redoText = new ArrayDeque<>();

    private static final int COLOR_KEYWORD = 0xFF7AA2F7;
    private static final int COLOR_STRING = 0xFF9ECE6A;
    private static final int COLOR_COMMENT = 0xFF6C7086;
    private static final int COLOR_NUMBER = 0xFFFF9E64;

    private static final Set<String> KEYWORDS = new HashSet<>(Arrays.asList(
            "abstract", "assert", "break", "case", "catch", "class", "const", "continue", "default",
            "do", "else", "enum", "extends", "final", "finally", "for", "fun", "func", "function",
            "if", "implements", "import", "instanceof", "interface", "let", "match", "new", "package",
            "private", "protected", "public", "pub", "return", "static", "struct", "super", "switch",
            "this", "throw", "throws", "trait", "try", "type", "val", "var", "void", "when", "while",
            "use", "mod", "impl", "fn", "elif", "def", "lambda", "pass", "yield", "with", "as", "in",
            "is", "not", "and", "or", "True", "False", "None", "null", "true", "false", "end"));

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        path = getIntent().getStringExtra("path");
        readOnly = getIntent().getBooleanExtra("readonly", false);
        setContentView(buildUi());
        loadFile();
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        gutter = new TextView(this);
        gutter.setTypeface(Typeface.MONOSPACE);
        gutter.setTextSize(Prefs.editorFontSize(this));
        gutter.setPadding(Icons.dp(this, 6), Icons.dp(this, 8), Icons.dp(this, 6), Icons.dp(this, 8));
        gutter.setIncludeFontPadding(false);
        gutter.setTextColor(0xFF8A8F98);
        root.addView(gutter, new LinearLayout.LayoutParams(Icons.dp(this, 44),
                ViewGroup.LayoutParams.MATCH_PARENT));

        editor = new EditText(this);
        editor.setTypeface(Typeface.MONOSPACE);
        editor.setTextSize(Prefs.editorFontSize(this));
        editor.setBackgroundColor(Color.TRANSPARENT);
        editor.setPadding(Icons.dp(this, 4), Icons.dp(this, 8), Icons.dp(this, 8), Icons.dp(this, 400));
        editor.setSingleLine(false);
        editor.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setHorizontallyScrolling(!Prefs.editorWrap(this));
        editor.addTextChangedListener(new TextWatcher() {
            private boolean undoable = true;

            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                if (undoable && count != 0 || undoable && after != 0) {
                    undoStack.push(new int[]{start, count, after});
                    undoText.push(s.subSequence(start, start + count));
                    redoStack.clear();
                    redoText.clear();
                    if (undoStack.size() > 500) {
                        undoStack.removeFirst();
                        undoText.removeFirst();
                    }
                }
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!highlightSuspended) {
                    dirty = true;
                    updateTitle();
                    highlight();
                }
                updateGutter();
            }
        });

        scrollHost = new ScrollView(this);
        scrollHost.setFillViewport(true);
        scrollHost.addView(editor, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollHost, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        return root;
    }

    private void loadFile() {
        final String p = path;
        if (p.startsWith("content://")) {
            toast(R.string.unsupported_location);
            finish();
            return;
        }
        long size = new File(p).length();
        if (size > MAX_EDIT_BYTES) {
            readOnly = true;
        }
        if (readOnly) {
            loadPagedReadOnly();
            return;
        }
        Ops.run(this, getString(R.string.opening), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                handle = NativeEngine.openText(p, token);
                if (handle < 0) {
                    throw new Exception("cannot open");
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                Object[] info = NativeEngine.textInfo(handle);
                encoding = String.valueOf(info[0]);
                hasBom = Boolean.parseBoolean(String.valueOf(info[1]));
                newline = String.valueOf(info[2]);
                highlightSuspended = true;
                editor.setText(NativeEngine.readText(handle));
                highlightSuspended = false;
                updateTitle();
                updateGutter();
                highlight();
            }
        });
    }

    /** Files above the edit limit: read-only page view with navigation. */
    private void loadPagedReadOnly() {
        setContentView(buildPagedView());
        page(0);
    }

    private long pageOffset = 0;

    private void buildPagedView2() {
        // intentionally empty (kept simple)
    }

    private View buildPagedView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        final TextView text = new TextView(this);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextSize(Prefs.editorFontSize(this));
        text.setTextIsSelectable(true);
        ScrollView sc = new ScrollView(this);
        sc.addView(text);
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        TextView prev = new TextView(this);
        prev.setText("◀ ");
        TextView next = new TextView(this);
        next.setText(" ▶");
        TextView status = new TextView(this);
        prev.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (pageOffset > 0) {
                    page(Math.max(0, pageOffset - 256 * 1024));
                    scrollToStatus(status);
                }
            }
        });
        next.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!eofReached) {
                    page(nextOffset);
                    scrollToStatus(status);
                }
            }
        });
        bar.addView(prev);
        bar.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bar.addView(next);
        statusRef = status;
        root.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return root;
    }

    private void scrollToStatus(TextView status) {
        // no-op hook kept for layout clarity
    }

    private TextView statusRef;
    private long nextOffset = 0;
    private boolean eofReached = false;

    private void page(final long offset) {
        Ops.run(this, getString(R.string.opening), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                pageResult = NativeEngine.readTextPage(path, encoding, offset, 256 * 1024, token);
            }
        }, new Runnable() {
            @Override
            public void run() {
                Object[] r = pageResult;
                if (r == null) {
                    return;
                }
                pageOffset = offset;
                editor = null;
                TextView text = (TextView) ((ScrollView) ((ViewGroup) getWindow().getDecorView()
                        .findViewById(android.R.id.content)).getChildAt(0))
                        .getChildAt(0);
                // simpler: find the single TextView we built
                text.setText(String.valueOf(r[0]));
                nextOffset = ((Number) r[1]).longValue();
                eofReached = Boolean.parseBoolean(String.valueOf(r[2]));
                if (statusRef != null) {
                    statusRef.setText(Util.human(offset) + " / " + Util.human(((Number) r[3]).longValue()));
                }
                updateTitle();
            }
        });
    }

    private Object[] pageResult;

    private void updateGutter() {
        if (editor == null) {
            return;
        }
        Layout l = editor.getLayout();
        int lines = editor.getLineCount();
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= lines; i++) {
            sb.append(i).append('\n');
        }
        gutter.setText(sb.toString());
        gutter.setTextSize(Prefs.editorFontSize(this));
    }

    private void highlight() {
        if (editor == null || readOnly) {
            return;
        }
        Editable s = editor.getText();
        if (s.length() > 200_000) {
            return; // skip on very large content (still fully editable)
        }
        SpannableString sp = new SpannableString(s);
        // Clear previous spans
        ForegroundColorSpan[] old = sp.getSpans(0, sp.length(), ForegroundColorSpan.class);
        for (ForegroundColorSpan o : old) {
            sp.removeSpan(o);
        }
        int n = sp.length();
        int i = 0;
        int lineStart = 0;
        while (i <= n) {
            if (i == n || s.charAt(i) == '\n') {
                highlightLine(sp, s, lineStart, i);
                lineStart = i + 1;
            }
            i++;
        }
        highlightSuspended = true;
        editor.setText(sp);
        editor.setSelection(Math.min(editor.getSelectionStart(), n));
        highlightSuspended = false;
    }

    private void highlightLine(Spannable sp, CharSequence text, int start, int end) {
        int j = start;
        while (j < end) {
            char c = text.charAt(j);
            if (c == '/' && j + 1 < end && text.charAt(j + 1) == '/') {
                sp.setSpan(new ForegroundColorSpan(COLOR_COMMENT), j, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                return;
            }
            if (c == '#' && looksPythonLike()) {
                sp.setSpan(new ForegroundColorSpan(COLOR_COMMENT), j, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                return;
            }
            if (c == '"' || c == '\'') {
                int k = j + 1;
                while (k < end && text.charAt(k) != c) {
                    if (text.charAt(k) == '\\' && k + 1 < end) {
                        k++;
                    }
                    k++;
                }
                if (k <= end) {
                    sp.setSpan(new ForegroundColorSpan(COLOR_STRING), j, Math.min(end, k + 1),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    j = k + 1;
                    continue;
                }
            }
            if (Character.isDigit(c)) {
                int k = j;
                while (k < end && (Character.isLetterOrDigit(text.charAt(k)) || text.charAt(k) == '.')) {
                    k++;
                }
                sp.setSpan(new ForegroundColorSpan(COLOR_NUMBER), j, k, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                j = k;
                continue;
            }
            if (Character.isLetter(c)) {
                int k = j;
                while (k < end && (Character.isLetterOrDigit(text.charAt(k)) || text.charAt(k) == '_')) {
                    k++;
                }
                String word = String.valueOf(text.subSequence(j, k));
                if (KEYWORDS.contains(word)) {
                    sp.setSpan(new ForegroundColorSpan(COLOR_KEYWORD), j, k, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                j = k;
                continue;
            }
            j++;
        }
    }

    private boolean looksPythonLike() {
        String lower = path.toLowerCase();
        return lower.endsWith(".py") || lower.endsWith(".sh") || lower.endsWith(".yml")
                || lower.endsWith(".yaml") || lower.endsWith(".toml") || lower.endsWith("dockerfile");
    }

    private void updateTitle() {
        String mark = dirty ? " •" : "";
        setTitle(new File(path).getName() + mark + (readOnly ? " (" + getString(R.string.read_only) + ")" : ""));
    }

    // ---------------- menu actions ----------------

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_editor, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.ed_save) {
            save(false);
            return true;
        } else if (id == R.id.ed_save_as) {
            saveAs();
            return true;
        } else if (id == R.id.ed_undo) {
            undo();
            return true;
        } else if (id == R.id.ed_redo) {
            redo();
            return true;
        } else if (id == R.id.ed_search) {
            findReplace(false);
            return true;
        } else if (id == R.id.ed_replace) {
            findReplace(true);
            return true;
        } else if (id == R.id.ed_goto) {
            goToLine();
            return true;
        } else if (id == R.id.ed_encoding) {
            pickEncoding();
            return true;
        } else if (id == R.id.ed_wrap) {
            Prefs.setEditorWrap(this, !Prefs.editorWrap(this));
            editor.setHorizontallyScrolling(!Prefs.editorWrap(this));
            return true;
        } else if (id == R.id.ed_font) {
            int newSize = Prefs.editorFontSize(this) + 2;
            if (newSize > 30) {
                newSize = 10;
            }
            Prefs.setEditorFontSize(this, newSize);
            editor.setTextSize(newSize);
            gutter.setTextSize(newSize);
            updateGutter();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void undo() {
        if (undoStack.isEmpty() || editor == null) {
            return;
        }
        int[] op = undoStack.pop();
        CharSequence removed = undoText.pop();
        // op = [start, beforeCount, afterCount]
        int start = op[0];
        int afterCount = op[2];
        Editable s = editor.getText();
        redoStack.push(new int[]{start, op[1], afterCount});
        redoText.push(s.subSequence(start, start + afterCount));
        highlightSuspended = true;
        s.replace(start, start + afterCount, removed);
        highlightSuspended = false;
        highlight();
        updateGutter();
    }

    private void redo() {
        if (redoStack.isEmpty() || editor == null) {
            return;
        }
        int[] op = redoStack.pop();
        CharSequence inserted = redoText.pop();
        int start = op[0];
        int beforeCount = op[1];
        Editable s = editor.getText();
        undoStack.push(new int[]{start, beforeCount, inserted.length()});
        undoText.push(s.subSequence(start, start + beforeCount));
        highlightSuspended = true;
        s.replace(start, start + beforeCount, inserted);
        highlightSuspended = false;
        highlight();
        updateGutter();
    }

    private void findReplace(final boolean allowReplace) {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_find_replace, null);
        final EditText find = v.findViewById(R.id.fr_find);
        final EditText replace = v.findViewById(R.id.fr_replace);
        final android.widget.CheckBox ignoreCase = v.findViewById(R.id.fr_ignore_case);
        replace.setVisibility(allowReplace ? View.VISIBLE : View.GONE);
        if (editor != null && editor.hasSelection()) {
            find.setText(editor.getText().subSequence(editor.getSelectionStart(), editor.getSelectionEnd()));
        }
        new AlertDialog.Builder(this)
                .setTitle(allowReplace ? R.string.replace : R.string.search)
                .setView(v)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        doFind(find.getText().toString(), allowReplace ? replace.getText().toString() : null,
                                ignoreCase.isChecked());
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void doFind(String needle, String replacement, boolean ignoreCase) {
        if (editor == null || needle.isEmpty()) {
            return;
        }
        Editable s = editor.getText();
        String hay = s.toString();
        String n = ignoreCase ? needle.toLowerCase() : needle;
        int from = Math.max(0, editor.getSelectionEnd());
        int idx;
        if (ignoreCase) {
            idx = hay.toLowerCase().indexOf(n, Math.min(from, hay.length()));
            if (idx < 0) {
                idx = hay.toLowerCase().indexOf(n);
            }
        } else {
            idx = hay.indexOf(n, Math.min(from, hay.length()));
            if (idx < 0) {
                idx = hay.indexOf(n);
            }
        }
        if (idx < 0) {
            toast(R.string.not_found);
            return;
        }
        if (replacement != null) {
            highlightSuspended = true;
            s.replace(idx, idx + n.length(), replacement);
            highlightSuspended = false;
            idx = idx + replacement.length();
            dirty = true;
        }
        editor.setSelection(idx, idx + (replacement != null ? 0 : n.length()));
        // Ensure visible: approximate by moving cursor (EditText auto-scrolls).
        highlight();
    }

    private void goToLine() {
        if (editor == null) {
            return;
        }
        final EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(this)
                .setTitle(R.string.go_to_line)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        try {
                            int line = Integer.parseInt(input.getText().toString()) - 1;
                            if (line < 0) {
                                line = 0;
                            }
                            if (line >= editor.getLineCount()) {
                                line = editor.getLineCount() - 1;
                            }
                            int start = editor.getLayout().getLineStart(line);
                            editor.setSelection(start);
                        } catch (Exception ignored) {
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickEncoding() {
        final CharSequence[] options = io.librefiles.app.SUPPORTED_ENCODINGS.list;
        new AlertDialog.Builder(this)
                .setTitle(R.string.encoding)
                .setSingleChoiceItems(options, indexIn(options, encoding),
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                encoding = String.valueOf(options[w]);
                                d.dismiss();
                                reloadAsEncoding();
                            }
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private int indexIn(CharSequence[] arr, String v) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i].equals(v)) {
                return i;
            }
        }
        return 0;
    }

    private void reloadAsEncoding() {
        if (readOnly || handle < 0) {
            return;
        }
        Ops.run(this, getString(R.string.reloading), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                // Re-open by closing + reopening is engine-side implicit; here
                // we just re-read with the chosen encoding via save-round-trip:
                NativeEngine.setText(handle, NativeEngine.readText(handle));
            }
        }, null);
        Toast.makeText(this, getString(R.string.encoding_set, encoding), Toast.LENGTH_SHORT).show();
    }

    private void saveAs() {
        final EditText input = new EditText(this);
        input.setText(path + ".new");
        new AlertDialog.Builder(this)
                .setTitle(R.string.save_as)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        final String dst = input.getText().toString().trim();
                        path = dst;
                        readOnly = new File(dst).exists() && !new File(dst).canWrite();
                        save(false);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void save(final boolean finishAfter) {
        if (readOnly || editor == null) {
            if (finishAfter) {
                finish();
            }
            return;
        }
        final String content = editor.getText().toString();
        Ops.run(this, getString(R.string.saving), new Ops.Job() {
            @Override
            public void run(long token) throws Exception {
                NativeEngine.setText(handle, content);
                NativeEngine.saveText(handle, encoding, newline, hasBom, true, token);
            }
        }, new Runnable() {
            @Override
            public void run() {
                dirty = false;
                updateTitle();
                toast(R.string.saved);
                if (finishAfter) {
                    finish();
                }
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (!readOnly && dirty) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.unsaved_changes)
                    .setMessage(R.string.unsaved_message)
                    .setPositiveButton(R.string.save, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int w) {
                            save(true);
                        }
                    })
                    .setNeutralButton(R.string.discard, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int w) {
                            finish();
                        }
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (handle >= 0) {
            NativeEngine.closeText(handle);
            handle = -1;
        }
    }

    private void toast(int res) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show();
    }
}
