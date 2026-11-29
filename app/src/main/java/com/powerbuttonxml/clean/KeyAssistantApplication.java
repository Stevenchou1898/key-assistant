package com.powerbuttonxml.clean;

import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;

/** Applies the saved app language before activities and services are created. */
public class KeyAssistantApplication extends Application {
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocaleHelper.wrap(base));
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        LocaleHelper.applyLanguage(this);
    }
}
