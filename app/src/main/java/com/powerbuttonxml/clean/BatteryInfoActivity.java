package com.powerbuttonxml.clean;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Read-only battery dashboard. All values come from the public BatteryManager
 * API and, for capacity only, best-effort sysfs reads; nothing is uploaded.
 */
public class BatteryInfoActivity extends Activity {
    private static final long REFRESH_MS = 1_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, TextView> values = new HashMap<>();
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, REFRESH_MS);
        }
    };
    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            batteryIntent = intent;
            refresh();
        }
    };

    private Intent batteryIntent;
    private boolean receiverRegistered;
    private TextView levelView;
    private TextView statusView;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildScreen();
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.background));
        Ui.applyInsets(this, scroll);

        LinearLayout content = Ui.vertical(this);
        content.setPadding(0, dp(12), 0, dp(24));
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout header = Ui.vertical(this);
        TextView back = Ui.text(this, getString(R.string.back), 14, R.color.accent, true);
        back.setPadding(0, dp(4), 0, dp(4));
        back.setOnClickListener(v -> finish());
        header.addView(back);
        TextView title = Ui.text(this, getString(R.string.battery_info_title), 30,
                R.color.text_primary, true);
        title.setPadding(0, dp(8), 0, 0);
        header.addView(title);
        TextView subtitle = Ui.text(this, getString(R.string.battery_info_subtitle), 14,
                R.color.text_secondary, false);
        subtitle.setPadding(0, dp(6), 0, dp(14));
        header.addView(subtitle);
        content.addView(header);

        content.addView(statusCard());
        content.addView(infoCard());
        content.addView(capacityCard());
    }

    private LinearLayout statusCard() {
        LinearLayout card = Ui.card(this);
        levelView = Ui.text(this, "--", 46, R.color.accent, true);
        card.addView(levelView);
        statusView = Ui.text(this, "", 15, R.color.text_primary, false);
        statusView.setPadding(0, dp(2), 0, 0);
        card.addView(statusView);
        return card;
    }

    private LinearLayout infoCard() {
        LinearLayout card = Ui.card(this);
        card.addView(row(getString(R.string.battery_label_status), "status"));
        card.addView(row(getString(R.string.battery_label_voltage), "voltage"));
        card.addView(row(getString(R.string.battery_label_current), "current"));
        card.addView(row(getString(R.string.battery_label_power), "power"));
        card.addView(row(getString(R.string.battery_label_temperature), "temperature"));
        card.addView(row(getString(R.string.battery_label_health), "health"));
        card.addView(row(getString(R.string.battery_label_charge_counter), "counter"));
        card.addView(row(getString(R.string.battery_label_cycles), "cycles"));
        card.addView(row(getString(R.string.battery_label_technology), "technology"));
        return card;
    }

    private LinearLayout capacityCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.text(this, getString(R.string.battery_capacity_title), 16,
                R.color.text_primary, true));
        TextView note = Ui.text(this, getString(R.string.battery_capacity_note), 12,
                R.color.text_secondary, false);
        note.setPadding(0, dp(6), 0, dp(6));
        card.addView(note);

        card.addView(row(getString(R.string.battery_label_learned_full), "learned"));
        card.addView(row(getString(R.string.battery_label_system_full), "system_full"));
        card.addView(designRow());
        card.addView(row(getString(R.string.battery_label_health_percent), "health_percent"));
        return card;
    }

    private LinearLayout row(String label, String tag) {
        LinearLayout row = Ui.horizontal(this);
        row.setPadding(0, dp(9), 0, dp(9));
        TextView name = Ui.text(this, label, 14, R.color.text_secondary, false);
        name.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(name);
        TextView value = Ui.text(this, "—", 14, R.color.text_primary, false);
        value.setGravity(Gravity.END);
        value.setTag(tag);
        values.put(tag, value);
        row.addView(value);
        return row;
    }

    private LinearLayout designRow() {
        LinearLayout row = row(getString(R.string.battery_label_design), "design");
        ((TextView) values.get("design")).setTextColor(getColor(R.color.accent));
        TextView arrow = Ui.text(this, "›", 18, R.color.text_secondary, false);
        arrow.setPadding(dp(8), 0, 0, 0);
        row.addView(arrow);
        row.setOnClickListener(v -> showDesignDialog());
        return row;
    }

    private void refresh() {
        BatteryManager manager =
                (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
        if (batteryIntent == null) {
            // Sticky broadcast is normally available immediately; fall back to a
            // properties-only view if an OEM hides it.
            batteryIntent = registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        }
        Intent battery = batteryIntent;

        int level = -1;
        int scale = 100;
        int status = -1;
        int plugged = 0;
        int health = -1;
        int voltageMv = -1;
        int tempTenths = Integer.MIN_VALUE;
        String technology = null;
        if (battery != null) {
            level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            health = battery.getIntExtra(BatteryManager.EXTRA_HEALTH, -1);
            voltageMv = battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
            tempTenths = battery.getIntExtra(
                    BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
            technology = battery.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY);
        }
        int percent = -1;
        if (manager != null) {
            int property = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (property > 0) {
                percent = property;
            }
        }
        if (percent < 0 && level >= 0 && scale > 0) {
            percent = Math.round(level * 100f / scale);
        }

        boolean charging = BatteryUtils.isCharging(status, plugged);

        int currentUa = Integer.MIN_VALUE;
        long chargeCounterUah = -1;
        if (manager != null) {
            currentUa = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            chargeCounterUah = BatteryUtils.normalizeChargeCounter(
                    manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER));
        }

        levelView.setText(percent < 0 ? "—" : getString(R.string.battery_level_format, percent));
        String pluggedText = plugged == 0 ? "" : BatteryUtils.plugLabel(this, plugged);
        String statusText = BatteryUtils.statusLabel(this, status);
        if (pluggedText.isEmpty()) {
            statusView.setText(statusText);
        } else {
            statusView.setText(getString(R.string.battery_status_with_plug,
                    statusText, pluggedText));
        }
        setValue("status", statusText);

        if (voltageMv > 0) {
            setValue("voltage", String.format(Locale.getDefault(),
                    getString(R.string.battery_voltage_format), voltageMv / 1000f));
        } else {
            setValue("voltage", "—");
        }

        if (currentUa != Integer.MIN_VALUE && currentUa != 0) {
            int magnitude = Math.abs(currentUa);
            String sign = charging ? "+" : (status == BatteryManager.BATTERY_STATUS_DISCHARGING
                    ? "-" : "");
            setValue("current", sign + getString(R.string.battery_ma_format, magnitude / 1000));
            if (voltageMv > 0) {
                double watts = magnitude / 1_000_000d * (voltageMv / 1000d);
                setValue("power", String.format(Locale.getDefault(),
                        getString(R.string.battery_watt_format), watts));
            } else {
                setValue("power", "—");
            }
        } else {
            setValue("current", "—");
            setValue("power", "—");
        }

        if (tempTenths != Integer.MIN_VALUE) {
            setValue("temperature", String.format(Locale.getDefault(),
                    getString(R.string.battery_temp_format), tempTenths / 10f));
        } else {
            setValue("temperature", "—");
        }

        setValue("health", healthText(health));

        if (chargeCounterUah > 0) {
            setValue("counter", String.format(Locale.getDefault(),
                    getString(R.string.battery_mah_format), chargeCounterUah / 1000));
        } else {
            setValue("counter", "—");
        }

        int cycles = -1;
        if (battery != null && Build.VERSION.SDK_INT >= 34) {
            cycles = battery.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1);
        }
        if (cycles < 0) {
            cycles = BatteryUtils.cycleCount();
        }
        setValue("cycles", cycles >= 0 ? String.valueOf(cycles)
                : getString(R.string.battery_unknown));

        setValue("technology", technology == null || technology.trim().isEmpty()
                ? getString(R.string.battery_unknown) : technology);

        BatteryUtils.recordFullChargeSample(this, battery, manager);
        updateCapacity();
    }

    private void updateCapacity() {
        long learnedUah = Prefs.batteryLearnedFullUah(this);
        int learnedMah = (int) Math.round(learnedUah / 1000d);
        setValue("learned", learnedMah > 0
                ? getString(R.string.battery_mah_format, learnedMah)
                : getString(R.string.battery_learned_pending));

        int systemFullMah = BatteryUtils.fullCapacityMah();
        setValue("system_full", systemFullMah > 0
                ? getString(R.string.battery_mah_format, systemFullMah)
                : "—");

        int designMah = Prefs.batteryDesignMah(this);
        boolean manual = designMah > 0;
        if (!manual) {
            designMah = BatteryUtils.designCapacityMah();
        }
        if (designMah > 0) {
            setValue("design", getString(R.string.battery_mah_format, designMah));
        } else {
            setValue("design", getString(R.string.battery_design_missing));
        }

        int fullMah = systemFullMah > 0 ? systemFullMah : learnedMah;
        if (fullMah > 0 && designMah > 0) {
            setValue("health_percent", String.format(Locale.getDefault(),
                    getString(R.string.battery_percent_format),
                    fullMah * 100f / designMah));
        } else {
            setValue("health_percent", "—");
        }
    }

    private void showDesignDialog() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint(R.string.battery_design_hint);
        int design = Prefs.batteryDesignMah(this);
        if (design <= 0) {
            design = BatteryUtils.designCapacityMah();
        }
        if (design > 0) {
            input.setText(String.valueOf(design));
            input.setSelection(input.getText().length());
        }
        int padding = dp(20);
        input.setPadding(padding, dp(8), padding, dp(8));

        new AlertDialog.Builder(this)
                .setTitle(R.string.battery_design_dialog_title)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String text = input.getText().toString().trim();
                    if (text.isEmpty()) {
                        Prefs.setBatteryDesignMah(this, 0);
                        refresh();
                        return;
                    }
                    int value;
                    try {
                        value = Integer.parseInt(text);
                    } catch (NumberFormatException e) {
                        value = -1;
                    }
                    if (value < 100 || value > 30_000) {
                        android.widget.Toast.makeText(this,
                                R.string.battery_design_invalid,
                                android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    Prefs.setBatteryDesignMah(this, value);
                    refresh();
                })
                .setNeutralButton(R.string.battery_design_reset, (dialog, which) -> {
                    Prefs.setBatteryDesignMah(this, 0);
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void setValue(String tag, String text) {
        TextView view = values.get(tag);
        if (view != null) {
            view.setText(text);
        }
    }

    private String healthText(int health) {
        switch (health) {
            case BatteryManager.BATTERY_HEALTH_GOOD:
                return getString(R.string.battery_health_good);
            case BatteryManager.BATTERY_HEALTH_OVERHEAT:
                return getString(R.string.battery_health_overheat);
            case BatteryManager.BATTERY_HEALTH_DEAD:
                return getString(R.string.battery_health_dead);
            case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE:
                return getString(R.string.battery_health_over_voltage);
            case BatteryManager.BATTERY_HEALTH_COLD:
                return getString(R.string.battery_health_cold);
            case BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE:
                return getString(R.string.battery_health_failure);
            default:
                return getString(R.string.battery_unknown);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!receiverRegistered) {
            batteryIntent = registerReceiver(batteryReceiver,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            receiverRegistered = true;
        }
        refresh();
        handler.removeCallbacks(ticker);
        handler.postDelayed(ticker, REFRESH_MS);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(ticker);
        if (receiverRegistered) {
            unregisterReceiver(batteryReceiver);
            receiverRegistered = false;
        }
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }
}
