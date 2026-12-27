package com.bydwatch.companion.lab;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Global presentation preferences for OverDrive UI.
 *
 * <p>Per-vehicle endpoints, device bindings, access codes, and JWTs live strictly in
 * {@link OverdriveSession} (encrypted and VIN-keyed). Legacy singleton keys in {@code car_web}
 * are kept readable only through {@link OverdriveLegacy} for explicit owner-confirmed import.
 */
public final class CarWebPrefs {

    private static final String PREFS = "car_web";
    private static final String KEY_SHOW = "show_overdrive_entry";
    private static final String KEY_HIDE_URL = "hide_url_bar";
    // Kept as the old key name so an existing toggle survives the rename.
    private static final String KEY_CONTROLS = "overdrive_shortcuts_enabled";
    private static final String KEY_CONTROLS_VISIBILITY = "overdrive_controls_visibility";
    private static final String KEY_DEFAULT_LIVE_VIEW = "default_live_view";

    /** Main-page Overdrive controls: always visible, only while connected, or never. */
    public static final String CONTROLS_ALWAYS = "always";
    public static final String CONTROLS_CONNECTED = "connected";
    public static final String CONTROLS_HIDDEN = "hidden";

    /** Default OverDrive Live View framing: split grid (mode 0) or unsplit full frame (mode 5). */
    public static final String LIVE_VIEW_GRID = "grid";
    public static final String LIVE_VIEW_FULL = "full";

    private CarWebPrefs() {}

    public static boolean showOverdrive(Context context) {
        return prefs(context).getBoolean(KEY_SHOW, false);
    }

    public static void setShowOverdrive(Context context, boolean show) {
        prefs(context).edit().putBoolean(KEY_SHOW, show).apply();
    }

    public static boolean hideUrlBar(Context context) {
        return prefs(context).getBoolean(KEY_HIDE_URL, true);
    }

    public static void setHideUrlBar(Context context, boolean hide) {
        prefs(context).edit().putBoolean(KEY_HIDE_URL, hide).apply();
    }

    public static boolean overdriveControlsEnabled(Context context) {
        return !CONTROLS_HIDDEN.equals(overdriveControlsVisibility(context));
    }

    public static void setOverdriveControlsEnabled(Context context, boolean enabled) {
        setOverdriveControlsVisibility(context,
                enabled ? CONTROLS_CONNECTED : CONTROLS_HIDDEN);
    }

    /**
     * Three-way main-page visibility. The old on/off toggle is read as a fallback so
     * existing installs keep showing the card the way they did before.
     */
    public static String overdriveControlsVisibility(Context context) {
        SharedPreferences prefs = prefs(context);
        String stored = prefs.getString(KEY_CONTROLS_VISIBILITY, null);
        if (stored == null) {
            return prefs.getBoolean(KEY_CONTROLS, false) ? CONTROLS_CONNECTED : CONTROLS_HIDDEN;
        }
        return normalizeControlsVisibility(stored);
    }

    public static void setOverdriveControlsVisibility(Context context, String visibility) {
        prefs(context).edit()
                .putString(KEY_CONTROLS_VISIBILITY,
                        normalizeControlsVisibility(visibility))
                .apply();
    }

    static String normalizeControlsVisibility(String visibility) {
        if (CONTROLS_ALWAYS.equals(visibility)) return CONTROLS_ALWAYS;
        if (CONTROLS_CONNECTED.equals(visibility)) return CONTROLS_CONNECTED;
        return CONTROLS_HIDDEN;
    }

    public static String defaultLiveView(Context context) {
        return normalizeDefaultLiveView(prefs(context).getString(KEY_DEFAULT_LIVE_VIEW, LIVE_VIEW_GRID));
    }

    public static void setDefaultLiveView(Context context, String mode) {
        prefs(context).edit()
                .putString(KEY_DEFAULT_LIVE_VIEW, normalizeDefaultLiveView(mode))
                .apply();
    }

    static String normalizeDefaultLiveView(String mode) {
        return LIVE_VIEW_FULL.equals(mode) ? LIVE_VIEW_FULL : LIVE_VIEW_GRID;
    }

    public static void reset(Context context) {
        prefs(context).edit()
                .remove(KEY_SHOW)
                .remove(KEY_HIDE_URL)
                .remove(KEY_CONTROLS)
                .remove(KEY_CONTROLS_VISIBILITY)
                .remove(KEY_DEFAULT_LIVE_VIEW)
                .apply();
        OverdriveLegacy.clearLegacy(context, null);
        OverdriveSession.clearAll(context);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
