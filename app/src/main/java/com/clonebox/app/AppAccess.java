package com.clonebox.app;

import android.content.Context;

/** The user's local opt-in. This does not grant an Android/ROM permission. */
public final class AppAccess {
    private static final String PREFERENCES = "clonebox_user_access";
    private static final String INSTALLED_APPS = "installed_apps_allowed_v1";

    private AppAccess() { }

    public static boolean isEnabled(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .getBoolean(INSTALLED_APPS, false);
    }

    public static void setEnabled(Context context, boolean enabled) {
        context.getApplicationContext().getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit().putBoolean(INSTALLED_APPS, enabled).apply();
    }
}
