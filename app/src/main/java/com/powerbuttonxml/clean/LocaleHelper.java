package com.powerbuttonxml.clean;

import android.app.LocaleManager;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.os.LocaleList;

import java.util.Locale;

/**
 * App-selected language support without adding AndroidX.
 *
 * Android 13+ uses the platform per-app locale API so the system can recreate
 * components and update the launcher label correctly. Older releases wrap each
 * component context at attach time; a running service additionally updates its
 * resources and notification when the preference changes.
 */
final class LocaleHelper {
    private LocaleHelper() { }

    static Context wrap(Context base) {
        if (Prefs.language(base) == Prefs.LANGUAGE_SYSTEM) {
            return base;
        }
        Configuration configuration = new Configuration(base.getResources().getConfiguration());
        Locale locale = selectedLocale(base);
        configuration.setLocale(locale);
        configuration.setLayoutDirection(locale);
        return base.createConfigurationContext(configuration);
    }

    static void applyLanguage(Context context) {
        if (Build.VERSION.SDK_INT >= 33) {
            LocaleManager manager = (LocaleManager) context.getSystemService(Context.LOCALE_SERVICE);
            if (manager != null) {
                LocaleList locales = Prefs.language(context) == Prefs.LANGUAGE_SYSTEM
                        ? LocaleList.getEmptyLocaleList()
                        : LocaleList.forLanguageTags(languageTag(Prefs.language(context)));
                manager.setApplicationLocales(locales);
                return;
            }
        }
        applyLegacyLocale(context);
    }

    static void applyLegacyLocale(Context context) {
        Locale locale = selectedLocale(context);
        Configuration configuration = new Configuration(context.getResources().getConfiguration());
        configuration.setLocale(locale);
        configuration.setLayoutDirection(locale);
        // ContextWrapper.createConfigurationContext cannot replace an already
        // attached Service base context, so update that service's resources.
        context.getResources().updateConfiguration(configuration,
                context.getResources().getDisplayMetrics());
    }

    private static Locale selectedLocale(Context context) {
        int language = Prefs.language(context);
        if (language == Prefs.LANGUAGE_ZH) {
            return Locale.SIMPLIFIED_CHINESE;
        }
        if (language == Prefs.LANGUAGE_EN) {
            return Locale.ENGLISH;
        }
        Configuration system = Resources.getSystem().getConfiguration();
        if (Build.VERSION.SDK_INT >= 24 && !system.getLocales().isEmpty()) {
            return system.getLocales().get(0);
        }
        return Locale.getDefault();
    }

    private static String languageTag(int language) {
        return language == Prefs.LANGUAGE_ZH ? "zh-CN" : "en";
    }
}
