package com.powerbuttonxml.clean;

import android.Manifest;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.widget.Toast;

import java.util.List;

/** Small helpers shared by the onboarding and settings screens. */
public final class SystemUtils {
    // Torch state is process-wide because the accessibility service can be
    // rebound; the system reports changes through this callback so a torch
    // switched off by another app is not turned "off" again on the next tap.
    private static CameraManager torchManager;
    private static String torchCameraId;
    private static boolean torchOn;
    private static boolean torchCallbackRegistered;

    private SystemUtils() { }

    public static boolean isAccessibilityEnabled(Context context) {
        String enabled = Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtilsEmpty(enabled)) {
            return false;
        }
        String expected = context.getPackageName() + "/" + PowerButtonService.class.getName();
        for (String component : enabled.split(":")) {
            if (component.equalsIgnoreCase(expected)) {
                return true;
            }
        }
        return false;
    }

    private static boolean TextUtilsEmpty(String value) {
        return value == null || value.trim().isEmpty();
    }

    public static void openAccessibilitySettings(Context context) {
        Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    public static boolean isBatteryOptimizationIgnored(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    /**
     * Battery saver is separate from the optimization whitelist. On ColorOS
     * (and several other skins) it suspends the system lift-to-wake sensor and
     * restricts background wake services, which makes the screen look dead
     * even though the hardware is fine. The app can only surface this state.
     */
    public static boolean isPowerSaveMode(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isPowerSaveMode();
    }

    public static void openBatterySaverSettings(Context context) {
        Intent intent = new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException ignored) {
            openAppDetails(context);
        }
    }

    public static void openBatteryOptimizationSettings(Context context, boolean requestExemption) {
        Intent intent;
        if (requestExemption) {
            intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + context.getPackageName()));
        } else {
            intent = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException ignored) {
            openAppDetails(context);
        }
    }

    /**
     * One-tap request for the battery-optimization exemption. Some OEM builds
     * reject ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (or hide it), so always
     * fall back to the exemption list instead of crashing the settings screen.
     */
    public static void requestBatteryOptimizationExemption(Context context) {
        if (isBatteryOptimizationIgnored(context)) {
            openBatteryOptimizationSettings(context, false);
            return;
        }
        Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
        intent.setData(Uri.parse("package:" + context.getPackageName()));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException ignored) {
            openBatteryOptimizationSettings(context, false);
        }
    }

    private static void openAppDetails(Context context) {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        intent.setData(Uri.parse("package:" + context.getPackageName()));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
        } catch (ActivityNotFoundException ignored) {
            // Nothing else to open; the caller only uses this as a fallback.
        }
    }

    /**
     * Toggle the rear-camera torch without opening the camera. CameraManager's
     * torch mode does not need the CAMERA permission on stock Android; a few OEM
     * builds still reject it, in which case the user sees a short toast instead
     * of a crash.
     */
    public static void toggleFlashlight(Context context) {
        CameraManager manager =
                (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        if (manager == null) {
            toast(context, R.string.flashlight_unavailable);
            return;
        }
        if (manager != torchManager) {
            torchManager = manager;
            torchCameraId = null;
            torchOn = false;
            torchCallbackRegistered = false;
        }
        if (torchCameraId == null) {
            torchCameraId = findFlashCamera(manager);
            if (torchCameraId == null) {
                toast(context, R.string.flashlight_unavailable);
                return;
            }
        }
        if (!torchCallbackRegistered) {
            try {
                manager.registerTorchCallback(new CameraManager.TorchCallback() {
                    @Override
                    public void onTorchModeChanged(String cameraId, boolean enabled) {
                        if (cameraId.equals(torchCameraId)) {
                            torchOn = enabled;
                        }
                    }

                    @Override
                    public void onTorchModeUnavailable(String cameraId) {
                        if (cameraId.equals(torchCameraId)) {
                            torchOn = false;
                        }
                    }
                }, new Handler(Looper.getMainLooper()));
                torchCallbackRegistered = true;
            } catch (RuntimeException ignored) {
                // The toggle below still works; state is then tracked optimistically.
            }
        }
        try {
            boolean next = !torchOn;
            manager.setTorchMode(torchCameraId, next);
            // Update immediately so a quick second tap toggles back even before
            // the asynchronous TorchCallback arrives.
            torchOn = next;
        } catch (CameraAccessException | RuntimeException ignored) {
            toast(context, R.string.flashlight_failed);
        }
    }

    private static String findFlashCamera(CameraManager manager) {
        try {
            for (String cameraId : manager.getCameraIdList()) {
                Boolean flash = manager.getCameraCharacteristics(cameraId)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                if (Boolean.TRUE.equals(flash)) {
                    return cameraId;
                }
            }
        } catch (CameraAccessException | RuntimeException ignored) {
            // No usable camera service on this device.
        }
        return null;
    }

    /** Open the system camera app; camera intents are the only public API. */
    public static void openCamera(Context context) {
        Intent intent = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(intent);
            return;
        } catch (ActivityNotFoundException | SecurityException ignored) {
            // Fall through to the lock-screen-secure camera intent.
        }
        Intent fallback = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA_SECURE);
        fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(fallback);
        } catch (ActivityNotFoundException | SecurityException ignored) {
            toast(context, R.string.camera_unavailable);
        }
    }

    private static void toast(Context context, int messageRes) {
        Toast.makeText(context, messageRes, Toast.LENGTH_SHORT).show();
    }

    /** Whether the runtime permission for incoming-call state is granted. */
    public static boolean hasReadPhoneState(Context context) {
        return context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Bluetooth access for connection callbacks. Android 12 split the old
     * install-time BLUETOOTH permission into BLUETOOTH_CONNECT, which is a
     * runtime permission requested only when Bluetooth auto-play is enabled.
     */
    public static boolean hasBluetoothConnect(Context context) {
        if (Build.VERSION.SDK_INT < 31) {
            return true;
        }
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean isPackageInstalled(Context context, String packageName) {
        try {
            context.getPackageManager().getPackageInfo(packageName, 0);
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return false;
        }
    }

    public static String appLabel(Context context, String packageName) {
        try {
            PackageManager manager = context.getPackageManager();
            ApplicationInfo info = manager.getApplicationInfo(packageName, 0);
            CharSequence label = info.loadLabel(manager);
            return label == null || label.length() == 0 ? packageName : label.toString();
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return packageName;
        }
    }

    /**
     * Best-effort player detection for the Bluetooth target. An app counts as a
     * player when it declares the audio category, exposes a media browser
     * service, handles media buttons, or accepts audio-view intents. Tomato
     * Music is always treated as a player even if a release hides those hints.
     */
    public static boolean isMediaPlayerPackage(Context context, String packageName) {
        if (Prefs.DEFAULT_BLUETOOTH_TARGET.equals(packageName)) {
            return true;
        }
        PackageManager manager = context.getPackageManager();
        try {
            ApplicationInfo info = manager.getApplicationInfo(packageName, 0);
            if (Build.VERSION.SDK_INT >= 26
                    && info.category == ApplicationInfo.CATEGORY_AUDIO) {
                return true;
            }
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return false;
        }
        try {
            Intent browse = new Intent("android.media.browse.MediaBrowserService");
            browse.setPackage(packageName);
            if (!manager.queryIntentServices(browse, 0).isEmpty()) {
                return true;
            }
        } catch (RuntimeException ignored) {
            // Fall through to the remaining probes.
        }
        try {
            Intent mediaButton = new Intent(Intent.ACTION_MEDIA_BUTTON);
            mediaButton.setPackage(packageName);
            if (!manager.queryBroadcastReceivers(mediaButton, 0).isEmpty()) {
                return true;
            }
        } catch (RuntimeException ignored) {
            // Fall through.
        }
        try {
            Intent viewAudio = new Intent(Intent.ACTION_VIEW);
            viewAudio.setType("audio/*");
            viewAudio.setPackage(packageName);
            return !manager.queryIntentActivities(viewAudio, 0).isEmpty();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** Whether the app may post notifications (runtime permission on Android 13+). */
    public static boolean isNotificationEnabled(Context context) {
        if (Build.VERSION.SDK_INT >= 33) {
            return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        }
        NotificationManager manager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        return manager == null || manager.areNotificationsEnabled();
    }

    /** Open the system notification settings for this app so the user can enable it. */
    public static void openNotificationSettings(Context context) {
        Intent intent;
        if (Build.VERSION.SDK_INT >= 26) {
            intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.getPackageName());
        } else {
            intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + context.getPackageName()));
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    /**
     * Open the OEM "autostart" management page when one exists. Several vendors
     * (Xiaomi, Huawei, OPPO, vivo, ...) block BOOT_COMPLETED and background
     * restarts until the user whitelists the app there; the accessibility service
     * itself is rebound by the system, but the app process needs this permission
     * to stay alive for shake-to-wake and the notification toolbar after reboot.
     * Falls back to the app details page when no known OEM page is present.
     */
    public static void openAutoStartSettings(Context context) {
        String[][] components = {
                {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
                {"com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"},
                {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"},
                {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                {"com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"},
                {"com.letv.android.letvsafe", "com.letv.android.letvsafe.AutobootManageActivity"},
                {"com.asus.mobilemanager", "com.asus.mobilemanager.entry.FunctionActivity"},
        };
        for (String[] component : components) {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(component[0], component[1]));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                context.startActivity(intent);
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // Try the next vendor page.
            }
        }
        Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        fallback.setData(Uri.parse("package:" + context.getPackageName()));
        fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(fallback);
    }
}
