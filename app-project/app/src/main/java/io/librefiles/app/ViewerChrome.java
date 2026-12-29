package io.librefiles.app;

import android.app.Activity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toolbar;

final class ViewerChrome {
    static TextView attach(Activity activity, View body) {
        activity.setContentView(R.layout.viewer_host);
        AppWindow.apply(activity);
        Toolbar toolbar = activity.findViewById(R.id.viewer_toolbar);
        activity.setActionBar(toolbar);
        if (activity.getActionBar() != null) {
            activity.getActionBar().setDisplayHomeAsUpEnabled(true);
            activity.getActionBar().setHomeAsUpIndicator(R.drawable.ic_back);
            activity.getActionBar().setHomeActionContentDescription(R.string.back);
        }
        FrameLayout content = activity.findViewById(R.id.viewer_content);
        content.addView(body);
        return activity.findViewById(R.id.viewer_status);
    }

    private ViewerChrome() {
    }
}
