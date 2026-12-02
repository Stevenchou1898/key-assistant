package com.powerbuttonxml.clean;

import android.content.Context;
import android.content.SharedPreferences;

/** Single source of truth for local-only user settings. */
public final class Prefs {
    public static final int SCREEN_OFF = 1;
    public static final int POWER_MENU = 2;
    public static final int NO_ACTION = 3;
    public static final int LANGUAGE_SYSTEM = 0;
    public static final int LANGUAGE_ZH = 1;
    public static final int LANGUAGE_EN = 2;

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

    public static int shakeLevel(Context context) {
        return get(context).getInt("shake_level", 0);
    }

    public static boolean enhancedMode(Context context) {
        return get(context).getBoolean("enhanced_mode", false);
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
}
