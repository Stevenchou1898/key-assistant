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
    // A screen-on broadcast that follows our own wake request by less than this
    // is attributed to the app; anything later is treated as a system wake.
    private static final long WAKE_ATTRIBUTION_MS = 5_000L;

    static final int WAKE_SOURCE_UNKNOWN = 0;
    static final int WAKE_SOURCE_SYSTEM = 1;
    static final int WAKE_SOURCE_APP = 2;

    // Incoming calls need a lock of their own. wake() intentionally does
    // nothing while the display is already on, but on ColorOS the screen-off
    // timer can fire a few hundred milliseconds after RINGING starts, while
    // InCallUI is still coming up. The call lock is therefore acquired even
    // when interactive and stays held for the whole ring.
    private static final long CALL_WAKE_MAX_MS = 120_000L;

    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static PowerManager.WakeLock wakeLock;
    private static PowerManager.WakeLock callWakeLock;
    private static final Runnable release = ScreenWakeState::releaseLock;
    private static final Runnable releaseCall = ScreenWakeState::releaseCallLock;

    /** Uptime of the last requested wake; used to swallow an accidental key press. */
    static volatile long lastWakeAt;

    /** Uptime of the last wake request that actually had to light the display. */
    private static volatile long lastAppWakeAt;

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
        long requestedAt = lastWakeAt;
        lastAppWakeAt = requestedAt;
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
            if (lastAppWakeAt == requestedAt) {
                lastAppWakeAt = 0L;
            }
        }
    }

    /**
     * Keeps the display awake for the whole incoming-call ring, including when
     * the screen happened to be on at the RINGING transition. Released as soon
     * as the call is answered, rejected, or missed. The timeout is only a
     * safety net in case no further telephony state arrives; the call listener
     * normally releases the lock itself.
     */
    static void holdForCall(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (pm == null) {
            return;
        }
        lastWakeAt = SystemClock.uptimeMillis();
        long requestedAt = lastWakeAt;
        lastAppWakeAt = requestedAt;
        try {
            if (callWakeLock == null) {
                callWakeLock = pm.newWakeLock(
                        PowerManager.ACQUIRE_CAUSES_WAKEUP
                                | PowerManager.SCREEN_BRIGHT_WAKE_LOCK,
                        "PowerButtonClean:CallWake");
                callWakeLock.setReferenceCounted(false);
            }
            if (!callWakeLock.isHeld()) {
                callWakeLock.acquire();
            }
            handler.removeCallbacks(releaseCall);
            handler.postDelayed(releaseCall, CALL_WAKE_MAX_MS);
        } catch (RuntimeException ignored) {
            // A manufacturer battery policy can reject the lock; call wake
            // then falls back to whatever InCallUI itself is allowed to do.
            if (lastAppWakeAt == requestedAt) {
                lastAppWakeAt = 0L;
            }
        }
    }

    static void releaseCallWake() {
        handler.removeCallbacks(releaseCall);
        releaseCallLock();
    }

    private static void releaseCallLock() {
        try {
            if (callWakeLock != null && callWakeLock.isHeld()) {
                callWakeLock.release();
            }
        } catch (RuntimeException ignored) {
            // The lock may already have been released during teardown.
        }
    }

    /**
     * Attributes a screen-on broadcast and remembers the result for the
     * persistent notification. A wake requested by any of our services is
     * consumed here so a later system wake is not misreported.
     */
    static int recordScreenOn(Context context) {
        long now = SystemClock.uptimeMillis();
        long requestedAt = lastAppWakeAt;
        int source = requestedAt > 0L && now >= requestedAt
                && now - requestedAt <= WAKE_ATTRIBUTION_MS
                ? WAKE_SOURCE_APP : WAKE_SOURCE_SYSTEM;
        lastAppWakeAt = 0L;
        Prefs.setWakeSource(context, source);
        return source;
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
