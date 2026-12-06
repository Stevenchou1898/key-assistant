package com.powerbuttonxml.clean;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.widget.RemoteViews;

/**
 * Foreground accessibility service for volume-key mapping and shake-to-wake.
 *
 * Lifecycle note: the system owns this service. It can be rebound after process
 * death, so all mutable state is reloaded from SharedPreferences in
 * onServiceConnected instead of being trusted from a previous process.
 */
public class PowerButtonService extends AccessibilityService implements SensorEventListener {
    public static final String CHANNEL_ID = "power_button_service";
    private static final int NOTIFICATION_ID = 1001;
    private static final long SHAKE_COOLDOWN_MS = 500L;
    // Two presses of the same volume key within this window count as a double tap.
    private static final long DOUBLE_PRESS_TIMEOUT_MS = 350L;

    // Assigned only for quick-action calls from MainActivity; never used as
    // persistent state. A stale reference is cleared in onDestroy.
    private static volatile PowerButtonService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences preferences;
    private SensorManager sensorManager;
    private Sensor accelerometer;
    private PowerManager.WakeLock shakeWakeLock;
    // Keeps the CPU awake while listening for a shake with the screen off, so a
    // light bump is delivered immediately instead of waiting for the next doze
    // maintenance window. Held only during screen-off shake listening.
    private PowerManager.WakeLock cpuWakeLock;
    private boolean screenOn = true;
    private boolean sensorRegistered;
    private float shakeThreshold = Float.MAX_VALUE;
    private long lastShakeAt;
    private int volumeUpAction = Prefs.SCREEN_OFF;
    private int volumeDownAction = Prefs.POWER_MENU;
    private int volumeUpDoubleAction = Prefs.FLASHLIGHT;
    private int volumeDownDoubleAction = Prefs.CAMERA;
    // Double-tap bookkeeping. The timestamp is reset to 0 after a double action
    // so a third press starts a fresh pair instead of firing again.
    private long lastVolumeUpDownAt;
    private long lastVolumeDownDownAt;
    private Runnable pendingVolumeUpSingle;
    private Runnable pendingVolumeDownSingle;
    private boolean consumeVolumeUpUp;
    private boolean consumeVolumeDownUp;
    private int shakeLevel;
    private boolean enhancedMode;

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(action)) {
                screenOn = true;
                applySensorState();
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                screenOn = false;
                applySensorState();
            }
        }
    };

    // NOTE: do not override attachBaseContext here. Wrapping the base context of
    // an AccessibilityService with createConfigurationContext interferes with the
    // framework's key-event filtering binding on some devices, which broke volume
    // key mapping after a language switch in v1.1.1. The service keeps its original
    // base context; notification strings are localized through a derived context
    // in startInForeground()/createNotificationChannel() instead.

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        preferences = getSharedPreferences("power_button_clean", MODE_PRIVATE);
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener);

        // Key-event filtering is declared entirely in the service XML
        // (canRequestFilterKeyEvents + flagRequestFilterKeyEvents). Do not call
        // setServiceInfo here: rebuilding the info at runtime reset flags on some
        // OEM accessibility managers and stopped volume keys from being routed.
        createNotificationChannel();
        startInForeground();
        // Re-arm the periodic health check; the system may have rebooted since
        // the last time the service was bound.
        ServiceWatchdog.ensureChannel(this);
        ServiceWatchdog.schedule(this);

        sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sensorManager != null) {
            // Prefer the wake-up variant so events are delivered even when the
            // application processor would otherwise be suspended.
            accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true);
            if (accelerometer == null) {
                accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            }
        }
        PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
        if (powerManager != null) {
            // Matches the original mechanism: wake the display, then release the
            // lock automatically so it cannot keep the screen on indefinitely.
            shakeWakeLock = powerManager.newWakeLock(
                    PowerManager.ACQUIRE_CAUSES_WAKEUP
                            | PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                            | PowerManager.ON_AFTER_RELEASE,
                    "PowerButtonClean:ShakeWake");
            cpuWakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "PowerButtonClean:ShakeCpu");
            cpuWakeLock.setReferenceCounted(false);
        }

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        screenOn = pm == null || pm.isInteractive();
        reloadSettings();
        registerScreenReceiver();
    }

    @Override
    public void onDestroy() {
        if (preferences != null) {
            preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener);
        }
        unregisterScreenReceiver();
        unregisterSensor();
        releaseShakeWakeLock();
        releaseCpuWakeLock();
        cancelPendingSingles();
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (instance == this) {
            startInForeground();
        }
    }

    private final SharedPreferences.OnSharedPreferenceChangeListener preferenceListener =
            (sharedPreferences, key) -> handler.post(() -> {
                if (instance == this) {
                    if ("language".equals(key)) {
                        // Only rebuild the notification with localized strings.
                        // The activity already applied the app locale; mutating
                        // this service's own resources or base context is avoided
                        // so key-event filtering stays intact.
                        startInForeground();
                    }
                    reloadSettings();
                }
            });

    private void reloadSettings() {
        if (preferences == null) {
            return;
        }
        volumeUpAction = preferences.getInt("volume_up", Prefs.SCREEN_OFF);
        volumeDownAction = preferences.getInt("volume_down", Prefs.POWER_MENU);
        volumeUpDoubleAction = preferences.getInt("volume_up_double", Prefs.FLASHLIGHT);
        volumeDownDoubleAction = preferences.getInt("volume_down_double", Prefs.CAMERA);
        shakeLevel = preferences.getInt("shake_level", 0);
        enhancedMode = preferences.getBoolean("enhanced_mode", false);
        // Thresholds and sampling rates mirror the original app exactly. The
        // detector triggers when the combined acceleration rises ABOVE gravity by
        // more than the threshold; High 2 (0.1 m/s²) is sensitive enough that a
        // light bump of the table wakes the screen.
        switch (shakeLevel) {
            case 1:
                shakeThreshold = 50.0f;
                break;
            case 2:
                shakeThreshold = 5.0f;
                break;
            case 3:
                shakeThreshold = 6.0f;
                break;
            case 4:
                shakeThreshold = 2.1f;
                break;
            case 5:
                shakeThreshold = 0.1f;
                break;
            default:
                shakeThreshold = Float.MAX_VALUE;
                break;
        }
        applySensorState();
    }

    @Override
    public boolean onKeyEvent(KeyEvent event) {
        if (event == null) {
            return false;
        }
        boolean volumeUp = event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP;
        boolean volumeDown = event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN;
        if (!volumeUp && !volumeDown) {
            return false;
        }
        int action = event.getAction();
        int singleAction = volumeUp ? volumeUpAction : volumeDownAction;
        int doubleAction = volumeUp ? volumeUpDoubleAction : volumeDownDoubleAction;

        // Key repeat means the key is held, not tapped twice. Keep the previous
        // behavior: consume repeats when the app owns the single action, and let
        // the system repeat the normal volume adjustment otherwise.
        if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() > 0) {
            return singleAction != Prefs.NO_ACTION;
        }

        if (action == KeyEvent.ACTION_DOWN) {
            long now = SystemClock.uptimeMillis();
            long lastAt = lastDownAt(volumeUp);
            if (doubleAction != Prefs.DOUBLE_NONE
                    && lastAt > 0L && now - lastAt <= DOUBLE_PRESS_TIMEOUT_MS) {
                // Second tap of a pair: cancel the deferred single action and run
                // the double action instead. Consume this press's key-up too.
                cancelPendingSingle(volumeUp);
                setLastDownAt(volumeUp, 0L);
                setConsumeKeyUp(volumeUp, true);
                performConfiguredAction(doubleAction);
                return true;
            }
            setLastDownAt(volumeUp, now);

            if (singleAction == Prefs.NO_ACTION) {
                // Let the first tap reach the system immediately so the normal
                // volume adjustment is not delayed. A double tap still changes
                // volume by one step; only the second tap is consumed.
                return false;
            }
            if (doubleAction != Prefs.DOUBLE_NONE) {
                // Delay the single action long enough to see whether a second
                // tap arrives, otherwise double-tapping would be impossible.
                schedulePendingSingle(volumeUp, singleAction);
            } else {
                performConfiguredAction(singleAction);
            }
            // Consume key-up as well, otherwise Android can show the volume panel
            // after a handled key-down and make the screen light up again.
            setConsumeKeyUp(volumeUp, true);
            return true;
        }

        if (action == KeyEvent.ACTION_UP && consumeKeyUp(volumeUp)) {
            setConsumeKeyUp(volumeUp, false);
            return true;
        }
        return false;
    }

    private long lastDownAt(boolean volumeUp) {
        return volumeUp ? lastVolumeUpDownAt : lastVolumeDownDownAt;
    }

    private void setLastDownAt(boolean volumeUp, long value) {
        if (volumeUp) {
            lastVolumeUpDownAt = value;
        } else {
            lastVolumeDownDownAt = value;
        }
    }

    private boolean consumeKeyUp(boolean volumeUp) {
        return volumeUp ? consumeVolumeUpUp : consumeVolumeDownUp;
    }

    private void setConsumeKeyUp(boolean volumeUp, boolean value) {
        if (volumeUp) {
            consumeVolumeUpUp = value;
        } else {
            consumeVolumeDownUp = value;
        }
    }

    private void schedulePendingSingle(final boolean volumeUp, final int action) {
        cancelPendingSingle(volumeUp);
        Runnable pending = () -> {
            if (volumeUp) {
                pendingVolumeUpSingle = null;
            } else {
                pendingVolumeDownSingle = null;
            }
            performConfiguredAction(action);
        };
        if (volumeUp) {
            pendingVolumeUpSingle = pending;
        } else {
            pendingVolumeDownSingle = pending;
        }
        handler.postDelayed(pending, DOUBLE_PRESS_TIMEOUT_MS);
    }

    private void cancelPendingSingle(boolean volumeUp) {
        Runnable pending = volumeUp ? pendingVolumeUpSingle : pendingVolumeDownSingle;
        if (pending == null) {
            return;
        }
        handler.removeCallbacks(pending);
        if (volumeUp) {
            pendingVolumeUpSingle = null;
        } else {
            pendingVolumeDownSingle = null;
        }
    }

    private void cancelPendingSingles() {
        cancelPendingSingle(true);
        cancelPendingSingle(false);
    }

    private void performConfiguredAction(int action) {
        if (action == Prefs.SCREEN_OFF) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
        } else if (action == Prefs.POWER_MENU) {
            performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
        } else if (action == Prefs.FLASHLIGHT) {
            SystemUtils.toggleFlashlight(this);
        } else if (action == Prefs.CAMERA) {
            SystemUtils.openCamera(this);
        }
    }

    public static boolean performQuickAction(Context context, int action) {
        PowerButtonService service = instance;
        if (service == null) {
            return false;
        }
        if (action == Prefs.SCREEN_OFF) {
            return service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
        }
        if (action == Prefs.POWER_MENU) {
            return service.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
        }
        return false;
    }

    /** True only while the accessibility service is bound in this process. */
    public static boolean isRunning() {
        return instance != null;
    }

    public static void adjustVolume(Context context, boolean increase) {
        AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) {
            return;
        }
        int direction = increase ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER;
        // FLAG_SHOW_UI makes programmatic adjustments visible in the system
        // volume panel. FLAG_PLAY_SOUND preserves the normal key-press feedback.
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction,
                AudioManager.FLAG_SHOW_UI | AudioManager.FLAG_PLAY_SOUND);
    }

    private void registerScreenReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenReceiver, filter);
        }
    }

    private void unregisterScreenReceiver() {
        try {
            unregisterReceiver(screenReceiver);
        } catch (IllegalArgumentException ignored) {
            // The system may already have removed a receiver during teardown.
        }
    }

    private void applySensorState() {
        boolean shouldListen = accelerometer != null && sensorManager != null
                && shakeLevel > 0 && (enhancedMode || !screenOn);
        // Keep the CPU awake only while listening with the screen off; when the
        // screen is on the processor is already awake.
        if (shouldListen && !screenOn) {
            acquireCpuWakeLock();
        } else {
            releaseCpuWakeLock();
        }
        if (shouldListen == sensorRegistered) {
            return;
        }
        if (shouldListen) {
            // Sampling rates mirror the original app: the two high levels use the
            // game rate (50 Hz), which is fast enough to catch a quick bump.
            int samplingPeriod;
            switch (shakeLevel) {
                case 1:
                    samplingPeriod = SensorManager.SENSOR_DELAY_NORMAL;
                    break;
                case 2:
                    samplingPeriod = SensorManager.SENSOR_DELAY_NORMAL;
                    break;
                case 3:
                    samplingPeriod = SensorManager.SENSOR_DELAY_UI;
                    break;
                case 4:
                    samplingPeriod = SensorManager.SENSOR_DELAY_GAME;
                    break;
                default:
                    samplingPeriod = SensorManager.SENSOR_DELAY_GAME;
                    break;
            }
            sensorRegistered = sensorManager.registerListener(
                    this, accelerometer, samplingPeriod);
        } else {
            unregisterSensor();
        }
    }

    private void unregisterSensor() {
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
        sensorRegistered = false;
        releaseCpuWakeLock();
    }

    private void acquireCpuWakeLock() {
        if (cpuWakeLock != null && !cpuWakeLock.isHeld()) {
            try {
                cpuWakeLock.acquire();
            } catch (RuntimeException ignored) {
                // A manufacturer restriction can reject the wake lock; shake
                // detection still works while the CPU happens to be awake.
            }
        }
    }

    private void releaseCpuWakeLock() {
        if (cpuWakeLock != null && cpuWakeLock.isHeld()) {
            cpuWakeLock.release();
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        // Screen-state gating is handled by register/unregister in applySensorState
        // (the sensor is only registered while the screen is off, or always in
        // enhanced mode). Do NOT gate on screenOn here: the previous
        // "!screenOn && !enhancedMode" clause discarded exactly the screen-off
        // events normal mode relies on, so shake-to-wake never fired unless
        // enhanced mode was enabled.
        if (event == null || event.values == null || event.values.length < 3
                || shakeLevel == 0) {
            return;
        }
        float x = event.values[0];
        float y = event.values[1];
        float z = event.values[2];
        float magnitude = (float) Math.sqrt(x * x + y * y + z * z);
        // Same detection as the original app: trigger only when the combined
        // acceleration rises above gravity by more than the threshold.
        float deviation = magnitude - 9.80665f;
        long now = System.currentTimeMillis();
        if (deviation > shakeThreshold && now - lastShakeAt >= SHAKE_COOLDOWN_MS) {
            lastShakeAt = now;
            wakeScreen();
        }
    }

    private void wakeScreen() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm == null || pm.isInteractive() || shakeWakeLock == null) {
            return;
        }
        if (shakeWakeLock.isHeld()) {
            shakeWakeLock.release();
        }
        try {
            shakeWakeLock.acquire(1500L);
        } catch (RuntimeException ignored) {
            // A manufacturer battery restriction can reject a wake lock. The
            // accessibility key mapping remains functional in that case.
        }
    }

    private void releaseShakeWakeLock() {
        if (shakeWakeLock != null && shakeWakeLock.isHeld()) {
            shakeWakeLock.release();
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        // Accuracy changes do not alter the acceleration threshold.
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Accessibility events are not used; volume keys arrive through onKeyEvent.
        // The XML requests typeAllMask only so the service is treated as active by
        // OEM accessibility managers, with packageNames limited to our own app.
    }

    @Override
    public void onInterrupt() {
        // There is no feedback stream to interrupt, but the callback is required.
    }

    private void createNotificationChannel() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager == null) {
            return;
        }
        Context strings = LocaleHelper.wrap(this);
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, strings.getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(strings.getString(R.string.notification_channel_desc));
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    private void startInForeground() {
        // Localized strings come from a derived context so the service's own base
        // context (and therefore key-event filtering) is never replaced.
        Context strings = LocaleHelper.wrap(this);
        Intent openApp = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 0, openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        // The platform template displays only three standard action buttons. A
        // custom layout keeps all four shortcuts visible. Title/text are drawn by
        // DecoratedCustomViewStyle so they adapt to the shade theme; the action
        // chips use a bright accent background with dark icons/labels to stay
        // visible on both light and dark notification shades.
        RemoteViews compactViews = new RemoteViews(
                getPackageName(), R.layout.notification_actions_compact);
        RemoteViews expandedViews = new RemoteViews(
                getPackageName(), R.layout.notification_actions_expanded);

        bindNotificationAction(compactViews, expandedViews,
                R.id.notification_screen_off, R.id.notification_screen_off_action,
                R.drawable.ic_action_screen_off, NotificationActionReceiver.ACTION_SCREEN_OFF, 1);
        bindNotificationAction(compactViews, expandedViews,
                R.id.notification_power_menu, R.id.notification_power_menu_action,
                R.drawable.ic_action_power, NotificationActionReceiver.ACTION_POWER_MENU, 2);
        bindNotificationAction(compactViews, expandedViews,
                R.id.notification_volume_down, R.id.notification_volume_down_action,
                R.drawable.ic_action_volume_down, NotificationActionReceiver.ACTION_VOLUME_DOWN, 3);
        bindNotificationAction(compactViews, expandedViews,
                R.id.notification_volume_up, R.id.notification_volume_up_action,
                R.drawable.ic_action_volume_up, NotificationActionReceiver.ACTION_VOLUME_UP, 4);

        Notification notification = builder
                .setSmallIcon(R.drawable.ic_stat_power)
                .setContentTitle(strings.getString(R.string.notification_title))
                .setContentText(strings.getString(R.string.notification_text))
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
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void bindNotificationAction(RemoteViews compactViews,
            RemoteViews expandedViews, int iconViewId, int expandedClickViewId,
            int icon, String action, int requestCode) {
        Intent intent = new Intent(this, NotificationActionReceiver.class);
        intent.setAction(action);
        intent.setPackage(getPackageName());
        PendingIntent pendingIntent = PendingIntent.getBroadcast(this, requestCode,
                intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        // Compact: the ImageButton is both icon and click target.
        compactViews.setImageViewResource(iconViewId, icon);
        compactViews.setOnClickPendingIntent(iconViewId, pendingIntent);
        // Expanded: the icon lives inside a chip container; make the whole chip
        // clickable while setting the image on the inner ImageView.
        expandedViews.setImageViewResource(iconViewId, icon);
        expandedViews.setOnClickPendingIntent(expandedClickViewId, pendingIntent);
    }
}
