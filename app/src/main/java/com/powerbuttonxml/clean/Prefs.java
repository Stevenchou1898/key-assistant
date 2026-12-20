package com.powerbuttonxml.clean;

import android.content.Context;
import android.content.SharedPreferences;

/** Single source of truth for local-only user settings. */
public final class Prefs {
    public static final int SCREEN_OFF = 1;
    public static final int POWER_MENU = 2;
    public static final int NO_ACTION = 3;
    public static final int DOUBLE_NONE = 0;
    public static final int FLASHLIGHT = 4;
    public static final int CAMERA = 5;
    public static final int LANGUAGE_SYSTEM = 0;
    public static final int LANGUAGE_ZH = 1;
    public static final int LANGUAGE_EN = 2;
    public static final String DEFAULT_BLUETOOTH_TARGET = "com.xs.fm.lite";

    private Prefs() { }

    private static SharedPreferences get(Context context) {
        Context appContext = context.getApplicationContext();
        return (appContext == null ? context : appContext)
                .getSharedPreferences("power_button_clean", Context.MODE_PRIVATE);
    }

    public static int language(Context context) {
        return get(context).getInt("language", LANGUAGE_SYSTEM);
    }

    public static void setLanguage(Context context, int value) {
        get(context).edit().putInt("language", value).apply();
    }

    public static int volumeUp(Context context) {
        return get(context).getInt("volume_up", SCREEN_OFF);
    }

    public static int volumeDown(Context context) {
        return get(context).getInt("volume_down", POWER_MENU);
    }

    /** Defaults requested for this build: up toggles torch, down opens camera. */
    public static int volumeUpDouble(Context context) {
        return get(context).getInt("volume_up_double", FLASHLIGHT);
    }

    public static int volumeDownDouble(Context context) {
        return get(context).getInt("volume_down_double", CAMERA);
    }

    public static int shakeLevel(Context context) {
        return get(context).getInt("shake_level", 0);
    }

    public static boolean enhancedMode(Context context) {
        return get(context).getBoolean("enhanced_mode", false);
    }

    /**
     * Shake-to-wake is gated by the proximity sensor while the screen is off so
     * gait in a pocket does not wake the display. On by default; devices without
     * a proximity sensor transparently fall back to ungated waking.
     */
    public static boolean pocketMode(Context context) {
        return get(context).getBoolean("pocket_mode", true);
    }

    public static void setPocketMode(Context context, boolean value) {
        get(context).edit().putBoolean("pocket_mode", value).apply();
    }

    /**
     * Opt-in incoming-call screen wake. Requires READ_PHONE_STATE, so it stays
     * off until the user enables the switch and grants the runtime permission.
     */
    public static boolean wakeOnCall(Context context) {
        return get(context).getBoolean("wake_on_call", false);
    }

    public static void setWakeOnCall(Context context, boolean value) {
        get(context).edit().putBoolean("wake_on_call", value).apply();
    }

    /**
     * Opt-in Bluetooth auto-play. The accessibility service listens for A2DP
     * connections and resumes or opens Tomato Music; it stays off unless the
     * user enables the switch and grants BLUETOOTH_CONNECT.
     */
    public static boolean bluetoothAutoPlay(Context context) {
        return get(context).getBoolean("bluetooth_auto_play", false);
    }

    public static void setBluetoothAutoPlay(Context context, boolean value) {
        get(context).edit().putBoolean("bluetooth_auto_play", value).apply();
    }

    /** Package opened on A2DP connect. Tomato Music stays the default. */
    public static String bluetoothTargetPackage(Context context) {
        return get(context).getString("bluetooth_target_package",
                DEFAULT_BLUETOOTH_TARGET);
    }

    public static void setBluetoothTargetPackage(Context context, String value) {
        get(context).edit().putString("bluetooth_target_package", value).apply();
    }

    /**
     * When enabled, volume up wakes the screen while it is off and is consumed;
     * volume down is left completely native in that state. Volume-key mappings
     * continue to work normally while the screen is on. This is the alternative
     * to shake-to-wake for pocket use.
     */
    public static boolean volumeUpWake(Context context) {
        return get(context).getBoolean("volume_up_wake", false);
    }

    public static void setVolumeUpWake(Context context, boolean value) {
        get(context).edit().putBoolean("volume_up_wake", value).apply();
    }

    public static boolean onboardingComplete(Context context) {
        return get(context).getBoolean("onboarding_complete", false);
    }

    public static void setOnboardingComplete(Context context, boolean complete) {
        get(context).edit().putBoolean("onboarding_complete", complete).apply();
    }

    public static void setVolumeUp(Context context, int value) {
        get(context).edit().putInt("volume_up", value).apply();
    }

    public static void setVolumeDown(Context context, int value) {
        get(context).edit().putInt("volume_down", value).apply();
    }

    public static void setVolumeUpDouble(Context context, int value) {
        get(context).edit().putInt("volume_up_double", value).apply();
    }

    public static void setVolumeDownDouble(Context context, int value) {
        get(context).edit().putInt("volume_down_double", value).apply();
    }

    public static void setShakeLevel(Context context, int value) {
        get(context).edit().putInt("shake_level", value).apply();
    }

    public static void setEnhancedMode(Context context, boolean value) {
        get(context).edit().putBoolean("enhanced_mode", value).apply();
    }

    public static boolean notificationPrompted(Context context) {
        return get(context).getBoolean("notification_prompted", false);
    }

    public static void setNotificationPrompted(Context context, boolean value) {
        get(context).edit().putBoolean("notification_prompted", value).apply();
    }

    /** The user has visited the vendor autostart page; actual state is unreadable. */
    public static boolean autoStartConfirmed(Context context) {
        return get(context).getBoolean("autostart_confirmed", false);
    }

    public static void setAutoStartConfirmed(Context context, boolean value) {
        get(context).edit().putBoolean("autostart_confirmed", value).apply();
    }

    /** Last observed screen-on source, shown in the persistent notification. */
    public static int wakeSource(Context context) {
        return get(context).getInt("wake_source",
                ScreenWakeState.WAKE_SOURCE_UNKNOWN);
    }

    public static void setWakeSource(Context context, int value) {
        get(context).edit().putInt("wake_source", value).apply();
    }

    /** Throttles repeated reliability alerts once the user has dismissed one. */
    public static long watchdogLastAlert(Context context) {
        return get(context).getLong("watchdog_last_alert", 0L);
    }

    public static void setWatchdogLastAlert(Context context, long value) {
        get(context).edit().putLong("watchdog_last_alert", value).apply();
    }

    /** Anchor and best result of the battery-capacity test. */
    public static int batteryAnchorCounter(Context context) {
        return get(context).getInt("battery_anchor_counter", 0);
    }

    public static int batteryAnchorLevel(Context context) {
        return get(context).getInt("battery_anchor_level", 0);
    }

    public static long batteryAnchorAt(Context context) {
        return get(context).getLong("battery_anchor_at", 0L);
    }

    public static void setBatteryAnchor(Context context, int counterUah, int level,
            long elapsedRealtime) {
        get(context).edit()
                .putInt("battery_anchor_counter", counterUah)
                .putInt("battery_anchor_level", level)
                .putLong("battery_anchor_at", elapsedRealtime)
                .apply();
    }

    public static int batteryBestMah(Context context) {
        return get(context).getInt("battery_best_mah", 0);
    }

    public static int batteryBestSpan(Context context) {
        return get(context).getInt("battery_best_span", 0);
    }

    public static long batteryBestAt(Context context) {
        return get(context).getLong("battery_best_at", 0L);
    }

    public static void setBatteryBest(Context context, int mah, int spanPercent, long at) {
        get(context).edit()
                .putInt("battery_best_mah", mah)
                .putInt("battery_best_span", spanPercent)
                .putLong("battery_best_at", at)
                .apply();
    }

    public static void clearBatteryBest(Context context) {
        get(context).edit()
                .remove("battery_best_mah")
                .remove("battery_best_span")
                .remove("battery_best_at")
                .apply();
    }

    /** Measured charge-counter capacity at the last full charge. */
    public static int batteryFullMah(Context context) {
        return get(context).getInt("battery_full_mah", 0);
    }

    public static void setBatteryFullMah(Context context, int value) {
        get(context).edit().putInt("battery_full_mah", value).apply();
    }

    public static void resetBatteryMeasurement(Context context) {
        get(context).edit()
                .remove("battery_anchor_counter")
                .remove("battery_anchor_level")
                .remove("battery_anchor_at")
                .remove("battery_best_mah")
                .remove("battery_best_span")
                .remove("battery_best_at")
                .apply();
    }

    public static int batteryDesignMah(Context context) {
        return get(context).getInt("battery_design_mah", 0);
    }

    public static void setBatteryDesignMah(Context context, int value) {
        get(context).edit().putInt("battery_design_mah", value).apply();
    }
}
