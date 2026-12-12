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

    private ServiceNotification() { }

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

    static Notification build(Context context, boolean accessibilityOff) {
        ensureChannel(context);
        Context strings = LocaleHelper.wrap(context);
        Intent openApp = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(context, 0, openApp,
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

        return builder
                .setSmallIcon(R.drawable.ic_stat_power)
                .setContentTitle(strings.getString(R.string.notification_title))
                .setContentText(strings.getString(accessibilityOff
                        ? R.string.notification_text_accessibility_off
                        : R.string.notification_text))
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

    static void startForeground(Service service, boolean accessibilityOff) {
        Notification notification = build(service, accessibilityOff);
        if (Build.VERSION.SDK_INT >= 34) {
            service.startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            service.startForeground(NOTIFICATION_ID, notification);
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
