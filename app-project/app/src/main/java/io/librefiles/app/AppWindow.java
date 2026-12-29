package io.librefiles.app;

import android.app.Activity;
import android.graphics.Insets;
import android.os.Build;
import android.view.View;
import android.view.WindowInsets;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/** Framework-only window support. Older releases keep their existing layout and Back handling. */
final class AppWindow {
    private AppWindow() {
    }

    static void apply(Activity activity) {
        if (Build.VERSION.SDK_INT < 35) return;
        final View content = activity.findViewById(android.R.id.content);
        final int left = content.getPaddingLeft();
        final int top = content.getPaddingTop();
        final int right = content.getPaddingRight();
        final int bottom = content.getPaddingBottom();
        content.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(left + safe.left, top + safe.top,
                        right + safe.right, bottom + safe.bottom);
                return WindowInsets.CONSUMED;
            }
        });
        content.requestApplyInsets();
    }

    static void registerBack(Activity activity) {
        if (Build.VERSION.SDK_INT >= 33) BackBridge.register(activity);
    }

    private static final class BackBridge {
        static void register(final Activity activity) {
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, new OnBackInvokedCallback() {
                        @Override
                        public void onBackInvoked() {
                            activity.onBackPressed();
                        }
                    });
        }
    }
}
