package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.Spannable;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.method.KeyListener;
import android.text.style.ForegroundColorSpan;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.nio.charset.StandardCharsets;

/** Standalone files are editable. Archive entries and decoded Android XML are read-only. */
public class TextEditorActivity extends Activity implements View.OnClickListener {
    public static final int MAX_EDIT_BYTES = SafeWrite.MAX;

    private String path;
    private String archiveEntry;
    private TextDocument document;
    private boolean readOnly = true;
    private boolean preview;
    private boolean binaryXml;
    private boolean changing;
    private boolean loaded;
    private String encoding = "UTF-8";
    private String newline = "LF";
    private EditText editor;
    private TextView title;
    private TextView status;
    private KeyListener originalKeys;
    private LineGutter gutter;
    private FindPanel find;
    private final EditorHistory history = new EditorHistory();
    private int tagColor;
    private int attrColor;
    private int prefixColor;
    private int valueColor;
    private int commentColor;
    private int numberColor;
    private static final int HIGHLIGHT_LIMIT = 200000;

    private final Runnable paintSyntax = new Runnable() {
        @Override
        public void run() {
            highlight();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        path = getIntent().getStringExtra("path");
        archiveEntry = getIntent().getStringExtra("archive_entry");
        if (!PaneTransfer.isLocal(path)) {
            finish();
            return;
        }
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        setContentView(R.layout.editor_screen);
        AppWindow.apply(this);
        AppWindow.registerBack(this);
        editor = findViewById(R.id.ed_body);
        title = findViewById(R.id.ed_title);
        status = findViewById(R.id.ed_status);
        gutter = findViewById(R.id.ed_gutter);
        editor.setTextSize(Prefs.editorFontSize(this));
        editor.setHorizontallyScrolling(!Prefs.editorWrap(this));
        originalKeys = editor.getKeyListener();
        editor.setEnabled(false);
        boolean dark = darkTheme();
        tagColor = getColor(dark ? R.color.ed_tag_dark : R.color.ed_tag_light);
        attrColor = getColor(dark ? R.color.ed_attr_dark : R.color.ed_attr_light);
        prefixColor = getColor(dark ? R.color.ed_prefix_dark : R.color.ed_prefix_light);
        valueColor = getColor(dark ? R.color.ed_value_dark : R.color.ed_value_light);
        commentColor = getColor(dark ? R.color.ed_comment_dark : R.color.ed_comment_light);
        numberColor = getColor(dark ? R.color.ed_number_dark : R.color.ed_number_light);
        gutter.bind(editor, commentColor);
        find = new FindPanel(this, editor, getColor(dark ? R.color.ed_hit_dark : R.color.ed_hit_light));
        bindSymbols();
        for (int id : new int[]{R.id.ed_back, R.id.ed_undo, R.id.ed_redo, R.id.ed_find, R.id.ed_more,
                R.id.ed_save_now, R.id.ed_format, R.id.ed_status}) {
            findViewById(id).setOnClickListener(this);
        }
        watchChanges();
        updateTitle();
        loadFile(null);
    }

    private boolean darkTheme() {
        return Prefs.darkTheme(this);
    }

    private String name() {
        return new File(archiveEntry == null ? path : archiveEntry).getName();
    }

    private void bindSymbols() {
        android.widget.LinearLayout row = findViewById(R.id.ed_symbols_row);
        for (final String symbol : new String[]{"\t", "{", "}", "(", ")", ";", "\"", "/", "="}) {
            android.widget.Button key = (android.widget.Button) getLayoutInflater()
                    .inflate(R.layout.item_symbol, row, false);
            key.setText("\t".equals(symbol) ? getString(R.string.ed_symbol_tab) : symbol);
            key.setContentDescription("\t".equals(symbol) ? getString(R.string.ed_tab_insert)
                    : getString(R.string.ed_quick_insert, symbol));
            key.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (readOnly || !loaded) return;
                    int start = Math.max(0, editor.getSelectionStart());
                    int end = Math.max(0, editor.getSelectionEnd());
                    editor.getText().replace(Math.min(start, end), Math.max(start, end), symbol);
                    editor.setSelection(Math.min(start, end) + symbol.length());
                    editor.requestFocus();
                }
            });
            row.addView(key);
        }
    }

    private void watchChanges() {
        editor.setFilters(new android.text.InputFilter[]{new android.text.InputFilter() {
            @Override
            public CharSequence filter(CharSequence source, int start, int end, Spanned dest,
                    int dstart, int dend) {
                if (changing || readOnly || end - start != 1 || source.charAt(start) != '\n'
                        || !Prefs.autoIndent(TextEditorActivity.this)) return null;
                String indent = TextDocument.indentation(dest, dstart);
                return indent.isEmpty() ? null : "\n" + indent;
            }
        }});
        editor.addTextChangedListener(new TextWatcher() {
            private String removed;

            @Override
            public void beforeTextChanged(CharSequence text, int start, int count, int after) {
                if (!changing) removed = text.subSequence(start, start + count).toString();
            }

            @Override
            public void onTextChanged(CharSequence text, int start, int before, int count) {
                if (!changing && removed != null) {
                    history.record(start, removed, text.subSequence(start, start + count).toString());
                    removed = null;
                }
            }

            @Override
            public void afterTextChanged(Editable text) {
                if (!changing) changed();
            }
        });
    }

    private void changed() {
        gutter.refresh();
        updateTitle();
        find.refresh();
        editor.removeCallbacks(paintSyntax);
        editor.postDelayed(paintSyntax, 120);
    }

    private static final class Opened {
        TextDocument document;
        String text;
        String encoding;
        String newline = "LF";
        boolean readOnly;
        boolean preview;
        boolean binary;
        boolean badEncoding;
    }

    private Opened readDocument(String choice, SafeArchive.Progress progress) throws IOException {
        Opened result = new Opened();
        File file = new File(path);
        if (archiveEntry != null) {
            SafeArchive archive = SafeArchive.list(file, progress);
            byte[] bytes = archive.preview(archiveEntry, progress);
            ArchivePreview item = ArchivePreview.read(archiveEntry, bytes, "APK".equals(archive.format));
            if (!item.isText()) throw new IOException("Not text.");
            result.text = item.content();
            result.encoding = item.format();
            result.preview = item.isTruncated();
            result.binary = AndroidXml.matches(bytes);
            result.readOnly = true;
            return result;
        }
        FileFormat type = FileFormat.inspect(file, Util.mimeFor(file.getName()));
        if (type.category != FileFormat.Category.TEXT && file.length() > 0) {
            throw new IOException("Not text. Open in Hex instead.");
        }
        result.readOnly = type.readOnly || getIntent().getBooleanExtra("readonly", false);
        result.encoding = choice == null ? type.encoding : choice;
        if ("AXML".equals(type.encoding)) {
            if (file.length() > AndroidXml.MAX_INPUT) throw new IOException("Android XML is too large.");
            result.text = AndroidXml.read(java.nio.file.Files.readAllBytes(file.toPath()));
            result.binary = true;
            result.readOnly = true;
        } else if (file.length() > MAX_EDIT_BYTES) {
            result.text = TextDocument.preview(file, result.encoding);
            result.preview = true;
            result.readOnly = true;
            result.newline = type.newline;
        } else {
            result.document = TextDocument.load(file, result.encoding);
            result.encoding = result.document.encoding;
            result.newline = result.document.ending;
            result.text = result.document.text;
            result.readOnly |= "Mixed".equals(result.newline);
        }
        return result;
    }

    private void loadFile(final String choice) {
        final Opened[] result = new Opened[1];
        Ops.runSafe(this, getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                try {
                    result[0] = readDocument(choice, progress);
                } catch (java.nio.charset.CharacterCodingException e) {
                    if (archiveEntry != null) throw e;
                    result[0] = new Opened();
                    result[0].badEncoding = true;
                }
                progress.check();
            }
        }, new Runnable() {
            @Override
            public void run() {
                Opened opened = result[0];
                if (opened.badEncoding) {
                    toast(R.string.safe_invalid_encoding);
                    pickEncoding();
                    return;
                }
                find.close();
                document = opened.document;
                encoding = opened.encoding;
                newline = opened.newline;
                readOnly = opened.readOnly;
                preview = opened.preview;
                binaryXml = opened.binary;
                history.reset();
                changing = true;
                editor.setText(opened.text);
                editor.setEnabled(true);
                editor.setTextIsSelectable(readOnly);
                editor.setKeyListener(readOnly ? null : originalKeys);
                editor.setSelection(savedCursor());
                changing = false;
                loaded = true;
                gutter.refresh();
                updateTitle();
                highlight();
                if (preview) toast(R.string.ed_large_notice);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (!loaded) finish();
            }
        });
    }

    private boolean xml() {
        String file = name().toLowerCase(Locale.ROOT);
        return binaryXml || file.endsWith(".xml") || file.endsWith(".html") || file.endsWith(".svg");
    }

    private void updateTitle() {
        String mark = history.dirty() ? " •" : "";
        title.setText(name() + mark);
        setTitle(name() + mark);
        String badge = !loaded ? getString(R.string.opening) : binaryXml ? getString(R.string.ed_binary_xml)
                : (xml() ? getString(R.string.ed_xml) + " · " : "") + encoding;
        if (loaded) {
            if (readOnly) badge += " · " + getString(R.string.safe_read_only);
            else badge += " · " + newline;
            if (preview) badge += " · " + getString(R.string.ed_preview);
        }
        status.setText(badge);
        findViewById(R.id.ed_symbols).setVisibility(loaded && !readOnly && !find.visible()
                ? View.VISIBLE : View.GONE);
        enable(R.id.ed_save_now, loaded && !readOnly && history.dirty());
        enable(R.id.ed_format, loaded && !readOnly && CodeFormat.supports(name()));
        enable(R.id.ed_status, loaded);
        enable(R.id.ed_undo, !readOnly && history.canUndo());
        enable(R.id.ed_redo, !readOnly && history.canRedo());
        enable(R.id.ed_find, loaded);
        enable(R.id.ed_more, loaded);
    }

    private void enable(int id, boolean value) {
        View action = findViewById(id);
        action.setEnabled(value);
        action.setAlpha(value ? 1f : 0.38f);
    }

    @Override
    public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.ed_back) onBackPressed();
        else if (id == R.id.ed_undo) step(true);
        else if (id == R.id.ed_redo) step(false);
        else if (id == R.id.ed_find) find.open(!readOnly, false);
        else if (id == R.id.ed_more) showMenu(view);
        else if (id == R.id.ed_format) formatCode();
        else if (id == R.id.ed_save_now) save(false);
        else if (id == R.id.ed_status) positionInfo();
    }

    private void positionInfo() {
        final int offset = Math.max(0, editor.getSelectionStart());
        final int line = gutter.lineAt(offset);
        if (document == null || readOnly) {
            goToLine();
            return;
        }
        final String prefix = editor.getText().subSequence(0, offset).toString();
        final TextDocument original = document;
        final int[] bytes = new int[1];
        Ops.runSafe(this, getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                bytes[0] = original.encode(prefix).length;
            }
        }, new Runnable() {
            @Override
            public void run() {
                new AlertDialog.Builder(TextEditorActivity.this)
                        .setTitle(getString(R.string.ed_cursor_position, line, bytes[0]))
                        .setItems(new String[]{getString(R.string.go_to_line), getString(R.string.ed_byte_label),
                                getString(R.string.ed_percent_label), getString(R.string.ed_convert_output)},
                                new android.content.DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(android.content.DialogInterface d, int which) {
                                        if (which == 0) goToLine();
                                        else if (which == 1) goToByte();
                                        else if (which == 2) goToPercent();
                                        else convertOutput();
                                    }
                                })
                        .show();
            }
        }, null);
    }

    private void formatCode() {
        if (readOnly || document == null) return;
        final String content = editor.getText().toString();
        final int version = history.revision();
        final String[] formatted = new String[1];
        Ops.runSafe(this, getString(R.string.ed_format_code), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                formatted[0] = CodeFormat.apply(name(), content);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (formatted[0].equals(content) || history.revision() != version) return;
                new AlertDialog.Builder(TextEditorActivity.this)
                        .setMessage(R.string.ed_format_note)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int which) {
                                if (history.revision() == version) {
                                    editor.getText().replace(0, editor.length(), formatted[0]);
                                }
                            }
                        }).show();
            }
        }, null);
    }

    private void showMenu(View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        popup.inflate(R.menu.menu_editor);
        Menu menu = popup.getMenu();
        for (int id : new int[]{R.id.ed_save, R.id.ed_save_as, R.id.ed_replace_mode}) {
            menu.findItem(id).setVisible(!readOnly && document != null);
        }
        menu.findItem(R.id.ed_convert).setVisible(!readOnly && document != null);
        menu.findItem(R.id.ed_byte_offset).setVisible(document != null && !readOnly);
        menu.findItem(R.id.ed_color).setVisible(document != null && !readOnly);
        menu.findItem(R.id.ed_indent).setVisible(document != null && !readOnly)
                .setChecked(Prefs.autoIndent(this));
        menu.findItem(R.id.ed_wrap).setChecked(Prefs.editorWrap(this));
        menu.findItem(R.id.ed_encoding).setVisible(archiveEntry == null && !binaryXml);
        menu.findItem(R.id.ed_hex).setVisible(archiveEntry == null);
        popup.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                int id = item.getItemId();
                if (id == R.id.ed_save) save(false);
                else if (id == R.id.ed_save_as) saveAs();
                else if (id == R.id.ed_replace_mode) find.open(!readOnly, true);
                else if (id == R.id.ed_goto) goToLine();
                else if (id == R.id.ed_encoding) pickEncoding();
                else if (id == R.id.ed_convert) convertOutput();
                else if (id == R.id.ed_percent) goToPercent();
                else if (id == R.id.ed_byte_offset) goToByte();
                else if (id == R.id.ed_color) EditorColor.show(TextEditorActivity.this, editor);
                else if (id == R.id.ed_indent) {
                    Prefs.setAutoIndent(TextEditorActivity.this, !Prefs.autoIndent(TextEditorActivity.this));
                } else if (id == R.id.ed_wrap) {
                    Prefs.setEditorWrap(TextEditorActivity.this, !Prefs.editorWrap(TextEditorActivity.this));
                    editor.setHorizontallyScrolling(!Prefs.editorWrap(TextEditorActivity.this));
                    gutter.invalidate();
                } else if (id == R.id.ed_font) {
                    int size = Prefs.editorFontSize(TextEditorActivity.this) + 2;
                    if (size > 30) size = 10;
                    Prefs.setEditorFontSize(TextEditorActivity.this, size);
                    editor.setTextSize(size);
                    gutter.resize();
                } else if (id == R.id.ed_hex) {
                    startActivity(new Intent(TextEditorActivity.this, HexEditorActivity.class)
                            .putExtra("path", path).putExtra("format", "Text"));
                } else return false;
                return true;
            }
        });
        popup.show();
    }

    private void step(boolean undo) {
        if (readOnly) return;
        EditorHistory.Change edit = history.step(undo);
        if (edit == null) return;
        String old = undo ? edit.after : edit.before;
        String value = undo ? edit.before : edit.after;
        changing = true;
        try {
            editor.getText().replace(edit.offset, edit.offset + old.length(), value);
            editor.setSelection(edit.offset + value.length());
        } finally {
            changing = false;
        }
        changed();
    }

    private void goToLine() {
        final EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint("1 – " + gutter.lines());
        new AlertDialog.Builder(this)
                .setTitle(R.string.go_to_line)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        try {
                            int line = Integer.parseInt(input.getText().toString());
                            if (line >= 1 && line <= gutter.lines()) {
                                int offset = gutter.offset(line);
                                editor.setSelection(offset);
                                editor.bringPointIntoView(offset);
                                return;
                            }
                        } catch (NumberFormatException ignored) {
                        }
                        Toast.makeText(TextEditorActivity.this, getString(R.string.ed_invalid_line,
                                gutter.lines()), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void highlight() {
        final Editable text = editor.getText();
        int length = text.length();
        for (ForegroundColorSpan span : text.getSpans(0, length, ForegroundColorSpan.class)) {
            text.removeSpan(span);
        }
        if (length == 0 || length > HIGHLIGHT_LIMIT) return;
        if (xml()) {
            XmlSyntax.scan(text.toString(), new XmlSyntax.Sink() {
                private int tokens;

                @Override
                public void token(int start, int end, XmlSyntax.Kind kind) {
                    if (++tokens > 12000) return;
                    int color;
                    switch (kind) {
                        case PREFIX: color = prefixColor; break;
                        case ATTRIBUTE: color = attrColor; break;
                        case VALUE: color = valueColor; break;
                        case COMMENT: color = commentColor; break;
                        default: color = tagColor;
                    }
                    text.setSpan(new ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            });
        } else if (syntaxEnabled()) {
            int start = 0;
            for (int i = 0; i <= length; i++) {
                if (i == length || text.charAt(i) == '\n') {
                    highlightLine(text, text, start, i);
                    start = i + 1;
                }
            }
        }
    }

    private static final Set<String> KEYWORDS = new HashSet<>(Arrays.asList(
            "abstract", "assert", "break", "case", "catch", "class", "const", "continue", "default",
            "do", "else", "enum", "extends", "final", "finally", "for", "fun", "func", "function",
            "if", "implements", "import", "instanceof", "interface", "let", "match", "new", "package",
            "private", "protected", "public", "pub", "return", "static", "struct", "super", "switch",
            "this", "throw", "throws", "trait", "try", "type", "val", "var", "void", "when", "while",
            "use", "mod", "impl", "fn", "elif", "def", "lambda", "pass", "yield", "with", "as", "in",
            "is", "not", "and", "or", "True", "False", "None", "null", "true", "false", "end"));

    private boolean syntaxEnabled() {
        String name = name().toLowerCase(Locale.ROOT);
        String ext = name.substring(name.lastIndexOf('.') + 1);
        return (" java kt c cpp h rs js ts py sh go sql xml html json css yaml yml toml ")
                .contains(" " + ext + " ");
    }

    private void highlightLine(Spannable sp, CharSequence text, int start, int end) {
        int j = start;
        while (j < end) {
            char c = text.charAt(j);
            if (c == '/' && j + 1 < end && text.charAt(j + 1) == '/') {
                sp.setSpan(new ForegroundColorSpan(commentColor), j, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                return;
            }
            if (c == '#' && looksPythonLike()) {
                sp.setSpan(new ForegroundColorSpan(commentColor), j, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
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
                    sp.setSpan(new ForegroundColorSpan(valueColor), j, Math.min(end, k + 1),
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
                sp.setSpan(new ForegroundColorSpan(numberColor), j, k, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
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
                    sp.setSpan(new ForegroundColorSpan(tagColor), j, k, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                j = k;
                continue;
            }
            j++;
        }
    }

    private boolean looksPythonLike() {
        String lower = name().toLowerCase(Locale.ROOT);
        return lower.endsWith(".py") || lower.endsWith(".sh") || lower.endsWith(".yml")
                || lower.endsWith(".yaml") || lower.endsWith(".toml") || lower.endsWith("dockerfile");
    }

    private String cursorKey() {
        SafeWrite.Revision rev = document.revision;
        return UUID.nameUUIDFromBytes(path.getBytes(StandardCharsets.UTF_8))
                + ":" + rev.size + ":" + rev.modified;
    }

    private int savedCursor() {
        if (document == null) return 0;
        int cursor = getSharedPreferences("editor_cursors", MODE_PRIVATE).getInt(cursorKey(), 0);
        return Math.max(0, Math.min(cursor, editor.length()));
    }

    private void goToByte() {
        final EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint(R.string.hex_offset_hint);
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_byte_label)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        try {
                            jumpToByte(HexPage.parseOffset(input.getText().toString()));
                        } catch (NumberFormatException invalid) {
                            toast(R.string.bad_offset);
                        }
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void jumpToByte(final long offset) {
        final TextDocument original = document;
        final String content = editor.getText().toString();
        final int[] index = new int[1];
        Ops.runSafe(this, getString(R.string.ed_byte_label), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                index[0] = original.cursorAtByte(content, offset);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (original != document || index[0] > editor.length()) return;
                editor.setSelection(index[0]);
                editor.bringPointIntoView(index[0]);
            }
        }, null);
    }

    private void goToPercent() {
        final EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint("0 – 100");
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_percent_label)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        try {
                            int value = Integer.parseInt(input.getText().toString());
                            if (value >= 0 && value <= 100) {
                                int offset = (int) (editor.length() * (long) value / 100);
                                if (offset < editor.length() && Character.isLowSurrogate(
                                        editor.getText().charAt(offset))) offset = Math.max(0, offset - 1);
                                editor.setSelection(offset);
                                editor.bringPointIntoView(offset);
                                return;
                            }
                        } catch (NumberFormatException ignored) {
                        }
                        toast(R.string.ed_bad_percent);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void convertOutput() {
        if (readOnly || document == null) return;
        View layout = getLayoutInflater().inflate(R.layout.dialog_convert, null);
        final Spinner charset = layout.findViewById(R.id.output_charset);
        final Spinner lines = layout.findViewById(R.id.output_lines);
        charset.setSelection(indexIn(getResources().getStringArray(R.array.editor_output_encodings), encoding));
        lines.setSelection(indexIn(getResources().getStringArray(R.array.editor_endings), newline));
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_convert_output)
                .setView(layout)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface dialog, int which) {
                        applyOutput(charset.getSelectedItem().toString(), lines.getSelectedItem().toString());
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void applyOutput(final String charset, final String lines) {
        if (charset.equals(encoding) && lines.equals(newline)) return;
        final String content = editor.getText().toString();
        final TextDocument original = document;
        final TextDocument[] converted = new TextDocument[1];
        Ops.runSafe(this, getString(R.string.ed_convert_output), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                converted[0] = original.convert(charset, lines, content);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (document != original) return;
                document = converted[0];
                encoding = document.encoding;
                newline = document.ending;
                history.formatChanged();
                updateTitle();
            }
        }, null);
    }

    private void pickEncoding() {
        final CharSequence[] options = io.librefiles.app.SUPPORTED_ENCODINGS.list;
        new AlertDialog.Builder(this)
                .setTitle(R.string.encoding)
                .setSingleChoiceItems(options, indexIn(options, encoding),
                        new android.content.DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(android.content.DialogInterface d, int w) {
                                d.dismiss();
                                final String choice = String.valueOf(options[w]);
                                if (!history.dirty()) {
                                    loadFile(choice);
                                    return;
                                }
                                new AlertDialog.Builder(TextEditorActivity.this)
                                        .setMessage(R.string.safe_encoding_change)
                                        .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                                            @Override
                                            public void onClick(android.content.DialogInterface d, int which) {
                                                loadFile(choice);
                                            }
                                        })
                                        .setNegativeButton(android.R.string.cancel, null)
                                        .show();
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

    private void saveAs() {
        final EditText input = new EditText(this);
        input.setText(path + ".new");
        new AlertDialog.Builder(this)
                .setTitle(R.string.save_as)
                .setView(input)
                .setPositiveButton(android.R.string.ok, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        String dst = input.getText().toString();
                        if (!PaneTransfer.isLocal(dst)) {
                            toast(R.string.folder_path_invalid);
                            return;
                        }
                        saveTo(new File(dst), false);
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void save(final boolean finishAfter) {
        saveTo(null, finishAfter);
    }

    private void saveTo(final File destination, final boolean finishAfter) {
        if (readOnly || document == null) return;
        final String content = editor.getText().toString();
        final TextDocument original = document;
        final int version = history.revision();
        final SafeWrite.Commit[] result = new SafeWrite.Commit[1];
        Ops.runSafe(this, getString(R.string.saving), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                byte[] data = original.encode(content);
                result[0] = destination == null ? SafeWrite.save(original.revision, data, progress)
                        : SafeWrite.saveAs(destination, data, progress);
            }
        }, new Runnable() {
            @Override
            public void run() {
                document = original.saved(result[0], content);
                path = document.revision.file.getPath();
                history.saved(version);
                highlight();
                updateTitle();
                if (result[0].backup == null) toast(R.string.saved);
                else Toast.makeText(TextEditorActivity.this,
                        getString(R.string.safe_created, result[0].backup.getName()), Toast.LENGTH_LONG).show();
                if (finishAfter && !history.dirty()) finish();
            }
        }, null);
    }

    @Override
    public void onBackPressed() {
        if (find.visible()) {
            find.close();
            return;
        }
        if (!readOnly && history.dirty()) {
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
        if (document != null && loaded && !history.dirty() && editor.getSelectionStart() >= 0) {
            getSharedPreferences("editor_cursors", MODE_PRIVATE).edit()
                    .putInt(cursorKey(), editor.getSelectionStart()).apply();
        }
        if (editor != null) editor.removeCallbacks(paintSyntax);
        if (find != null) find.dispose();
        super.onDestroy();
    }

    private void toast(int res) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show();
    }
}
