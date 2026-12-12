package com.powerbuttonxml.clean;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;

/**
 * One process-wide bright-screen wake lock shared by the accessibility service
 * (volume-up and incoming-call wake) and the standalone shake service.
 *
 * Keeping a single lock avoids two services extending each other's timeout. The
 * lock is deliberately held for the display's own auto-off interval: releasing
 * it as soon as ACTION_SCREEN_ON arrives made several vendor builds turn the
 * screen off again immediately.
 */
final class ScreenWakeState {
    private static final long MIN_HOLD_MS = 5_000L;
    private static final long MAX_HOLD_MS = 60_000L;
    private static final long DEFAULT_HOLD_MS = 30_000L;

    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static PowerManager.WakeLock wakeLock;
    private static final Runnable release = ScreenWakeState::releaseLock;

    /** Uptime of the last requested wake; used to swallow an accidental key press. */
    static volatile long lastWakeAt;

    private ScreenWakeState() { }

    static long displayHoldMs(Context context) {
        long timeout = DEFAULT_HOLD_MS;
        try {
            timeout = Settings.System.getInt(context.getContentResolver(),
                    Settings.System.SCREEN_OFF_TIMEOUT, (int) DEFAULT_HOLD_MS);
        } catch (RuntimeException ignored) {
            // Fall back to the default if the setting is unavailable.
        }
        return Math.max(MIN_HOLD_MS, Math.min(timeout, MAX_HOLD_MS));
    }

    static void wake(Context context, long holdMs) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (pm == null) {
            return;
        }
        lastWakeAt = SystemClock.uptimeMillis();
        if (pm.isInteractive()) {
            return;
        }
        try {
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(
                        PowerManager.ACQUIRE_CAUSES_WAKEUP
                                | PowerManager.SCREEN_BRIGHT_WAKE_LOCK,
                        "PowerButtonClean:ScreenWake");
                wakeLock.setReferenceCounted(false);
            }
            if (wakeLock.isHeld()) {
                wakeLock.release();
            }
            wakeLock.acquire();
            handler.removeCallbacks(release);
            handler.postDelayed(release, Math.max(MIN_HOLD_MS, holdMs));
        } catch (RuntimeException ignored) {
            // A manufacturer battery policy can reject the lock; the caller's
            // other fallback (for example the system lift-to-wake) still works.
        }
    }

    private static void releaseLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (RuntimeException ignored) {
            // The lock may already have been released during teardown.
        }
    }
}
