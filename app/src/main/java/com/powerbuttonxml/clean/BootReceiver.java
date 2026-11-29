package com.powerbuttonxml.clean;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.text.TextUtils;

/** Restarts the foreground service after reboot when the user enabled it. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        String enabled = Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        String expected = context.getPackageName() + "/" + PowerButtonService.class.getName();
        if (enabled != null) {
            for (String component : enabled.split(":")) {
                if (component.equalsIgnoreCase(expected)) {
                    context.startForegroundService(new Intent(context, PowerButtonService.class));
                    return;
                }
            }
        }
    }
}
