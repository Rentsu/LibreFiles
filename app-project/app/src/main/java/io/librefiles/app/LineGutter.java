package io.librefiles.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.Layout;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;

/** Draw only the visible logical lines. Wrapped continuations do not consume a number. */
public final class LineGutter extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final LineIndex index = new LineIndex();
    private EditText body;
    private final int inset;
    private int touchY = -1;
    private int anchor;

    public LineGutter(Context context, AttributeSet attrs) {
        super(context, attrs);
        paint.setTextAlign(Paint.Align.RIGHT);
        inset = Icons.dp(context, 8);
    }

    void bind(EditText editor, int color) {
        body = editor;
        paint.setColor(color);
        setOnLongClickListener(new OnLongClickListener() {
            @Override
            public boolean onLongClick(View view) {
                return selectLine();
            }
        });
        body.setOnScrollChangeListener(new OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int x, int y, int oldX, int oldY) {
                if (y != oldY) postInvalidateOnAnimation();
            }
        });
        body.addOnLayoutChangeListener(new OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int l, int t, int r, int b,
                    int oldL, int oldT, int oldR, int oldB) {
                invalidate();
            }
        });
        refresh();
    }

    void setInk(int color) {
        paint.setColor(color);
        invalidate();
    }

    void refresh() {
        anchor = 0;
        index.reset(body.getText());
        resize();
    }

    void replace(int start, int removed, int added) {
        int previous = index.count();
        anchor = 0;
        index.replace(body.getText(), start, removed, added);
        if (previous != index.count()) resize();
        else invalidate();
    }

    void resize() {
        paint.setTypeface(body.getTypeface());
        paint.setTextSize(body.getTextSize() * 0.85f);
        int width = Math.max(Icons.dp(getContext(), 36),
                (int) Math.ceil(paint.measureText(String.valueOf(index.count()))) + 2 * inset);
        if (getLayoutParams().width != width) {
            getLayoutParams().width = width;
            requestLayout();
        }
        invalidate();
    }

    int lineAt(int offset) {
        return index.number(offset);
    }

    int lines() {
        return index.count();
    }

    int offset(int line) {
        return index.start(line);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            touchY = (int) event.getY();
        } else if (event.getActionMasked() == MotionEvent.ACTION_UP
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            touchY = -1;
        }
        return super.onTouchEvent(event);
    }

    private boolean selectLine() {
        Layout layout = body.getLayout();
        if (layout == null) return false;
        int offset = Math.max(0, body.getSelectionStart());
        if (touchY >= 0) {
            int y = touchY + body.getScrollY() - body.getTotalPaddingTop();
            if (y < 0 || y >= layout.getHeight()) return false;
            offset = layout.getLineStart(layout.getLineForVertical(y));
        }
        int line = index.number(offset);
        if (anchor != 0) {
            int[] previous = index.range(anchor, anchor);
            if (previous[0] != body.getSelectionStart() || previous[1] != body.getSelectionEnd()) {
                anchor = 0;
            }
        }
        int[] range = index.range(anchor == 0 ? line : anchor, line);
        body.requestFocus();
        body.setSelection(range[0], range[1]);
        anchor = anchor == 0 ? line : 0;
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (body == null || body.getLayout() == null) return;
        Layout layout = body.getLayout();
        int top = body.getTotalPaddingTop() - body.getScrollY();
        int first = layout.getLineForVertical(-top);
        int last = layout.getLineForVertical(getHeight() - top);
        for (int row = first; row <= last; row++) {
            int offset = layout.getLineStart(row);
            if (index.isStart(offset)) {
                canvas.drawText(String.valueOf(index.number(offset)), getWidth() - inset,
                        top + layout.getLineBaseline(row), paint);
            }
        }
    }
}
