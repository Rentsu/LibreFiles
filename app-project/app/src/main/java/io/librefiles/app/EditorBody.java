package io.librefiles.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.Layout;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.widget.EditText;
import android.widget.OverScroller;

/** A single scroll surface. EditText still owns taps, long presses, selection and IME input. */
public final class EditorBody extends EditText {
    private final Paint active = new Paint();
    private final OverScroller momentum;
    private final int slop;
    private final int minVelocity;
    private final int maxVelocity;
    private VelocityTracker tracker;
    private MotionEvent pendingDown;
    private boolean ownsTouch;
    private boolean showLine = true;
    private Runnable selectionListener;
    private boolean horizontal;
    private boolean dragging;
    private float downX;
    private float downY;
    private int startX;
    private int startY;
    private int maxX;
    private int maxY;

    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            if (pendingDown == null) return;
            handOffToEditor();
            // Use the native selection menu, without scheduling a second long press.
            cancelLongPress();
            performLongClick();
        }
    };

    public EditorBody(Context context, AttributeSet attrs) {
        super(context, attrs);
        active.setColor(context.getColor(Prefs.darkTheme(context)
                ? R.color.ed_current_dark : R.color.ed_current_light));
        ViewConfiguration config = ViewConfiguration.get(context);
        slop = config.getScaledTouchSlop();
        minVelocity = config.getScaledMinimumFlingVelocity();
        maxVelocity = config.getScaledMaximumFlingVelocity();
        momentum = new OverScroller(context);
    }

    boolean isScrolling() {
        return dragging || !momentum.isFinished();
    }

    void setSelectionListener(Runnable listener) {
        selectionListener = listener;
    }

    void setLineColor(int color) {
        active.setColor(color);
        invalidate();
    }

    void setShowLine(boolean value) {
        showLine = value;
        invalidate();
    }

    @Override
    public void setHorizontallyScrolling(boolean enabled) {
        horizontal = enabled;
        stopMotion();
        super.setHorizontallyScrolling(enabled);
        setHorizontalScrollBarEnabled(enabled);
        if (!enabled && getScrollX() != 0) scrollTo(0, getScrollY());
    }

    private void stopMotion() {
        if (momentum != null) momentum.forceFinished(true);
        finishTouch();
    }

    private void clearPendingTap() {
        if (pendingDown == null) return;
        removeCallbacks(longPress);
        pendingDown.recycle();
        pendingDown = null;
    }

    private void finishTouch() {
        clearPendingTap();
        if (tracker != null) tracker.recycle();
        tracker = null;
        dragging = false;
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        stopMotion();
        super.onSizeChanged(width, height, oldWidth, oldHeight);
    }

    @Override
    protected void onDetachedFromWindow() {
        stopMotion();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onTextChanged(CharSequence text, int start, int before, int count) {
        stopMotion();
        super.onTextChanged(text, start, before, count);
    }

    @Override
    protected void onSelectionChanged(int start, int end) {
        super.onSelectionChanged(start, end);
        if (selectionListener != null) selectionListener.run();
        if (momentum != null) momentum.forceFinished(true);
        invalidate();
    }

    private void handOffToEditor() {
        MotionEvent down = pendingDown;
        pendingDown = null;
        removeCallbacks(longPress);
        finishTouch();
        ownsTouch = false;
        super.onTouchEvent(down);
        down.recycle();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            boolean braking = !momentum.isFinished();
            stopMotion();
            ownsTouch = isEnabled() && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER;
            if (!ownsTouch) return super.onTouchEvent(event);

            tracker = VelocityTracker.obtain();
            tracker.addMovement(event);
            downX = event.getX();
            downY = event.getY();
            startX = getScrollX();
            startY = getScrollY();
            // A finger stopping a fling is not a request to reposition the caret.
            if (!braking) {
                pendingDown = MotionEvent.obtain(event);
                postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
            }
            return true;
        }
        if (!ownsTouch) return super.onTouchEvent(event);
        // A resize, edit or second pointer can cancel the gesture before its final UP.
        if (tracker == null) return true;

        tracker.addMovement(event);
        float dx = downX - event.getX();
        float dy = downY - event.getY();
        boolean moved = Math.max(Math.abs(dx), Math.abs(dy)) > slop;
        if (action == MotionEvent.ACTION_MOVE && (dragging || moved)) {
            if (!dragging) beginDrag(dx);
            int x = horizontal ? EditorScroll.bound(startX + Math.round(dx), maxX) : 0;
            int y = EditorScroll.bound(startY + Math.round(dy), maxY);
            scrollTo(x, y);
        } else if (action == MotionEvent.ACTION_UP) {
            if (pendingDown != null && !moved) {
                handOffToEditor();
                return super.onTouchEvent(event);
            }
            if (dragging) fling();
            finishTouch();
        } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
            finishTouch();
        }
        return true;
    }

    private void beginDrag(float dx) {
        // Consume swipes even at a scroll boundary and when text is already selected.
        clearPendingTap();
        dragging = true;
        Layout layout = getLayout();
        int height = getHeight() - getTotalPaddingTop() - getTotalPaddingBottom();
        maxY = layout == null ? startY : EditorScroll.limit(layout.getHeight(), height);
        maxX = horizontal && layout != null && Math.abs(dx) > slop ? rightEdge(layout, height) : startX;
    }

    private int rightEdge(Layout layout, int height) {
        int width = getWidth() - getTotalPaddingLeft() - getTotalPaddingRight();
        int first = layout.getLineForVertical(startY);
        int last = layout.getLineForVertical(startY + height);
        float edge = 0;
        for (int row = first; row <= last; row++) {
            edge = Math.max(edge, layout.getLineRight(row));
        }
        return Math.max(startX, EditorScroll.limit((int) Math.ceil(edge), width));
    }

    private void fling() {
        tracker.computeCurrentVelocity(1000, maxVelocity);
        int x = Math.round(-tracker.getXVelocity());
        int y = Math.round(-tracker.getYVelocity());
        if (maxX == 0 || Math.abs(x) < minVelocity) x = 0;
        if (maxY == 0 || Math.abs(y) < minVelocity) y = 0;
        if (x == 0 && y == 0) return;
        momentum.fling(getScrollX(), getScrollY(), x, y, 0, maxX, 0, maxY);
        postInvalidateOnAnimation();
    }

    @Override
    public void computeScroll() {
        super.computeScroll();
        if (momentum != null && momentum.computeScrollOffset()) {
            scrollTo(momentum.getCurrX(), momentum.getCurrY());
            if (!momentum.isFinished()) postInvalidateOnAnimation();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        Layout layout = getLayout();
        int cursor = getSelectionStart();
        if (showLine && layout != null && cursor >= 0 && cursor == getSelectionEnd()) {
            int row = layout.getLineForOffset(cursor);
            int top = getTotalPaddingTop() + layout.getLineTop(row);
            int bottom = getTotalPaddingTop() + layout.getLineBottom(row);
            canvas.drawRect(getScrollX(), top, getScrollX() + getWidth(), bottom, active);
        }
        super.onDraw(canvas);
    }
}
