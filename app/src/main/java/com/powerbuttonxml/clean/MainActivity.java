package com.powerbuttonxml.clean;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Main settings screen, with only local controls and no ad placeholders. */
public class MainActivity extends Activity {
    /** Order must match the double-tap spinner in gestureCard(). */
    private static final int[] DOUBLE_ACTION_VALUES = {
            Prefs.DOUBLE_NONE, Prefs.FLASHLIGHT, Prefs.CAMERA
    };
    private static final int REQUEST_READ_PHONE_STATE = 21;
    private static final int REQUEST_BLUETOOTH_CONNECT = 22;

    private Switch wakeOnCallSwitch;
    private Switch volumeUpWakeSwitch;
    private Switch bluetoothAutoPlaySwitch;
    private TextView bluetoothTargetLabel;
    private TextView batteryDesignValue;
    private TextView batteryMeasuredValue;
    private TextView batteryHealthValue;
    private TextView batterySpanText;
    private TextView batteryUpdatedText;
    private BroadcastReceiver batteryReceiver;
    private boolean batteryReceiverRegistered;
    // Prevents the programmatic re-check of a switch from writing the preference
    // or showing the "keep one wake method" toast again.
    private boolean syncingWakeToggles;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildScreen();
        maybeRequestNotificationPermission();
    }

    /**
     * Notifications power the persistent quick-action toolbar, so ask for the
     * permission proactively on first entry (Android 13+). Users who skipped
     * onboarding still get the prompt; the in-app switch lets them retry later.
     */
    private void maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && !Prefs.notificationPrompted(this)
                && !SystemUtils.isNotificationEnabled(this)) {
            Prefs.setNotificationPrompted(this, true);
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 20);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
            int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_READ_PHONE_STATE) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            Prefs.setWakeOnCall(this, granted);
            if (wakeOnCallSwitch != null) {
                wakeOnCallSwitch.setChecked(granted);
            }
            PowerButtonService.refreshCallWake();
            if (!granted) {
                Toast.makeText(this, R.string.call_wake_permission_denied,
                        Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQUEST_BLUETOOTH_CONNECT) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            Prefs.setBluetoothAutoPlay(this, granted);
            if (bluetoothAutoPlaySwitch != null) {
                bluetoothAutoPlaySwitch.setChecked(granted);
            }
            PowerButtonService.refreshBluetoothAutoPlay();
            if (!granted) {
                Toast.makeText(this, R.string.bluetooth_auto_play_permission_denied,
                        Toast.LENGTH_LONG).show();
            }
        }
        updateStatus();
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

        content.addView(header());
        content.addView(statusCard());
        content.addView(languageCard());
        content.addView(Ui.sectionTitle(this, getString(R.string.gesture_settings)));
        content.addView(gestureCard());
        content.addView(Ui.sectionTitle(this, getString(R.string.wake_settings)));
        content.addView(wakeCard());
        content.addView(Ui.sectionTitle(this, getString(R.string.battery_section)));
        content.addView(batteryCard());
        content.addView(Ui.sectionTitle(this, getString(R.string.quick_actions)));
        content.addView(quickActionCard());
        content.addView(Ui.sectionTitle(this, getString(R.string.bluetooth_auto_play_section)));
        content.addView(bluetoothAutoPlayCard());
        content.addView(Ui.sectionTitle(this, getString(R.string.reliability)));
        content.addView(environmentCard());
        content.addView(reliabilityCard());
        content.addView(aboutCard());

        setContentView(scroll);
    }

    private LinearLayout header() {
        LinearLayout header = Ui.vertical(this);
        TextView title = Ui.text(this, getString(R.string.main_title), 30, R.color.text_primary, true);
        header.addView(title);
        TextView subtitle = Ui.text(this, getString(R.string.main_subtitle), 14,
                R.color.text_secondary, false);
        subtitle.setPadding(0, dp(6), 0, dp(12));
        header.addView(subtitle);
        return header;
    }

    private LinearLayout statusCard() {
        LinearLayout card = Ui.card(this);
        LinearLayout row = Ui.horizontal(this);
        TextView title = Ui.text(this, "", 18, R.color.text_primary, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(title);
        TextView badge = Ui.badge(this, "", false);
        row.addView(badge);
        card.addView(row);

        TextView detail = Ui.text(this, getString(R.string.status_ready_detail), 14,
                R.color.text_secondary, false);
        detail.setPadding(0, dp(10), 0, 0);
        card.addView(detail);

        Button settings = new Button(this);
        settings.setText(R.string.accessibility_settings);
        settings.setAllCaps(false);
        settings.setBackgroundResource(R.drawable.bg_button);
        settings.setTextColor(getColor(R.color.accent));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        params.topMargin = dp(14);
        settings.setLayoutParams(params);
        settings.setOnClickListener(v -> SystemUtils.openAccessibilitySettings(this));
        card.addView(settings);

        TextView accessibilityHint = Ui.text(this,
                getString(R.string.accessibility_button_hint), 12,
                R.color.text_secondary, false);
        accessibilityHint.setPadding(0, dp(12), 0, 0);
        card.addView(accessibilityHint);
        return card;
    }

    private LinearLayout languageCard() {
        LinearLayout card = Ui.card(this);
        String[] languages = {
                getString(R.string.language_system),
                getString(R.string.language_zh),
                getString(R.string.language_en)
        };
        card.addView(spinnerRow(getString(R.string.language), languages,
                Prefs.language(this), position -> {
                    if (Prefs.language(this) == position) {
                        return;
                    }
                    Prefs.setLanguage(this, position);
                    LocaleHelper.applyLanguage(this);
                    // The platform locale manager recreates the activity on
                    // Android 13+. Older versions need an explicit recreation.
                    if (Build.VERSION.SDK_INT < 33) {
                        recreate();
                    }
                }));
        return card;
    }

    private LinearLayout gestureCard() {
        LinearLayout card = Ui.card(this);
        String[] actions = {
                getString(R.string.action_screen_off),
                getString(R.string.action_power_menu),
                getString(R.string.action_no_action)
        };
        String[] shakeLevels = {
                getString(R.string.shake_disabled),
                getString(R.string.shake_low),
                getString(R.string.shake_medium_one),
                getString(R.string.shake_medium_two),
                getString(R.string.shake_high_one),
                getString(R.string.shake_high_two)
        };

        card.addView(spinnerRow(getString(R.string.volume_up), actions, Prefs.volumeUp(this) - 1,
                position -> Prefs.setVolumeUp(this, position + 1)));
        card.addView(spinnerRow(getString(R.string.volume_down), actions, Prefs.volumeDown(this) - 1,
                position -> Prefs.setVolumeDown(this, position + 1)));

        String[] doubleActions = {
                getString(R.string.double_press_none),
                getString(R.string.action_flashlight),
                getString(R.string.action_camera)
        };
        card.addView(spinnerRow(getString(R.string.volume_up_double), doubleActions,
                doubleActionIndex(Prefs.volumeUpDouble(this)),
                position -> Prefs.setVolumeUpDouble(this, doubleActionValue(position))));
        card.addView(spinnerRow(getString(R.string.volume_down_double), doubleActions,
                doubleActionIndex(Prefs.volumeDownDouble(this)),
                position -> Prefs.setVolumeDownDouble(this, doubleActionValue(position))));
        TextView doubleNote = Ui.text(this, getString(R.string.double_press_hint), 12,
                R.color.text_secondary, false);
        doubleNote.setPadding(0, 0, 0, dp(6));
        card.addView(doubleNote);

        TextView shakeNote = Ui.text(this, getString(R.string.shake_how_it_works), 12,
                R.color.text_secondary, false);
        shakeNote.setPadding(0, dp(2), 0, dp(4));
        card.addView(shakeNote);
        TextView shakeDetail = Ui.text(this, shakeDetailText(Prefs.shakeLevel(this)), 12,
                R.color.accent, false);
        shakeDetail.setPadding(0, 0, 0, dp(6));
        final int[] previousShakeLevel = { Prefs.shakeLevel(this) };
        card.addView(spinnerRow(getString(R.string.shake_to_wake), shakeLevels,
                Prefs.shakeLevel(this), position -> {
                    // Spinners can deliver an initial callback for the already
                    // selected item; ignore it so opening the app never changes
                    // the wake toggles by itself.
                    if (position == previousShakeLevel[0]) {
                        return;
                    }
                    previousShakeLevel[0] = position;
                    Prefs.setShakeLevel(this, position);
                    shakeDetail.setText(shakeDetailText(position));
                    // Also reconcile here: the accessibility service may be off,
                    // in which case nothing else starts the standalone listener.
                    if (position > 0) {
                        ShakeWakeService.start(this);
                    } else {
                        ShakeWakeService.stop(this);
                    }
                    // At least one screen-wake method stays available. Turning
                    // shake off while volume-up wake is off enables volume-up
                    // wake instead of silently leaving both disabled.
                    if (position == 0 && !Prefs.volumeUpWake(this)
                            && !syncingWakeToggles) {
                        Prefs.setVolumeUpWake(this, true);
                        syncingWakeToggles = true;
                        if (volumeUpWakeSwitch != null) {
                            volumeUpWakeSwitch.setChecked(true);
                        }
                        syncingWakeToggles = false;
                        Toast.makeText(this, R.string.auto_enabled_volume_wake,
                                Toast.LENGTH_LONG).show();
                    }
                }));
        card.addView(shakeDetail);
        TextView vendorNote = Ui.text(this, getString(R.string.shake_vendor_note), 12,
                R.color.text_secondary, false);
        vendorNote.setPadding(0, 0, 0, dp(4));
        card.addView(vendorNote);
        return card;
    }

    private LinearLayout wakeCard() {
        LinearLayout card = Ui.card(this);

        volumeUpWakeSwitch = new Switch(this);
        volumeUpWakeSwitch.setChecked(Prefs.volumeUpWake(this));
        volumeUpWakeSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (syncingWakeToggles) {
                return;
            }
            if (!isChecked && Prefs.shakeLevel(this) == 0) {
                // Refuse to leave shake and volume-up wake both disabled.
                syncingWakeToggles = true;
                volumeUpWakeSwitch.setChecked(true);
                syncingWakeToggles = false;
                Toast.makeText(this, R.string.keep_one_wake_method,
                        Toast.LENGTH_LONG).show();
                return;
            }
            Prefs.setVolumeUpWake(this, isChecked);
        });
        card.addView(switchRow(getString(R.string.volume_up_wake_title),
                getString(R.string.volume_up_wake_detail), volumeUpWakeSwitch));

        Switch pocketMode = new Switch(this);
        pocketMode.setChecked(Prefs.pocketMode(this));
        pocketMode.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setPocketMode(this, isChecked));
        card.addView(switchRow(getString(R.string.pocket_mode_title),
                getString(R.string.pocket_mode_detail), pocketMode));

        wakeOnCallSwitch = new Switch(this);
        wakeOnCallSwitch.setChecked(Prefs.wakeOnCall(this));
        wakeOnCallSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!isChecked) {
                Prefs.setWakeOnCall(this, false);
                PowerButtonService.refreshCallWake();
                return;
            }
            if (SystemUtils.hasReadPhoneState(this)) {
                Prefs.setWakeOnCall(this, true);
                PowerButtonService.refreshCallWake();
            } else {
                requestPermissions(new String[]{Manifest.permission.READ_PHONE_STATE},
                        REQUEST_READ_PHONE_STATE);
            }
        });
        card.addView(switchRow(getString(R.string.call_wake_title),
                getString(R.string.call_wake_detail), wakeOnCallSwitch));

        TextView hint = Ui.text(this, getString(R.string.wake_recommendation), 12,
                R.color.text_secondary, false);
        hint.setPadding(0, 0, 0, dp(4));
        card.addView(hint);
        return card;
    }

    private LinearLayout batteryCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.text(this, getString(R.string.battery_capacity_title), 18,
                R.color.text_primary, true));
        TextView detail = Ui.text(this, getString(R.string.battery_capacity_detail), 13,
                R.color.text_secondary, false);
        detail.setPadding(0, dp(6), 0, dp(12));
        card.addView(detail);

        batteryDesignValue = batteryMetric(card, R.string.battery_design_label);
        batteryMeasuredValue = batteryMetric(card, R.string.battery_measured_label);
        batteryMeasuredValue.setTextColor(getColor(R.color.accent));
        batteryHealthValue = batteryMetric(card, R.string.battery_health_label);

        batterySpanText = Ui.text(this, "", 13, R.color.text_secondary, false);
        batterySpanText.setPadding(0, dp(10), 0, 0);
        card.addView(batterySpanText);

        batteryUpdatedText = Ui.text(this, "", 12, R.color.text_secondary, false);
        batteryUpdatedText.setPadding(0, dp(4), 0, dp(8));
        card.addView(batteryUpdatedText);

        Button restart = new Button(this);
        restart.setText(R.string.battery_restart);
        restart.setAllCaps(false);
        restart.setBackgroundResource(R.drawable.bg_button);
        restart.setTextColor(getColor(R.color.accent));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        params.topMargin = dp(4);
        restart.setLayoutParams(params);
        restart.setOnClickListener(v -> {
            Prefs.resetBatteryMeasurement(this);
            refreshBatteryCard();
            Toast.makeText(this, R.string.battery_restarted, Toast.LENGTH_SHORT).show();
        });
        card.addView(restart);

        TextView method = Ui.text(this, getString(R.string.battery_method_note), 12,
                R.color.text_secondary, false);
        method.setPadding(0, dp(10), 0, 0);
        card.addView(method);

        refreshBatteryCard();
        return card;
    }

    private TextView batteryMetric(LinearLayout card, int labelRes) {
        LinearLayout row = Ui.horizontal(this);
        row.setPadding(0, dp(5), 0, dp(5));
        TextView label = Ui.text(this, getString(labelRes), 14,
                R.color.text_secondary, false);
        label.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(label);
        TextView value = Ui.text(this, "—", 15, R.color.text_primary, true);
        row.addView(value);
        card.addView(row);
        return value;
    }

    private void refreshBatteryCard() {
        if (batteryMeasuredValue == null) {
            return;
        }
        BatteryCapacity.Measurement m = BatteryCapacity.sample(this);
        if (!m.supported) {
            batteryDesignValue.setText(R.string.battery_design_unknown);
            batteryMeasuredValue.setText(R.string.battery_design_unknown);
            batteryHealthValue.setText("—");
            batterySpanText.setText(R.string.battery_unsupported);
            batteryUpdatedText.setText("");
            return;
        }
        batteryDesignValue.setText(m.designMah > 0
                ? getString(R.string.battery_design_format, m.designMah)
                : getString(R.string.battery_design_unknown));
        batteryMeasuredValue.setText(m.measuredMah > 0
                ? (m.reliable
                        ? getString(R.string.battery_measured_format, m.measuredMah)
                        : getString(R.string.battery_measured_estimate_format, m.measuredMah))
                : getString(R.string.battery_measuring));
        boolean healthKnown = m.designMah > 0 && m.healthPercent > 0;
        if (healthKnown) {
            batteryHealthValue.setText(
                    getString(R.string.battery_health_format, m.healthPercent));
        } else {
            batteryHealthValue.setText(m.designMah > 0
                    ? getString(R.string.battery_health_pending) : "—");
        }
        batteryHealthValue.setTextColor(getColor(healthKnown
                ? (m.healthPercent >= 80 ? R.color.accent : R.color.warning)
                : R.color.text_secondary));
        if (m.fullCharge) {
            batterySpanText.setText(R.string.battery_full_charge);
        } else if (m.spanPercent <= 0) {
            batterySpanText.setText(getString(R.string.battery_span_start, m.level));
        } else if (m.spanPercent < 10) {
            batterySpanText.setText(getString(R.string.battery_span_progress, m.spanPercent));
        } else {
            batterySpanText.setText(getString(R.string.battery_span_reliable, m.spanPercent));
        }
        String time = DateFormat.getTimeFormat(this).format(new Date(m.sampledAt));
        batteryUpdatedText.setText(getString(R.string.battery_updated_format, time));
    }

    private void registerBatteryReceiver() {
        if (batteryReceiverRegistered) {
            return;
        }
        batteryReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                refreshBatteryCard();
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(batteryReceiver, filter);
        }
        batteryReceiverRegistered = true;
    }

    private void unregisterBatteryReceiver() {
        if (!batteryReceiverRegistered) {
            return;
        }
        try {
            unregisterReceiver(batteryReceiver);
        } catch (RuntimeException ignored) {
            // The activity may already have lost its receiver registration.
        }
        batteryReceiverRegistered = false;
        batteryReceiver = null;
    }

    private static int doubleActionIndex(int value) {
        for (int i = 0; i < DOUBLE_ACTION_VALUES.length; i++) {
            if (DOUBLE_ACTION_VALUES[i] == value) {
                return i;
            }
        }
        return 0;
    }

    private static int doubleActionValue(int position) {
        if (position < 0 || position >= DOUBLE_ACTION_VALUES.length) {
            return Prefs.DOUBLE_NONE;
        }
        return DOUBLE_ACTION_VALUES[position];
    }

    /** Concrete parameters behind each shake level, shown live under the spinner. */
    private String shakeDetailText(int level) {
        if (level <= 0) {
            return getString(R.string.shake_detail_off);
        }
        String threshold;
        String rate;
        switch (level) {
            case 1:
                threshold = "50.0";
                rate = getString(R.string.shake_rate_normal);
                break;
            case 2:
                threshold = "5.0";
                rate = getString(R.string.shake_rate_normal);
                break;
            case 3:
                threshold = "6.0";
                rate = getString(R.string.shake_rate_ui);
                break;
            case 4:
                threshold = "2.1";
                rate = getString(R.string.shake_rate_game);
                break;
            default:
                threshold = "0.1";
                rate = getString(R.string.shake_rate_game);
                break;
        }
        return getString(R.string.shake_detail_format, threshold, rate);
    }

    private View spinnerRow(String labelText, String[] options, int selected,
            OnSelected listener) {
        LinearLayout row = Ui.vertical(this);
        TextView label = Ui.text(this, labelText, 15, R.color.text_primary, false);
        row.addView(label);
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, Arrays.asList(options));
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(Math.max(0, selected));
        spinner.setBackgroundTintList(ColorStateList.valueOf(getColor(R.color.accent)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        params.topMargin = dp(6);
        params.bottomMargin = dp(14);
        spinner.setLayoutParams(params);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                listener.onSelected(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) { }
        });
        row.addView(spinner);
        return row;
    }

    private LinearLayout quickActionCard() {
        LinearLayout card = Ui.card(this);
        LinearLayout firstRow = Ui.horizontal(this);
        LinearLayout secondRow = Ui.horizontal(this);
        addQuickButton(firstRow, getString(R.string.quick_screen_off), () -> quickGlobal(Prefs.SCREEN_OFF));
        addQuickButton(firstRow, getString(R.string.quick_power_menu), () -> quickGlobal(Prefs.POWER_MENU));
        addQuickButton(secondRow, getString(R.string.quick_volume_up),
                () -> PowerButtonService.adjustVolume(this, true));
        addQuickButton(secondRow, getString(R.string.quick_volume_down),
                () -> PowerButtonService.adjustVolume(this, false));
        card.addView(firstRow);
        card.addView(secondRow);
        return card;
    }

    private void addQuickButton(LinearLayout row, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setBackgroundResource(R.drawable.bg_button);
        button.setTextColor(getColor(R.color.text_primary));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, dp(58), 1f);
        params.rightMargin = dp(8);
        params.topMargin = dp(8);
        button.setLayoutParams(params);
        button.setOnClickListener(v -> action.run());
        row.addView(button);
    }

    private LinearLayout bluetoothAutoPlayCard() {
        LinearLayout card = Ui.card(this);
        bluetoothAutoPlaySwitch = new Switch(this);
        bluetoothAutoPlaySwitch.setChecked(Prefs.bluetoothAutoPlay(this));
        bluetoothAutoPlaySwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!isChecked) {
                Prefs.setBluetoothAutoPlay(this, false);
                PowerButtonService.refreshBluetoothAutoPlay();
                return;
            }
            String target = Prefs.bluetoothTargetPackage(this);
            if (!SystemUtils.isPackageInstalled(this, target)) {
                bluetoothAutoPlaySwitch.setChecked(false);
                Toast.makeText(this, R.string.bluetooth_auto_play_missing,
                        Toast.LENGTH_LONG).show();
                return;
            }
            if (!SystemUtils.hasBluetoothConnect(this)) {
                requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},
                        REQUEST_BLUETOOTH_CONNECT);
                return;
            }
            Prefs.setBluetoothAutoPlay(this, true);
            PowerButtonService.refreshBluetoothAutoPlay();
        });
        card.addView(switchRow(getString(R.string.bluetooth_auto_play_title),
                getString(R.string.bluetooth_auto_play_detail), bluetoothAutoPlaySwitch));

        LinearLayout targetRow = Ui.horizontal(this);
        targetRow.setGravity(Gravity.CENTER_VERTICAL);
        targetRow.setPadding(0, dp(2), 0, dp(10));
        TextView targetTitle = Ui.text(this, getString(R.string.bluetooth_target_app),
                15, R.color.text_primary, false);
        targetTitle.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        targetRow.addView(targetTitle);
        bluetoothTargetLabel = Ui.text(this, "", 14, R.color.accent, false);
        targetRow.addView(bluetoothTargetLabel);
        TextView arrow = Ui.text(this, "›", 20, R.color.text_secondary, false);
        arrow.setPadding(dp(8), 0, 0, 0);
        targetRow.addView(arrow);
        targetRow.setOnClickListener(v -> showBluetoothTargetPicker());
        card.addView(targetRow);
        updateBluetoothTargetLabel();
        return card;
    }

    private void updateBluetoothTargetLabel() {
        if (bluetoothTargetLabel == null) {
            return;
        }
        String target = Prefs.bluetoothTargetPackage(this);
        bluetoothTargetLabel.setText(SystemUtils.appLabel(this, target));
        bluetoothTargetLabel.setTextColor(getColor(
                SystemUtils.isPackageInstalled(this, target)
                        ? R.color.accent : R.color.warning));
    }

    private void showBluetoothTargetPicker() {
        Intent launcher = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = getPackageManager()
                .queryIntentActivities(launcher, 0);
        Map<String, String> labels = new HashMap<>();
        for (ResolveInfo info : resolved) {
            if (info.activityInfo == null) {
                continue;
            }
            String packageName = info.activityInfo.packageName;
            if (getPackageName().equals(packageName)
                    || labels.containsKey(packageName)) {
                continue;
            }
            labels.put(packageName, SystemUtils.appLabel(this, packageName));
        }
        if (labels.isEmpty()) {
            return;
        }
        final List<String> packages = new ArrayList<>(labels.keySet());
        Collections.sort(packages,
                (left, right) -> labels.get(left).compareToIgnoreCase(labels.get(right)));
        String[] items = new String[packages.size()];
        for (int i = 0; i < packages.size(); i++) {
            items[i] = labels.get(packages.get(i));
        }
        // -1 leaves nothing highlighted when the saved target is not launchable.
        int checked = packages.indexOf(Prefs.bluetoothTargetPackage(this));
        new AlertDialog.Builder(this)
                .setTitle(R.string.bluetooth_target_dialog_title)
                .setSingleChoiceItems(items, checked, (dialog, which) -> {
                    Prefs.setBluetoothTargetPackage(this, packages.get(which));
                    updateBluetoothTargetLabel();
                    PowerButtonService.refreshBluetoothAutoPlay();
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /**
     * Five checks the app cannot perform for the user. Accessibility, the
     * notification permission, the battery exemption and power saver are read
     * from the system; the vendor autostart page exposes no readable state, so
     * tapping that row records that the user has visited it.
     */
    private LinearLayout environmentCard() {
        LinearLayout card = Ui.card(this);
        LinearLayout heading = Ui.horizontal(this);
        TextView title = Ui.text(this, getString(R.string.environment_check), 16,
                R.color.text_primary, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heading.addView(title);
        TextView summary = Ui.text(this, "", 13, R.color.accent, true);
        summary.setTag("env_summary");
        heading.addView(summary);
        card.addView(heading);

        card.addView(environmentRow("env_access", R.string.check_accessibility_title,
                () -> SystemUtils.openAccessibilitySettings(this)));
        card.addView(environmentRow("env_notification", R.string.check_notification_title,
                this::fixNotification));
        card.addView(environmentRow("env_battery", R.string.check_battery_title,
                () -> SystemUtils.requestBatteryOptimizationExemption(this)));
        card.addView(environmentRow("env_saver", R.string.check_power_saver_title,
                () -> SystemUtils.openBatterySaverSettings(this)));
        card.addView(environmentRow("env_autostart", R.string.check_autostart_title, () -> {
            Prefs.setAutoStartConfirmed(this, true);
            SystemUtils.openAutoStartSettings(this);
            updateEnvironmentCard();
        }));
        return card;
    }

    private LinearLayout environmentRow(String tag, int titleRes, Runnable action) {
        LinearLayout row = Ui.horizontal(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        TextView state = Ui.text(this, "", 18, R.color.accent, true);
        state.setLayoutParams(new LinearLayout.LayoutParams(
                dp(30), ViewGroup.LayoutParams.WRAP_CONTENT));
        state.setTag(tag + "_state");
        row.addView(state);

        LinearLayout texts = Ui.vertical(this);
        TextView title = Ui.text(this, getString(titleRes), 15, R.color.text_primary, true);
        TextView detail = Ui.text(this, "", 12, R.color.text_secondary, false);
        detail.setPadding(0, dp(2), 0, 0);
        detail.setTag(tag + "_detail");
        texts.addView(title);
        texts.addView(detail);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = Ui.text(this, "›", 20, R.color.text_secondary, false);
        arrow.setPadding(dp(8), 0, 0, 0);
        row.addView(arrow);
        row.setOnClickListener(v -> action.run());
        return row;
    }

    private void updateEnvironmentCard() {
        boolean accessibility = SystemUtils.isAccessibilityEnabled(this);
        boolean notification = SystemUtils.isNotificationEnabled(this);
        boolean battery = SystemUtils.isBatteryOptimizationIgnored(this);
        boolean autostart = Prefs.autoStartConfirmed(this);
        boolean saver = SystemUtils.isPowerSaveMode(this);

        View root = findViewById(android.R.id.content);
        updateEnvRow(root, "env_access", accessibility,
                accessibility ? R.string.check_accessibility_ok
                        : R.string.check_accessibility_missing);
        updateEnvRow(root, "env_notification", notification,
                notification ? R.string.check_notification_ok
                        : R.string.check_notification_missing);
        updateEnvRow(root, "env_battery", battery,
                battery ? R.string.check_battery_ok : R.string.check_battery_missing);
        updateEnvRow(root, "env_saver", !saver,
                saver ? R.string.check_power_saver_missing
                        : R.string.check_power_saver_ok);
        updateEnvRow(root, "env_autostart", autostart,
                autostart ? R.string.check_autostart_ok : R.string.check_autostart_manual);

        int ready = (accessibility ? 1 : 0) + (notification ? 1 : 0)
                + (battery ? 1 : 0) + (saver ? 0 : 1) + (autostart ? 1 : 0);
        View summary = root.findViewWithTag("env_summary");
        if (summary instanceof TextView) {
            ((TextView) summary).setText(
                    getString(R.string.environment_summary_format, ready, 5));
            ((TextView) summary).setTextColor(
                    getColor(ready == 5 ? R.color.accent : R.color.warning));
        }
    }

    private void updateEnvRow(View root, String tag, boolean ok, int detailRes) {
        View state = root.findViewWithTag(tag + "_state");
        if (state instanceof TextView) {
            ((TextView) state).setText(ok ? "✓" : "!");
            ((TextView) state).setTextColor(
                    getColor(ok ? R.color.accent : R.color.warning));
        }
        View detail = root.findViewWithTag(tag + "_detail");
        if (detail instanceof TextView) {
            ((TextView) detail).setText(detailRes);
        }
    }

    private void fixNotification() {
        if (SystemUtils.isNotificationEnabled(this)) {
            SystemUtils.openNotificationSettings(this);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 20);
        } else {
            SystemUtils.openNotificationSettings(this);
        }
    }

    private LinearLayout reliabilityCard() {
        LinearLayout card = Ui.card(this);
        Switch enhanced = new Switch(this);
        LinearLayout enhancedRow = switchRow(getString(R.string.reliability_title),
                getString(R.string.reliability_detail), enhanced);
        enhanced.setChecked(Prefs.enhancedMode(this));
        enhanced.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setEnhancedMode(this, isChecked));
        card.addView(enhancedRow);
        return card;
    }

    private LinearLayout switchRow(String titleText, String detailText, Switch switchView) {
        LinearLayout row = Ui.vertical(this);
        LinearLayout heading = Ui.horizontal(this);
        TextView title = Ui.text(this, titleText, 16, R.color.text_primary, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heading.addView(title);
        heading.addView(switchView);
        row.addView(heading);
        TextView detail = Ui.text(this, detailText, 13, R.color.text_secondary, false);
        detail.setPadding(0, dp(4), 0, dp(16));
        row.addView(detail);
        return row;
    }

    private LinearLayout aboutCard() {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.text(this, getString(R.string.about), 16, R.color.text_primary, true));
        TextView body = Ui.text(this, getString(R.string.about_body), 13,
                R.color.text_secondary, false);
        body.setPadding(0, dp(8), 0, 0);
        card.addView(body);
        TextView version = Ui.text(this, getString(R.string.version), 12,
                R.color.accent, true);
        version.setPadding(0, dp(12), 0, 0);
        card.addView(version);
        return card;
    }

    private void quickGlobal(int action) {
        if (!PowerButtonService.performQuickAction(this, action)) {
            Toast.makeText(this, R.string.enable_service_first, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerBatteryReceiver();
        refreshBatteryCard();
        // The permission can be revoked in system settings while the app is in
        // the background; keep the switch and stored state truthful.
        if (Prefs.wakeOnCall(this) && !SystemUtils.hasReadPhoneState(this)) {
            Prefs.setWakeOnCall(this, false);
            if (wakeOnCallSwitch != null) {
                wakeOnCallSwitch.setChecked(false);
            }
            PowerButtonService.refreshCallWake();
        }
        String bluetoothTarget = Prefs.bluetoothTargetPackage(this);
        if (Prefs.bluetoothAutoPlay(this)
                && (!SystemUtils.hasBluetoothConnect(this)
                || !SystemUtils.isPackageInstalled(this, bluetoothTarget))) {
            Prefs.setBluetoothAutoPlay(this, false);
            if (bluetoothAutoPlaySwitch != null) {
                bluetoothAutoPlaySwitch.setChecked(false);
            }
            PowerButtonService.refreshBluetoothAutoPlay();
        }
        updateBluetoothTargetLabel();
        // Keep the fallback listener in sync with the stored setting, including
        // after the app was force-stopped or updated in the background.
        if (Prefs.shakeLevel(this) > 0) {
            if (!ShakeWakeService.isRunning()) {
                ShakeWakeService.start(this);
            }
        } else if (ShakeWakeService.isRunning()) {
            ShakeWakeService.stop(this);
        }
        ServiceWatchdog.clearAlert(this);
        updateStatus();
    }

    @Override
    protected void onPause() {
        unregisterBatteryReceiver();
        super.onPause();
    }

    private void updateStatus() {
        // statusCard is the second direct child of the content layout.
        ScrollView scroll = (ScrollView) ((android.view.ViewGroup)
                findViewById(android.R.id.content)).getChildAt(0);
        if (!(scroll.getChildAt(0) instanceof LinearLayout)) {
            return;
        }
        LinearLayout content = (LinearLayout) scroll.getChildAt(0);
        LinearLayout card = (LinearLayout) content.getChildAt(1);
        LinearLayout row = (LinearLayout) card.getChildAt(0);
        TextView title = (TextView) row.getChildAt(0);
        TextView badge = (TextView) row.getChildAt(1);
        boolean enabled = SystemUtils.isAccessibilityEnabled(this);
        title.setText(enabled ? R.string.status_active : R.string.status_inactive);
        title.setTextColor(getColor(enabled ? R.color.accent : R.color.warning));
        badge.setText(enabled ? R.string.status_ready : R.string.permission_required);
        badge.setTextColor(getColor(enabled ? R.color.accent : R.color.warning));

        updateEnvironmentCard();
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }

    private interface OnSelected {
        void onSelected(int position);
    }
}
