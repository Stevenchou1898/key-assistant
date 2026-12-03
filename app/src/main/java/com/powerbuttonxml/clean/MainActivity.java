package com.powerbuttonxml.clean;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;

/** Main settings screen, with only local controls and no ad placeholders. */
public class MainActivity extends Activity {
    private boolean updatingBatterySwitch;
    private boolean updatingNotificationSwitch;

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
        content.addView(Ui.sectionTitle(this, getString(R.string.quick_actions)));
        content.addView(quickActionCard());
        content.addView(Ui.sectionTitle(this, getString(R.string.reliability)));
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

        TextView shakeNote = Ui.text(this, getString(R.string.shake_how_it_works), 12,
                R.color.text_secondary, false);
        shakeNote.setPadding(0, dp(2), 0, dp(4));
        card.addView(shakeNote);
        TextView shakeDetail = Ui.text(this, shakeDetailText(Prefs.shakeLevel(this)), 12,
                R.color.accent, false);
        shakeDetail.setPadding(0, 0, 0, dp(6));
        card.addView(spinnerRow(getString(R.string.shake_to_wake), shakeLevels,
                Prefs.shakeLevel(this), position -> {
                    Prefs.setShakeLevel(this, position);
                    shakeDetail.setText(shakeDetailText(position));
                }));
        card.addView(shakeDetail);
        return card;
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

    private LinearLayout reliabilityCard() {
        LinearLayout card = Ui.card(this);
        Switch notification = new Switch(this);
        LinearLayout notificationRow = switchRow(getString(R.string.notification_toggle_title),
                getString(R.string.notification_toggle_detail), notification);
        notification.setTag("notification_switch");
        notification.setChecked(SystemUtils.isNotificationEnabled(this));
        notification.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (updatingNotificationSwitch) {
                return;
            }
            if (isChecked && !SystemUtils.isNotificationEnabled(this)) {
                if (Build.VERSION.SDK_INT >= 33) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 20);
                } else {
                    SystemUtils.openNotificationSettings(this);
                }
            } else if (!isChecked) {
                // The platform does not allow revoking the permission programmatically;
                // take the user to the system notification settings instead.
                SystemUtils.openNotificationSettings(this);
            }
        });
        card.addView(notificationRow);
        card.addView(switchRow(getString(R.string.battery_title),
                getString(R.string.battery_detail), null));
        Switch enhanced = new Switch(this);
        LinearLayout enhancedRow = switchRow(getString(R.string.reliability_title),
                getString(R.string.reliability_detail), enhanced);
        enhanced.setChecked(Prefs.enhancedMode(this));
        enhanced.setOnCheckedChangeListener((buttonView, isChecked) ->
                Prefs.setEnhancedMode(this, isChecked));
        card.addView(enhancedRow);
        card.addView(autoStartRow());
        return card;
    }

    /** Guidance row that jumps to the vendor autostart page (or app details). */
    private LinearLayout autoStartRow() {
        LinearLayout row = Ui.vertical(this);
        row.addView(Ui.text(this, getString(R.string.autostart_title), 16, R.color.text_primary, true));
        TextView detail = Ui.text(this, getString(R.string.autostart_detail), 13,
                R.color.text_secondary, false);
        detail.setPadding(0, dp(4), 0, dp(10));
        row.addView(detail);
        Button button = new Button(this);
        button.setText(R.string.autostart_button);
        button.setAllCaps(false);
        button.setBackgroundResource(R.drawable.bg_button);
        button.setTextColor(getColor(R.color.accent));
        button.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        button.setOnClickListener(v -> SystemUtils.openAutoStartSettings(this));
        row.addView(button);
        return row;
    }

    private LinearLayout switchRow(String titleText, String detailText, Switch switchView) {
        LinearLayout row = Ui.vertical(this);
        LinearLayout heading = Ui.horizontal(this);
        TextView title = Ui.text(this, titleText, 16, R.color.text_primary, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        heading.addView(title);
        Switch target = switchView;
        if (target == null) {
            target = new Switch(this);
            target.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (updatingBatterySwitch) {
                    return;
                }
                SystemUtils.openBatteryOptimizationSettings(this, isChecked);
            });
            target.setTag("battery_switch");
        }
        heading.addView(target);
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
        updateStatus();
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

        updatingBatterySwitch = true;
        View battery = content.findViewWithTag("battery_switch");
        if (battery instanceof Switch) {
            ((Switch) battery).setChecked(SystemUtils.isBatteryOptimizationIgnored(this));
        }
        updatingBatterySwitch = false;

        updatingNotificationSwitch = true;
        View notification = content.findViewWithTag("notification_switch");
        if (notification instanceof Switch) {
            ((Switch) notification).setChecked(SystemUtils.isNotificationEnabled(this));
        }
        updatingNotificationSwitch = false;
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }

    private interface OnSelected {
        void onSelected(int position);
    }
}
