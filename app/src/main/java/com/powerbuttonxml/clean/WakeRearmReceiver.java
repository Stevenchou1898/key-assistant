package com.powerbuttonxml.clean;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Receives the while-idle alarm that refreshes shake-to-wake's sensor triggers.
 *
 * ColorOS sleep standby can take the sensor hub away from third-party clients
 * while the phone is asleep, and Doze ignores the service's partial wake lock.
 * An alarm is the only component that still runs in long idle, so the shake
 * service schedules this receiver every ten minutes while the screen is off.
 * The receiver is a thin forwarder: the service owns the sensor state and
 * reschedules the next alarm.
 */
public class WakeRearmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null
                || !"com.powerbuttonxml.clean.action.WAKE_REARM".equals(intent.getAction())) {
            return;
        }
        ShakeWakeService.rearmFromAlarm(context);
    }
}
