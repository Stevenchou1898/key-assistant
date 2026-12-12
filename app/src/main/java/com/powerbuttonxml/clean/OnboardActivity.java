package com.powerbuttonxml.clean;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Three-page first-run flow explaining permissions before the main screen. */
public class OnboardActivity extends Activity {
    private int page;
    private TextView heading;
    private TextView body;
    private TextView stepLabel;
    private TextView permissionStatus;
    private TextView accessibilityHint;
    private Button actionButton;
    private LinearLayout dots;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LocaleHelper.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Prefs.onboardingComplete(this)) {
            openMain();
            return;
        }
        buildScreen();
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.background));
        Ui.applyInsets(this, scroll);

        LinearLayout content = Ui.vertical(this);
        int maxWidth = dp(640);
        content.setPadding(0, dp(24), 0, dp(12));
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView brand = Ui.text(this, getString(R.string.brand_title), 13, R.color.accent, true);
        brand.setLetterSpacing(0.18f);
        content.addView(brand);
        TextView tagline = Ui.text(this, getString(R.string.onboarding_subtitle), 14,
                R.color.text_secondary, false);
        tagline.setPadding(0, dp(8), 0, 0);
        content.addView(tagline);

        LinearLayout spacer = new LinearLayout(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        content.addView(spacer);

        stepLabel = Ui.text(this, "1 / 3", 13, R.color.text_secondary, true);
        content.addView(stepLabel);
        heading = Ui.text(this, "", 32, R.color.text_primary, true);
        heading.setPadding(0, dp(12), 0, dp(16));
        content.addView(heading);
        body = Ui.text(this, "", 17, R.color.text_secondary, false);
        content.addView(body);

        accessibilityHint = Ui.text(this,
                getString(R.string.accessibility_button_hint), 13,
                R.color.text_secondary, false);
        accessibilityHint.setPadding(0, dp(14), 0, 0);
        content.addView(accessibilityHint);

        permissionStatus = Ui.badge(this, "", true);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusParams.topMargin = dp(24);
        permissionStatus.setLayoutParams(statusParams);
        content.addView(permissionStatus);

        LinearLayout bottomSpacer = new LinearLayout(this);
        bottomSpacer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        content.addView(bottomSpacer);

        dots = Ui.horizontal(this);
        for (int i = 0; i < 3; i++) {
            View dot = new View(this);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(24), dp(6));
            params.rightMargin = dp(7);
            dot.setLayoutParams(params);
            dots.addView(dot);
        }
        content.addView(dots);

        actionButton = new Button(this);
        actionButton.setAllCaps(false);
        actionButton.setTextSize(16);
        actionButton.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        buttonParams.topMargin = dp(24);
        actionButton.setLayoutParams(buttonParams);
        content.addView(actionButton);
        actionButton.setOnClickListener(v -> onActionClicked());

        Button skip = new Button(this);
        skip.setText(getString(R.string.skip));
        skip.setAllCaps(false);
        skip.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        skip.setTextColor(getColor(R.color.text_secondary));
        skip.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        skip.setOnClickListener(v -> finishOnboarding());
        content.addView(skip);

        setContentView(scroll);
        // Keep a readable measure on tablets without changing phone layout.
        scroll.setOnClickListener(null);
        renderPage();
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }

    private void renderPage() {
        stepLabel.setText((page + 1) + " / 3");
        switch (page) {
            case 0:
                heading.setText(R.string.page_start_title);
                body.setText(R.string.page_start_body);
                permissionStatus.setVisibility(View.GONE);
                accessibilityHint.setVisibility(View.GONE);
                actionButton.setText(R.string.next);
                break;
            case 1:
                heading.setText(R.string.page_access_title);
                body.setText(R.string.page_access_body);
                permissionStatus.setVisibility(View.VISIBLE);
                accessibilityHint.setVisibility(View.VISIBLE);
                actionButton.setText(R.string.open_settings);
                updatePermissionStatus();
                break;
            default:
                heading.setText(R.string.page_battery_title);
                body.setText(R.string.page_battery_body);
                permissionStatus.setVisibility(View.GONE);
                accessibilityHint.setVisibility(View.GONE);
                actionButton.setText(R.string.finish);
                break;
        }
        for (int i = 0; i < dots.getChildCount(); i++) {
            View dot = dots.getChildAt(i);
            dot.setBackgroundResource(i == page ? R.drawable.bg_badge : R.drawable.bg_card);
        }
    }

    private void updatePermissionStatus() {
        boolean enabled = SystemUtils.isAccessibilityEnabled(this);
        permissionStatus.setText(enabled ? R.string.permission_enabled : R.string.permission_required);
        permissionStatus.setTextColor(getColor(enabled ? R.color.accent : R.color.warning));
    }

    private void onActionClicked() {
        if (page == 0) {
            page = 1;
            renderPage();
        } else if (page == 1) {
            if (SystemUtils.isAccessibilityEnabled(this)) {
                page = 2;
                renderPage();
            } else {
                SystemUtils.openAccessibilitySettings(this);
            }
        } else {
            finishOnboarding();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (page == 1 && permissionStatus != null) {
            updatePermissionStatus();
        }
    }

    private void finishOnboarding() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 10);
        }
        Prefs.setOnboardingComplete(this, true);
        openMain();
    }

    private void openMain() {
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }
}
