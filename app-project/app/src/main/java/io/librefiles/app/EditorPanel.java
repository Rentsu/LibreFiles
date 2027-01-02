package io.librefiles.app;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.ScrollView;

/** Keep search reachable on short screens without covering the entire document. */
public final class EditorPanel extends ScrollView {
    public EditorPanel(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        if (MeasureSpec.getMode(heightSpec) == MeasureSpec.AT_MOST) {
            int available = MeasureSpec.getSize(heightSpec);
            int target = getResources().getDimensionPixelSize(R.dimen.touch_target);
            int limit = Math.max(0, Math.min(available - target, Math.max(2 * target, available / 2)));
            heightSpec = MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST);
        }
        super.onMeasure(widthSpec, heightSpec);
    }
}
