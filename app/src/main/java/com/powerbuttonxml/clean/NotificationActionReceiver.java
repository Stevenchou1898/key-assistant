package com.powerbuttonxml.clean;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Handles the immutable PendingIntents attached to notification actions. */
public class NotificationActionReceiver extends BroadcastReceiver {
    public static final String ACTION_SCREEN_OFF =
            "com.powerbuttonxml.clean.notification.SCREEN_OFF";
    public static final String ACTION_POWER_MENU =
            "com.powerbuttonxml.clean.notification.POWER_MENU";
    public static final String ACTION_VOLUME_UP =
            "com.powerbuttonxml.clean.notification.VOLUME_UP";
    public static final String ACTION_VOLUME_DOWN =
            "com.powerbuttonxml.clean.notification.VOLUME_DOWN";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        switch (intent.getAction()) {
            case ACTION_SCREEN_OFF:
                PowerButtonService.performQuickAction(context, Prefs.SCREEN_OFF);
                break;
            case ACTION_POWER_MENU:
                PowerButtonService.performQuickAction(context, Prefs.POWER_MENU);
                break;
            case ACTION_VOLUME_UP:
                PowerButtonService.adjustVolume(context, true);
                break;
            case ACTION_VOLUME_DOWN:
                PowerButtonService.adjustVolume(context, false);
                break;
            default:
                break;
        }
    }
}
