package com.bydwatch.companion.lab;

import android.content.Context;
import android.content.SharedPreferences;

import com.bydwatch.companion.data.ConfigStore;

/**
 * One-shot move of the old Overdrive menu toggle (CarWebPrefs) onto the single
 * ConfigStore pref. The legacy value is read once and never written again, so a user who
 * turns the new toggle off later is not silently re-enabled on the next launch.
 */
public final class OverdriveMenuMigration {

    static final String PREFS = "byd_menu_migration";
    static final String KEY_OVERDRIVE_DONE = "overdrive_menu_migrated_v1";

    private OverdriveMenuMigration() {
    }

    public static void migrate(Context context, ConfigStore store) {
        if (context == null || store == null) return;
        SharedPreferences prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (prefs.getBoolean(KEY_OVERDRIVE_DONE, false)) return;
        if (CarWebPrefs.showOverdrive(context)) {
            store.setShowOverdriveMenu(true);
        }
        prefs.edit().putBoolean(KEY_OVERDRIVE_DONE, true).apply();
    }
}
