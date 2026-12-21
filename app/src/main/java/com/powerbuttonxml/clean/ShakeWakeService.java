package com.powerbuttonxml.clean;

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
    // A significant-motion trigger only confirms that the phone moved. Sample
    // the accelerometer for this long to distinguish a real shake from a lift.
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
    // TriggerEventListener is an abstract class (not an interface), so the
    // service cannot implement it; this small instance receives the one-shot
    // significant-motion event and forwards it.
    private final TriggerEventListener triggerListener = new TriggerEventListener() {
        @Override
        public void onTrigger(TriggerEvent event) {
            handleMotionTrigger(event);
        }
    };
    private SharedPreferences preferences;
    private SensorManager sensorManager;
    private Sensor accelerometer;
    private Sensor proximitySensor;
    private Sensor significantMotion;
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
    private boolean motionBurstActive;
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
        }
        PowerManager powerManager = (PowerManager) getSystemService(POWER_SERVICE);
        if (powerManager != null) {
            cpuWakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "PowerButtonClean:ShakeCpu");
            cpuWakeLock.setReferenceCounted(false);
        }
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        screenOn = pm == null || pm.isInteractive();
        Log.i(TAG, "shake service create accel="
                + (accelerometer == null ? "none" : accelerometer.getName())
                + " sig=" + (significantMotion == null ? "none" : significantMotion.getName())
                + " powerSave=" + (pm != null && pm.isPowerSaveMode()));
        WakeTrace.log(this, "shake service create level=" + shakeLevel + " accel="
                + (accelerometer != null) + " sig=" + (significantMotion != null)
                + " powerSave=" + (pm != null && pm.isPowerSaveMode()));
        reloadSettings();
        registerScreenReceiver();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        reloadSettings();
        if (shakeLevel == 0) {
            stopSelf();
            return START_NOT_STICKY;
        }
        updateNotification();
        applySensorState();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(screenOnGuardEnd);
        handler.removeCallbacks(wakeLockGuard);
        stopMotionBurst();
        cancelSignificantMotion();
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
        lastScreenOnAt = now;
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
        screenOnGuardActive = false;
        handler.removeCallbacks(screenOnGuardEnd);
        WakeTrace.log(this, "screen off");
        // Re-register at the configured screen-off rate (the on-guard window
        // uses a slower rate to save power).
        unregisterSensor();
        applySensorState();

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
        boolean shouldGateByProximity = shouldListen && pocketMode
                && proximitySensor != null && !screenOn;
        if (shouldListen && !screenOn) {
            acquireCpuWakeLock();
        } else {
            releaseCpuWakeLock();
        }
        updateProximityRegistration(shouldGateByProximity);
        updateSignificantMotionRegistration(shouldListen && !screenOn);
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

    private void finishMotionBurst() {
        motionBurstActive = false;
        handler.removeCallbacks(endMotionBurst);
        // The trigger is one-shot. Re-arm it only after the sampling window so
        // a single lift cannot produce a burst of wake attempts.
        Log.i(TAG, "motion burst end, re-arming");
        applySensorState();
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
        boolean inCall = callActive();
        if (pocketMode && !inCall && proximityRegistered && proximityKnown && proximityNear) {
            WakeTrace.log(this, "motion trigger blocked by pocket gate");
            applySensorState();
            return;
        }
        if (inCall) {
            // A ringtone is playing: this is a deliberate shake to look at the
            // caller, so neither a stale near reading nor a pocket-gate hold may
            // suppress it.
            WakeTrace.log(this, "motion trigger during call, pocket gate bypassed");
        }
        if (!sensorRegistered && sensorManager != null) {
            sensorRegistered = sensorManager.registerListener(
                    this, accelerometer, SensorManager.SENSOR_DELAY_GAME);
            if (sensorRegistered) {
                sensorRegisteredAt = SystemClock.uptimeMillis();
            }
        }
        motionBurstActive = true;
        acquireCpuWakeLock();
        handler.removeCallbacks(endMotionBurst);
        handler.postDelayed(endMotionBurst, MOTION_BURST_MS);
        Log.i(TAG, "significant-motion trigger, sampling");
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
        cancelSignificantMotion();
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
                } else if (!proximityNear) {
                    // Still settling: treat the gate as undecided so a single
                    // transient sample cannot block waking.
                    proximityKnown = false;
                }
            } else {
                if (proximityNear) {
                    Log.i(TAG, "pocket gate: far value=" + value + " range=" + maxRange);
                }
                proximityNear = false;
                proximityKnown = true;
                proximityNearSince = 0L;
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
        long now = SystemClock.uptimeMillis();
        // Track handling in the short screen-on window. This distinguishes a
        // vendor tilt-sleep from the user deliberately pressing power while the
        // phone lies still.
        if (Math.abs(deviation) > MOTION_DEVIATION) {
            lastMotionAt = now;
        }
        if (screenOn) {
            return;
        }
        if (!motionBurstActive && now - sensorRegisteredAt < SENSOR_SETTLE_MS) {
            return;
        }
        if (deviation > shakeThreshold && now - lastShakeAt >= SHAKE_COOLDOWN_MS) {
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
            WakeTrace.log(this, "shake wake deviation=" + deviation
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
