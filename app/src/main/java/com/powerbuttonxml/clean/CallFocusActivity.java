package com.powerbuttonxml.clean;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.WindowManager;

/**
 * Transparent, touch-through window that takes window focus away from the
 * vendor in-call UI for the duration of the ring.
 *
 * On ColorOS 14 the vendor InCallUI acquires a PROXIMITY_SCREEN_OFF wake lock
 * as soon as its activity starts, and the sensor reports "near" even when the
 * phone lies untouched on a table. The display is then force-suspended about
 * 70 ms after RINGING and every wake request afterwards (wake lock or
 * turnScreenOn activity) is refused until the call ends. That wake lock is
 * only held while the vendor activity has window focus, so this window sits
 * above it and takes focus away; FLAG_NOT_TOUCHABLE lets taps fall through to
 * the system answer/reject controls, and KEEP_SCREEN_ON holds the panel once
 * it has been lit. The window keeps re-fronting itself because InCallUI
 * re-requests focus on its own updates.
 */
public class CallFocusActivity extends Activity {
    private static final long MAX_LIFETIME_MS = 75_000L;
    // The vendor call UI enables its proximity lock about 100 ms after it gains
    // window focus, so regaining focus has to happen immediately, with one
    // second-chance attempt in case the first start loses the race.
    private static final long REFOCUS_RETRY_MS = 100L;
    private static final long STATE_LOG_INTERVAL_MS = 2_000L;

    private static CallFocusActivity instance;
    // Once the call leaves RINGING every retry path must stay silent; without
    // this flag the focus-loss handler restarts the window after finish() and
    // it would keep re-creating itself after the call ended.
    private static volatile boolean stopped;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable finishTask = this::finish;
    private final Runnable refocusTask = this::refocus;
    private final Runnable refocusFallbackTask = () -> {
        if (!stopped) {
            start(CallFocusActivity.this);
        }
    };
    private final Runnable stateLogTask = new Runnable() {
        @Override
        public void run() {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            WakeTrace.log(CallFocusActivity.this, "call focus window interactive="
                    + (pm != null && pm.isInteractive()));
            handler.postDelayed(this, STATE_LOG_INTERVAL_MS);
        }
    };

    /** Starts a ring session; the only entry point that may revive the window. */
    static void begin(Context context) {
        stopped = false;
        start(context);
    }

    static void start(Context context) {
        if (stopped) {
            return;
        }
        try {
            Intent intent = new Intent(context, CallFocusActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            context.startActivity(intent);
        } catch (RuntimeException e) {
            WakeTrace.log(context, "call focus start blocked: "
                    + e.getClass().getSimpleName());
        }
    }

    static void stop() {
        stopped = true;
        CallFocusActivity activity = instance;
        if (activity != null) {
            activity.handler.post(activity::finish);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;
        WindowManager.LayoutParams params = getWindow().getAttributes();
        params.width = WindowManager.LayoutParams.MATCH_PARENT;
        params.height = WindowManager.LayoutParams.MATCH_PARENT;
        params.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            params.flags |= WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON;
        }
        getWindow().setAttributes(params);
        WakeTrace.log(this, "call focus window shown");
        handler.postDelayed(finishTask, MAX_LIFETIME_MS);
        handler.postDelayed(stateLogTask, STATE_LOG_INTERVAL_MS);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        WakeTrace.log(this, "call focus hasFocus=" + hasFocus);
        handler.removeCallbacks(refocusTask);
        handler.removeCallbacks(refocusFallbackTask);
        if (!hasFocus && !stopped) {
            handler.post(refocusTask);
            handler.postDelayed(refocusFallbackTask, REFOCUS_RETRY_MS);
        }
    }

    private void refocus() {
        if (stopped) {
            return;
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        WakeTrace.log(this, "call focus refocus interactive="
                + (pm != null && pm.isInteractive()));
        // The accessibility service is exempt from background-activity-start
        // restrictions, so prefer it when available.
        PowerButtonService.bringCallFocusFront();
        start(this);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (instance == this) {
            instance = null;
        }
        WakeTrace.log(this, "call focus window hidden");
        super.onDestroy();
    }
}
