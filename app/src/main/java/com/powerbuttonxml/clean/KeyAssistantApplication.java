package com.powerbuttonxml.clean;

import android.app.Application;
import android.content.Context;
import android.content.res.Configuration;

/** Applies the saved app language before activities and services are created. */
public class KeyAssistantApplication extends Application {
    @Override
    public void attachBaseContext(Context base) {
        super.attachBaseContext(LocaleHelper.wrap(base));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        // Make sure the reliability channel exists even if the user has not
        // opened the app since installing, then arm the service health check.
        ServiceWatchdog.ensureChannel(this);
        ServiceWatchdog.schedule(this);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        LocaleHelper.applyLanguage(this);
    }
}
