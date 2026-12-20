package com.powerbuttonxml.clean;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;

/**
 * Periodic self-check for the accessibility service.
 *
 * This app only works while the system keeps our AccessibilityService bound.
 * OEM "battery savers" and accidental toggles can disable it; when that happens
 * volume-key remapping and shake-to-wake silently stop and the user is left
 * without their power-button substitute. The system normally rebinds an enabled
 * service after a process kill, so the important state to detect is:
 *
 *   1. the service is disabled in Settings (it will never come back on its own);
 *   2. the service is enabled but still not bound shortly after a process start.
 *
 * A 15-minute inexact alarm wakes this receiver. If the service was merely
 * killed, it is already running by then and the alert is cleared. Alerts are
 * throttled to avoid nagging, and the notification opens either the app or the
 * accessibility settings page.
 */
public class ServiceWatchdog extends BroadcastReceiver {
    public static final String CHANNEL_ID = "reliability_alerts";
    private static final String ACTION_CHECK = "com.powerbuttonxml.clean.WATCHDOG_CHECK";
    private static final String EXTRA_RECHECK = "recheck";
    private static final int ALERT_ID = 1002;
    private static final int REQUEST_ALARM = 10;
    private static final int REQUEST_RECHECK = 11;
    private static final int REQUEST_CONTENT = 12;
    private static final int REQUEST_ENABLE = 13;
    private static final int REQUEST_QUICK = 14;
    private static final long INTERVAL_MS = 10 * 60 * 1000L;
    private static final long RECHECK_DELAY_MS = 90 * 1000L;
    private static final long QUICK_DELAY_MS = 30 * 1000L;
    private static final long ALERT_THROTTLE_MS = 30 * 60 * 1000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || !ACTION_CHECK.equals(intent.getAction())) {
            return;
        }
        try {
            ensureChannel(context);
            // ColorOS power saving can kill the foreground shake service even
            // while its notification is ongoing. Restart it on every health
            // check; the service itself is a no-op when already running.
            if (Prefs.shakeLevel(context) > 0 && !ShakeWakeService.isRunning()) {
                ShakeWakeService.start(context);
            }
            boolean enabled = SystemUtils.isAccessibilityEnabled(context);
            if (!enabled) {
                cancelRecheck(context);
                // Ask the fallback service to re-render its notification text;
                // this also covers a binding loss where onDestroy was skipped.
                ShakeWakeService.updateNotification(context);
                if (ShakeWakeService.isRunning()) {
                    // The ongoing notification is already visible and carries
                    // the warning, so do not post a second alert.
                    ServiceNotification.setIssueState(context,
                            ServiceNotification.STATE_ACCESSIBILITY_DISABLED);
                    clearAlert(context);
                    return;
                }
                notifyStopped(context, false);
                return;
            }
            if (PowerButtonService.isRunning()) {
                cancelRecheck(context);
                ServiceNotification.clearIssue(context);
                clearAlert(context);
                return;
            }
            // Enabled but not bound yet. A fresh process may need a moment, so
            // confirm with one delayed recheck before raising an alert.
            if (!intent.getBooleanExtra(EXTRA_RECHECK, false)) {
                scheduleRecheck(context);
                return;
            }
            if (ShakeWakeService.isRunning()) {
                ServiceNotification.setIssueState(context,
                        ServiceNotification.STATE_SERVICE_STOPPED);
                clearAlert(context);
                return;
            }
            notifyStopped(context, true);
        } catch (RuntimeException ignored) {
            // A watchdog must never crash the app process.
        }
    }

    public static void schedule(Context context) {
        AlarmManager alarmManager =
                (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        PendingIntent pending = PendingIntent.getBroadcast(context, REQUEST_ALARM,
                checkIntent(context, false),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            alarmManager.setInexactRepeating(AlarmManager.RTC,
                    System.currentTimeMillis() + INTERVAL_MS, INTERVAL_MS, pending);
        } catch (SecurityException ignored) {
            // Some heavily restricted builds reject alarms; the app still works
            // while it is running, just without proactive health checks.
        }
    }

    /**
     * One-shot check shortly after the accessibility binding disappears, so a
     * revocation is reported in about half a minute instead of after a full
     * periodic interval.
     */
    public static void scheduleQuickCheck(Context context) {
        AlarmManager alarmManager =
                (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        PendingIntent pending = PendingIntent.getBroadcast(context, REQUEST_QUICK,
                checkIntent(context, false),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC,
                    System.currentTimeMillis() + QUICK_DELAY_MS, pending);
        } catch (SecurityException ignored) {
            // The periodic alarm still covers this case on restricted builds.
        }
    }

    public static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager manager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        Context strings = LocaleHelper.wrap(context);
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                strings.getString(R.string.watchdog_channel),
                NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription(strings.getString(R.string.watchdog_channel_desc));
        channel.setShowBadge(true);
        manager.createNotificationChannel(channel);
    }

    private static Intent checkIntent(Context context, boolean recheck) {
        Intent intent = new Intent(context, ServiceWatchdog.class);
        intent.setAction(ACTION_CHECK);
        intent.putExtra(EXTRA_RECHECK, recheck);
        return intent;
    }

    private static void scheduleRecheck(Context context) {
        AlarmManager alarmManager =
                (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        PendingIntent pending = PendingIntent.getBroadcast(context, REQUEST_RECHECK,
                checkIntent(context, true),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            alarmManager.set(AlarmManager.RTC,
                    System.currentTimeMillis() + RECHECK_DELAY_MS, pending);
        } catch (SecurityException ignored) {
            // Without the recheck we simply skip the alert for this cycle.
        }
    }

    private static void cancelRecheck(Context context) {
        AlarmManager alarmManager =
                (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        Intent intent = checkIntent(context, true);
        PendingIntent pending = PendingIntent.getBroadcast(context, REQUEST_RECHECK,
                intent, PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pending != null) {
            alarmManager.cancel(pending);
            pending.cancel();
        }
    }

    public static void clearAlert(Context context) {
        NotificationManager manager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager != null) {
            manager.cancel(ALERT_ID);
        }
        // A successful rebind proves the setup is healthy again, so the next
        // revocation deserves its own alert instead of being throttled.
        Prefs.setWatchdogLastAlert(context, 0L);
    }

    private static void notifyStopped(Context context, boolean enabledButNotRunning) {
        if (!SystemUtils.isNotificationEnabled(context)) {
            // Nothing can be shown without the runtime permission; the in-app
            // environment checklist is the only fallback.
            return;
        }
        long now = System.currentTimeMillis();
        long last = Prefs.watchdogLastAlert(context);
        if (last > 0 && now - last < ALERT_THROTTLE_MS) {
            return;
        }
        Prefs.setWatchdogLastAlert(context, now);

        NotificationManager manager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        ensureChannel(context);
        Context strings = LocaleHelper.wrap(context);

        Intent openApp = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(context, REQUEST_CONTENT,
                openApp, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent enable = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent enableIntent = PendingIntent.getActivity(context, REQUEST_ENABLE,
                enable, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title = strings.getString(enabledButNotRunning
                ? R.string.watchdog_stopped_title : R.string.watchdog_disabled_title);
        String text;
        if (!enabledButNotRunning && Prefs.shakeLevel(context) > 0) {
            text = strings.getString(R.string.watchdog_disabled_text_fallback);
        } else {
            text = strings.getString(enabledButNotRunning
                    ? R.string.watchdog_stopped_text : R.string.watchdog_disabled_text);
        }

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(context, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(context);
            builder.setPriority(Notification.PRIORITY_DEFAULT);
        }
        builder.setSmallIcon(R.drawable.ic_stat_power)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(contentIntent)
                .addAction(0, strings.getString(R.string.watchdog_enable), enableIntent)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_ERROR);
        manager.notify(ALERT_ID, builder.build());
    }
}
