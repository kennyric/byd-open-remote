package com.bydwatch.companion.backup;

import android.content.Context;

import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.data.LocationStore;
import com.bydwatch.companion.data.SecureConfigStore;
import com.bydwatch.companion.ui.VehicleWidgetProvider;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Collects, encrypts, inspects and applies one {@code .bydbackup} archive.
 *
 * <p>All methods that touch preferences, files or SQLite are synchronous by design: the UI layer
 * calls them from a background executor so no disk work ever lands on the main thread.
 */
public final class BackupManager {

    /** Matches {@code LocationStore.DB_VERSION} for the ping schema written by this app. */
    private static final int BACKUP_DB_VERSION = 3;
    private static final String ICONS_DIR = "vehicle_icons";
    private static final String SECURE_PREFS = "securePrefs";
    private static final String WIDGET_PREFS = "widgetPrefs";
    private static final String PINGS = "pings";
    private static final String ICONS = "icons";

    /**
     * Explicit allowlist of non-secret preferences that may cross devices. Credentials, Overdrive
     * secrets, biometric auth/grace state and unknown future keys are deliberately absent.
     */
    private static final Set<String> SAFE_SECURE_KEYS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "byd_username",
                    "byd_vin",
                    "byd_region",
                    "byd_country_code",
                    "byd_vehicle_name",
                    "byd_custom_vehicle_name",
                    "byd_vehicles_json",
                    "byd_vehicles_fetched_at",
                    "byd_vehicle_custom_names",
                    "byd_widget_vehicles",
                    "byd_vehicle_icons_emoji",
                    "byd_vehicle_icons_photo",
                    "byd_vehicle_show_plate",
                    "byd_vehicle_plates",
                    "byd_vehicle_swipe_hint_dismissed",
                    "byd_default_temp_c",
                    "byd_default_temp_gear",
                    "byd_default_fan_level",
                    "byd_default_wind_mode",
                    "byd_default_ac_duration_min",
                    "byd_manual_ac_override",
                    "byd_manual_ac_detected",
                    "byd_vehicle_manual_ac_map",
                    "byd_dist_unit",
                    "byd_temp_unit",
                    "byd_pres_unit",
                    "byd_overlay_offset_top",
                    "byd_overlay_offset_bottom",
                    "byd_overlay_offset_right",
                    "byd_overlay_offset_preset",
                    "byd_watch_target",
                    "byd_vehicle_status_target",
                    "byd_alerts_enabled",
                    "byd_disclaimer_accepted",
                    "byd_widget_sync_minutes",
                    "byd_drive_tracking",
                    "byd_drive_interval_minutes",
                    "byd_last_vehicle_on",
                    "byd_last_vehicle_on_ts",
                    "byd_session_ttl_minutes",
                    "byd_battery_capacity_kwh",
                    "byd_ac_tariff_per_kwh",
                    "byd_dc_tariff_per_kwh",
                    "byd_widget_style",
                    "byd_hide_extra_controls",
                    "hide_seat_ventilation",
                    "byd_verbose_logs",
                    "byd_mini_map_enabled",
                    "byd_show_watch_bridge_menu",
                    "byd_show_overdrive_menu",
                    "byd_debug_preview_zoom",
                    "byd_debug_context_zoom",
                    "byd_app_language",
                    "byd_widget_status_json",
                    "byd_widget_last_sync_ms",
                    "byd_action_combos_json",
                    "byd_widget_slots_json",
                    "byd_home_custom_buttons_json",
                    "byd_show_home_climate",
                    "byd_show_home_alerts",
                    "byd_show_home_location",
                    "byd_show_home_health",
                    "byd_last_update_check_ms",
                    "timelapse_branding",
                    "timelapse_export_seconds",
                    "timelapse_preview_seconds",
                    "byd_drive_burst_until_ms",
                    "byd_support_card_dismissed",
                    "journey_tracking_prompt_dismissed",
                    "byd_single_flight_action")));

    private static final Set<String> SAFE_WIDGET_KEYS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "last_status_json",
                    "last_sync_ms",
                    "banner_text",
                    "banner_expires_ms")));

    private static final String[] SAFE_WIDGET_PREFIXES = {
            "widget_status_",
            "widget_status_vin_",
            "widget_sync_ms_"
    };

    /** Progress is reported on the caller's worker thread; the UI marshals it itself. */
    public interface ProgressListener {
        void onProgress(int percent);
    }

    public static final class ExportSummary {
        public int settingsKeys;
        public int widgetKeys;
        public int vehicles;
        public int pings;
        public int photos;
    }

    public static final class RestorePreview {
        public long createdAt;
        public int appVersionCode;
        public String appVersionName = "";
        public int settingsKeys;
        public int vehicles;
        public int pings;
        public int photos;
    }

    public static final class RestoreResult {
        public int settingsRestored;
        public int widgetPrefsRestored;
        public int pingsInserted;
        public int pingsSkipped;
        public int photosRestored;
    }

    private BackupManager() {
    }

    /** "byd-open-remote-YYYYMMDD.bydbackup" for the document picker. */
    public static String suggestedFileName() {
        String stamp = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
        return "byd-open-remote-" + stamp + ".bydbackup";
    }

    /** Build the payload, GZIP it, encrypt it and write the envelope to {@code out}. */
    public static ExportSummary export(Context context, OutputStream out, char[] passphrase,
                                       ProgressListener listener) throws Exception {
        Context app = appContext(context);
        notify(listener, 5);
        ExportSummary summary = new ExportSummary();
        JSONObject payload = buildPayload(app, summary, listener);
        notify(listener, 72);

        byte[] gzipped = gzip(BackupCrypto.utf8(payload.toString()));
        notify(listener, 82);

        String envelope = BackupCrypto.seal(gzipped, passphrase);
        notify(listener, 94);

        out.write(envelope.getBytes(StandardCharsets.UTF_8));
        out.flush();
        notify(listener, 100);
        return summary;
    }

    /** Read a picked document into memory (payload is base64 text, so UTF-8 is lossless). */
    public static String readText(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[16 * 1024];
        int read;
        while ((read = in.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
        }
        return buffer.toString(StandardCharsets.UTF_8.name());
    }

    /** Gunzip the decrypted payload bytes. */
    public static byte[] gunzip(byte[] gzipped) throws IOException {
        try (GZIPInputStream gzip = new GZIPInputStream(
                new java.io.ByteArrayInputStream(gzipped))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, gzipped.length * 2));
            byte[] chunk = new byte[16 * 1024];
            int read;
            while ((read = gzip.read(chunk)) != -1) {
                out.write(chunk, 0, read);
            }
            return out.toByteArray();
        }
    }

    /** Count what a decrypted payload holds, for the confirmation dialog. */
    public static RestorePreview preview(JSONObject payload) {
        RestorePreview preview = new RestorePreview();
        preview.createdAt = payload.optLong("createdAt", 0L);
        preview.appVersionCode = payload.optInt("appVersionCode", 0);
        preview.appVersionName = payload.optString("appVersionName", "");
        JSONObject secure = payload.optJSONObject(SECURE_PREFS);
        preview.settingsKeys = countSafeSecureKeys(secure);
        JSONArray pings = payload.optJSONArray(PINGS);
        preview.pings = pings != null ? pings.length() : 0;
        JSONArray icons = payload.optJSONArray(ICONS);
        preview.photos = icons != null ? icons.length() : 0;
        preview.vehicles = distinctVins(pings).size();
        return preview;
    }

    /** Apply a decrypted payload: prefs, widget prefs, pings (idempotent) and photos. */
    public static RestoreResult apply(Context context, JSONObject payload) throws Exception {
        Context app = appContext(context);
        return apply(app, payload, new SecureConfigStore(app));
    }

    /** Same as {@link #apply(Context, JSONObject)} with an injectable store for tests. */
    static RestoreResult apply(Context context, JSONObject payload, SecureConfigStore secureStore)
            throws Exception {
        Context app = appContext(context);
        RestoreResult result = new RestoreResult();

        JSONObject secure = payload.optJSONObject(SECURE_PREFS);
        if (secure != null) {
            Map<String, Object> prefs = safeSecurePrefs(decodePrefs(secure));
            result.settingsRestored = secureStore.restoreAllPrefs(prefs);
        }

        JSONObject widget = payload.optJSONObject(WIDGET_PREFS);
        if (widget != null) {
            result.widgetPrefsRestored =
                    VehicleWidgetProvider.restorePrefs(app, safeWidgetPrefs(decodePrefs(widget)));
        }

        JSONArray pings = payload.optJSONArray(PINGS);
        if (pings != null && pings.length() > 0) {
            LocationStore store = LocationStore.get(app);
            if (store != null) {
                result.pingsInserted = store.importPingsJson(pings);
                result.pingsSkipped = Math.max(0, pings.length() - result.pingsInserted);
            }
        }

        JSONArray icons = payload.optJSONArray(ICONS);
        if (icons != null && icons.length() > 0) {
            result.photosRestored = writeIcons(app, icons);
        }
        return result;
    }

    private static JSONObject buildPayload(Context context, ExportSummary summary,
                                           ProgressListener listener) throws Exception {
        return buildPayload(context, summary, listener, new SecureConfigStore(context));
    }

    /** Same as the private overload, with an injectable store for tests. */
    static JSONObject buildPayload(Context context, ExportSummary summary,
                                   ProgressListener listener, SecureConfigStore secureStore)
            throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("createdAt", System.currentTimeMillis());
        payload.put("appVersionCode", BuildConfig.VERSION_CODE);
        payload.put("appVersionName", BuildConfig.VERSION_NAME);
        payload.put("dbVersion", BACKUP_DB_VERSION);

        Map<String, ?> securePrefs = secureStore.dumpAllPrefs();
        Map<String, Object> exportSecure = safeSecurePrefs(securePrefs);
        payload.put(SECURE_PREFS, encodePrefs(exportSecure));
        summary.settingsKeys = exportSecure.size();
        notify(listener, 25);

        Map<String, Object> widgetPrefs =
                safeWidgetPrefs(VehicleWidgetProvider.dumpPrefs(context));
        payload.put(WIDGET_PREFS, encodePrefs(widgetPrefs));
        summary.widgetKeys = widgetPrefs.size();
        notify(listener, 40);

        JSONArray pings = new JSONArray();
        LocationStore store = LocationStore.get(context);
        if (store != null) {
            pings = store.exportPingsJson();
        }
        payload.put(PINGS, pings);
        summary.pings = pings.length();
        summary.vehicles = distinctVins(pings).size();
        notify(listener, 60);

        JSONArray icons = readIcons(context);
        payload.put(ICONS, icons);
        summary.photos = icons.length();
        notify(listener, 68);
        return payload;
    }

    static Map<String, Object> safeSecurePrefs(Map<String, ?> prefs) {
        Map<String, Object> out = new HashMap<>();
        if (prefs == null) return out;
        for (Map.Entry<String, ?> entry : prefs.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (key != null && value != null && SAFE_SECURE_KEYS.contains(key)) {
                out.put(key, value);
            }
        }
        return out;
    }

    static Map<String, Object> safeWidgetPrefs(Map<String, ?> prefs) {
        Map<String, Object> out = new HashMap<>();
        if (prefs == null) return out;
        for (Map.Entry<String, ?> entry : prefs.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (key != null && value != null && isSafeWidgetKey(key)) {
                out.put(key, value);
            }
        }
        return out;
    }

    private static boolean isSafeWidgetKey(String key) {
        if (SAFE_WIDGET_KEYS.contains(key)) return true;
        for (String prefix : SAFE_WIDGET_PREFIXES) {
            if (key.startsWith(prefix) && key.length() > prefix.length()) {
                String suffix = key.substring(prefix.length());
                boolean digits = true;
                for (int i = 0; i < suffix.length(); i++) {
                    if (!Character.isDigit(suffix.charAt(i))) {
                        digits = false;
                        break;
                    }
                }
                if (digits) return true;
            }
        }
        return false;
    }

    private static int countSafeSecureKeys(JSONObject secure) {
        if (secure == null) return 0;
        int count = 0;
        Iterator<String> keys = secure.keys();
        while (keys.hasNext()) {
            if (SAFE_SECURE_KEYS.contains(keys.next())) count++;
        }
        return count;
    }

    private static JSONObject encodePrefs(Map<String, ?> prefs) throws JSONException {
        JSONObject out = new JSONObject();
        if (prefs == null) return out;
        for (Map.Entry<String, ?> entry : prefs.entrySet()) {
            if (entry.getKey() == null) continue;
            JSONObject tagged = encodePrefValue(entry.getValue());
            if (tagged != null) {
                out.put(entry.getKey(), tagged);
            }
        }
        return out;
    }

    /** Tagged form so String/Boolean/Integer/Long/Float/Set survive a JSON round trip. */
    private static JSONObject encodePrefValue(Object value) throws JSONException {
        if (value == null) return null;
        JSONObject out = new JSONObject();
        if (value instanceof String) {
            out.put("t", "s");
            out.put("v", value);
        } else if (value instanceof Boolean) {
            out.put("t", "b");
            out.put("v", value);
        } else if (value instanceof Integer) {
            out.put("t", "i");
            out.put("v", value);
        } else if (value instanceof Long) {
            out.put("t", "l");
            out.put("v", value);
        } else if (value instanceof Float) {
            out.put("t", "f");
            out.put("v", ((Float) value).doubleValue());
        } else if (value instanceof Set) {
            JSONArray array = new JSONArray();
            for (Object item : (Set<?>) value) {
                if (item != null) array.put(String.valueOf(item));
            }
            out.put("t", "z");
            out.put("v", array);
        } else {
            // Unknown future pref type: keep the readable string rather than dropping the key.
            out.put("t", "s");
            out.put("v", String.valueOf(value));
        }
        return out;
    }

    private static Map<String, Object> decodePrefs(JSONObject tagged) throws JSONException {
        Map<String, Object> out = new HashMap<>();
        if (tagged == null) return out;
        Iterator<String> keys = tagged.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONObject wrapper = tagged.optJSONObject(key);
            if (wrapper == null) continue;
            String type = wrapper.optString("t", "s");
            switch (type) {
                case "b":
                    out.put(key, wrapper.optBoolean("v", false));
                    break;
                case "i":
                    out.put(key, wrapper.optInt("v", 0));
                    break;
                case "l":
                    out.put(key, wrapper.optLong("v", 0L));
                    break;
                case "f":
                    out.put(key, (float) wrapper.optDouble("v", 0d));
                    break;
                case "z": {
                    Set<String> set = new HashSet<>();
                    JSONArray array = wrapper.optJSONArray("v");
                    if (array != null) {
                        for (int i = 0; i < array.length(); i++) {
                            set.add(array.optString(i, ""));
                        }
                    }
                    out.put(key, set);
                    break;
                }
                case "s":
                default:
                    out.put(key, wrapper.optString("v", ""));
                    break;
            }
        }
        return out;
    }

    private static JSONArray readIcons(Context context) throws IOException, JSONException {
        JSONArray icons = new JSONArray();
        File dir = new File(context.getFilesDir(), ICONS_DIR);
        File[] files = dir.listFiles();
        if (files == null) return icons;
        for (File file : files) {
            if (file == null || !file.isFile()) continue;
            JSONObject icon = new JSONObject();
            icon.put("name", file.getName());
            icon.put("data", Base64.getEncoder().encodeToString(readFile(file)));
            icons.put(icon);
        }
        return icons;
    }

    private static int writeIcons(Context context, JSONArray icons) throws IOException {
        File dir = new File(context.getFilesDir(), ICONS_DIR);
        if (!dir.exists() && !dir.mkdirs()) return 0;
        int restored = 0;
        for (int i = 0; i < icons.length(); i++) {
            JSONObject icon = icons.optJSONObject(i);
            if (icon == null) continue;
            String name = icon.optString("name", "");
            String data = icon.optString("data", "");
            if (!isSafeFileName(name) || data.isEmpty()) continue;
            byte[] bytes;
            try {
                bytes = Base64.getDecoder().decode(data);
            } catch (IllegalArgumentException malformed) {
                continue;
            }
            try (FileOutputStream out = new FileOutputStream(new File(dir, name))) {
                out.write(bytes);
            }
            restored++;
        }
        return restored;
    }

    /** Reject separators and dot-names so an archive cannot write outside vehicle_icons/. */
    private static boolean isSafeFileName(String name) {
        return name != null
                && !name.isEmpty()
                && !".".equals(name)
                && !"..".equals(name)
                && name.indexOf('/') < 0
                && name.indexOf('\\') < 0
                && new File(name).getName().equals(name);
    }

    private static Set<String> distinctVins(JSONArray pings) {
        Set<String> vins = new HashSet<>();
        if (pings == null) return vins;
        for (int i = 0; i < pings.length(); i++) {
            JSONObject ping = pings.optJSONObject(i);
            if (ping == null) continue;
            String vin = ping.optString("vin", "").trim();
            if (!vin.isEmpty()) vins.add(vin);
        }
        return vins;
    }

    private static byte[] readFile(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(64, file.length()));
            byte[] chunk = new byte[8 * 1024];
            int read;
            while ((read = in.read(chunk)) != -1) {
                out.write(chunk, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static byte[] gzip(byte[] raw) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(Math.max(64, raw.length / 2));
        try (GZIPOutputStream gzip = new GZIPOutputStream(buffer)) {
            gzip.write(raw);
        }
        return buffer.toByteArray();
    }

    private static void notify(ProgressListener listener, int percent) {
        if (listener != null) {
            listener.onProgress(percent);
        }
    }

    private static Context appContext(Context context) {
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }
}
