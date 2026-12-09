package com.umar.nako;

import android.app.Application;

import com.umar.nako.util.ThemeManager;

/** Application entry point: applies the saved light/dark theme before any screen is shown. */
public class NakoApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        ThemeManager.applySavedTheme(this);
    }
}
