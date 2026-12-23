package com.powerbuttonxml.clean;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioManager;
import android.hardware.TriggerEvent;
import android.hardware.TriggerEventListener;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * Standalone foreground shake-to-wake service.
 *
 * It deliberately does not depend on the accessibility service. OEM security
 * and battery features sometimes revoke third-party accessibility access; the
 * volume keys then fall back to the system, but shake-to-wake must keep working
 * so the user can still light the screen. The service owns the single persistent
 * notification while shake is enabled and keeps a partial wake lock only while
 * listening with the screen off.
 *
 * It also counters vendor "lift-to-wake then immediately sleep" behavior: the
 * accelerometer is sampled for a short window after every screen-on. If the
 * display goes off again within that window while the phone was being moved,
 * the screen is lit again (at most twice per episode) and held for the normal
 * display timeout.
 */
public class ShakeWakeService extends Service
        implements SensorEventListener {
    private static final String TAG = "PowerButtonClean";
    private static final String ACTION_REARM = "com.powerbuttonxml.clean.action.WAKE_REARM";
    private static final int REQUEST_REARM_ALARM = 21;
    // ColorOS sleep standby (deep_sleep_switch_state=1) takes over the sensor
    // hub about ten minutes after screen-off and can silently disable a third
    // party's wake-up clients. Re-arm both triggers on this interval; inexact
    // while-idle alarms need no exact-alarm permission and are delivered in
    // doze windows. Observed failure: the app's trigger was requested once at
    // screen-off, the hardware fired 25 minutes later, but no sensor event
    // ever reached the app and the screen stayed dark until USB power woke the
    // CPU.
    private static final long REARM_INTERVAL_MS = 10 * 60_000L;
    // Sensor.TYPE_TILT_DETECTOR is not in the public SDK (the vendor gesture
    // service uses it internally); 22 is the platform value exposed by the
    // pick_up_motion sensor on this phone.
    private static final int TYPE_TILT_DETECTOR = 22;
    // Motion in the first seconds after screen-off is usually the phone being
    // set down, not a deliberate lift. The always-on accelerometer (which is
    // still alive in this window) keeps handling shakes then.
    private static final long WAKE_AFTER_SCREEN_OFF_MS = 15_000L;
    // The proximity sensor is a wake-up sensor, so it still delivers after the
    // vendor sleep controller suspends the non-wake-up accelerometer. A
    // transition (hand approaching, or the phone leaving a pocket) wakes the
    // CPU; sample the accelerometer briefly and light the display if the phone
    // is actually being picked up. This is the only lift-to-wake path that does
    // not depend on the system gesture setting, which is off on this phone.
    private static final long PROXIMITY_WAKE_BURST_MS = 2_500L;
    private static final long PROXIMITY_WAKE_COOLDOWN_MS = 10_000L;
    private static final float PROXIMITY_MOTION_THRESHOLD = 0.8f;
    private static final int PROXIMITY_MOTION_SAMPLES = 2;
    private static final long SHAKE_COOLDOWN_MS = 500L;
    private static final long PROXIMITY_UNKNOWN_GRACE_MS = 1_500L;
    private static final long PROXIMITY_STALE_NS = 2_000_000_000L;
    // A proximity sensor can emit a transient "near" sample right after it is
    // registered (the IR emitter is still settling). Near must persist this
    // long before it is allowed to gate a shake.
    private static final long PROXIMITY_NEAR_SETTLE_MS = 250L;
    private static final long PROXIMITY_GATE_LOG_MS = 10_000L;
    private static final long SCREEN_ON_GUARD_MS = 3_000L;
    private static final long QUICK_OFF_WINDOW_MS = 3_000L;
    private static final long MOTION_WINDOW_MS = 2_000L;
    private static final float MOTION_DEVIATION = 0.6f;
    private static final long QUICK_REWAKE_COOLDOWN_MS = 1_000L;
    private static final int MAX_QUICK_REWAKES = 2;
    // ColorOS force-releases a long-held partial wake lock in power saving.
    // The wake lock is checked on this interval so a release while the CPU is
    // still running does not leave the sensor without a CPU until the next
    // screen event.
    private static final long WAKE_LOCK_GUARD_MS = 60_000L;
    // On levels 1-2 (and right after screen-off) a motion trigger samples the
    // accelerometer for this long: those levels intentionally require a real
    // shake rather than a lift.
    private static final long MOTION_BURST_MS = 3_000L;
    // The first samples after the accelerometer is (re)registered can carry a
    // startup transient that looks like a hard shake. Ignore them briefly so
    // pressing power with the phone in hand does not turn the screen straight
    // back on.
    private static final long SENSOR_SETTLE_MS = 1_500L;

    private static volatile ShakeWakeService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable endMotionBurst = this::finishMotionBurst;
    private final Runnable wakeLockGuard = this::checkCpuWakeLock;
    private final Runnable endProximityBurst = this::finishProximityBurst;
    // TriggerEventListener is an abstract class (not an interface), so the
    // service cannot implement it; this small instance receives the one-shot
    // significant-motion event and forwards it.
    private final TriggerEventListener triggerListener = new TriggerEventListener() {
        @Override
        public void onTrigger(TriggerEvent event) {
            handleMotionTrigger(event);
        }
    };
    // The vendor "lift to wake" gesture service uses the pick-up tilt trigger.
    // Requesting it here as well gives a second wake-up path that is not
    // dependent on the significance classifier; on levels 3-5 a lift lights the
    // screen directly.
    private final TriggerEventListener tiltListener = new TriggerEventListener() {
        @Override
        public void onTrigger(TriggerEvent event) {
            handleTiltTrigger(event);
        }
    };
    private SharedPreferences preferences;
    private SensorManager sensorManager;
    private Sensor accelerometer;
    private Sensor proximitySensor;
    private Sensor significantMotion;
    private Sensor tiltDetector;
    private PowerManager.WakeLock cpuWakeLock;
    private boolean screenOn = true;
    private boolean sensorRegistered;
    private long sensorRegisteredAt;
    private boolean proximityRegistered;
    private boolean proximityKnown;
    private boolean proximityNear;
    private long proximityRegisteredAt;
    private long proximityNearSince;
    private long proximityLastGateLogAt;
    private boolean significantMotionArmed;
    private boolean tiltArmed;
    private boolean motionBurstActive;
    private int burstSamples;
    private float burstMaxAbs;
    private long lastScreenOffAt;
    private boolean proximityBurstActive;
    private int proximityMotionSamples;
    private long lastProximityWakeAttemptAt;
    private float shakeThreshold = Float.MAX_VALUE;
    private long lastShakeAt;
    private long lastMotionAt;
    private long lastScreenOnAt;
    private long lastQuickRewakeAt;
    private int quickRewakes;
    private boolean screenOnGuardActive;
    private int shakeLevel;
    private boolean enhancedMode;
    private boolean pocketMode;

    private final Runnable screenOnGuardEnd = () -> {
        screenOnGuardActive = false;
        if (screenOn) {
            // The display survived the lift; treat the next auto-off as normal.
            quickRewakes = 0;
            applySensorState();
        }
    };

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(action)) {
                handleScreenOn();
            } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                handleScreenOff();
            } else if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(action)) {
                // Power saving suspends lift-to-wake and can force-release the
                // partial wake lock. Refresh the warning immediately.
                updateNotification();
                applySensorState();
            }
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener preferenceListener =
            (sharedPreferences, key) -> handler.post(() -> {
                if (instance != this) {
                    return;
                }
                if ("language".equals(key)) {
                    updateNotification();
                }
                reloadSettings();
                if (shakeLevel == 0) {
                    stopSelf();
                }
            });

    public static void start(Context context) {
        Intent intent = new Intent(context, ShakeWakeService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (RuntimeException ignored) {
            // A background foreground-service start can be rejected on some
            // OEM builds. The accessibility service still handles shake when it
            // is available; the watchdog reports the loss.
        }
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, ShakeWakeService.class));
    }

    public static boolean isRunning() {
        return instance != null;
    }

    /** Refresh the persistent text when accessibility is enabled or revoked. */
    public static void updateNotification(Context context) {
        ShakeWakeService service = instance;
        if (service != null) {
            service.handler.post(service::updateNotification);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        ServiceNotification.startForeground(this);
        preferences = getSharedPreferences("power_button_clean", MODE_PRIVATE);
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener);
        sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sensorManager != null) {
            accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true);
            if (accelerometer == null) {
                accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            }
            proximitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
            // This phone (and many ColorOS builds) has no wake-up
            // accelerometer. Significant motion is the only generic wake-up
            // motion trigger, so use it to wake the CPU after the vendor
            // releases the partial wake lock, then sample the accelerometer.
            significantMotion = sensorManager.getDefaultSensor(
                    Sensor.TYPE_SIGNIFICANT_MOTION, true);
            if (significantMotion == null) {
                significantMotion = sensorManager.getDefaultSensor(
                        Sensor.TYPE_SIGNIFICANT_MOTION);
            }
            tiltDetector = sensorManager.getDefaultSensor(TYPE_TILT_DETECTOR, true);
            if (tiltDetector == null) {
                tiltDetector = sensorManager.getDefaultSensor(TYPE_TILT_DETECTOR);
            }
        }
        PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
        if (powerManager != null) {
            cpuWakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "PowerButtonClean:ShakeCpu");
            cpuWakeLock.setReferenceCounted(false);
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        screenOn = pm == null || pm.isInteractive();
        // Unknown screen-off time (service restarted while the screen was off)
        // is treated as "long ago" so the first lift still wakes immediately.
        lastScreenOffAt = 0L;
        Log.i(TAG, "shake service create accel="
                + (accelerometer == null ? "none" : accelerometer.getName())
                + " sig=" + (significantMotion == null ? "none" : significantMotion.getName())
                + " tilt=" + (tiltDetector == null ? "none" : tiltDetector.getName())
                + " powerSave=" + (pm != null && pm.isPowerSaveMode()));
        reloadSettings();
        WakeTrace.log(this, "shake service create level=" + shakeLevel + " accel="
                + (accelerometer != null) + " sig=" + (significantMotion != null)
                + " tilt=" + (tiltDetector != null)
                + " powerSave=" + (pm != null && pm.isPowerSaveMode()));
        registerScreenReceiver();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        reloadSettings();
        if (shakeLevel == 0) {
            cancelRearm();
            stopSelf();
            return START_NOT_STICKY;
        }
        updateNotification();
        boolean rearm = intent != null && ACTION_REARM.equals(intent.getAction());
        if (rearm) {
            rearmFromAlarm();
        } else {
            applySensorState();
            if (screenOn) {
                cancelRearm();
            } else {
                scheduleRearm();
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        cancelRearm();
        handler.removeCallbacks(screenOnGuardEnd);
        handler.removeCallbacks(wakeLockGuard);
        stopMotionBurst();
        cancelSignificantMotion();
        cancelTilt();
        if (preferences != null) {
            preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener);
        }
        unregisterScreenReceiver();
        unregisterSensor();
        releaseCpuWakeLock();
        // When accessibility is enabled its service takes the notification over.
        // Otherwise nothing else can use the app, so remove it.
        stopForeground(SystemUtils.isAccessibilityEnabled(this)
                ? STOP_FOREGROUND_DETACH : STOP_FOREGROUND_REMOVE);
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void handleScreenOn() {
        long now = SystemClock.uptimeMillis();
        screenOn = true;
        stopMotionBurst();
        stopProximityBurst();
        lastScreenOnAt = now;
        cancelRearm();
        ScreenWakeState.recordScreenOn(this);
        screenOnGuardActive = shakeLevel > 0;
        handler.removeCallbacks(screenOnGuardEnd);
        if (screenOnGuardActive) {
            handler.postDelayed(screenOnGuardEnd, SCREEN_ON_GUARD_MS);
        }
        applySensorState();
        // Accessibility can be toggled while the screen is off; refresh the
        // persisted warning as soon as the user looks at the shade.
        updateNotification();
    }

    private void handleScreenOff() {
        long now = SystemClock.uptimeMillis();
        screenOn = false;
        lastScreenOffAt = now;
        screenOnGuardActive = false;
        handler.removeCallbacks(screenOnGuardEnd);
        WakeTrace.log(this, "screen off");
        // Re-register at the configured screen-off rate (the on-guard window
        // uses a slower rate to save power).
        unregisterSensor();
        applySensorState();
        scheduleRearm();

        boolean quickOff = lastScreenOnAt > 0
                && now - lastScreenOnAt <= QUICK_OFF_WINDOW_MS;
        boolean moved = lastMotionAt > 0
                && now - lastMotionAt <= MOTION_WINDOW_MS;
        if (shakeLevel > 0 && quickOff && moved
                && quickRewakes < MAX_QUICK_REWAKES
                && now - lastQuickRewakeAt >= QUICK_REWAKE_COOLDOWN_MS) {
            quickRewakes++;
            lastQuickRewakeAt = now;
            // A vendor tilt/pocket rule just turned the freshly lit screen off
            // again. Light it once more and hold it for the normal timeout.
            ScreenWakeState.wake(this, ScreenWakeState.displayHoldMs(this));
        }
    }

    private void reloadSettings() {
        if (preferences == null) {
            return;
        }
        shakeLevel = preferences.getInt("shake_level", 0);
        enhancedMode = preferences.getBoolean("enhanced_mode", false);
        pocketMode = preferences.getBoolean("pocket_mode", true);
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

    private void updateNotification() {
        ServiceNotification.startForeground(this);
    }

    private void registerScreenReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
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
        boolean guard = screenOn && screenOnGuardActive;
        boolean shouldListen = accelerometer != null && sensorManager != null
                && shakeLevel > 0 && (enhancedMode || !screenOn || guard);
        // The proximity sensor is tracked even when the pocket gate is
        // disabled: it doubles as a wake-up source for the lift detector.
        boolean shouldTrackProximity = shouldListen && proximitySensor != null && !screenOn;
        if (shouldListen && !screenOn) {
            acquireCpuWakeLock();
        } else {
            releaseCpuWakeLock();
        }
        updateProximityRegistration(shouldTrackProximity);
        updateSignificantMotionRegistration(shouldListen && !screenOn);
        updateTiltRegistration(shouldListen && !screenOn && shakeLevel >= 3);
        updateWakeLockGuard(shouldListen && !screenOn);
        if (shouldListen == sensorRegistered) {
            return;
        }
        if (shouldListen) {
            int samplingPeriod;
            if (screenOn) {
                // Only the short post-wake motion window is sampled while the
                // display is on; a slow rate is enough to detect handling.
                samplingPeriod = SensorManager.SENSOR_DELAY_UI;
            } else {
                switch (shakeLevel) {
                    case 1:
                    case 2:
                        samplingPeriod = SensorManager.SENSOR_DELAY_NORMAL;
                        break;
                    case 3:
                        samplingPeriod = SensorManager.SENSOR_DELAY_UI;
                        break;
                    default:
                        samplingPeriod = SensorManager.SENSOR_DELAY_GAME;
                        break;
                }
            }
            sensorRegistered = sensorManager.registerListener(
                    this, accelerometer, samplingPeriod);
            if (sensorRegistered) {
                sensorRegisteredAt = SystemClock.uptimeMillis();
            }
        } else {
            unregisterSensor();
        }
    }

    private void updateProximityRegistration(boolean shouldRegister) {
        if (shouldRegister == proximityRegistered) {
            return;
        }
        if (shouldRegister) {
            proximityKnown = false;
            proximityNear = false;
            proximityNearSince = 0L;
            proximityRegisteredAt = SystemClock.uptimeMillis();
            proximityRegistered = sensorManager.registerListener(
                    this, proximitySensor, SensorManager.SENSOR_DELAY_NORMAL);
        } else {
            if (sensorManager != null) {
                sensorManager.unregisterListener(this, proximitySensor);
            }
            proximityRegistered = false;
            proximityKnown = false;
            proximityNear = false;
            proximityNearSince = 0L;
            proximityRegisteredAt = 0L;
        }
    }

    private void updateSignificantMotionRegistration(boolean shouldArm) {
        if (sensorManager == null || significantMotion == null
                || shouldArm == significantMotionArmed) {
            return;
        }
        try {
            if (shouldArm) {
                significantMotionArmed = sensorManager.requestTriggerSensor(
                        triggerListener, significantMotion);
                Log.i(TAG, "significant-motion armed=" + significantMotionArmed);
                WakeTrace.log(this, "sig-motion arm=" + significantMotionArmed);
            } else {
                sensorManager.cancelTriggerSensor(triggerListener, significantMotion);
                significantMotionArmed = false;
            }
        } catch (RuntimeException ignored) {
            // A vendor sensor policy can reject the trigger. The always-on
            // accelerometer listener and the system lift-to-wake remain.
            significantMotionArmed = false;
        }
    }

    private void updateTiltRegistration(boolean shouldArm) {
        if (sensorManager == null || tiltDetector == null
                || shouldArm == tiltArmed) {
            return;
        }
        try {
            if (shouldArm) {
                tiltArmed = sensorManager.requestTriggerSensor(tiltListener, tiltDetector);
                WakeTrace.log(this, "tilt arm=" + tiltArmed);
            } else {
                sensorManager.cancelTriggerSensor(tiltListener, tiltDetector);
                tiltArmed = false;
            }
        } catch (RuntimeException ignored) {
            // The vendor gesture service may reserve the sensor; smd and the
            // accelerometer still cover shake-to-wake.
            tiltArmed = false;
        }
    }

    private void cancelSignificantMotion() {
        if (sensorManager != null && significantMotion != null) {
            try {
                sensorManager.cancelTriggerSensor(triggerListener, significantMotion);
            } catch (RuntimeException ignored) {
                // The trigger may already be disarmed with the service.
            }
        }
        significantMotionArmed = false;
    }

    private void cancelTilt() {
        if (sensorManager != null && tiltDetector != null) {
            try {
                sensorManager.cancelTriggerSensor(tiltListener, tiltDetector);
            } catch (RuntimeException ignored) {
                // The vendor policy may already have released the trigger.
            }
        }
        tiltArmed = false;
    }

    /**
     * While-idle alarm that keeps the wake-up triggers alive. The vendor sleep
     * controller can drop our sensor-hub clients without telling the framework,
     * and Android Doze ignores partial wake locks, so an alarm is the only
     * component guaranteed to run in long idle.
     */
    private void scheduleRearm() {
        AlarmManager alarmManager = (AlarmManager) getSystemService(ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        long triggerAt = System.currentTimeMillis() + REARM_INTERVAL_MS;
        PendingIntent pending = rearmPendingIntent();
        try {
            // Exact while-idle alarms need the "Alarms & reminders" grant on
            // Android 12+. When it is available the re-arm lands at ten
            // minutes; otherwise the inexact fallback still runs in a doze
            // maintenance window, just with a wider delivery window.
            if (Build.VERSION.SDK_INT < 31 || alarmManager.canScheduleExactAlarms()) {
                alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, triggerAt, pending);
            } else {
                alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, triggerAt, pending);
            }
        } catch (RuntimeException e) {
            try {
                alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, triggerAt, pending);
            } catch (RuntimeException ignored) {
                // Some restricted builds reject alarms; the service still
                // works through the next screen cycle in that case.
            }
        }
    }

    private void cancelRearm() {
        AlarmManager alarmManager = (AlarmManager) getSystemService(ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        Intent intent = new Intent(this, WakeRearmReceiver.class).setAction(ACTION_REARM);
        PendingIntent pending = PendingIntent.getBroadcast(this, REQUEST_REARM_ALARM,
                intent, PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pending != null) {
            alarmManager.cancel(pending);
            pending.cancel();
        }
    }

    private PendingIntent rearmPendingIntent() {
        Intent intent = new Intent(this, WakeRearmReceiver.class).setAction(ACTION_REARM);
        return PendingIntent.getBroadcast(this, REQUEST_REARM_ALARM, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Entry point for {@link WakeRearmReceiver}; runs on the service thread. */
    static void rearmFromAlarm(Context context) {
        ShakeWakeService service = instance;
        if (service != null) {
            service.handler.post(service::rearmFromAlarm);
            return;
        }
        Intent intent = new Intent(context, ShakeWakeService.class).setAction(ACTION_REARM);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (RuntimeException ignored) {
            // The watchdog or the next screen cycle will restart the service.
        }
    }

    private void rearmFromAlarm() {
        if (screenOn || shakeLevel == 0) {
            cancelRearm();
            return;
        }
        // A full reset is intentional: after sleep standby takes over,
        // SensorManager can still report the trigger as armed while the hub no
        // longer delivers anything, so a plain re-request would be a no-op.
        unregisterSensor();
        applySensorState();
        WakeTrace.log(this, "alarm rearm smd=" + significantMotionArmed
                + " tilt=" + tiltArmed + " accel=" + sensorRegistered);
        scheduleRearm();
    }

    private void updateWakeLockGuard(boolean active) {
        handler.removeCallbacks(wakeLockGuard);
        if (active) {
            handler.postDelayed(wakeLockGuard, WAKE_LOCK_GUARD_MS);
        }
    }

    private void checkCpuWakeLock() {
        if (screenOn || shakeLevel == 0) {
            return;
        }
        if (cpuWakeLock != null && !cpuWakeLock.isHeld()) {
            acquireCpuWakeLock();
            Log.i(TAG, "wakelock reacquired");
        }
        handler.postDelayed(wakeLockGuard, WAKE_LOCK_GUARD_MS);
    }

    private void stopMotionBurst() {
        motionBurstActive = false;
        handler.removeCallbacks(endMotionBurst);
    }

    private void stopProximityBurst() {
        proximityBurstActive = false;
        proximityMotionSamples = 0;
        handler.removeCallbacks(endProximityBurst);
    }

    private void finishMotionBurst() {
        motionBurstActive = false;
        handler.removeCallbacks(endMotionBurst);
        Log.i(TAG, "motion burst end, re-arming");
        WakeTrace.log(this, "motion burst samples=" + burstSamples
                + " maxAbs=" + burstMaxAbs);
        applySensorState();
    }

    /**
     * The proximity sensor still works in deep sleep because it is a wake-up
     * sensor. Use it only as a wake source for the CPU, not as a trigger by
     * itself: a hand passing over the phone must not light the screen, but a
     * lift or taking the phone out of a pocket moves the accelerometer and
     * lights it.
     */
    private void onProximityTransition() {
        if (screenOn || shakeLevel == 0 || accelerometer == null) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (lastScreenOffAt > 0 && now - lastScreenOffAt < WAKE_AFTER_SCREEN_OFF_MS) {
            return;
        }
        if (now - lastProximityWakeAttemptAt < PROXIMITY_WAKE_COOLDOWN_MS) {
            return;
        }
        lastProximityWakeAttemptAt = now;
        proximityMotionSamples = 0;
        proximityBurstActive = true;
        if (!sensorRegistered && sensorManager != null) {
            sensorRegistered = sensorManager.registerListener(
                    this, accelerometer, SensorManager.SENSOR_DELAY_GAME);
            if (sensorRegistered) {
                sensorRegisteredAt = SystemClock.uptimeMillis();
            }
        }
        acquireCpuWakeLock();
        handler.removeCallbacks(endProximityBurst);
        handler.postDelayed(endProximityBurst, PROXIMITY_WAKE_BURST_MS);
        WakeTrace.log(this, "proximity burst near=" + proximityNear);
    }

    private void finishProximityBurst() {
        if (!proximityBurstActive) {
            return;
        }
        proximityBurstActive = false;
        handler.removeCallbacks(endProximityBurst);
        WakeTrace.log(this, "proximity burst end samples=" + proximityMotionSamples);
        if (!motionBurstActive) {
            applySensorState();
        }
    }

    private void startMotionBurst() {        if (!sensorRegistered && sensorManager != null) {
            sensorRegistered = sensorManager.registerListener(
                    this, accelerometer, SensorManager.SENSOR_DELAY_GAME);
            if (sensorRegistered) {
                sensorRegisteredAt = SystemClock.uptimeMillis();
            }
        }
        motionBurstActive = true;
        burstSamples = 0;
        burstMaxAbs = 0f;
        acquireCpuWakeLock();
        handler.removeCallbacks(endMotionBurst);
        handler.postDelayed(endMotionBurst, MOTION_BURST_MS);
        // Re-arm immediately. The trigger is one-shot; waiting for the end of
        // the sampling window left it disabled forever whenever the CPU was
        // suspended mid-window (exactly what happens in ColorOS deep sleep).
        rearmTriggersNow();
    }

    private void rearmTriggersNow() {
        if (screenOn || shakeLevel == 0) {
            return;
        }
        significantMotionArmed = false;
        updateSignificantMotionRegistration(true);
        if (shakeLevel >= 3) {
            tiltArmed = false;
            updateTiltRegistration(true);
        }
    }

    /**
     * Lights the display for a hardware motion trigger. At levels 3-5 a lift is
     * enough, matching the phone's own lift-to-wake: requiring accelerometer
     * samples here meant that a trigger delivered while the sensor hub was
     * still resuming produced no samples and the screen stayed dark.
     */
    private void wakeFromMotion(String source, boolean inCall) {
        long now = SystemClock.uptimeMillis();
        if (now - lastShakeAt < SHAKE_COOLDOWN_MS) {
            return;
        }
        lastShakeAt = now;
        WakeTrace.log(this, source + " wake" + (inCall ? " during call" : ""));
        ScreenWakeState.wake(this, ScreenWakeState.displayHoldMs(this));
        // Re-arm before the screen-on broadcast arrives, otherwise a trigger
        // that fired at the same moment as the wake can be lost.
        rearmTriggersNow();
    }

    private void handleMotionTrigger(TriggerEvent event) {
        if (event == null || event.sensor == null
                || event.sensor.getType() != Sensor.TYPE_SIGNIFICANT_MOTION) {
            return;
        }
        significantMotionArmed = false;
        if (screenOn || shakeLevel == 0 || accelerometer == null) {
            applySensorState();
            return;
        }
        long now = SystemClock.uptimeMillis();
        long offFor = lastScreenOffAt > 0 ? now - lastScreenOffAt : -1L;
        WakeTrace.log(this, "sig-motion trigger screenOff=" + offFor + "ms");
        boolean inCall = callActive();
        if (pocketMode && !inCall && proximityRegistered && proximityKnown) {
            if (proximityNear) {
                WakeTrace.log(this, "sig-motion blocked by pocket gate");
                rearmTriggersNow();
                return;
            }
        }
        if (!inCall && offFor >= 0 && offFor < WAKE_AFTER_SCREEN_OFF_MS) {
            // Likely the phone being set down. Give the accelerometer (still
            // streaming in this window) the chance to confirm a real shake.
            startMotionBurst();
            return;
        }
        if (shakeLevel >= 3) {
            wakeFromMotion("sig-motion", inCall);
            return;
        }
        startMotionBurst();
    }

    private void handleTiltTrigger(TriggerEvent event) {
        if (event == null || event.sensor == null
                || event.sensor.getType() != TYPE_TILT_DETECTOR) {
            return;
        }
        tiltArmed = false;
        if (screenOn || shakeLevel < 3) {
            updateTiltRegistration(false);
            return;
        }
        long now = SystemClock.uptimeMillis();
        long offFor = lastScreenOffAt > 0 ? now - lastScreenOffAt : -1L;
        if (offFor >= 0 && offFor < WAKE_AFTER_SCREEN_OFF_MS) {
            updateTiltRegistration(true);
            return;
        }
        boolean inCall = callActive();
        if (pocketMode && !inCall && proximityRegistered && proximityKnown
                && proximityNear) {
            WakeTrace.log(this, "tilt blocked by pocket gate");
            updateTiltRegistration(true);
            return;
        }
        WakeTrace.log(this, "tilt trigger screenOff=" + offFor + "ms");
        wakeFromMotion("tilt", inCall);
        if (!screenOn) {
            updateTiltRegistration(true);
        }
    }

    private void unregisterSensor() {
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
        sensorRegistered = false;
        proximityRegistered = false;
        proximityKnown = false;
        proximityNear = false;
        proximityNearSince = 0L;
        proximityRegisteredAt = 0L;
        stopMotionBurst();
        stopProximityBurst();
        cancelSignificantMotion();
        cancelTilt();
        handler.removeCallbacks(wakeLockGuard);
        releaseCpuWakeLock();
    }

    private void acquireCpuWakeLock() {
        if (cpuWakeLock != null && !cpuWakeLock.isHeld()) {
            try {
                cpuWakeLock.acquire();
            } catch (RuntimeException ignored) {
                // Detection still works whenever the CPU happens to be awake.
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
        if (event == null || event.values == null || event.values.length == 0) {
            return;
        }
        if (event.sensor != null && event.sensor.getType() == Sensor.TYPE_PROXIMITY) {
            float maxRange = event.sensor.getMaximumRange();
            long ageNanos = SystemClock.elapsedRealtimeNanos() - event.timestamp;
            boolean fresh = event.timestamp > 0L && ageNanos >= 0L
                    && ageNanos < PROXIMITY_STALE_NS;
            float value = event.values[0];
            if (!fresh || maxRange <= 0f) {
                proximityKnown = false;
                proximityNear = false;
                proximityNearSince = 0L;
                return;
            }
            long now = SystemClock.uptimeMillis();
            // Binary proximity sensors report 0 when covered and the maximum
            // range when clear. Comparing against the first sample (the old
            // behavior) locked the gate to whatever the IR emitter happened to
            // report while it was still settling, which could be "near" even
            // with the phone in hand; every later "far" sample was then
            // misread as near and shake-to-wake stayed blocked all night.
            float nearThreshold = Math.min(maxRange * 0.5f, 5f);
            if (value < nearThreshold) {
                if (proximityNearSince == 0L) {
                    proximityNearSince = now;
                }
                if (!proximityNear
                        && now - proximityNearSince >= PROXIMITY_NEAR_SETTLE_MS) {
                    proximityNear = true;
                    proximityKnown = true;
                    Log.i(TAG, "pocket gate: near value=" + value + " range=" + maxRange);
                    onProximityTransition();
                } else if (!proximityNear) {
                    // Still settling: treat the gate as undecided so a single
                    // transient sample cannot block waking.
                    proximityKnown = false;
                }
            } else {
                boolean wasNear = proximityNear;
                if (wasNear) {
                    Log.i(TAG, "pocket gate: far value=" + value + " range=" + maxRange);
                }
                proximityNear = false;
                proximityKnown = true;
                proximityNearSince = 0L;
                if (wasNear) {
                    onProximityTransition();
                }
            }
            return;
        }
        if (shakeLevel == 0 || event.values.length < 3) {
            return;
        }
        float x = event.values[0];
        float y = event.values[1];
        float z = event.values[2];
        float magnitude = (float) Math.sqrt(x * x + y * y + z * z);
        float deviation = magnitude - 9.80665f;
        // A shake accelerates in both directions. The old one-sided test only
        // counted "upward" peaks, so half of every shake was invisible; the
        // logged successes sat barely above the level-4 threshold for the same
        // reason.
        float absDeviation = Math.abs(deviation);
        long now = SystemClock.uptimeMillis();
        if (motionBurstActive) {
            burstSamples++;
            if (absDeviation > burstMaxAbs) {
                burstMaxAbs = absDeviation;
            }
        }
        // Track handling in the short screen-on window. This distinguishes a
        // vendor tilt-sleep from the user deliberately pressing power while the
        // phone lies still.
        if (absDeviation > MOTION_DEVIATION) {
            lastMotionAt = now;
        }
        if (screenOn) {
            return;
        }
        if (!motionBurstActive && now - sensorRegisteredAt < SENSOR_SETTLE_MS) {
            return;
        }
        if (proximityBurstActive && absDeviation > PROXIMITY_MOTION_THRESHOLD) {
            proximityMotionSamples++;
            if (proximityMotionSamples >= PROXIMITY_MOTION_SAMPLES) {
                proximityBurstActive = false;
                handler.removeCallbacks(endProximityBurst);
                boolean covered = pocketMode && proximityKnown && proximityNear;
                if (!covered && now - lastShakeAt >= SHAKE_COOLDOWN_MS) {
                    lastShakeAt = now;
                    WakeTrace.log(this, "proximity motion wake dev=" + absDeviation
                            + " known=" + proximityKnown + " near=" + proximityNear);
                    ScreenWakeState.wake(this, ScreenWakeState.displayHoldMs(this));
                    rearmTriggersNow();
                }
            }
        }
        if (absDeviation > shakeThreshold && now - lastShakeAt >= SHAKE_COOLDOWN_MS) {
            boolean inCall = callActive();
            boolean blocked = false;
            if (pocketMode && proximityRegistered && !inCall) {
                if (proximityKnown) {
                    blocked = proximityNear;
                } else {
                    blocked = now - proximityRegisteredAt < PROXIMITY_UNKNOWN_GRACE_MS;
                }
            }
            if (blocked) {
                if (now - proximityLastGateLogAt >= PROXIMITY_GATE_LOG_MS) {
                    proximityLastGateLogAt = now;
                    WakeTrace.log(this, "shake blocked by pocket gate near=" + proximityNear
                            + " known=" + proximityKnown);
                }
                return;
            }
            lastShakeAt = now;
            WakeTrace.log(this, "shake wake deviation=" + absDeviation
                    + " burst=" + motionBurstActive
                    + (inCall ? " during call" : ""));
            ScreenWakeState.wake(this, ScreenWakeState.displayHoldMs(this));
        }
    }

    /**
     * True while the phone is ringing or in a call. Used to bypass the pocket
     * gate: the user pulling the phone out of a pocket to see the caller often
     * keeps a hand over the proximity sensor, and a sticky "near" reading must
     * not make the ring impossible to see.
     */
    private boolean callActive() {
        AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (audio == null) {
            return false;
        }
        int mode = audio.getMode();
        return mode == AudioManager.MODE_RINGTONE
                || mode == AudioManager.MODE_IN_CALL
                || mode == AudioManager.MODE_IN_COMMUNICATION;
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        // Accuracy changes do not alter the acceleration threshold.
    }
}
