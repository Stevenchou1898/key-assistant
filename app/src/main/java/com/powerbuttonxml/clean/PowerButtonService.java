package com.powerbuttonxml.clean;

import android.accessibilityservice.AccessibilityService;
import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.view.accessibility.AccessibilityEvent;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.telephony.PhoneStateListener;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Foreground accessibility service for volume-key mapping and call wake.
 *
 * Shake-to-wake deliberately lives in the standalone ShakeWakeService so it
 * keeps working when the system revokes this accessibility binding.
 *
 * Lifecycle note: the system owns this service. It can be rebound after process
 * death, so all mutable state is reloaded from SharedPreferences in
 * onServiceConnected instead of being trusted from a previous process.
 */
public class PowerButtonService extends AccessibilityService {
    private static final String TAG = "PowerButtonClean";
    // Two presses of the same volume key within this window count as a double tap.
    private static final long DOUBLE_PRESS_TIMEOUT_MS = 350L;
    // A2DP stacks occasionally deliver two CONNECTED callbacks for one link.
    private static final long BT_CONNECT_DEBOUNCE_MS = 1_500L;
    // Give a paused player time to answer a media key before opening its UI.
    private static final long BT_RESUME_PROBE_MS = 900L;
    // Ignore a configured screen-off action for a moment after a shake/key wake.
    // An accidental volume-key press while picking the phone up would otherwise
    // lock the screen right after the wake lit it.
    private static final long SHAKE_WAKE_GUARD_MS = 1_000L;
    // Cold starts need time to register a media session before the next PLAY.
    private static final long BT_LAUNCH_PROBE_MS = 1_400L;

    // Assigned only for quick-action calls from MainActivity; never used as
    // persistent state. A stale reference is cleared in onDestroy.
    private static volatile PowerButtonService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences preferences;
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
    private boolean wakeOnCall;
    private boolean volumeUpWake;
    private boolean bluetoothAutoPlay;
    private boolean bluetoothReceiverRegistered;
    private boolean screenReceiverRegistered;
    private long lastBluetoothConnectAt;
    private String bluetoothTargetPackage = Prefs.DEFAULT_BLUETOOTH_TARGET;
    private boolean bluetoothTargetIsPlayer;
    // Keeps the screen-on half of a quick double tap from running the normal
    // volume-up mapping (screen off/power menu) right after a wake press.
    private long lastVolumeWakeAt;
    private final List<CallRegistration> callRegistrations = new ArrayList<>();
    // Subscription ids currently in RINGING. Kept so a call waiting while the
    // other line is already off-hook is not released by that line's state
    // change, and so dual-SIM teardown cannot drop a still-ringing call.
    private final Set<Integer> ringingSubscriptions = new HashSet<>();

    // ColorOS force-suspends the display while ringing because the vendor
    // in-call UI holds a proximity screen-off wake lock. CallFocusActivity
    // makes it drop that lock; these retries then re-light the panel if the
    // first turnScreenOn attempt arrived while the lock was still held.
    private static final long RING_RELIGHT_INTERVAL_MS = 2_500L;
    private int ringRelightAttempt;
    private final Runnable ringRelightTask = new Runnable() {
        @Override
        public void run() {
            if (ringingSubscriptions.isEmpty()) {
                return;
            }
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            boolean interactive = pm != null && pm.isInteractive();
            WakeTrace.log(PowerButtonService.this, "ring relight attempt="
                    + ringRelightAttempt + " interactive=" + interactive);
            if (!interactive) {
                ringRelightAttempt++;
                ScreenWakeState.ensureDisplayOn(PowerButtonService.this);
                handler.postDelayed(this, RING_RELIGHT_INTERVAL_MS);
            }
        }
    };

    // The vendor in-call UI only enables its proximity screen-off wake lock in
    // the window-focus callback of OplusInCallActivity (verified: focus at
    // 26.934, lock at 27.062). Keeping the transparent focus window in front
    // therefore prevents the lock from ever being created, which is the only
    // app-level way to stop the forced blackout. Re-fronting is heavy by
    // design: the call UI is launched on top of us and must be pushed back
    // within roughly 100 ms.
    private static final long RING_FRONT_INTERVAL_MS = 150L;
    private static final int RING_FRONT_MAX_ROUNDS = 80;
    private int ringFrontRound;
    private final Runnable ringFrontTask = new Runnable() {
        @Override
        public void run() {
            if (ringingSubscriptions.isEmpty()
                    || ringFrontRound++ >= RING_FRONT_MAX_ROUNDS) {
                return;
            }
            CallFocusActivity.start(PowerButtonService.this);
            handler.postDelayed(this, RING_FRONT_INTERVAL_MS);
        }
    };

    private final Runnable bluetoothLaunchPlay = () -> {
        if (bluetoothAutoPlay && bluetoothTargetIsPlayer
                && !callAudioActive() && !isMusicActive()) {
            sendMediaPlay();
        }
    };

    private final Runnable bluetoothResumeProbe = () -> {
        if (!bluetoothAutoPlay || !SystemUtils.hasBluetoothConnect(this)
                || callAudioActive()) {
            return;
        }
        if (!bluetoothTargetIsPlayer) {
            launchTargetApp();
            return;
        }
        if (isMusicActive()) {
            return;
        }
        if (!launchTargetApp()) {
            // The UI could not be opened (BAL policy); retry the media key once
            // so an already-running but silent session can still resume.
            sendMediaPlay();
            return;
        }
        // A cold start can take several seconds before the player owns a media
        // session; try twice without interrupting playback that already began.
        handler.postDelayed(bluetoothLaunchPlay, BT_LAUNCH_PROBE_MS);
        handler.postDelayed(bluetoothLaunchPlay, BT_LAUNCH_PROBE_MS * 2);
    };

    private final BroadcastReceiver bluetoothReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null
                    || !BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(
                            intent.getAction())) {
                return;
            }
            int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
            int previous = intent.getIntExtra(
                    BluetoothProfile.EXTRA_PREVIOUS_STATE, -1);
            if (state == BluetoothProfile.STATE_CONNECTED) {
                if (previous != BluetoothProfile.STATE_CONNECTED) {
                    handleBluetoothConnected();
                }
            } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                cancelBluetoothPlay();
            }
        }
    };

    // The shake service normally owns screen-on tracking because it already
    // listens for screen events. This receiver covers the case where shake is
    // off and this accessibility service owns the notification alone.
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !Intent.ACTION_SCREEN_ON.equals(intent.getAction())
                    || ShakeWakeService.isRunning()) {
                return;
            }
            ScreenWakeState.recordScreenOn(PowerButtonService.this);
            ServiceNotification.refresh(PowerButtonService.this);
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
        // Load the shake level before choosing the notification owner; the
        // field defaults to 0 and would otherwise hand ownership to this
        // service even when shake is enabled.
        reloadSettings();
        ServiceNotification.clearIssue(this);
        ServiceNotification.ensureChannel(this);
        startInForeground();
        registerScreenReceiver();
        // Re-arm the periodic health check; the system may have rebooted since
        // the last time the service was bound.
        ServiceWatchdog.ensureChannel(this);
        ServiceWatchdog.schedule(this);
        ServiceWatchdog.clearAlert(this);
        ShakeWakeService.updateNotification(this);
    }

    @Override
    public void onDestroy() {
        if (preferences != null) {
            preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener);
        }
        unregisterBluetoothReceiver();
        unregisterScreenReceiver();
        stopCallListening();
        ringingSubscriptions.clear();
        ScreenWakeState.releaseCallWake();
        cancelPendingSingles();
        ServiceWatchdog.scheduleQuickCheck(this);
        ShakeWakeService.updateNotification(this);
        if (!ShakeWakeService.isRunning()) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        }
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
                    // Rebuilding through startInForeground() also hands the
                    // notification to (or takes it back from) the standalone
                    // shake service when the shake level changes.
                    reloadSettings();
                    startInForeground();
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
        wakeOnCall = preferences.getBoolean("wake_on_call", false);
        volumeUpWake = preferences.getBoolean("volume_up_wake", false);
        bluetoothAutoPlay = preferences.getBoolean("bluetooth_auto_play", false);
        bluetoothTargetPackage = preferences.getString("bluetooth_target_package",
                Prefs.DEFAULT_BLUETOOTH_TARGET);
        bluetoothTargetIsPlayer = SystemUtils.isMediaPlayerPackage(
                this, bluetoothTargetPackage);
        WakeTrace.log(this, "settings wakeOnCall=" + wakeOnCall + " shake=" + shakeLevel
                + " volumeUpWake=" + volumeUpWake + " powerSave="
                + SystemUtils.isPowerSaveMode(this));
        updateCallListening();
        updateBluetoothReceiver();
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
                ScreenWakeState.wake(this, ScreenWakeState.displayHoldMs(this));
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
                    ScreenWakeState.wake(this, ScreenWakeState.displayHoldMs(this));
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
            if (SystemClock.uptimeMillis() - ScreenWakeState.lastWakeAt
                    < SHAKE_WAKE_GUARD_MS) {
                return;
            }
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

    /** Rebuilds the persistent notification while this service owns it. */
    public static void updateNotification(Context context) {
        PowerButtonService service = instance;
        if (service != null) {
            service.handler.post(() -> {
                if (instance == service) {
                    service.startInForeground();
                }
            });
        }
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

    /**
     * Registers the A2DP connection receiver only while the option is enabled
     * and the runtime permission is granted. It is a separate receiver from the
     * screen-state one so Bluetooth failures can never affect shake-to-wake.
     */
    private void updateBluetoothReceiver() {
        boolean shouldRegister = bluetoothAutoPlay
                && SystemUtils.hasBluetoothConnect(this);
        if (shouldRegister == bluetoothReceiverRegistered) {
            return;
        }
        if (shouldRegister) {
            IntentFilter filter = new IntentFilter(
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                // Only the system can send this protected broadcast, so exporting
                // the receiver does not expose it to other apps.
                registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(bluetoothReceiver, filter);
            }
            bluetoothReceiverRegistered = true;
        } else {
            unregisterBluetoothReceiver();
        }
    }

    private void unregisterBluetoothReceiver() {
        cancelBluetoothPlay();
        if (!bluetoothReceiverRegistered) {
            return;
        }
        try {
            unregisterReceiver(bluetoothReceiver);
        } catch (IllegalArgumentException ignored) {
            // The system may already have removed the receiver during teardown.
        }
        bluetoothReceiverRegistered = false;
    }

    private void registerScreenReceiver() {
        if (screenReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenReceiver, filter);
        }
        screenReceiverRegistered = true;
    }

    private void unregisterScreenReceiver() {
        if (!screenReceiverRegistered) {
            return;
        }
        try {
            unregisterReceiver(screenReceiver);
        } catch (IllegalArgumentException ignored) {
            // The system may already have removed the receiver during teardown.
        }
        screenReceiverRegistered = false;
    }

    private void handleBluetoothConnected() {
        if (!bluetoothAutoPlay || !SystemUtils.hasBluetoothConnect(this)
                || callAudioActive()) {
            return;
        }
        // A player must not interrupt something already playing; a plain app is
        // still opened because it does not take over audio focus.
        if (bluetoothTargetIsPlayer && isMusicActive()) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastBluetoothConnectAt < BT_CONNECT_DEBOUNCE_MS) {
            return;
        }
        lastBluetoothConnectAt = now;
        cancelBluetoothPlay();
        if (!bluetoothTargetIsPlayer) {
            launchTargetApp();
            return;
        }
        // Resume a paused session first; this needs no UI and no screen wake.
        sendMediaPlay();
        handler.postDelayed(bluetoothResumeProbe, BT_RESUME_PROBE_MS);
    }

    private void cancelBluetoothPlay() {
        handler.removeCallbacks(bluetoothResumeProbe);
        handler.removeCallbacks(bluetoothLaunchPlay);
    }

    private boolean launchTargetApp() {
        PackageManager packageManager = getPackageManager();
        Intent launch = packageManager.getLaunchIntentForPackage(bluetoothTargetPackage);
        if (launch == null) {
            return false;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            // Accessibility services are exempt from the background-activity
            // launch restriction, so this also works while the screen is off.
            startActivity(launch);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private void sendMediaPlay() {
        AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (audio == null) {
            return;
        }
        try {
            audio.dispatchMediaKeyEvent(
                    new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY));
            audio.dispatchMediaKeyEvent(
                    new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY));
        } catch (RuntimeException ignored) {
            // Some vendor builds block synthetic media keys; opening the player
            // remains as the fallback for the next probe.
        }
    }

    private boolean isMusicActive() {
        AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        return audio != null && audio.isMusicActive();
    }

    /** Never start music while ringing or in a call, mirroring the volume-key rule. */
    private boolean callAudioActive() {
        int mode = audioMode();
        return mode == AudioManager.MODE_RINGTONE
                || mode == AudioManager.MODE_IN_CALL
                || mode == AudioManager.MODE_IN_COMMUNICATION;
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
            ringingSubscriptions.clear();
            ScreenWakeState.releaseCallWake();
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
                    WakeTrace.log(this, "subscription " + id + " listener failed");
                    // Skip an inaccessible subscription and keep the others.
                }
            }
        }
        WakeTrace.log(this, "call listening subs=" + subscriptionIds
                + " registrations=" + callRegistrations.size());
    }

    @SuppressLint("MissingPermission") // hasReadPhoneState() gates updateCallListening().
    private void registerCallListener(TelephonyManager manager) {
        try {
            int subscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
            try {
                subscriptionId = manager.getSubscriptionId();
            } catch (RuntimeException ignored) {
                // Fall back to the shared invalid id; the callback still works.
            }
            if (Build.VERSION.SDK_INT >= 31) {
                ModernCallCallback callback = new ModernCallCallback(subscriptionId);
                Api31.register(manager, getMainExecutor(), callback);
                callRegistrations.add(new CallRegistration(manager, callback, true));
            } else {
                LegacyCallListener listener = new LegacyCallListener(subscriptionId);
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
                    Api31.unregister(registration.manager, registration.callback);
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

    /**
     * Runs on the main thread for every telephony state change. The screen must
     * be held for the entire ring: on the observed failure the display was
     * still on at RINGING, so wake() skipped it, and ColorOS then slept the
     * display 0.7 s later while InCallUI was starting. A dedicated call lock is
     * acquired even when interactive and released as soon as the call leaves
     * RINGING (answered, rejected, or missed).
     */
    private void handleCallState(int subscriptionId, int state) {
        WakeTrace.log(this, "call state=" + state + " sub=" + subscriptionId
                + " wakeOnCall=" + wakeOnCall + " powerSave="
                + SystemUtils.isPowerSaveMode(this));
        if (state == TelephonyManager.CALL_STATE_RINGING) {
            ringingSubscriptions.add(subscriptionId);
            if (!wakeOnCall) {
                return;
            }
            ScreenWakeState.holdForCall(this);
            WakeTrace.log(this, "RINGING on subscription " + subscriptionId
                    + ": holding screen on");
            CallFocusActivity.begin(this);
            handler.removeCallbacks(ringRelightTask);
            ringRelightAttempt = 0;
            handler.postDelayed(ringRelightTask, 1_800L);
            handler.removeCallbacks(ringFrontTask);
            ringFrontRound = 0;
            handler.post(ringFrontTask);
            return;
        }
        boolean wasRinging = ringingSubscriptions.remove(subscriptionId);
        if (ringingSubscriptions.isEmpty()) {
            handler.removeCallbacks(ringRelightTask);
            handler.removeCallbacks(ringFrontTask);
            CallFocusActivity.stop();
            ScreenWakeState.releaseCallWake();
            if (wasRinging) {
                WakeTrace.log(this, "Call state " + state + " on subscription "
                        + subscriptionId + ": released call wake");
            }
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

    // API 31 types are isolated here so loading PowerButtonService on older
    // releases never resolves TelephonyCallback. stopCallListening() runs on
    // every service start, including Android 7-11 where the class is absent.
    @TargetApi(Build.VERSION_CODES.S)
    private static final class Api31 {
        static void register(TelephonyManager manager,
                java.util.concurrent.Executor executor, Object callback) {
            manager.registerTelephonyCallback(executor, (TelephonyCallback) callback);
        }

        static void unregister(TelephonyManager manager, Object callback) {
            manager.unregisterTelephonyCallback((TelephonyCallback) callback);
        }
    }

    @TargetApi(Build.VERSION_CODES.S)
    private final class ModernCallCallback extends TelephonyCallback
            implements TelephonyCallback.CallStateListener {
        private final int subscriptionId;

        ModernCallCallback(int subscriptionId) {
            this.subscriptionId = subscriptionId;
        }

        @Override
        public void onCallStateChanged(int state) {
            int id = subscriptionId;
            handler.post(() -> handleCallState(id, state));
        }
    }

    @SuppressWarnings("deprecation")
    private final class LegacyCallListener extends PhoneStateListener {
        private final int subscriptionId;

        LegacyCallListener(int subscriptionId) {
            this.subscriptionId = subscriptionId;
        }

        @Override
        public void onCallStateChanged(int state, String phoneNumber) {
            int id = subscriptionId;
            handler.post(() -> handleCallState(id, state));
        }
    }

    /** Called after the user grants or revokes READ_PHONE_STATE in the app. */
    public static void refreshCallWake() {
        PowerButtonService service = instance;
        if (service != null) {
            service.handler.post(service::updateCallListening);
        }
    }

    /** Called after BLUETOOTH_CONNECT is granted or revoked in the app. */
    public static void refreshBluetoothAutoPlay() {
        PowerButtonService service = instance;
        if (service != null) {
            service.handler.post(() -> {
                if (service.preferences != null) {
                    service.bluetoothAutoPlay = service.preferences
                            .getBoolean("bluetooth_auto_play", false);
                }
                service.updateBluetoothReceiver();
            });
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // The vendor call UI enabling proximity is a race of roughly 100 ms
        // after its window gains focus, so its window event is the earliest
        // possible trigger to push our focus window back in front.
        if (ringingSubscriptions.isEmpty()) {
            return;
        }
        CharSequence pkg = event.getPackageName();
        if (pkg == null || !"com.android.incallui".contentEquals(pkg)) {
            return;
        }
        WakeTrace.log(this, "incallui window event type=" + event.getEventType()
                + " class=" + event.getClassName());
        CallFocusActivity.start(this);
        handler.postDelayed(() -> CallFocusActivity.start(this), 60L);
        handler.postDelayed(() -> CallFocusActivity.start(this), 160L);
    }

    /** Re-fronts the call focus window when ringing; used by its own retries. */
    static void bringCallFocusFront() {
        PowerButtonService service = instance;
        if (service == null) {
            return;
        }
        service.handler.post(() -> {
            if (!service.ringingSubscriptions.isEmpty()) {
                CallFocusActivity.start(service);
            }
        });
    }

    @Override
    public void onInterrupt() {
        // There is no feedback stream to interrupt, but the callback is required.
    }

    /**
     * Keeps exactly one foreground owner for the shared notification.
     *
     * When shake is enabled the standalone ShakeWakeService owns it, because
     * that service must survive the system revoking this accessibility binding.
     * Otherwise this service owns it, since it is the only thing still running.
     */
    private void startInForeground() {
        if (shakeLevel > 0) {
            // Detach first so the platform does not tear down the notification
            // between the two calls; the shake service then re-posts it with the
            // same id as its own foreground notification.
            stopForeground(STOP_FOREGROUND_DETACH);
            ShakeWakeService.start(this);
            ShakeWakeService.updateNotification(this);
            return;
        }
        ShakeWakeService.stop(this);
        ServiceNotification.startForeground(this);
    }
}
