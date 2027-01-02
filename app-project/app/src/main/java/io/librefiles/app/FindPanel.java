package io.librefiles.app;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Bottom search controls. Older results cannot replace a newer query or document. */
final class FindPanel implements View.OnClickListener {
    private final TextEditorActivity host;
    private final EditText body;
    private final View panel;
    private final EditText query;
    private final EditText replacement;
    private final TextView counter;
    private int hitColor;

    private static final class Hit extends BackgroundColorSpan {
        private final int ink;

        Hit(int color, int ink) {
            super(color);
            this.ink = ink;
        }

        @Override
        public void updateDrawState(TextPaint paint) {
            super.updateDrawState(paint);
            paint.setColor(ink);
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Future<?> task;
    private int generation;
    private boolean regex;
    private boolean whole;
    private boolean exact;
    private boolean writable;
    private EditorSearch hits;
    private int current = -1;

    FindPanel(TextEditorActivity host, EditText body, int color) {
        this.host = host;
        this.body = body;
        hitColor = color;
        panel = host.findViewById(R.id.ed_panel);
        query = host.findViewById(R.id.ed_query);
        replacement = host.findViewById(R.id.ed_replacement);
        counter = host.findViewById(R.id.ed_count);
        for (int id : new int[]{R.id.ed_close, R.id.ed_previous, R.id.ed_next,
                R.id.ed_replace, R.id.ed_all, R.id.ed_options,
                R.id.ed_case_chip, R.id.ed_regex_chip, R.id.ed_word_chip}) {
            host.findViewById(id).setOnClickListener(this);
        }
        query.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable text) {
                refresh();
            }
        });
        query.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int action, android.view.KeyEvent event) {
                if (action != EditorInfo.IME_ACTION_NEXT) return false;
                navigate(false);
                return true;
            }
        });
    }

    void setHitColor(int color) {
        hitColor = color;
    }

    boolean visible() {
        return panel.getVisibility() == View.VISIBLE;
    }

    void open(boolean allowEdit, boolean replace) {
        writable = allowEdit;
        panel.setVisibility(View.VISIBLE);
        host.updateTitle();
        updateChips();
        host.findViewById(R.id.ed_replace).setVisibility(writable ? View.VISIBLE : View.GONE);
        host.findViewById(R.id.ed_all).setVisibility(writable ? View.VISIBLE : View.GONE);
        replacement.setVisibility(writable && replace ? View.VISIBLE : View.GONE);
        int start = body.getSelectionStart();
        int end = body.getSelectionEnd();
        if (start >= 0 && end > start && end - start <= 256 && query.length() == 0) {
            query.setText(body.getText().subSequence(start, end).toString());
        }
        query.requestFocus();
        query.selectAll();
        refresh();
        InputMethodManager input = host.getSystemService(InputMethodManager.class);
        if (input != null) input.showSoftInput(query, InputMethodManager.SHOW_IMPLICIT);
    }

    void close() {
        if (!visible()) return;
        reset();
        InputMethodManager input = host.getSystemService(InputMethodManager.class);
        if (input != null) input.hideSoftInputFromWindow(query.getWindowToken(), 0);
        panel.setVisibility(View.GONE);
        host.updateTitle();
        body.requestFocus();
    }

    void resetDocument() {
        query.setText("");
        replacement.setText("");
    }

    void dispose() {
        reset();
        worker.shutdownNow();
    }

    private void reset() {
        generation++;
        if (task != null) task.cancel(true);
        ui.removeCallbacksAndMessages(null);
        hits = null;
        current = -1;
        Editable text = body.getText();
        for (Hit span : text.getSpans(0, text.length(), Hit.class)) {
            text.removeSpan(span);
        }
        counter.setText("");
        actions(false);
    }

    private void actions(boolean active) {
        host.findViewById(R.id.ed_previous).setEnabled(active);
        host.findViewById(R.id.ed_next).setEnabled(active);
        host.findViewById(R.id.ed_replace).setEnabled(active && writable);
        host.findViewById(R.id.ed_all).setEnabled(active && writable && hits != null && !hits.limited);
    }

    void refresh() {
        if (!visible()) return;
        reset();
        if (query.length() == 0) return;
        final int version = generation;
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                final String needle = query.getText().toString();
                final String text = body.getText().toString();
                final boolean useRegex = regex;
                final boolean wholeWord = whole;
                final boolean matchCase = exact;
                task = worker.submit(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final EditorSearch result = new EditorSearch(text, needle, useRegex, matchCase, wholeWord);
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    if (generation == version) show(result);
                                }
                            });
                        } catch (EditorSearch.Limit | StackOverflowError ex) {
                            error(version, R.string.ed_search_limit);
                        } catch (IllegalArgumentException ex) {
                            error(version, R.string.ed_bad_pattern);
                        }
                    }
                });
            }
        }, 180);
    }

    private void error(final int version, final int message) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (version == generation) query.setError(host.getString(message));
            }
        });
    }

    private void show(EditorSearch result) {
        hits = result;
        if (hits.count == 0) {
            counter.setText(R.string.ed_no_match);
            return;
        }
        Editable text = body.getText();
        for (int i = 0; i < Math.min(hits.count, 512); i++) {
            if (hits.start(i) != hits.end(i)) {
                text.setSpan(new Hit(hitColor, body.getCurrentTextColor()), hits.start(i), hits.end(i),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        actions(true);
        select(hits.nearest(Math.max(0, body.getSelectionStart()), false));
        if (hits.limited) Toast.makeText(host, R.string.ed_bounded_notice, Toast.LENGTH_SHORT).show();
    }

    private void navigate(boolean previous) {
        if (hits != null && hits.count > 0) select(hits.step(current, previous));
    }

    private void select(int index) {
        current = index;
        int start = hits.start(index);
        int end = hits.end(index);
        body.setSelection(start, end);
        body.bringPointIntoView(start);
        counter.setText(host.getString(R.string.ed_count, index + 1, hits.count) + (hits.limited ? "+" : ""));
    }

    @Override
    public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.ed_close) close();
        else if (id == R.id.ed_previous) navigate(true);
        else if (id == R.id.ed_next) navigate(false);
        else if (id == R.id.ed_options) options(view);
        else if (id == R.id.ed_case_chip || id == R.id.ed_regex_chip || id == R.id.ed_word_chip) {
            if (id == R.id.ed_case_chip) exact = !exact;
            if (id == R.id.ed_regex_chip) regex = !regex;
            if (id == R.id.ed_word_chip) whole = !whole;
            updateChips();
            refresh();
        }
        else if (writable && hits != null && hits.count > 0) {
            if (replacement.getVisibility() != View.VISIBLE) {
                replacement.setVisibility(View.VISIBLE);
                replacement.requestFocus();
            } else if (id == R.id.ed_all) {
                final int version = generation;
                new AlertDialog.Builder(host)
                        .setMessage(host.getString(R.string.ed_replace_confirmation, hits.count))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.ed_replace_all, new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                if (version == generation) replace(-1);
                            }
                        })
                        .show();
            } else if (id == R.id.ed_replace) {
                replace(current);
            }
        }
    }

    private void replace(final int index) {
        final EditorSearch result = hits;
        final int version = generation;
        final String value = replacement.getText().toString();
        actions(false);
        task = worker.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    final String inserted = result.replacement(value, index);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (version != generation) return;
                            int start = index == -1 ? 0 : result.start(index);
                            int end = index == -1 ? body.length() : result.end(index);
                            if ((long) body.length() - (end - start) + inserted.length() > SafeWrite.MAX) {
                                replacement.setError(host.getString(R.string.ed_search_limit));
                                actions(true);
                                return;
                            }
                            body.getText().replace(start, end, inserted);
                            body.setSelection(Math.min(body.length(), start + inserted.length()));
                            refresh();
                        }
                    });
                } catch (RuntimeException | StackOverflowError ex) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (generation != version) return;
                            replacement.setError(host.getString(R.string.ed_bad_pattern));
                            actions(true);
                        }
                    });
                }
            }
        });
    }

    private void updateChips() {
        chip(R.id.ed_case_chip, exact);
        chip(R.id.ed_regex_chip, regex);
        chip(R.id.ed_word_chip, whole);
    }

    private void chip(int id, boolean selected) {
        TextView view = host.findViewById(id);
        view.setSelected(selected);
        view.setTypeface(null, selected ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        view.setBackgroundResource(R.drawable.pane_footer_bg);
        view.setActivated(selected);
    }

    private void options(View anchor) {
        PopupMenu menu = new PopupMenu(host, anchor);
        menu.inflate(R.menu.editor_find);
        menu.getMenu().findItem(R.id.ed_whole_word).setChecked(whole);
        menu.getMenu().findItem(R.id.ed_regex).setChecked(regex);
        menu.getMenu().findItem(R.id.ed_match_case).setChecked(exact);
        menu.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
            @Override
            public boolean onMenuItemClick(MenuItem item) {
                int id = item.getItemId();
                if (id == R.id.ed_close_find) {
                    close();
                    return true;
                }
                if (id == R.id.ed_whole_word) whole = !whole;
                if (id == R.id.ed_regex) regex = !regex;
                if (id == R.id.ed_match_case) exact = !exact;
                updateChips();
                refresh();
                return true;
            }
        });
        menu.show();
    }
}
