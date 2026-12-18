package com.powerbuttonxml.clean;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Estimates usable battery capacity from the fuel-gauge charge counter.
 *
 * The percentage is only used as the state of charge. The actual capacity comes
 * from the charge counter: either counter / level for an instant estimate, or
 * the change in counter divided by the change in level across a wider span.
 * The latter cancels a constant counter offset and is the value used once the
 * charge has changed enough; a reading at 99-100% uses the counter directly.
 *
 * Measurements are persisted in SharedPreferences. A reboot, a counter reset,
 * or a direction mismatch starts a fresh anchor instead of mixing incompatible
 * readings.
 */
final class BatteryCapacity {
    private static final String TAG = "PowerButtonClean";
    private static final int MIN_SPAN_PERCENT = 5;
    private static final int GOOD_SPAN_PERCENT = 10;

    static final class Measurement {
        boolean supported;
        int designMah;
        int measuredMah;
        int instantMah;
        int level;
        int spanPercent;
        int healthPercent;
        boolean reliable;
        boolean fullCharge;
        long sampledAt;
    }

    private BatteryCapacity() { }

    static Measurement sample(Context context) {
        Measurement result = new Measurement();
        result.sampledAt = System.currentTimeMillis();
        BatteryManager battery = (BatteryManager) context.getSystemService(
                Context.BATTERY_SERVICE);
        if (battery == null) {
            return result;
        }
        int counterUah = battery.getIntProperty(
                BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        int level = -1;
        int status = BatteryManager.BATTERY_STATUS_UNKNOWN;
        Intent state = context.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (state != null) {
            int raw = state.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = state.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (raw >= 0 && scale > 0) {
                level = Math.round(raw * 100f / scale);
            }
            status = state.getIntExtra(BatteryManager.EXTRA_STATUS,
                    BatteryManager.BATTERY_STATUS_UNKNOWN);
        }
        if (level < 0) {
            level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        }
        if (counterUah <= 0 || level <= 0 || level > 100) {
            return result;
        }

        result.supported = true;
        result.level = level;
        result.designMah = designCapacity(context);
        result.instantMah = level >= 99
                ? Math.round(counterUah / 1000f)
                : Math.round(counterUah / 10f / level);

        long nowElapsed = SystemClock.elapsedRealtime();
        int anchorCounter = Prefs.batteryAnchorCounter(context);
        int anchorLevel = Prefs.batteryAnchorLevel(context);
        long anchorElapsed = Prefs.batteryAnchorAt(context);
        boolean reset = anchorCounter <= 0 || anchorLevel <= 0 || anchorElapsed <= 0
                || nowElapsed < anchorElapsed;
        if (!reset) {
            int levelDelta = level - anchorLevel;
            int counterDeltaMah = Math.round((counterUah - anchorCounter) / 1000f);
            if (levelDelta != 0 && counterDeltaMah != 0
                    && Integer.signum(levelDelta) != Integer.signum(counterDeltaMah)) {
                // A counter reset or a vendor recalibration flips the relation.
                reset = true;
            } else if (Math.abs(counterDeltaMah) > 15000) {
                reset = true;
            }
        }
        if (reset) {
            Prefs.setBatteryAnchor(context, counterUah, level, nowElapsed);
            Prefs.clearBatteryBest(context);
            anchorCounter = counterUah;
            anchorLevel = level;
        } else if (level != anchorLevel) {
            int levelDelta = level - anchorLevel;
            int counterDeltaMah = Math.round((counterUah - anchorCounter) / 1000f);
            int spanCapacity = Math.round(counterDeltaMah * 100f / levelDelta);
            if (spanCapacity >= 500 && spanCapacity <= 15000
                    && Math.abs(levelDelta) > Math.abs(Prefs.batteryBestSpan(context))) {
                Prefs.setBatteryBest(context, spanCapacity, levelDelta,
                        System.currentTimeMillis());
            }
        }

        int bestSpan = Prefs.batteryBestSpan(context);
        int bestMah = Prefs.batteryBestMah(context);
        result.spanPercent = Math.abs(bestSpan);
        if (level >= 99) {
            result.measuredMah = Math.round(counterUah / 1000f);
            result.fullCharge = true;
            result.reliable = true;
        } else if (result.spanPercent >= MIN_SPAN_PERCENT && bestMah > 0) {
            result.measuredMah = bestMah;
            result.reliable = result.spanPercent >= GOOD_SPAN_PERCENT;
        } else {
            result.measuredMah = result.instantMah;
        }
        if (result.designMah > 0 && result.measuredMah > 0) {
            result.healthPercent = Math.round(
                    result.measuredMah * 100f / result.designMah);
        }

        Log.i(TAG, String.format(Locale.US,
                "battery design=%d level=%d counter=%d instant=%d span=%d best=%d",
                result.designMah, level, counterUah, result.instantMah,
                bestSpan, result.measuredMah));
        return result;
    }

    /**
     * Reads the capacity baked into power_profile.xml. PowerProfile is a
     * greylisted framework class (not blocked for target 35), but an OEM build
     * can remove it; in that case the card simply omits the design value.
     */
    private static int designCapacity(Context context) {
        int cached = Prefs.batteryDesignMah(context);
        if (cached > 0) {
            return cached;
        }
        try {
            Class<?> type = Class.forName("com.android.internal.os.PowerProfile");
            Constructor<?> constructor = type.getConstructor(Context.class);
            Object profile = constructor.newInstance(context.getApplicationContext());
            Method method = type.getMethod("getBatteryCapacity");
            Object value = method.invoke(profile);
            if (value instanceof Double) {
                double capacity = (Double) value;
                if (capacity >= 500 && capacity <= 30000) {
                    int mah = (int) Math.round(capacity);
                    Prefs.setBatteryDesignMah(context, mah);
                    return mah;
                }
            }
        } catch (Throwable ignored) {
            // Hidden API or OEM restriction: no design capacity is shown.
        }
        return 0;
    }
}
