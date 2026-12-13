package com.powerbuttonxml.clean;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Boot/update hook.
 *
 * An AccessibilityService cannot be started with startService/startForegroundService;
 * it is bound exclusively by the system. Android's AccessibilityManagerService
 * automatically rebinds every enabled accessibility service after BOOT_COMPLETED
 * and after the package is replaced, so volume-key mapping and shake-to-wake come
 * back on their own. The previous implementation called startForegroundService on
 * the service, which is invalid for an accessibility service and could throw on
 * Android 12+; that call has been removed.
 *
 * On several OEM skins the app process still needs the vendor "autostart"
 * permission to stay alive for the notification toolbar and sensor listening; the
 * in-app Reliability section links to that settings page. This receiver is kept so
 * the app is registered for boot broadcasts once the user whitelists it.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // The system rebinds the enabled accessibility service on its own. Arm
        // the periodic health check as well, so a service that stays disabled
        // (for example after an OEM update) produces a notification instead of
        // failing silently.
        ServiceWatchdog.ensureChannel(context);
        ServiceWatchdog.schedule(context);
        // The screen that is on after a boot was lit by the system, not by a
        // wake request from a previous process.
        Prefs.setWakeSource(context, ScreenWakeState.WAKE_SOURCE_SYSTEM);
        // The accessibility service is rebound by the system, but shake must
        // not depend on that binding.
        if (Prefs.shakeLevel(context) > 0) {
            ShakeWakeService.start(context);
        }
    }
}