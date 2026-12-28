package com.bydwatch.companion.automation;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * SharedPreferences-backed VIN-scoped store for v2.0 automations, smart alerts, cooldown state,
 * and recent execution logs.
 */
public final class AutomationStore {

    private static final String PREFS = "byd_automations_v2";
    private static final String KEY_SCHEDULES = "schedules";
    private static final String KEY_ZONES = "geofence_zones";
    private static final String KEY_ALERT_SETTINGS_PREFIX = "alert_settings_";
    private static final String KEY_ALERT_STATE_PREFIX = "alert_state_";
    private static final String KEY_LOGS = "logs";
    private static final int MAX_LOGS = 20;

    private AutomationStore() {}

    public static synchronized List<ClimateSchedule> getAllSchedules(Context context) {
        if (context == null) return Collections.emptyList();
        String raw = prefs(context).getString(KEY_SCHEDULES, "[]");
        List<ClimateSchedule> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                ClimateSchedule item = ClimateSchedule.fromJson(arr.optJSONObject(i));
                if (item != null) out.add(item);
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        return out;
    }

    public static synchronized List<ClimateSchedule> getSchedulesForVin(Context context, String vin) {
        String target = ClimateSchedule.normalizeVin(vin);
        if (target.isEmpty()) return Collections.emptyList();
        List<ClimateSchedule> out = new ArrayList<>();
        for (ClimateSchedule s : getAllSchedules(context)) {
            if (target.equals(s.vin)) out.add(s);
        }
        return out;
    }

    public static synchronized ClimateSchedule getScheduleById(Context context, String id) {
        if (id == null || id.trim().isEmpty()) return null;
        for (ClimateSchedule s : getAllSchedules(context)) {
            if (id.equals(s.id)) return s;
        }
        return null;
    }

    public static synchronized void saveSchedule(Context context, ClimateSchedule schedule) {
        if (context == null || schedule == null || schedule.vin.isEmpty()) return;
        List<ClimateSchedule> all = new ArrayList<>(getAllSchedules(context));
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(schedule.id)) {
                all.set(i, schedule);
                replaced = true;
                break;
            }
        }
        if (!replaced) all.add(schedule);
        persistSchedules(context, all);
    }

    public static synchronized void deleteSchedule(Context context, String id) {
        if (context == null || id == null || id.trim().isEmpty()) return;
        List<ClimateSchedule> all = new ArrayList<>(getAllSchedules(context));
        for (int i = all.size() - 1; i >= 0; i--) {
            if (id.equals(all.get(i).id)) all.remove(i);
        }
        persistSchedules(context, all);
    }

    private static void persistSchedules(Context context, List<ClimateSchedule> schedules) {
        JSONArray arr = new JSONArray();
        for (ClimateSchedule s : schedules) {
            try {
                arr.put(s.toJson());
            } catch (Exception ignored) {
            }
        }
        prefs(context).edit().putString(KEY_SCHEDULES, arr.toString()).apply();
    }

    public static synchronized SmartAlertSettings getAlertSettings(Context context, String vin) {
        String key = ClimateSchedule.normalizeVin(vin);
        if (context == null || key.isEmpty()) return SmartAlertSettings.defaults();
        String raw = prefs(context).getString(KEY_ALERT_SETTINGS_PREFIX + key, null);
        if (raw == null || raw.isEmpty()) return SmartAlertSettings.defaults();
        try {
            return SmartAlertSettings.fromJson(new JSONObject(raw));
        } catch (Exception ignored) {
            return SmartAlertSettings.defaults();
        }
    }

    public static synchronized void saveAlertSettings(Context context, String vin,
                                                      SmartAlertSettings settings) {
        String key = ClimateSchedule.normalizeVin(vin);
        if (context == null || key.isEmpty() || settings == null) return;
        try {
            prefs(context).edit()
                    .putString(KEY_ALERT_SETTINGS_PREFIX + key, settings.toJson().toString())
                    .apply();
        } catch (Exception ignored) {
        }
    }

    public static synchronized List<GeofenceZone> getZones(Context context) {
        if (context == null) return Collections.emptyList();
        String raw = prefs(context).getString(KEY_ZONES, "[]");
        List<GeofenceZone> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                GeofenceZone zone = GeofenceZone.fromJson(arr.optJSONObject(i));
                if (zone != null) out.add(zone);
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        return out;
    }

    public static synchronized GeofenceZone getZoneById(Context context, String id) {
        if (id == null || id.trim().isEmpty()) return null;
        for (GeofenceZone z : getZones(context)) {
            if (id.equals(z.id)) return z;
        }
        return null;
    }

    public static synchronized void saveZone(Context context, GeofenceZone zone) {
        if (context == null || zone == null) return;
        List<GeofenceZone> all = new ArrayList<>(getZones(context));
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id.equals(zone.id)) {
                all.set(i, zone);
                replaced = true;
                break;
            }
        }
        if (!replaced) all.add(zone);
        persistZones(context, all);
    }

    public static synchronized void deleteZone(Context context, String id) {
        if (context == null || id == null || id.trim().isEmpty()) return;
        List<GeofenceZone> all = new ArrayList<>(getZones(context));
        for (int i = all.size() - 1; i >= 0; i--) {
            if (id.equals(all.get(i).id)) all.remove(i);
        }
        persistZones(context, all);
    }

    private static void persistZones(Context context, List<GeofenceZone> zones) {
        JSONArray arr = new JSONArray();
        for (GeofenceZone z : zones) {
            try {
                arr.put(z.toJson());
            } catch (Exception ignored) {
            }
        }
        prefs(context).edit().putString(KEY_ZONES, arr.toString()).apply();
    }

    public static synchronized boolean anyZonesEnabled(Context context) {
        if (context == null) return false;
        for (GeofenceZone z : getZones(context)) {
            if (z.anyAlertEnabled()) return true;
        }
        return false;
    }

    public static synchronized boolean anyAlertsEnabled(Context context) {
        if (context == null) return false;
        if (anyZonesEnabled(context)) return true;
        SharedPreferences p = prefs(context);
        for (String key : p.getAll().keySet()) {
            if (key.startsWith(KEY_ALERT_SETTINGS_PREFIX)) {
                String raw = p.getString(key, null);
                if (raw != null) {
                    try {
                        if (SmartAlertSettings.fromJson(new JSONObject(raw)).anyEnabled()) {
                            return true;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return false;
    }

    public static synchronized SmartAlertEvaluator.AlertState getAlertState(
            Context context, String vin) {
        String key = ClimateSchedule.normalizeVin(vin);
        if (context == null || key.isEmpty()) return new SmartAlertEvaluator.AlertState();
        String raw = prefs(context).getString(KEY_ALERT_STATE_PREFIX + key, null);
        if (raw == null || raw.isEmpty()) return new SmartAlertEvaluator.AlertState();
        try {
            return SmartAlertEvaluator.AlertState.fromJson(new JSONObject(raw));
        } catch (Exception ignored) {
            return new SmartAlertEvaluator.AlertState();
        }
    }

    public static synchronized void saveAlertState(Context context, String vin,
                                                   SmartAlertEvaluator.AlertState state) {
        String key = ClimateSchedule.normalizeVin(vin);
        if (context == null || key.isEmpty() || state == null) return;
        try {
            prefs(context).edit()
                    .putString(KEY_ALERT_STATE_PREFIX + key, state.toJson().toString())
                    .apply();
        } catch (Exception ignored) {
        }
    }

    public static synchronized List<AutomationLogEntry> getLogs(Context context, String vin) {
        if (context == null) return Collections.emptyList();
        String target = ClimateSchedule.normalizeVin(vin);
        String raw = prefs(context).getString(KEY_LOGS, "[]");
        List<AutomationLogEntry> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                AutomationLogEntry entry = AutomationLogEntry.fromJson(arr.optJSONObject(i));
                if (entry != null && (target.isEmpty() || target.equals(entry.vin))) {
                    out.add(entry);
                }
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        return out;
    }

    public static synchronized void appendLog(Context context, AutomationLogEntry entry) {
        if (context == null || entry == null) return;
        List<AutomationLogEntry> all = new ArrayList<>();
        all.add(entry);
        all.addAll(getLogs(context, ""));
        if (all.size() > MAX_LOGS) {
            all = new ArrayList<>(all.subList(0, MAX_LOGS));
        }
        JSONArray arr = new JSONArray();
        for (AutomationLogEntry e : all) {
            try {
                arr.put(e.toJson());
            } catch (Exception ignored) {
            }
        }
        prefs(context).edit().putString(KEY_LOGS, arr.toString()).apply();
    }

    public static synchronized void clearAll(Context context) {
        if (context == null) return;
        prefs(context).edit().clear().apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
