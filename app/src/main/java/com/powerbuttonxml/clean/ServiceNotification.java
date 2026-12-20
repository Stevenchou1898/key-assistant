package com.powerbuttonxml.clean;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.widget.RemoteViews;

/**
 * Builds the single persistent notification shared by the accessibility service
 * and the standalone shake service.
 *
 * Exactly one of the two services owns this notification at a time. The shake
 * service owns it whenever shake-to-wake is enabled, so the fallback keeps a
 * foreground service (and therefore the sensor listener) alive even after the
 * accessibility service has been revoked by the system.
 */
final class ServiceNotification {
    static final String CHANNEL_ID = "power_button_service";
    static final int NOTIFICATION_ID = 1001;

    static final int STATE_NORMAL = 0;
    static final int STATE_ACCESSIBILITY_DISABLED = 1;
    static final int STATE_SERVICE_STOPPED = 2;
    static final int STATE_POWER_SAVER = 3;

    // Process-local watchdog state. The accessibility-disabled case is derived
    // from Settings on every build, so only the "enabled but not bound" state
    // needs to be carried here.
    private static volatile int issueState = STATE_NORMAL;

    private ServiceNotification() { }

    static void setIssueState(Context context, int state) {
        issueState = state;
        refresh(context);
    }

    static void clearIssue(Context context) {
        issueState = STATE_NORMAL;
    }

    /** Re-renders the notification through whichever service currently owns it. */
    static void refresh(Context context) {
        if (ShakeWakeService.isRunning()) {
            ShakeWakeService.updateNotification(context);
        } else if (PowerButtonService.isRunning()) {
            PowerButtonService.updateNotification(context);
        }
    }

    static void ensureChannel(Context context) {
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
                strings.getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(strings.getString(R.string.notification_channel_desc));
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    static Notification build(Context context) {
        ensureChannel(context);
        Context strings = LocaleHelper.wrap(context);
        int state = issueState;
        if (!SystemUtils.isAccessibilityEnabled(context)) {
            state = STATE_ACCESSIBILITY_DISABLED;
        } else if (state == STATE_NORMAL && Prefs.shakeLevel(context) > 0) {
            PowerManager pm = (PowerManager) context.getSystemService(
                    Context.POWER_SERVICE);
            if (pm != null && pm.isPowerSaveMode()) {
                // Power saving suspends lift-to-wake and force-releases the
                // partial wake lock, so shake stops until charging or the mode
                // is turned off.
                state = STATE_POWER_SAVER;
            }
        }
        Intent contentTarget;
        if (state == STATE_NORMAL) {
            contentTarget = new Intent(context, MainActivity.class);
        } else if (state == STATE_POWER_SAVER) {
            contentTarget = new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS);
        } else {
            // The warning is actionable: tapping the notification opens the
            // accessibility page where the user can restore the service.
            contentTarget = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        }
        contentTarget.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(context, 0, contentTarget,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(context, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(context);
        }
        RemoteViews compactViews = new RemoteViews(
                context.getPackageName(), R.layout.notification_actions_compact);
        RemoteViews expandedViews = new RemoteViews(
                context.getPackageName(), R.layout.notification_actions_expanded);

        bindAction(context, compactViews, expandedViews,
                R.id.notification_screen_off, R.id.notification_screen_off_action,
                R.drawable.ic_action_screen_off, NotificationActionReceiver.ACTION_SCREEN_OFF, 1);
        bindAction(context, compactViews, expandedViews,
                R.id.notification_power_menu, R.id.notification_power_menu_action,
                R.drawable.ic_action_power, NotificationActionReceiver.ACTION_POWER_MENU, 2);
        bindAction(context, compactViews, expandedViews,
                R.id.notification_volume_down, R.id.notification_volume_down_action,
                R.drawable.ic_action_volume_down, NotificationActionReceiver.ACTION_VOLUME_DOWN, 3);
        bindAction(context, compactViews, expandedViews,
                R.id.notification_volume_up, R.id.notification_volume_up_action,
                R.drawable.ic_action_volume_up, NotificationActionReceiver.ACTION_VOLUME_UP, 4);

        String wakeSource = strings.getString(wakeSourceLabel(Prefs.wakeSource(context)));
        compactViews.setTextViewText(R.id.notification_wake_source, wakeSource);
        expandedViews.setTextViewText(R.id.notification_wake_source, wakeSource);

        int titleRes = R.string.notification_title;
        int textRes = R.string.notification_text;
        if (state == STATE_ACCESSIBILITY_DISABLED) {
            titleRes = R.string.notification_title_accessibility_off;
            textRes = R.string.notification_text_accessibility_off;
        } else if (state == STATE_SERVICE_STOPPED) {
            titleRes = R.string.watchdog_stopped_title;
            textRes = R.string.watchdog_stopped_text;
        } else if (state == STATE_POWER_SAVER) {
            titleRes = R.string.notification_title_power_saver;
            textRes = R.string.notification_text_power_saver;
        }

        return builder
                .setSmallIcon(R.drawable.ic_stat_power)
                .setContentTitle(strings.getString(titleRes))
                .setContentText(strings.getString(textRes))
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setDefaults(0)
                .setSound(null)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setPriority(Notification.PRIORITY_LOW)
                .setStyle(new Notification.DecoratedCustomViewStyle())
                .setCustomContentView(compactViews)
                .setCustomBigContentView(expandedViews)
                .build();
    }

    static void startForeground(Service service) {
        Notification notification = build(service);
        if (Build.VERSION.SDK_INT >= 34) {
            service.startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            service.startForeground(NOTIFICATION_ID, notification);
        }
    }

    private static int wakeSourceLabel(int source) {
        switch (source) {
            case ScreenWakeState.WAKE_SOURCE_APP:
                return R.string.notification_wake_source_app;
            default:
                // Before the first observed screen-on, the display cannot have
                // been lit by a request from this process, so report system.
                return R.string.notification_wake_source_system;
        }
    }

    private static void bindAction(Context context, RemoteViews compactViews,
            RemoteViews expandedViews, int iconViewId, int expandedClickViewId,
            int icon, String action, int requestCode) {
        Intent intent = new Intent(context, NotificationActionReceiver.class);
        intent.setAction(action);
        intent.setPackage(context.getPackageName());
        PendingIntent pendingIntent = PendingIntent.getBroadcast(context, requestCode,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        compactViews.setImageViewResource(iconViewId, icon);
        compactViews.setOnClickPendingIntent(iconViewId, pendingIntent);
        expandedViews.setImageViewResource(iconViewId, icon);
        expandedViews.setOnClickPendingIntent(expandedClickViewId, pendingIntent);
    }
}
