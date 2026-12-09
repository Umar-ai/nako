package com.umar.nako.util;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDelegate;

/**
 * Persists the user's light/dark choice in SharedPreferences and applies it app-wide.
 * Until the user toggles once, the app follows the system setting.
 */
public final class ThemeManager {

    private static final String PREFS_NAME = "nako_prefs";
    private static final String KEY_NIGHT_MODE = "night_mode";

    private ThemeManager() {
        // Utility class.
    }

    /** Applies the saved mode. Call once from Application.onCreate(). */
    public static void applySavedTheme(@NonNull Context context) {
        AppCompatDelegate.setDefaultNightMode(getSavedMode(context));
    }

    /** Saves and applies the user's choice. The current activity is recreated automatically. */
    public static void setDarkEnabled(@NonNull Context context, boolean dark) {
        int mode = dark ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO;
        prefs(context).edit().putInt(KEY_NIGHT_MODE, mode).apply();
        AppCompatDelegate.setDefaultNightMode(mode);
    }

    /** Returns true if the dark theme is currently displayed (saved choice or system default). */
    public static boolean isDarkActive(@NonNull Context context) {
        int nightMask = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return nightMask == Configuration.UI_MODE_NIGHT_YES;
    }

    private static int getSavedMode(Context context) {
        int mode = prefs(context).getInt(KEY_NIGHT_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        // Guard against corrupted values.
        if (mode != AppCompatDelegate.MODE_NIGHT_YES && mode != AppCompatDelegate.MODE_NIGHT_NO) {
            return AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        }
        return mode;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
