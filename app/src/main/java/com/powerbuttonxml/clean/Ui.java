package com.powerbuttonxml.clean;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Programmatic UI helpers; no UI libraries or remote assets are needed. */
final class Ui {
    private Ui() { }

    static int dp(Activity activity, int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    static TextView text(Activity activity, String value, int size, int color, boolean bold) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(activity.getColor(color));
        view.setLineSpacing(dp(activity, 3), 1f);
        if (bold) {
            view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        return view;
    }

    static LinearLayout vertical(Activity activity) {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    static LinearLayout horizontal(Activity activity) {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    static LinearLayout card(Activity activity) {
        LinearLayout card = vertical(activity);
        card.setBackgroundResource(R.drawable.bg_card);
        card.setPadding(dp(activity, 20), dp(activity, 20), dp(activity, 20), dp(activity, 20));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(activity, 16);
        card.setLayoutParams(params);
        return card;
    }

    static TextView sectionTitle(Activity activity, String title) {
        TextView view = text(activity, title, 18, R.color.text_primary, true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(activity, 12);
        params.bottomMargin = dp(activity, 10);
        view.setLayoutParams(params);
        return view;
    }

    static TextView badge(Activity activity, String text, boolean positive) {
        TextView view = text(activity, text, 12, positive ? R.color.accent : R.color.warning, true);
        view.setPadding(dp(activity, 12), dp(activity, 7), dp(activity, 12), dp(activity, 7));
        view.setGravity(Gravity.CENTER);
        GradientDrawable background = new GradientDrawable();
        background.setColor(activity.getColor(positive ? R.color.accent_dark : R.color.surface_variant));
        background.setCornerRadius(dp(activity, 999));
        view.setBackground(background);
        return view;
    }

    static void applyInsets(Activity activity, View root) {
        int pad = dp(activity, 20);
        root.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            int left, top, right, bottom;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = windowInsets.getInsets(
                        android.view.WindowInsets.Type.systemBars()
                                | android.view.WindowInsets.Type.displayCutout());
                left = bars.left;
                top = bars.top;
                right = bars.right;
                bottom = bars.bottom;
            } else {
                left = windowInsets.getSystemWindowInsetLeft();
                top = windowInsets.getSystemWindowInsetTop();
                right = windowInsets.getSystemWindowInsetRight();
                bottom = windowInsets.getSystemWindowInsetBottom();
            }
            view.setPadding(left + pad, top + pad, right + pad, bottom + pad);
            return windowInsets;
        });
    }
}
