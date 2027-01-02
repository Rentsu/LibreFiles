package io.librefiles.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.Editable;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.method.KeyListener;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Standalone files are editable. Archive entries and decoded Android XML are read-only. */
public class TextEditorActivity extends Activity implements View.OnClickListener {
    public static final int MAX_EDIT_BYTES = SafeWrite.MAX;

    private String path;
    private String archiveEntry;
    private TextDocument document;
    private boolean readOnly = true;
    private boolean preview;
    private SourceAction.Kind action = SourceAction.Kind.NONE;
    private Dialog previewDialog;
    private boolean binaryXml;
    private boolean changing;
    private boolean loaded;
    private String encoding = "UTF-8";
    private String newline = "LF";
    private static final int PICK_DOCUMENT = 41;
    private SharedPreferences appearance;
    private EditorFiles files;
    private File folder;
    private String sharedName;
    private boolean protectedSource;
    private int syntax;
    private boolean shortViewport;
    private EditorBody editor;
    private TextView title;
    private TextView status;
    private TextView position;
    private int lastLine;
    private int lastColumn;
    private KeyListener originalKeys;
    private LineGutter gutter;
    private FindPanel find;
    private final EditorHistory history = new EditorHistory();
    private EditorPalette[] palettes;
    private EditorPalette palette;
    private static final int HIGHLIGHT_LIMIT = 200000;

    private final Runnable paintSyntax = new Runnable() {
        @Override
        public void run() {
            if (editor.isScrolling()) {
                editor.postDelayed(this, 250);
                return;
            }
            highlight();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.applyTheme(this);
        super.onCreate(savedInstanceState);
        path = getIntent().getStringExtra("path");
        archiveEntry = getIntent().getStringExtra("archive_entry");
        boolean blank = getIntent().getBooleanExtra("untitled", false);
        if (!blank && !PaneTransfer.isLocal(path)) {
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
        position = findViewById(R.id.ed_position);
        gutter = findViewById(R.id.ed_gutter);
        appearance = getSharedPreferences("editor_visuals", MODE_PRIVATE);
        files = new EditorFiles(this);
        folder = FolderPath.readableDirectory(getIntent().getStringExtra("directory"));
        if (folder == null) folder = android.os.Environment.getExternalStorageDirectory();
        palettes = EditorPalette.load(this);
        palette = palettes[EditorPalette.indexOf(palettes, appearance.getString("palette", "system"))];
        gutter.bind(editor, palette.comment);
        find = new FindPanel(this, editor, palette.search);
        applyStyles();
        originalKeys = editor.getKeyListener();
        editor.setEnabled(false);
        editor.setSelectionListener(new Runnable() {
            @Override
            public void run() {
                updatePosition();
            }
        });
        bindSymbols();
        for (int id : new int[]{R.id.ed_back, R.id.ed_undo, R.id.ed_redo, R.id.ed_find, R.id.ed_more,
                R.id.ed_save_now, R.id.ed_paste_now, R.id.ed_left, R.id.ed_right, R.id.ed_file_menu,
                R.id.ed_edit_menu, R.id.ed_action, R.id.ed_close_now}) {
            findViewById(id).setOnClickListener(this);
        }
        View screen = findViewById(R.id.ed_root);
        screen.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View view, int l, int t, int r, int b,
                    int oldLeft, int oldTop, int oldRight, int oldBottom) {
                boolean compact = b - t < Icons.dp(TextEditorActivity.this, 280);
                if (compact == shortViewport) return;
                shortViewport = compact;
                updateTitle();
            }
        });
        watchChanges();
        if (blank) newDocument();
        else {
            updateTitle();
            loadFile(null);
        }
    }

    private String name() {
        if (sharedName != null) return sharedName;
        if (path == null) return getString(R.string.ed_untitled);
        return new File(archiveEntry == null ? path : archiveEntry).getName();
    }

    private void bindSymbols() {
        android.widget.LinearLayout row = findViewById(R.id.ed_symbols_row);
        String[] symbols = {"\t", "/", "+", "-", "*", "=", "<", ">", "#", ":", ";",
                "{", "}", "(", ")", "\"", "'", ".", ","};
        for (final String symbol : symbols) {
            android.widget.Button key = (android.widget.Button) getLayoutInflater()
                    .inflate(R.layout.item_symbol, row, false);
            key.setText("\t".equals(symbol) ? getString(R.string.ed_symbol_tab) : symbol);
            key.setContentDescription("\t".equals(symbol) ? getString(R.string.ed_tab_insert)
                    : getString(R.string.ed_quick_insert, symbol));
            key.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (readOnly || !loaded) return;
                    insert(symbol);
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
                    gutter.replace(start, before, count);
                }
            }

            @Override
            public void afterTextChanged(Editable text) {
                if (!changing) changed();
            }
        });
    }

    private void changed() {
        updateTitle();
        find.refresh();
        editor.removeCallbacks(paintSyntax);
        editor.postDelayed(paintSyntax, 250);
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

    private Opened readDocument(File file, String entry, String choice, SafeArchive.Progress progress)
            throws IOException {
        Opened result = new Opened();
        if (entry != null) {
            SafeArchive archive = SafeArchive.list(file, progress);
            byte[] bytes = archive.preview(entry, progress);
            ArchivePreview item = ArchivePreview.read(entry, bytes, "APK".equals(archive.format));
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
        result.readOnly = type.readOnly || !file.canWrite() || (file.getPath().equals(getIntent().getStringExtra("path"))
                && getIntent().getBooleanExtra("readonly", false));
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

    private void loadFile(String choice) {
        if (path != null) loadFile(new File(path), archiveEntry, choice);
    }

    void openLocal(final File file) {
        guard(new Runnable() {
            @Override
            public void run() {
                loadFile(file, null, null);
            }
        });
    }

    private void loadFile(final File file, final String entry, final String choice) {
        final Opened[] result = new Opened[1];
        Ops.runSafe(this, getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                try {
                    result[0] = readDocument(file, entry, choice, progress);
                } catch (java.nio.charset.CharacterCodingException e) {
                    if (entry != null || (loaded && !file.getPath().equals(path))) throw e;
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
                if (file.getParentFile() != null) folder = file.getParentFile();
                display(opened, file.getPath(), entry, null);
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (!loaded) finish();
            }
        });
    }

    private void newDocument() {
        display(fromDocument(TextDocument.blank(), false), null, null, null);
    }

    void showShared(String label, TextDocument source) {
        display(fromDocument(source, true), null, null, label);
    }

    private Opened fromDocument(TextDocument source, boolean locked) {
        Opened opened = new Opened();
        opened.document = source;
        opened.text = source.text;
        opened.encoding = source.encoding;
        opened.newline = source.ending;
        opened.readOnly = locked;
        return opened;
    }

    private void display(Opened opened, String localPath, String entry, String label) {
        find.close();
        find.resetDocument();
        editor.removeCallbacks(paintSyntax);
        path = localPath;
        archiveEntry = entry;
        sharedName = label;
        document = opened.document;
        encoding = opened.encoding;
        newline = opened.newline;
        protectedSource = opened.readOnly;
        readOnly = protectedSource;
        preview = opened.preview;
        binaryXml = opened.binary;
        syntax = 0;
        history.reset();
        changing = true;
        try {
            editor.setText(opened.text);
            editor.setEnabled(true);
            applyReadOnly(savedCursor());
        } finally {
            changing = false;
        }
        loaded = true;
        gutter.refresh();
        updateTitle();
        highlight();
        if (preview) toast(R.string.ed_large_notice);
    }

    private void applyReadOnly(int cursor) {
        editor.setTextIsSelectable(readOnly);
        editor.setKeyListener(readOnly ? null : originalKeys);
        editor.setCursorVisible(!readOnly);
        editor.setHorizontallyScrolling(!Prefs.editorWrap(this));
        editor.setSelection(Math.max(0, Math.min(cursor, editor.length())));
        if (!readOnly) editor.requestFocus();
    }

    private boolean xml() {
        String file = name().toLowerCase(Locale.ROOT);
        if (syntax != 0) return syntax == 2;
        return binaryXml || file.endsWith(".xml") || file.endsWith(".html")
                || file.endsWith(".htm") || file.endsWith(".xhtml") || file.endsWith(".svg");
    }

    private void updatePosition() {
        if (!loaded || changing) return;
        int offset = editor.getSelectionEnd();
        if (offset < 0 || offset > editor.length()) return;
        int line = gutter.lineAt(offset);
        int column = offset - gutter.offset(line) + 1;
        if (line == lastLine && column == lastColumn) return;
        lastLine = line;
        lastColumn = column;
        position.setText(getString(R.string.ed_position, line, column));
        position.setContentDescription(getString(R.string.ed_position_label, line, column));
    }

    void updateTitle() {
        updatePosition();
        String heading = (history.dirty() ? "* " : "") + name();
        title.setText(heading);
        setTitle(heading);
        String badge = !loaded ? getString(R.string.opening) : binaryXml ? getString(R.string.ed_binary_xml)
                : (xml() ? getString(R.string.ed_xml) + " · " : "") + encoding;
        if (loaded) {
            if (readOnly) {
                badge += " · " + getString(sharedName == null ? R.string.safe_read_only : R.string.ed_saf_read);
            }
            else badge += " · " + newline;
            if (preview) badge += " · " + getString(R.string.ed_preview);
        }
        status.setText(badge);
        findViewById(R.id.ed_status_row).setVisibility(shortViewport ? View.GONE : View.VISIBLE);
        title.setContentDescription(shortViewport ? heading + ", " + badge : null);
        findViewById(R.id.ed_toolbar).setVisibility(appearance.getBoolean("mini", true)
                && !find.visible() ? View.VISIBLE : View.GONE);
        findViewById(R.id.ed_symbols).setVisibility(loaded && !readOnly && !find.visible()
                && !shortViewport && appearance.getBoolean("symbols", false)
                ? View.VISIBLE : View.GONE);
        updateSourceAction();
        enable(R.id.ed_save_now, loaded && !readOnly && history.dirty());
        enable(R.id.ed_paste_now, loaded && !readOnly);
        enable(R.id.ed_left, loaded);
        enable(R.id.ed_right, loaded);
        enable(R.id.ed_file_menu, loaded);
        enable(R.id.ed_edit_menu, loaded);
        enable(R.id.ed_undo, !readOnly && history.canUndo());
        enable(R.id.ed_redo, !readOnly && history.canRedo());
        enable(R.id.ed_find, loaded);
        enable(R.id.ed_more, loaded);
    }

    private void updateSourceAction() {
        SourceAction.Kind next = loaded && !preview && !binaryXml
                ? SourceAction.detect(name(), editor.getText()) : SourceAction.Kind.NONE;
        if (next == SourceAction.Kind.CODE && !canOpenInCodeApp()) next = SourceAction.Kind.NONE;
        if (next == action) return;
        action = next;
        View button = findViewById(R.id.ed_action);
        button.setVisibility(action == SourceAction.Kind.NONE ? View.GONE : View.VISIBLE);
        if (action != SourceAction.Kind.NONE) {
            String label = getString(actionLabel());
            button.setContentDescription(label);
            button.setTooltipText(label);
        }
    }

    private boolean canOpenInCodeApp() {
        return loaded && !preview && !binaryXml && !protectedSource && document != null
                && SourceAction.canOpen(name());
    }

    private int actionLabel() {
        if (action == SourceAction.Kind.JAVASCRIPT) return R.string.ed_run_js;
        if (action == SourceAction.Kind.HTML) return R.string.ed_preview_html;
        if (action == SourceAction.Kind.MARKDOWN) return R.string.ed_preview_markdown;
        return R.string.ed_code_app;
    }

    private boolean canPreview() {
        return action == SourceAction.Kind.HTML || action == SourceAction.Kind.MARKDOWN
                || action == SourceAction.Kind.JAVASCRIPT;
    }

    private void sourceAction() {
        if (editor.length() == 0) {
            toast(R.string.ed_code_empty);
        } else if (canPreview()) {
            if (previewDialog == null || !previewDialog.isShowing()) {
                previewDialog = EditorPreview.show(this, name(), action, editor.getText());
            }
        } else if (action == SourceAction.Kind.CODE) {
            openInCodeApp();
        }
    }

    private void enable(int id, boolean value) {
        View action = findViewById(id);
        action.setEnabled(value);
        action.setAlpha(value ? 1f : 0.38f);
    }

    @Override
    public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.ed_back || id == R.id.ed_close_now) onBackPressed();
        else if (id == R.id.ed_action) sourceAction();
        else if (id == R.id.ed_undo) step(true);
        else if (id == R.id.ed_redo) step(false);
        else if (id == R.id.ed_find) find.open(!readOnly, false);
        else if (id == R.id.ed_more) showMenu(view, R.menu.menu_editor);
        else if (id == R.id.ed_file_menu) showMenu(view, R.menu.menu_editor_file);
        else if (id == R.id.ed_edit_menu) showMenu(view, R.menu.menu_editor_edit);
        else if (id == R.id.ed_paste_now) paste();
        else if (id == R.id.ed_left || id == R.id.ed_right) moveCursor(id == R.id.ed_right);
        else if (id == R.id.ed_save_now) save(null);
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

    private void showMenu(View anchor, int layout) {
        PopupMenu popup = new PopupMenu(this, anchor);
        popup.inflate(layout);
        if (android.os.Build.VERSION.SDK_INT >= 29) popup.setForceShowIcon(true);
        Menu menu = popup.getMenu();
        boolean writable = !readOnly && document != null;
        if (layout == R.menu.menu_editor_file) {
            menu.findItem(R.id.ed_save).setEnabled(writable && history.dirty());
            menu.findItem(R.id.ed_save_as).setEnabled(writable);
            menu.findItem(R.id.ed_reload).setEnabled(path != null);
        } else if (layout == R.menu.menu_editor_edit) {
            menu.findItem(R.id.ed_undo_menu).setEnabled(writable && history.canUndo());
            menu.findItem(R.id.ed_redo_menu).setEnabled(writable && history.canRedo());
            menu.findItem(R.id.ed_select).setEnabled(editor.length() > 0);
            for (int id : new int[]{R.id.ed_paste, R.id.ed_time, R.id.ed_color, R.id.ed_increase}) {
                menu.findItem(id).setEnabled(writable);
            }
            menu.findItem(R.id.ed_decrease).setEnabled(writable && canOutdent());
            menu.findItem(R.id.ed_format).setEnabled(writable && CodeFormat.supports(name()));
            menu.findItem(R.id.ed_indent).setChecked(Prefs.autoIndent(this)).setEnabled(writable);
            menu.findItem(R.id.ed_symbols_toggle).setChecked(appearance.getBoolean("symbols", false))
                    .setEnabled(writable);
        } else {
            menu.findItem(R.id.ed_preview_action).setVisible(canPreview()).setTitle(actionLabel());
            menu.findItem(R.id.ed_code_app).setVisible(canOpenInCodeApp());
            menu.findItem(R.id.ed_share).setEnabled(isLocalDocument() && !history.dirty());
            menu.findItem(R.id.ed_print).setEnabled(editor.length() > 0 && !preview);
            menu.findItem(R.id.ed_replace_mode).setEnabled(writable);
            menu.findItem(R.id.ed_mini).setChecked(appearance.getBoolean("mini", true));
            menu.findItem(R.id.ed_wrap).setChecked(Prefs.editorWrap(this));
            menu.findItem(R.id.ed_lock).setChecked(readOnly).setEnabled(!protectedSource);
            menu.findItem(R.id.ed_encoding).setEnabled(writable
                    || (path != null && archiveEntry == null && !binaryXml));
            menu.findItem(R.id.ed_byte_offset).setVisible(writable);
            menu.findItem(R.id.ed_hex).setVisible(path != null && archiveEntry == null && !history.dirty());
        }
        popup.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                return runCommand(item.getItemId());
            }
        });
        popup.show();
    }

    private boolean runCommand(final int id) {
        if (id == R.id.ed_new || id == R.id.ed_reload || id == R.id.ed_exit) {
            guard(new Runnable() {
                @Override
                public void run() {
                    if (id == R.id.ed_new) newDocument();
                    else if (id == R.id.ed_reload) loadFile(null);
                    else finish();
                }
            });
        } else if (id == R.id.ed_open) files.browse(folder);
        else if (id == R.id.ed_saf) pickDocument();
        else if (id == R.id.ed_save) save(null);
        else if (id == R.id.ed_save_as) saveAs(null);
        else if (id == R.id.ed_undo_menu || id == R.id.ed_redo_menu) step(id == R.id.ed_undo_menu);
        else if (id == R.id.ed_select) {
            editor.requestFocus();
            editor.selectAll();
        } else if (id == R.id.ed_paste) paste();
        else if (id == R.id.ed_color) EditorColor.show(this, editor);
        else if (id == R.id.ed_time) insert(java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)));
        else if (id == R.id.ed_increase || id == R.id.ed_decrease) indent(id == R.id.ed_increase);
        else if (id == R.id.ed_keyboard) {
            InputMethodManager input = getSystemService(InputMethodManager.class);
            if (input != null) input.showInputMethodPicker();
        } else if (id == R.id.ed_format) formatCode();
        else if (id == R.id.ed_indent) Prefs.setAutoIndent(this, !Prefs.autoIndent(this));
        else if (id == R.id.ed_symbols_toggle) toggle("symbols", false);
        else if (id == R.id.ed_search || id == R.id.ed_replace_mode) find.open(!readOnly, id == R.id.ed_replace_mode);
        else if (id == R.id.ed_preview_action) sourceAction();
        else if (id == R.id.ed_code_app) openInCodeApp();
        else if (id == R.id.ed_share) share();
        else if (id == R.id.ed_goto) goToLine();
        else if (id == R.id.ed_syntax) selectSyntax();
        else if (id == R.id.ed_encoding) encodingMenu();
        else if (id == R.id.ed_visual) visualStyles();
        else if (id == R.id.ed_stats) statistics();
        else if (id == R.id.ed_print) EditorPrint.start(this, name(), editor.getText());
        else if (id == R.id.ed_mini) toggle("mini", true);
        else if (id == R.id.ed_wrap) {
            Prefs.setEditorWrap(this, !Prefs.editorWrap(this));
            editor.setHorizontallyScrolling(!Prefs.editorWrap(this));
            editor.scrollTo(0, editor.getScrollY());
            gutter.invalidate();
        } else if (id == R.id.ed_lock) {
            if (protectedSource) return false;
            find.close();
            readOnly = !readOnly;
            applyReadOnly(editor.getSelectionStart());
            updateTitle();
        } else if (id == R.id.ed_percent) goToPercent();
        else if (id == R.id.ed_byte_offset) goToByte();
        else if (id == R.id.ed_hex) {
            startActivity(new Intent(this, HexEditorActivity.class)
                    .putExtra("path", path).putExtra("format", "Text"));
        } else return false;
        return true;
    }

    private void pickDocument() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(intent, PICK_DOCUMENT);
        } catch (android.content.ActivityNotFoundException e) {
            toast(R.string.ed_no_picker);
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_DOCUMENT || result != RESULT_OK || data == null || data.getData() == null) return;
        final android.net.Uri uri = data.getData();
        guard(new Runnable() {
            @Override
            public void run() {
                files.openShared(uri);
            }
        });
    }

    private void openInCodeApp() {
        if (!canOpenInCodeApp()) {
            toast(R.string.ed_code_blocked);
            return;
        }
        if (editor.length() == 0) {
            toast(R.string.ed_code_empty);
            return;
        }
        if (history.dirty() || !isLocalDocument()) {
            if (readOnly) {
                toast(R.string.ed_code_blocked);
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle(R.string.ed_code_app)
                    .setMessage(R.string.ed_code_unsaved)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.ed_save_and_open, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            save(new Runnable() {
                                @Override
                                public void run() {
                                    openInCodeApp();
                                }
                            });
                        }
                    })
                    .show();
            return;
        }
        final SafeWrite.Revision revision = document.revision;
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_code_app)
                .setMessage(getString(R.string.ed_code_warning, name()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.ed_open_code, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        chooseCodeApp(revision);
                    }
                })
                .show();
    }

    private void chooseCodeApp(final SafeWrite.Revision revision) {
        Ops.runSafe(this, getString(R.string.opening), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                revision.check();
                FileFormat type = FileFormat.inspect(revision.file, Util.mimeFor(revision.file.getName()));
                if (type.category != FileFormat.Category.TEXT || "AXML".equals(type.encoding)) {
                    throw new IOException(getString(R.string.ed_code_blocked));
                }
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (!canOpenInCodeApp() || document.revision != revision || history.dirty()
                        || isFinishing() || isDestroyed()) return;
                try {
                    android.net.Uri uri = FileProviderCompat.uriFor(TextEditorActivity.this, revision.file);
                    Intent view = new Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, "text/plain")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(view, getString(R.string.ed_code_app)));
                } catch (android.content.ActivityNotFoundException | SecurityException e) {
                    toast(R.string.ed_code_failed);
                }
            }
        }, null);
    }

    private void share() {
        if (!isLocalDocument() || history.dirty()) return;
        try {
            android.net.Uri uri = FileProviderCompat.uriFor(this, document.revision.file);
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, getString(R.string.share)));
        } catch (RuntimeException e) {
            toast(R.string.ed_share_failed);
        }
    }

    private void moveCursor(boolean forward) {
        int a = Math.max(0, editor.getSelectionStart());
        int b = Math.max(0, editor.getSelectionEnd());
        int offset = a == b ? EditorTools.cursor(editor.getText(), a, forward)
                : forward ? Math.max(a, b) : Math.min(a, b);
        editor.requestFocus();
        editor.setSelection(offset);
        editor.bringPointIntoView(offset);
    }

    private void insert(String text) {
        if (readOnly) return;
        int a = Math.max(0, editor.getSelectionStart());
        int b = Math.max(0, editor.getSelectionEnd());
        int start = Math.min(a, b);
        if (text.length() > MAX_EDIT_BYTES - (editor.length() - Math.abs(a - b))) {
            toast(R.string.ed_too_large);
            return;
        }
        editor.getText().replace(start, Math.max(a, b), text);
        editor.setSelection(Math.min(editor.length(), start + text.length()));
        editor.requestFocus();
    }

    private void paste() {
        if (readOnly) return;
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        android.content.ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0 || clip.getItemAt(0).getText() == null) {
            toast(R.string.ed_no_text);
            return;
        }
        insert(clip.getItemAt(0).getText().toString());
    }

    private boolean canOutdent() {
        int a = Math.max(0, editor.getSelectionStart());
        int b = Math.max(0, editor.getSelectionEnd());
        int start = gutter.offset(gutter.lineAt(Math.min(a, b)));
        int end = Math.max(a, b);
        Editable text = editor.getText();
        for (int i = start; i < text.length() && (i == start || i < end); i++) {
            if (i == start || text.charAt(i - 1) == '\n') {
                if (text.charAt(i) == ' ' || text.charAt(i) == '\t') return true;
            }
        }
        return false;
    }

    private void indent(boolean increase) {
        if (readOnly) return;
        EditorTools.Edit edit = EditorTools.indent(editor.getText(), Math.max(0, editor.getSelectionStart()),
                Math.max(0, editor.getSelectionEnd()), increase);
        if (edit == null) return;
        if (edit.text.length() > MAX_EDIT_BYTES - (editor.length() - (edit.end - edit.start))) {
            toast(R.string.ed_too_large);
            return;
        }
        editor.getText().replace(edit.start, edit.end, edit.text);
        if (edit.caret >= 0) editor.setSelection(edit.caret);
        else editor.setSelection(edit.start, edit.start + edit.text.length());
        editor.requestFocus();
    }

    private void selectSyntax() {
        String[] choices = {getString(R.string.ed_auto), getString(R.string.ed_plain),
                getString(R.string.ed_xml), getString(R.string.ed_code)};
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_syntax)
                .setSingleChoiceItems(choices, syntax, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        syntax = which;
                        highlight();
                        updateTitle();
                        dialog.dismiss();
                    }
                })
                .show();
    }

    private void encodingMenu() {
        if (!isLocalDocument()) {
            if (!readOnly) convertOutput();
            return;
        }
        if (readOnly) {
            pickEncoding();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.encoding)
                .setItems(new String[]{getString(R.string.ed_reopen), getString(R.string.ed_convert_output)},
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                if (which == 0) pickEncoding();
                                else convertOutput();
                            }
                        })
                .show();
    }

    private void toggle(String key, boolean fallback) {
        appearance.edit().putBoolean(key, !appearance.getBoolean(key, fallback)).apply();
        updateTitle();
    }

    private void applyStyles() {
        editor.setTypeface(appearance.getBoolean("mono", true)
                ? android.graphics.Typeface.MONOSPACE : android.graphics.Typeface.DEFAULT);
        editor.setTextSize(Prefs.editorFontSize(this));
        editor.setShowLine(appearance.getBoolean("highlight", true));
        gutter.setVisibility(appearance.getBoolean("numbers", true) ? View.VISIBLE : View.GONE);
        gutter.resize();
        applyPalette();
    }

    private void applyPalette() {
        editor.setBackgroundColor(palette.paper);
        editor.setTextColor(palette.ink);
        editor.setHighlightColor(palette.selection);
        editor.setLineColor(palette.line);
        gutter.setBackgroundColor(palette.paper);
        gutter.setInk(palette.comment);
        find.setHitColor(palette.search);
        if (loaded) {
            editor.removeCallbacks(paintSyntax);
            highlight();
        }
    }

    private void visualStyles() {
        int checked = EditorPalette.indexOf(palettes, palette.key);
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_visual)
                .setSingleChoiceItems(new PaletteAdapter(this, palettes), checked, null)
                .setNeutralButton(R.string.ed_typography, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        textOptions();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int index = ((AlertDialog) dialog).getListView().getCheckedItemPosition();
                        if (index < 0 || index >= palettes.length || palette == palettes[index]) return;
                        palette = palettes[index];
                        appearance.edit().putString("palette", palette.key).apply();
                        applyPalette();
                    }
                })
                .show();
    }

    private void textOptions() {
        final int[] sizes = {9, 10, 11, 12, 14, 16, 18, 20, 22, 24, 26, 28, 30};
        String[] labels = new String[sizes.length];
        int selected = 4;
        int currentSize = Prefs.editorFontSize(this);
        for (int i = 0; i < sizes.length; i++) {
            labels[i] = sizes[i] + " sp";
            if (sizes[i] == currentSize) selected = i;
        }
        View panel = getLayoutInflater().inflate(R.layout.dialog_editor_style, null);
        final Spinner size = panel.findViewById(R.id.style_size);
        size.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
        size.setSelection(selected);
        final android.widget.CheckBox mono = panel.findViewById(R.id.style_mono);
        final android.widget.CheckBox line = panel.findViewById(R.id.style_highlight);
        final android.widget.CheckBox numbers = panel.findViewById(R.id.style_numbers);
        final android.widget.CheckBox colors = panel.findViewById(R.id.style_colors);
        colors.setChecked(appearance.getBoolean("css_colors", true));
        mono.setChecked(appearance.getBoolean("mono", true));
        line.setChecked(appearance.getBoolean("highlight", true));
        numbers.setChecked(appearance.getBoolean("numbers", true));
        new AlertDialog.Builder(this)
                .setTitle(R.string.ed_typography)
                .setView(panel)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Prefs.setEditorFontSize(TextEditorActivity.this, sizes[size.getSelectedItemPosition()]);
                        appearance.edit().putBoolean("mono", mono.isChecked())
                                .putBoolean("highlight", line.isChecked())
                                .putBoolean("numbers", numbers.isChecked())
                                .putBoolean("css_colors", colors.isChecked()).apply();
                        applyStyles();
                    }
                })
                .show();
    }

    private void statistics() {
        final String text = editor.getText().toString();
        final EditorTools.Stats[] result = new EditorTools.Stats[1];
        Ops.runSafe(this, getString(R.string.ed_stats), new Ops.SafeJob() {
            @Override
            public void run(SafeArchive.Progress progress) throws Exception {
                result[0] = new EditorTools.Stats(text);
                progress.check();
            }
        }, new Runnable() {
            @Override
            public void run() {
                new AlertDialog.Builder(TextEditorActivity.this)
                        .setTitle(R.string.ed_stats)
                        .setMessage(getString(R.string.ed_stats_summary, gutter.lines(), result[0].words,
                                result[0].characters, encoding, newline))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.ed_move_line, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                positionInfo();
                            }
                        })
                        .show();
            }
        }, null);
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
        gutter.replace(edit.offset, old.length(), value.length());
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
        EditorInk.clear(text);
        if (length == 0 || length > HIGHLIGHT_LIMIT || syntax == 1) return;
        boolean css = syntax == 0 && name().toLowerCase(Locale.ROOT).endsWith(".css");
        if (css || xml()) {
            boolean html = SourceAction.detect(name(), "") == SourceAction.Kind.HTML;
            EditorInk.markup(text, palette, css, html, appearance.getBoolean("css_colors", true));
        } else if (syntaxEnabled()) {
            int start = 0;
            for (int i = 0; i <= length; i++) {
                if (i == length || text.charAt(i) == '\n') {
                    highlightLine(text, start, i);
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
        if (syntax != 0) return syntax == 3;
        String name = name().toLowerCase(Locale.ROOT);
        String ext = name.substring(name.lastIndexOf('.') + 1);
        return (" java kt c cpp h rs js ts py sh go sql xml html json css yaml yml toml ")
                .contains(" " + ext + " ");
    }

    private void highlightLine(Editable text, int start, int end) {
        int j = start;
        while (j < end) {
            char c = text.charAt(j);
            if (c == '/' && j + 1 < end && text.charAt(j + 1) == '/') {
                EditorInk.color(text, j, end, palette.comment);
                return;
            }
            if (c == '#' && looksPythonLike()) {
                EditorInk.color(text, j, end, palette.comment);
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
                    EditorInk.color(text, j, Math.min(end, k + 1), palette.value);
                    j = k + 1;
                    continue;
                }
            }
            if (Character.isDigit(c)) {
                int k = j;
                while (k < end && (Character.isLetterOrDigit(text.charAt(k)) || text.charAt(k) == '.')) {
                    k++;
                }
                EditorInk.color(text, j, k, palette.number);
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
                    EditorInk.color(text, j, k, palette.tag);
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

    private boolean isLocalDocument() {
        return document != null && document.revision != null;
    }

    private String cursorKey() {
        SafeWrite.Revision rev = document.revision;
        return UUID.nameUUIDFromBytes(path.getBytes(StandardCharsets.UTF_8))
                + ":" + rev.size + ":" + rev.modified;
    }

    private int savedCursor() {
        if (!isLocalDocument()) return 0;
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

    private void saveAs(final Runnable next) {
        if (readOnly || document == null) return;
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(R.string.ed_save_hint);
        input.setText(path == null ? "untitled.txt" : name() + ".new");
        input.selectAll();
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.save_as)
                .setMessage(folder.getPath())
                .setView(input)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                String value = input.getText().toString();
                File target;
                if (PaneTransfer.isLocal(value)) target = new File(value);
                else if (FolderPath.validName(value)) target = new File(folder, value);
                else {
                    input.setError(getString(R.string.folder_path_invalid));
                    return;
                }
                if (!FolderPath.validName(target.getName()) || FileSafety.sidecar(target.getName())) {
                    input.setError(getString(R.string.ed_choose_name));
                    return;
                }
                dialog.dismiss();
                saveTo(target, next);
            }
        });
    }

    private void save(Runnable next) {
        if (readOnly || document == null) return;
        if (isLocalDocument()) saveTo(null, next);
        else saveAs(next);
    }

    private void saveTo(final File destination, final Runnable next) {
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
                folder = document.revision.file.getParentFile();
                history.saved(version);
                highlight();
                updateTitle();
                if (result[0].backup == null) toast(R.string.saved);
                else Toast.makeText(TextEditorActivity.this,
                        getString(R.string.safe_created, result[0].backup.getName()), Toast.LENGTH_LONG).show();
                if (next != null && !history.dirty()) next.run();
            }
        }, null);
    }

    private void guard(final Runnable action) {
        if (!history.dirty()) {
            action.run();
            return;
        }
        AlertDialog.Builder warning = new AlertDialog.Builder(this)
                .setTitle(R.string.unsaved_changes)
                .setMessage(R.string.ed_save_prompt)
                .setNeutralButton(R.string.discard, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        action.run();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null);
        if (readOnly && !protectedSource) {
            warning.setMessage(R.string.ed_unlock_save);
        }
        warning.setPositiveButton(R.string.save, new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                if (readOnly && !protectedSource) {
                    readOnly = false;
                    applyReadOnly(editor.getSelectionStart());
                    updateTitle();
                }
                save(action);
            }
        }).show();
    }

    @Override
    public void onBackPressed() {
        if (find.visible()) {
            find.close();
            return;
        }
        guard(new Runnable() {
            @Override
            public void run() {
                finish();
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (previewDialog != null) previewDialog.dismiss();
        if (isLocalDocument() && loaded && !history.dirty() && editor.getSelectionStart() >= 0) {
            getSharedPreferences("editor_cursors", MODE_PRIVATE).edit()
                    .putInt(cursorKey(), editor.getSelectionStart()).apply();
        }
        if (editor != null) {
            editor.setSelectionListener(null);
            editor.removeCallbacks(paintSyntax);
        }
        if (find != null) find.dispose();
        super.onDestroy();
    }

    private void toast(int res) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show();
    }
}
