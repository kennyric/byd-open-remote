package com.bydwatch.companion.battery;

import androidx.annotation.Nullable;

import com.bydwatch.companion.model.VehicleStatus;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.util.List;

/** CSV and JSON export of the battery history. Column names are fixed, untranslated. */
public final class BatteryCsv {

    public static final String HEADER =
            "timestamp_iso,timestamp_epoch,soc_percent,soc_first_percent,odo_km,charging,source";

    private BatteryCsv() {
    }

    public static String csv(List<BatterySample> samples) {
        StringBuilder out = new StringBuilder(HEADER).append('\n');
        if (samples != null) {
            for (BatterySample sample : samples) {
                out.append(row(sample)).append('\n');
            }
        }
        return out.toString();
    }

    public static String row(BatterySample sample) {
        return Instant.ofEpochSecond(sample.tsSec).toString()
                + ',' + sample.tsSec
                + ',' + value(sample.soc)
                + ',' + value(sample.socFirst)
                + ',' + value(sample.odoKm)
                + ',' + (sample.charging != 0 ? '1' : '0')
                + ',' + escape(sample.source);
    }

    public static String json(@Nullable String vin, String range, List<BatterySample> samples)
            throws JSONException {
        JSONObject root = new JSONObject();
        JSONObject meta = new JSONObject();
        meta.put("vin", vin != null ? vin : "");
        meta.put("range", range);
        meta.put("generated_at", Instant.now().toString());
        meta.put("point_count", samples != null ? samples.size() : 0);
        root.put("meta", meta);

        JSONArray points = new JSONArray();
        if (samples != null) {
            for (BatterySample sample : samples) {
                JSONObject point = new JSONObject();
                point.put("timestamp_iso", Instant.ofEpochSecond(sample.tsSec).toString());
                point.put("timestamp_epoch", sample.tsSec);
                putNullable(point, "soc_percent", sample.soc);
                putNullable(point, "soc_first_percent", sample.socFirst);
                putNullable(point, "odo_km", sample.odoKm);
                point.put("charging", sample.charging != 0 ? 1 : 0);
                point.put("source", sample.source);
                points.put(point);
            }
        }
        root.put("points", points);
        return root.toString();
    }

    /** CSV over the battery_sample series. Header and column order match {@link #HEADER}. */
    public static String csvPoints(@Nullable List<BatteryPoint> points) {
        StringBuilder out = new StringBuilder(HEADER).append('\n');
        if (points != null) {
            for (BatteryPoint point : points) {
                if (point != null) out.append(row(point)).append('\n');
            }
        }
        return out.toString();
    }

    public static String row(BatteryPoint point) {
        return Instant.ofEpochSecond(point.ts).toString()
                + ',' + point.ts
                + ',' + value(point.soc)
                + ','
                + ',' + value(point.odoKm)
                + ',' + (isCharging(point) ? '1' : '0')
                + ',';
    }

    /** JSON export over the battery_sample series; keeps the same field names as the legacy export. */
    public static String jsonPoints(@Nullable String vin, String range, List<BatteryPoint> points)
            throws JSONException {
        JSONObject root = new JSONObject();
        JSONObject meta = new JSONObject();
        meta.put("vin", vin != null ? vin : "");
        meta.put("range", range);
        meta.put("generated_at", Instant.now().toString());
        meta.put("point_count", points != null ? points.size() : 0);
        root.put("meta", meta);

        JSONArray out = new JSONArray();
        if (points != null) {
            for (BatteryPoint point : points) {
                if (point == null) continue;
                JSONObject item = new JSONObject();
                item.put("timestamp_iso", Instant.ofEpochSecond(point.ts).toString());
                item.put("timestamp_epoch", point.ts);
                putNullable(item, "soc_percent", point.soc);
                putNullable(item, "soc_first_percent", null);
                putNullable(item, "odo_km", point.odoKm);
                item.put("charging", isCharging(point) ? 1 : 0);
                item.put("source", "");
                out.put(item);
            }
        }
        root.put("points", out);
        return root.toString();
    }

    private static boolean isCharging(BatteryPoint point) {
        return point.charging != null && point.charging == VehicleStatus.CHARGING_ACTIVE;
    }

    private static void putNullable(JSONObject json, String key, @Nullable Integer value)
            throws JSONException {
        if (value == null) {
            json.put(key, JSONObject.NULL);
        } else {
            json.put(key, value);
        }
    }

    private static String value(@Nullable Integer value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String escape(String field) {
        if (field == null) return "";
        boolean quote = field.indexOf(',') >= 0 || field.indexOf('"') >= 0
                || field.indexOf('\n') >= 0 || field.indexOf('\r') >= 0;
        if (!quote) return field;
        return '"' + field.replace("\"", "\"\"") + '"';
    }
}
