package com.powerbuttonxml.clean;

import android.content.Context;
import android.content.Intent;
import android.os.BatteryManager;

import java.io.BufferedReader;
import java.io.FileReader;

/**
 * Battery helpers. Capacity values come from three layers, best first:
 * the sysfs fuel gauge (readable on some OEM builds), the real charge counter
 * at 100% (recorded by this app), and a manual design-capacity override.
 * None of these need root or the INTERNET permission.
 */
final class BatteryUtils {
    // Fuel gauges report charge in µAh; a few older kernels use mAh. Values
    // above this are treated as µAh, below it as mAh.
    private static final long UAH_UNIT_THRESHOLD = 30_000L;
    private static final int MIN_PLAUSIBLE_MAH = 100;
    private static final int MAX_PLAUSIBLE_MAH = 30_000;

    private static final String[] DESIGN_PATHS = {
            "/sys/class/power_supply/battery/charge_full_design",
            "/sys/class/power_supply/BATTERY/charge_full_design",
            "/sys/class/power_supply/bms/charge_full_design"
    };
    private static final String[] FULL_PATHS = {
            "/sys/class/power_supply/battery/charge_full",
            "/sys/class/power_supply/BATTERY/charge_full",
            "/sys/class/power_supply/bms/charge_full"
    };
    private static final String[] CYCLE_PATHS = {
            "/sys/class/power_supply/battery/cycle_count",
            "/sys/class/power_supply/BATTERY/cycle_count",
            "/sys/class/power_supply/bms/cycle_count"
    };

    private BatteryUtils() { }

    /** Design capacity in mAh, or 0 when the kernel does not expose it. */
    static int designCapacityMah() {
        return readCapacityMah(DESIGN_PATHS);
    }

    /** Fuel-gauge full-charge capacity in mAh, or 0 when unavailable. */
    static int fullCapacityMah() {
        return readCapacityMah(FULL_PATHS);
    }

    /** Battery cycle count, or -1 when the kernel does not expose it. */
    static int cycleCount() {
        for (String path : CYCLE_PATHS) {
            long value = readLong(path);
            if (value >= 0 && value <= 10_000) {
                return (int) value;
            }
        }
        return -1;
    }

    static String statusLabel(Context context, int status) {
        switch (status) {
            case BatteryManager.BATTERY_STATUS_CHARGING:
                return context.getString(R.string.battery_status_charging);
            case BatteryManager.BATTERY_STATUS_DISCHARGING:
                return context.getString(R.string.battery_status_discharging);
            case BatteryManager.BATTERY_STATUS_FULL:
                return context.getString(R.string.battery_status_full);
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING:
                return context.getString(R.string.battery_status_not_charging);
            default:
                return context.getString(R.string.battery_unknown);
        }
    }

    static String plugLabel(Context context, int plugged) {
        switch (plugged) {
            case BatteryManager.BATTERY_PLUGGED_AC:
                return context.getString(R.string.battery_plug_ac);
            case BatteryManager.BATTERY_PLUGGED_USB:
                return context.getString(R.string.battery_plug_usb);
            case BatteryManager.BATTERY_PLUGGED_WIRELESS:
                return context.getString(R.string.battery_plug_wireless);
            case BatteryManager.BATTERY_PLUGGED_DOCK:
                return context.getString(R.string.battery_plug_dock);
            default:
                return context.getString(R.string.battery_plug_none);
        }
    }

    static boolean isCharging(int status, int plugged) {
        return status == BatteryManager.BATTERY_STATUS_CHARGING
                || status == BatteryManager.BATTERY_STATUS_FULL
                || (status != BatteryManager.BATTERY_STATUS_DISCHARGING && plugged != 0);
    }

    /**
     * Remembers the highest charge counter seen while the battery is full.
     * Called from the battery broadcast in the accessibility service, so the
     * value is learnable without the settings screen being open.
     */
    static void recordFullChargeSample(Context context, Intent battery, BatteryManager manager) {
        if (battery == null || manager == null) {
            return;
        }
        int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        int percent = level >= 0 && scale > 0
                ? Math.round(level * 100f / scale) : -1;
        if (status != BatteryManager.BATTERY_STATUS_FULL && percent < 100) {
            return;
        }
        long counterUah = manager.getLongProperty(
                BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        counterUah = normalizeChargeCounter(counterUah);
        if (counterUah > Prefs.batteryLearnedFullUah(context)) {
            Prefs.setBatteryLearnedFullUah(context, counterUah);
        }
    }

    /**
     * The public API documents µAh, but a few fuel gauges report mAh. At full
     * charge a genuine counter is always far above 100,000 µAh, so smaller
     * values are treated as mAh.
     */
    static long normalizeChargeCounter(long raw) {
        return raw > 0 && raw < 100_000 ? raw * 1000 : raw;
    }

    private static int readCapacityMah(String[] paths) {
        for (String path : paths) {
            long raw = readLong(path);
            if (raw <= 0) {
                continue;
            }
            long mah = raw > UAH_UNIT_THRESHOLD ? raw / 1000 : raw;
            if (mah >= MIN_PLAUSIBLE_MAH && mah <= MAX_PLAUSIBLE_MAH) {
                return (int) mah;
            }
        }
        return 0;
    }

    private static long readLong(String path) {
        try (BufferedReader reader = new BufferedReader(new FileReader(path))) {
            String line = reader.readLine();
            return line == null ? -1 : Long.parseLong(line.trim());
        } catch (NumberFormatException | java.io.IOException | SecurityException ignored) {
            return -1;
        }
    }
}
