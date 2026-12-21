package com.powerbuttonxml.clean;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.WindowManager;

/**
 * Invisible activity that asks the window manager to turn the display on.
 *
 * Android 15 (and ColorOS 14) restrict {@code TURN_SCREEN_ON} to a signature /
 * privileged app-op whitelist, so a third-party wake lock with
 * {@code ACQUIRE_CAUSES_WAKEUP} is silently ignored: the vibration motor and
 * the ringtone continue while the panel stays black, and the display only
 * comes back when the system itself wakes for the missed-call notification.
 *
 * An activity with {@code setTurnScreenOn(true)} is the supported path for
 * alarms and incoming calls. It is not gated by that app-op. The activity is
 * translucent, not focusable and not touchable, so the in-call UI underneath
 * keeps the focus and receives the answer gesture, and it finishes by itself
 * after a short moment; the screen is kept awake afterwards by the normal
 * partial/bright wake locks and the display timeout.
 */
public class WakeActivity extends Activity {
    private static final String TAG = "PowerButtonClean";
    // Long enough for the window manager to apply the wake and for the panel to
    // ramp up, short enough not to sit on top of the in-call screen.
    private static final long FINISH_DELAY_MS = 800L;

    private static volatile boolean showing;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable finishTask = this::finish;

    static boolean isShowing() {
        return showing;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        showing = true;
        WindowManager.LayoutParams params = getWindow().getAttributes();
        // 1x1 transparent surface: nothing is drawn, but the window still goes
        // through the normal "activity became visible" path that turns the
        // screen on.
        params.width = 1;
        params.height = 1;
        params.gravity = android.view.Gravity.TOP | android.view.Gravity.START;
        params.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        getWindow().setAttributes(params);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        Log.i(TAG, "wake activity shown powerSave=" + SystemUtils.isPowerSaveMode(this));
        WakeTrace.log(this, "wake activity shown");
        handler.postDelayed(finishTask, FINISH_DELAY_MS);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(finishTask);
        showing = false;
        super.onDestroy();
    }
}
