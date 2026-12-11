package com.powerbuttonxml.clean;

import android.accessibilityservice.AccessibilityService;
import android.annotation.SuppressLint;
import android.annotation.TargetApi;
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
import android.telephony.PhoneStateListener;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.view.KeyEvent;
import android.widget.RemoteViews;

import java.util.ArrayList;
import java.util.List;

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
    // Safety timeout for the incoming-call wake lock; it is normally released as
    // soon as ACTION_SCREEN_ON arrives.
    private static final long CALL_WAKE_TIMEOUT_MS = 10_000L;

    // Assigned only for quick-action calls from MainActivity; never used as
    // persistent state. A stale reference is cleared in onDestroy.
    private static volatile PowerButtonService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences preferences;
    private SensorManager sensorManager;
    private Sensor accelerometer;
    private Sensor proximitySensor;
    private PowerManager.WakeLock shakeWakeLock;
    // Separate lock for incoming calls. Kept apart from the shake lock so the
    // short shake release cannot cut a call wake short.
    private PowerManager.WakeLock callWakeLock;
    // Keeps the CPU awake while listening for a shake with the screen off, so a
    // light bump is delivered immediately instead of waiting for the next doze
    // maintenance window. Held only during screen-off shake listening.
    private PowerManager.WakeLock cpuWakeLock;
    private boolean screenOn = true;
    private boolean sensorRegistered;
    private boolean proximityRegistered;
    // A proximity reading has to arrive before shake waking is allowed. Until
    // then the state is treated as "covered" so movement while putting the phone
    // into a pocket cannot slip through before the first sample.
    private boolean proximityKnown;
    private boolean proximityNear;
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
    private boolean pocketMode;
    private boolean wakeOnCall;
    private boolean volumeUpWake;
    // Keeps the screen-on half of a quick double tap from running the normal
    // volume-up mapping (screen off/power menu) right after a wake press.
    private long lastVolumeWakeAt;
    private final List<CallRegistration> callRegistrations = new ArrayList<>();

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(action)) {
                screenOn = true;
                releaseCallWakeLock();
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
            proximitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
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
            callWakeLock = powerManager.newWakeLock(
                    PowerManager.ACQUIRE_CAUSES_WAKEUP
                            | PowerManager.SCREEN_BRIGHT_WAKE_LOCK,
                    "PowerButtonClean:CallWake");
            callWakeLock.setReferenceCounted(false);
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
        releaseCallWakeLock();
        stopCallListening();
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
        pocketMode = preferences.getBoolean("pocket_mode", true);
        wakeOnCall = preferences.getBoolean("wake_on_call", false);
        volumeUpWake = preferences.getBoolean("volume_up_wake", false);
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
        updateCallListening();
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
        int mode = audioMode();
        // Never remap volume keys while ringing or in a call. Passing them to the
        // system keeps "volume key silences the ringer" and in-call volume
        // working, and an accidental pocket press cannot lock the screen while
        // the call is trying to light it.
        if (mode == AudioManager.MODE_RINGTONE
                || mode == AudioManager.MODE_IN_CALL
                || mode == AudioManager.MODE_IN_COMMUNICATION) {
            if (mode == AudioManager.MODE_RINGTONE && volumeUpWake && volumeUp
                    && action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0
                    && !isInteractive()) {
                lastVolumeWakeAt = SystemClock.uptimeMillis();
                wakeScreen();
            }
            return false;
        }

        // Pocket alternative to shake-to-wake: volume up wakes while the screen
        // is off and is consumed; volume down deliberately falls through to the
        // system so it stays a plain volume-down key.
        if (volumeUpWake && !isInteractive()) {
            if (volumeUp) {
                lastVolumeWakeAt = SystemClock.uptimeMillis();
                if (action == KeyEvent.ACTION_DOWN) {
                    cancelPendingSingle(true);
                    setLastDownAt(true, 0L);
                    setConsumeKeyUp(true, true);
                    wakeScreen();
                    return true;
                }
                if (action == KeyEvent.ACTION_UP) {
                    setConsumeKeyUp(true, false);
                }
                return true;
            }
            return false;
        }

        // The second press of a quick double tap arrives after the screen turns
        // on. Swallow it briefly so the screen-on mapping (for example "turn off
        // screen") cannot immediately undo the wake.
        if (volumeUpWake && volumeUp && isInteractive()
                && SystemClock.uptimeMillis() - lastVolumeWakeAt < 700L) {
            if (action == KeyEvent.ACTION_DOWN) {
                setConsumeKeyUp(true, true);
            } else if (action == KeyEvent.ACTION_UP) {
                setConsumeKeyUp(true, false);
            }
            return true;
        }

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

    private int audioMode() {
        AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        return audio == null ? AudioManager.MODE_NORMAL : audio.getMode();
    }

    private boolean isInteractive() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        return pm == null || pm.isInteractive();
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
        // Proximity gating only matters while the screen is off. With the screen
        // on the shake handler is a no-op, so skip the extra sensor.
        boolean shouldGateByProximity = shouldListen && pocketMode
                && proximitySensor != null && !screenOn;
        // Keep the CPU awake only while listening with the screen off; when the
        // screen is on the processor is already awake.
        if (shouldListen && !screenOn) {
            acquireCpuWakeLock();
        } else {
            releaseCpuWakeLock();
        }
        updateProximityRegistration(shouldGateByProximity);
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

    private void updateProximityRegistration(boolean shouldRegister) {
        if (shouldRegister == proximityRegistered) {
            return;
        }
        if (shouldRegister) {
            // Unknown is treated as covered until the first sample arrives. This
            // closes the short window while the phone is being slipped into a
            // pocket, when movement is most likely to look like a shake.
            proximityKnown = false;
            proximityNear = true;
            proximityRegistered = sensorManager.registerListener(
                    this, proximitySensor, SensorManager.SENSOR_DELAY_NORMAL);
        } else {
            if (sensorManager != null) {
                sensorManager.unregisterListener(this, proximitySensor);
            }
            proximityRegistered = false;
            proximityKnown = false;
            proximityNear = false;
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
        if (event == null || event.values == null || event.values.length == 0) {
            return;
        }
        // Proximity events are only routed here while the screen is off and
        // pocket mode is active. A covered sensor (pocket/bag) blocks the wake
        // below; walking then cannot light the display no matter how sensitive
        // the shake level is.
        if (event.sensor != null && event.sensor.getType() == Sensor.TYPE_PROXIMITY) {
            float maxRange = event.sensor.getMaximumRange();
            proximityKnown = true;
            proximityNear = maxRange > 0f && event.values[0] < maxRange;
            return;
        }
        // Screen-state gating is handled by register/unregister in applySensorState
        // (the sensor is only registered while the screen is off, or always in
        // enhanced mode). Do NOT gate on screenOn here: the previous
        // "!screenOn && !enhancedMode" clause discarded exactly the screen-off
        // events normal mode relies on, so shake-to-wake never fired unless
        // enhanced mode was enabled.
        if (shakeLevel == 0 || event.values.length < 3) {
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
            // Pocket mode: a covered sensor, or no sample yet, suppresses the
            // wake. lastShakeAt is intentionally not advanced, so the first
            // valid shake after taking the phone out wakes immediately.
            if (pocketMode && proximityRegistered
                    && (!proximityKnown || proximityNear)) {
                return;
            }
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

    /**
     * Listen for incoming calls only while the opt-in setting is on and
     * READ_PHONE_STATE is granted. Registering per active subscription covers
     * dual-SIM phones, where listening on the default manager alone can miss a
     * call that arrives on the second SIM.
     */
    @SuppressLint("MissingPermission") // hasReadPhoneState() is checked above.
    private void updateCallListening() {
        stopCallListening();
        if (!wakeOnCall || !SystemUtils.hasReadPhoneState(this)) {
            return;
        }
        TelephonyManager base = (TelephonyManager) getSystemService(TELEPHONY_SERVICE);
        if (base == null) {
            return;
        }
        List<Integer> subscriptionIds = new ArrayList<>();
        try {
            SubscriptionManager manager =
                    (SubscriptionManager) getSystemService(TELEPHONY_SUBSCRIPTION_SERVICE);
            if (manager != null) {
                List<SubscriptionInfo> subscriptions = manager.getActiveSubscriptionInfoList();
                if (subscriptions != null) {
                    for (SubscriptionInfo info : subscriptions) {
                        int id = info.getSubscriptionId();
                        if (!subscriptionIds.contains(id)) {
                            subscriptionIds.add(id);
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Some OEM builds restrict subscription queries; use the default below.
        }
        if (subscriptionIds.isEmpty()) {
            registerCallListener(base);
        } else {
            for (int id : subscriptionIds) {
                try {
                    registerCallListener(base.createForSubscriptionId(id));
                } catch (RuntimeException ignored) {
                    // Skip an inaccessible subscription and keep the others.
                }
            }
        }
    }

    private void registerCallListener(TelephonyManager manager) {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                ModernCallCallback callback = new ModernCallCallback();
                manager.registerTelephonyCallback(getMainExecutor(), callback);
                callRegistrations.add(new CallRegistration(manager, callback, true));
            } else {
                LegacyCallListener listener = new LegacyCallListener();
                manager.listen(listener, PhoneStateListener.LISTEN_CALL_STATE);
                callRegistrations.add(new CallRegistration(manager, listener, false));
            }
        } catch (RuntimeException ignored) {
            // Missing permission or an OEM restriction: call wake simply stays off.
        }
    }

    @SuppressWarnings("deprecation")
    private void stopCallListening() {
        for (CallRegistration registration : callRegistrations) {
            try {
                if (registration.modern && Build.VERSION.SDK_INT >= 31) {
                    registration.manager.unregisterTelephonyCallback(
                            (TelephonyCallback) registration.callback);
                } else {
                    registration.manager.listen(
                            (PhoneStateListener) registration.callback,
                            PhoneStateListener.LISTEN_NONE);
                }
            } catch (RuntimeException ignored) {
                // The manager may already have dropped the callback.
            }
        }
        callRegistrations.clear();
    }

    private void handleIncomingCall() {
        if (!wakeOnCall || isInteractive() || callWakeLock == null) {
            return;
        }
        if (callWakeLock.isHeld()) {
            return;
        }
        try {
            callWakeLock.acquire(CALL_WAKE_TIMEOUT_MS);
        } catch (RuntimeException ignored) {
            // A manufacturer battery policy can reject the lock; the system's
            // own incoming-call handling is unaffected.
        }
    }

    private void releaseCallWakeLock() {
        if (callWakeLock != null && callWakeLock.isHeld()) {
            callWakeLock.release();
        }
    }

    private static final class CallRegistration {
        final TelephonyManager manager;
        final Object callback;
        final boolean modern;

        CallRegistration(TelephonyManager manager, Object callback, boolean modern) {
            this.manager = manager;
            this.callback = callback;
            this.modern = modern;
        }
    }

    @TargetApi(Build.VERSION_CODES.S)
    private final class ModernCallCallback extends TelephonyCallback
            implements TelephonyCallback.CallStateListener {
        @Override
        public void onCallStateChanged(int state) {
            if (state == TelephonyManager.CALL_STATE_RINGING) {
                handleIncomingCall();
            }
        }
    }

    @SuppressWarnings("deprecation")
    private final class LegacyCallListener extends PhoneStateListener {
        @Override
        public void onCallStateChanged(int state, String phoneNumber) {
            if (state == TelephonyManager.CALL_STATE_RINGING) {
                handleIncomingCall();
            }
        }
    }

    /** Called after the user grants or revokes READ_PHONE_STATE in the app. */
    public static void refreshCallWake() {
        PowerButtonService service = instance;
        if (service != null) {
            service.handler.post(service::updateCallListening);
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
        if (Build.VERSION.SDK_INT < 26) {
            return; // Channels do not exist on Android 7.x.
        }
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
