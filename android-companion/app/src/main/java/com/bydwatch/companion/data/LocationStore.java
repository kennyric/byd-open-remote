package com.bydwatch.companion.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import com.bydwatch.companion.battery.BatteryPoint;
import com.bydwatch.companion.battery.BatterySample;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.VehicleStatus;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Local location history — first slice of the journey feature.
 *
 * <p>Records one breadcrumb per location-bearing status update, merging repeats so a car parked
 * overnight stays a single row instead of one per poll. Everything it decides is logged under the
 * {@code BydLoc} tag so a real device can prove the rules on real data.
 */
public final class LocationStore {

    public static final String TAG = "BydLoc";

    private static final String DB_NAME = "location_history.db";
    private static final int DB_VERSION = 5;
    /** How long a resolved OSRM road polyline stays usable before it is re-fetched. */
    public static final long ROUTE_CACHE_TTL_SECONDS = 7L * 24L * 3600L;
    /** Fixes closer than this are the same place. */
    private static final double SAME_PLACE_METERS = 40.0;
    /** Within this window a same-place fix is treated as jitter of the row above it. */
    private static final long MERGE_WINDOW_SECONDS = 15L * 60L;

    private static volatile LocationStore instance;
    /** Mirrors diagnostics into the in-app log panel so they can be copied without adb. */
    private static volatile java.util.function.Consumer<String> sink;

    public static void setSink(@Nullable java.util.function.Consumer<String> sink) {
        LocationStore.sink = sink;
    }

    /** Logs to logcat and, when the app has attached one, to the in-app log. */
    public static void diag(String message) {
        DebugLogStore.append(message);
        try {
            Log.i(TAG, message);
        } catch (RuntimeException ignored) {
            // Unit tests: no Android logger.
        }
        java.util.function.Consumer<String> current = sink;
        if (current != null) {
            try {
                current.accept(message);
            } catch (Throwable ignored) {
                // A detached activity must never break a fetch.
            }
        }
    }

    private final Context appContext;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "byd-loc-store");
        t.setDaemon(true);
        return t;
    });

    private Helper helper;
    private SQLiteDatabase db;
    private boolean opened;
    /** Guards the route cache so concurrent screen loads cannot race the lazy open/prune. */
    private final Object routeCacheLock = new Object();

    private LocationStore(Context appContext) {
        this.appContext = appContext;
    }

    @Nullable
    public static LocationStore get(@Nullable Context context) {
        if (context == null) return null;
        LocationStore local = instance;
        if (local == null) {
            synchronized (LocationStore.class) {
                local = instance;
                if (local == null) {
                    Context app = context.getApplicationContext();
                    local = new LocationStore(app != null ? app : context);
                    instance = local;
                }
            }
        }
        return local;
    }

    /** Fire-and-forget record of a status update that carries coordinates. */
    public static void recordStatus(@Nullable Context context, @Nullable VehicleStatus status, String source) {
        LocationStore store = get(context);
        if (store == null || status == null) return;
        store.record(status, source);
    }

    private void record(VehicleStatus status, String source) {
        io.execute(() -> {
            try {
                recordNow(status, source);
            } catch (Throwable t) {
                diag("[store] write failed: " + t);
            }
        });
    }

    private void recordNow(VehicleStatus status, String source) {
        String vin = status.vin;
        long nowSec = System.currentTimeMillis() / 1000L;
        long ts = status.gpsTs != null && status.gpsTs > 0 ? status.gpsTs : nowSec;
        String tsSource = status.gpsTs != null && status.gpsTs > 0 ? "car" : "device";
        if (ts > nowSec + 600L) {
            ts = nowSec;
            tsSource = "device-clamped";
        }
        if (vin != null && !vin.trim().isEmpty()) {
            appendBatterySample(vin, nowSec, status);
        }
        if (!status.hasLocation()) {
            diag("[store] skip no-location ts=" + status.gpsTs);
            return;
        }
        if (vin == null || vin.trim().isEmpty()) {
            diag("[store] skip no-vin lat=" + fmt(status.latitude) + " lng=" + fmt(status.longitude));
            return;
        }

        double lat = status.latitude;
        double lng = status.longitude;
        Double heading = status.gpsHeading;
        int soc = status.soc;
        int charging = status.chargingState;
        Integer odoKm = status.totalMileageKm;

        SQLiteDatabase d = db();
        Integer lastId = null;
        double lastLat = 0, lastLng = 0;
        long lastTs = 0;
        int samples = 0;
        try (Cursor c = d.rawQuery(
                "SELECT id, lat, lng, last_ts, samples FROM loc_ping WHERE vin = ? ORDER BY last_ts DESC LIMIT 1",
                new String[]{vin})) {
            if (c.moveToFirst()) {
                lastId = c.getInt(0);
                lastLat = c.getDouble(1);
                lastLng = c.getDouble(2);
                lastTs = c.getLong(3);
                samples = c.getInt(4);
            }
        }

        double distanceM = lastId == null ? -1 : LocationMath.distanceMeters(lastLat, lastLng, lat, lng);
        long gapS = lastId == null ? -1 : Math.max(0, ts - lastTs);

        ContentValues values = new ContentValues();
        values.put("lat", lat);
        values.put("lng", lng);
        values.put("last_ts", ts);
        values.put("soc", soc);
        values.put("charging", charging);
        values.put("source", source);
        values.put("ts_source", tsSource);
        if (heading != null) values.put("heading", heading);
        if (odoKm != null) values.put("odo_km", odoKm);

        String decision;
        long id;
        if (lastId != null && distanceM <= SAME_PLACE_METERS && gapS < MERGE_WINDOW_SECONDS) {
            values.put("samples", samples + 1);
            d.update("loc_ping", values, "id = ?", new String[]{String.valueOf(lastId)});
            decision = "MERGE";
            id = lastId;
        } else if (lastId != null && distanceM <= SAME_PLACE_METERS) {
            values.remove("lat");
            values.remove("lng");
            values.put("samples", samples + 1);
            d.update("loc_ping", values, "id = ?", new String[]{String.valueOf(lastId)});
            decision = "PARKED";
            id = lastId;
        } else {
            values.put("vin", vin);
            values.put("first_ts", ts);
            values.put("soc_first", soc);
            values.put("samples", 1);
            values.put("recorded", nowSec);
            id = d.insert("loc_ping", null, values);
            decision = "INSERT";
        }

        diag(String.format(Locale.US,
                "[store] %s id=%d vin=%s src=%s ts=%d(%s) lat=%.6f lng=%.6f hdg=%s soc=%d chg=%d "
                        + "odo=%s d=%.1fm dt=%ds samples=%d",
                decision, id, vin, source, ts, tsSource, lat, lng,
                heading == null ? "-" : String.format(Locale.US, "%.1f", heading),
                soc, charging,
                odoKm == null ? "-" : String.valueOf(odoKm),
                distanceM < 0 ? 0d : distanceM, Math.max(0, gapS),
                lastId == null ? 1 : samples + 1));
    }

    private void appendBatterySample(String vin, long deviceTs, VehicleStatus status) {
        try {
            long ts = deviceTs;
            try (Cursor c = db().rawQuery(
                    "SELECT MAX(ts) FROM battery_sample WHERE vin = ?",
                    new String[]{vin})) {
                if (c.moveToFirst() && !c.isNull(0)) {
                    long lastTs = c.getLong(0);
                    if (ts <= lastTs) ts = lastTs + 1L;
                }
            }
            ContentValues values = new ContentValues();
            values.put("vin", vin);
            values.put("ts", ts);
            if (status.soc > 0) {
                values.put("soc", status.soc);
            } else {
                values.putNull("soc");
            }
            values.put("charging", status.chargingState);
            if (status.hasChargePowerKw()) {
                values.put("charge_kw", status.chargePowerKw);
            }
            if (status.chargeRemainingMinutes != null) {
                values.put("remaining_min", status.chargeRemainingMinutes);
            }
            if (status.totalMileageKm != null) {
                values.put("odo_km", status.totalMileageKm);
            }
            values.put("range_km", status.rangeKm);
            db().insertWithOnConflict("battery_sample", null, values,
                    SQLiteDatabase.CONFLICT_IGNORE);
        } catch (Throwable failed) {
            diag("[store] battery write failed: " + failed);
        }
    }

    /** Battery samples for one car inside a window, oldest first. */
    public List<BatteryPoint> batteryPoints(String vin, long sinceTs, long untilTs) {
        List<BatteryPoint> out = new ArrayList<>();
        if (vin == null || vin.trim().isEmpty()) return out;
        try (Cursor c = db().rawQuery(
                "SELECT ts, soc, charging, charge_kw, remaining_min, odo_km, range_km "
                        + "FROM battery_sample WHERE vin = ? AND ts >= ? AND ts <= ? ORDER BY ts ASC",
                new String[]{vin, String.valueOf(sinceTs), String.valueOf(untilTs)})) {
            while (c.moveToNext()) {
                out.add(new BatteryPoint(
                        c.getLong(0),
                        c.isNull(1) ? null : c.getInt(1),
                        c.isNull(2) ? null : c.getInt(2),
                        c.isNull(3) ? null : c.getDouble(3),
                        c.isNull(4) ? null : c.getInt(4),
                        c.isNull(5) ? null : c.getInt(5),
                        c.isNull(6) ? null : c.getInt(6)));
            }
        } catch (Throwable unavailable) {
            diag("[store] battery points read failed: " + unavailable);
        }
        return out;
    }

    /**
     * Breadcrumbs for one car inside a window, oldest first. Reads happen on the caller's thread:
     * the timelapse screen loads them once, off the UI thread, before it starts playing.
     */
    /** SOC history for the battery page, oldest first; rows without a SOC are kept as gaps. */
    public List<BatterySample> batterySamples(String vin, long sinceTs) {
        List<BatterySample> out = new ArrayList<>();
        if (vin == null || vin.trim().isEmpty()) return out;
        try (Cursor c = db().rawQuery(
                "SELECT last_ts, soc, soc_first, odo_km, charging, source "
                        + "FROM loc_ping WHERE vin = ? AND last_ts >= ? ORDER BY last_ts ASC",
                new String[]{vin, String.valueOf(sinceTs)})) {
            while (c.moveToNext()) {
                out.add(new BatterySample(
                        c.getLong(0),
                        c.isNull(1) ? null : c.getInt(1),
                        c.isNull(2) ? null : c.getInt(2),
                        c.isNull(3) ? null : c.getInt(3),
                        c.isNull(4) ? 0 : c.getInt(4),
                        c.isNull(5) ? "" : c.getString(5)));
            }
        } catch (Throwable unavailable) {
            diag("[store] battery read failed: " + unavailable);
        }
        return out;
    }

    public List<Ping> pingsFor(String vin, long sinceTs, long untilTs) {
        List<Ping> pings = new ArrayList<>();
        if (vin == null || vin.trim().isEmpty()) return pings;
        try {
            SQLiteDatabase d = db();
            try (Cursor c = d.rawQuery(
                    "SELECT first_ts, last_ts, lat, lng, heading, samples, soc, soc_first "
                            + "FROM loc_ping "
                            + "WHERE vin = ? AND last_ts >= ? AND first_ts <= ? "
                            + "ORDER BY first_ts ASC",
                    new String[]{vin, String.valueOf(sinceTs), String.valueOf(untilTs)})) {
                while (c.moveToNext()) {
                    Double heading = c.isNull(4) ? null : c.getDouble(4);
                    Integer soc = c.isNull(6) ? null : c.getInt(6);
                    Integer socFirst = c.isNull(7) ? null : c.getInt(7);
                    pings.add(new Ping(c.getLong(0), c.getLong(1), c.getDouble(2), c.getDouble(3),
                            heading, c.getInt(5), soc, socFirst));
                }
            }
        } catch (Throwable unavailable) {
            diag("[store] read failed: " + unavailable);
        }
        return pings;
    }

    /** The distinct cars that have at least one breadcrumb inside the window, VIN ascending. */
    public List<String> vinsWithPings(long sinceTs, long untilTs) {
        List<String> vins = new ArrayList<>();
        try {
            SQLiteDatabase d = db();
            try (Cursor c = d.rawQuery(
                    "SELECT DISTINCT vin FROM loc_ping "
                            + "WHERE last_ts >= ? AND first_ts <= ? "
                            + "ORDER BY vin ASC",
                    new String[]{String.valueOf(sinceTs), String.valueOf(untilTs)})) {
                while (c.moveToNext()) {
                    String vin = c.getString(0);
                    if (vin != null && !vin.trim().isEmpty()) {
                        vins.add(vin);
                    }
                }
            }
        } catch (Throwable unavailable) {
            diag("[store] vinsWithPings failed: " + unavailable);
        }
        return vins;
    }

    /**
     * True when the newest breadcrumbs say the car is actually moving.
     *
     * <p>The windows are deliberately loose: at a 30-minute idle cadence two fixes are 30 minutes
     * apart, so a 15-minute window could never detect a drive. What matters is the implied speed —
     * a parked car reports the same place no matter how long the gap.
     */
    public boolean isDriving(String vin) {
        if (vin == null || vin.trim().isEmpty()) return false;
        try (Cursor c = db().rawQuery(
                "SELECT lat, lng, last_ts FROM loc_ping WHERE vin = ? ORDER BY last_ts DESC LIMIT 2",
                new String[]{vin})) {
            if (!c.moveToFirst()) return false;
            double latNew = c.getDouble(0);
            double lngNew = c.getDouble(1);
            long tsNew = c.getLong(2);
            if (!c.moveToNext()) return false;
            double latOld = c.getDouble(0);
            double lngOld = c.getDouble(1);
            long tsOld = c.getLong(2);

            long now = System.currentTimeMillis() / 1000L;
            if (now - tsNew > 3L * 3600L) return false;   // too stale to call anything "moving"
            long gap = Math.max(0L, tsNew - tsOld);
            if (gap > 2L * 3600L) return false;           // week-long gaps say nothing
            double moved = LocationMath.distanceMeters(latOld, lngOld, latNew, lngNew);
            double kmh = gap > 0 ? moved / gap * 3.6d : 0d;
            return moved >= 150d && kmh >= 10d;
        } catch (Throwable unavailable) {
            return false;
        }
    }

    /** Logs the newest rows so a probe shows what actually landed in the table. */
    public void dumpRecent(String reason, int limit) {
        io.execute(() -> {
            try {
                SQLiteDatabase d = db();
                int total = 0;
                try (Cursor c = d.rawQuery("SELECT COUNT(*) FROM loc_ping", null)) {
                    if (c.moveToFirst()) total = c.getInt(0);
                }
                diag("[dump] " + reason + " rows=" + total
                        + " db=" + appContext.getDatabasePath(DB_NAME).getAbsolutePath());
                try (Cursor c = d.rawQuery(
                        "SELECT id, vin, first_ts, last_ts, lat, lng, samples, source FROM loc_ping "
                                + "ORDER BY last_ts DESC LIMIT " + Math.max(1, limit), null)) {
                    while (c.moveToNext()) {
                        diag(String.format(Locale.US,
                                "[dump] id=%d vin=%s first=%d last=%d lat=%.6f lng=%.6f n=%d src=%s",
                                c.getInt(0), c.getString(1), c.getLong(2), c.getLong(3),
                                c.getDouble(4), c.getDouble(5), c.getInt(6), c.getString(7)));
                    }
                }
            } catch (Throwable t) {
                diag("[dump] failed: " + t);
            }
        });
    }

    /**
     * Every breadcrumb as JSON, oldest first, for the backup archive. Synchronous: the backup
     * export calls it from its own executor.
     */
    public JSONArray exportPingsJson() {
        JSONArray out = new JSONArray();
        try {
            SQLiteDatabase d = db();
            try (Cursor c = d.rawQuery(
                    "SELECT vin, first_ts, last_ts, lat, lng, heading, soc, soc_first, charging, "
                            + "odo_km, samples, ts_source, source, recorded FROM loc_ping "
                            + "ORDER BY id ASC",
                    null)) {
                while (c.moveToNext()) {
                    JSONObject ping = new JSONObject();
                    try {
                        ping.put("vin", c.getString(0));
                        ping.put("first_ts", c.getLong(1));
                        ping.put("last_ts", c.getLong(2));
                        ping.put("lat", c.getDouble(3));
                        ping.put("lng", c.getDouble(4));
                        ping.put("heading", c.isNull(5) ? JSONObject.NULL : c.getDouble(5));
                        ping.put("soc", c.isNull(6) ? JSONObject.NULL : c.getInt(6));
                        ping.put("soc_first", c.isNull(7) ? JSONObject.NULL : c.getInt(7));
                        ping.put("charging", c.isNull(8) ? JSONObject.NULL : c.getInt(8));
                        ping.put("odo_km", c.isNull(9) ? JSONObject.NULL : c.getInt(9));
                        ping.put("samples", c.getInt(10));
                        ping.put("ts_source", c.getString(11));
                        ping.put("source", c.getString(12));
                        ping.put("recorded", c.getLong(13));
                    } catch (JSONException malformed) {
                        continue;
                    }
                    out.put(ping);
                }
            }
        } catch (Throwable t) {
            diag("[backup] ping export failed: " + t);
        }
        return out;
    }

    /**
     * Raw trip rows for the diagnostic JSON export. Camel-case keys match the trip file schema.
     * Synchronous: callers run it on their own worker thread.
     */
    public JSONArray exportTripPingsJson(@Nullable String vin, long sinceTs, long untilTs) {
        JSONArray out = new JSONArray();
        if (vin == null || vin.trim().isEmpty()) return out;
        try {
            SQLiteDatabase d = db();
            try (Cursor c = d.rawQuery(
                    "SELECT id, first_ts, last_ts, samples, lat, lng, heading, soc, soc_first, "
                            + "charging, odo_km FROM loc_ping "
                            + "WHERE vin = ? AND last_ts >= ? AND first_ts <= ? "
                            + "ORDER BY first_ts ASC",
                    new String[]{vin, String.valueOf(sinceTs), String.valueOf(untilTs)})) {
                while (c.moveToNext()) {
                    JSONObject ping = new JSONObject();
                    try {
                        ping.put("id", c.getLong(0));
                        ping.put("firstTs", c.getLong(1));
                        ping.put("lastTs", c.getLong(2));
                        ping.put("samples", c.getInt(3));
                        ping.put("lat", c.getDouble(4));
                        ping.put("lng", c.getDouble(5));
                        ping.put("heading", c.isNull(6) ? JSONObject.NULL : c.getDouble(6));
                        ping.put("soc", socField(c, 7));
                        ping.put("socFirst", socField(c, 8));
                        ping.put("charging", c.isNull(9) ? JSONObject.NULL : c.getInt(9));
                        ping.put("odoKm", c.isNull(10) ? JSONObject.NULL : c.getInt(10));
                    } catch (JSONException malformed) {
                        continue;
                    }
                    out.put(ping);
                }
            }
        } catch (Throwable t) {
            diag("[trip] ping export failed: " + t);
        }
        return out;
    }

    /** Null for SQL NULL and for the schema's 0 "unknown" SOC sentinel. */
    private static Object socField(Cursor c, int index) {
        if (c.isNull(index)) return JSONObject.NULL;
        int value = c.getInt(index);
        return value > 0 ? value : JSONObject.NULL;
    }

    /**
     * INSERT OR IGNORE every row in {@code pings}, so re-importing the same backup is idempotent
     * (the unique index on vin+first_ts is the dedupe key). Returns the number actually inserted.
     */
    public int importPingsJson(JSONArray pings) {
        if (pings == null || pings.length() == 0) return 0;
        int inserted = 0;
        try {
            SQLiteDatabase d = db();
            for (int i = 0; i < pings.length(); i++) {
                JSONObject ping = pings.optJSONObject(i);
                if (ping == null) continue;
                String vin = ping.optString("vin", "").trim();
                if (vin.isEmpty()) continue;
                Long firstTs = optLongOrNull(ping, "first_ts");
                Long lastTs = optLongOrNull(ping, "last_ts");
                if (firstTs == null || lastTs == null) continue;

                ContentValues values = new ContentValues();
                values.put("vin", vin);
                values.put("first_ts", firstTs);
                values.put("last_ts", lastTs);
                values.put("lat", ping.optDouble("lat", 0d));
                values.put("lng", ping.optDouble("lng", 0d));
                if (!ping.isNull("heading")) values.put("heading", ping.optDouble("heading"));
                if (!ping.isNull("soc")) values.put("soc", ping.optInt("soc"));
                if (!ping.isNull("soc_first")) values.put("soc_first", ping.optInt("soc_first"));
                if (!ping.isNull("charging")) values.put("charging", ping.optInt("charging"));
                if (!ping.isNull("odo_km")) values.put("odo_km", ping.optInt("odo_km"));
                values.put("samples", Math.max(1, ping.optInt("samples", 1)));
                values.put("ts_source", ping.optString("ts_source", "device"));
                values.put("source", ping.optString("source", "restore"));
                Long recorded = optLongOrNull(ping, "recorded");
                values.put("recorded", recorded != null ? recorded : System.currentTimeMillis() / 1000L);

                long rowId = d.insertWithOnConflict(
                        "loc_ping", null, values, SQLiteDatabase.CONFLICT_IGNORE);
                if (rowId != -1L) inserted++;
            }
        } catch (Throwable t) {
            diag("[backup] ping import failed: " + t);
        }
        return inserted;
    }

    private static Long optLongOrNull(JSONObject object, String key) {
        if (object == null || object.isNull(key)) return null;
        long value = object.optLong(key, Long.MIN_VALUE);
        return value == Long.MIN_VALUE ? null : value;
    }

    /**
     * A road polyline stored for {@code cacheKey}, or {@code null} when missing or older than
     * {@link #ROUTE_CACHE_TTL_SECONDS}. Reads happen on the caller's thread; it is one indexed row.
     */
    @Nullable
    public List<double[]> getCachedRoute(@Nullable String cacheKey, long nowSec) {
        if (cacheKey == null || cacheKey.isEmpty()) return null;
        synchronized (routeCacheLock) {
            try (Cursor c = db().rawQuery(
                    "SELECT points_blob, cached_at_sec FROM route_cache WHERE cache_key = ?",
                    new String[]{cacheKey})) {
                if (!c.moveToFirst()) return null;
                String blob = c.getString(0);
                long cachedAtSec = c.getLong(1);
                if (nowSec - cachedAtSec > ROUTE_CACHE_TTL_SECONDS) {
                    db().delete("route_cache", "cache_key = ?", new String[]{cacheKey});
                    return null;
                }
                return decodeRoutePoints(blob);
            } catch (Throwable unavailable) {
                diag("[store] route cache read failed: " + unavailable);
                return null;
            }
        }
    }

    /** Stores a resolved road polyline and prunes every entry past the TTL. */
    public void putCachedRoute(@Nullable String cacheKey, @Nullable List<double[]> points, long nowSec) {
        if (cacheKey == null || cacheKey.isEmpty() || points == null || points.size() < 2) return;
        String blob = encodeRoutePoints(points);
        synchronized (routeCacheLock) {
            try {
                ContentValues values = new ContentValues();
                values.put("cache_key", cacheKey);
                values.put("points_blob", blob);
                values.put("cached_at_sec", nowSec);
                db().insertWithOnConflict("route_cache", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                db().delete("route_cache", "cached_at_sec < ?",
                        new String[]{String.valueOf(nowSec - ROUTE_CACHE_TTL_SECONDS)});
            } catch (Throwable failed) {
                diag("[store] route cache write failed: " + failed);
            }
        }
    }

    private static String encodeRoutePoints(List<double[]> points) {
        StringBuilder blob = new StringBuilder(points.size() * 24);
        for (int i = 0; i < points.size(); i++) {
            double[] point = points.get(i);
            if (i > 0) blob.append(';');
            blob.append(String.format(Locale.US, "%.6f,%.6f", point[0], point[1]));
        }
        return blob.toString();
    }

    @Nullable
    private static List<double[]> decodeRoutePoints(@Nullable String blob) {
        if (blob == null || blob.isEmpty()) return null;
        List<double[]> points = new ArrayList<>();
        for (String pair : blob.split(";")) {
            if (pair.isEmpty()) continue;
            String[] parts = pair.split(",");
            if (parts.length < 2) continue;
            try {
                points.add(new double[]{Double.parseDouble(parts[0]), Double.parseDouble(parts[1])});
            } catch (NumberFormatException malformed) {
                return null;
            }
        }
        return points.size() >= 2 ? points : null;
    }

    private synchronized SQLiteDatabase db() {
        if (!opened) {
            helper = new Helper(appContext);
            db = helper.getWritableDatabase();
            opened = true;
            diag("[store] opened " + db.getPath() + " v" + db.getVersion());
        }
        return db;
    }

    @Nullable
    private static String fmt(Double value) {
        return value == null ? "null" : String.format(Locale.US, "%.6f", value);
    }

    public static double normalizeHeading(double degrees) {
        return LocationMath.normalizeHeading(degrees);
    }

    @VisibleForTesting
    void recordNowForTesting(VehicleStatus status, String source) {
        recordNow(status, source);
    }

    @VisibleForTesting
    static void resetSingletonForTesting() {
        LocationStore local = instance;
        instance = null;
        if (local != null) local.closeForTesting();
    }

    @VisibleForTesting
    void resetForTesting() {
        try {
            db().delete("loc_ping", null, null);
            db().delete("route_cache", null, null);
            db().delete("battery_sample", null, null);
        } catch (Throwable ignored) {
        }
    }

    private void closeForTesting() {
        try {
            if (db != null) db.close();
        } catch (Throwable ignored) {
        }
        try {
            if (helper != null) helper.close();
        } catch (Throwable ignored) {
        }
        db = null;
        helper = null;
        opened = false;
    }

    @VisibleForTesting
    int rowCountForTesting() {
        return queryInt("SELECT COUNT(*) FROM loc_ping");
    }

    @VisibleForTesting
    int samplesForTesting() {
        return queryInt("SELECT MAX(samples) FROM loc_ping");
    }

    @VisibleForTesting
    long lastTimestampForTesting() {
        return queryLong("SELECT MAX(last_ts) FROM loc_ping");
    }

    @VisibleForTesting
    double lastHeadingForTesting() {
        try (Cursor c = db().rawQuery(
                "SELECT heading FROM loc_ping ORDER BY last_ts DESC LIMIT 1", null)) {
            return c.moveToFirst() ? c.getDouble(0) : Double.NaN;
        }
    }

    private int queryInt(String sql) {
        return (int) queryLong(sql);
    }

    private long queryLong(String sql) {
        try (Cursor c = db().rawQuery(sql, null)) {
            return c.moveToFirst() ? c.getLong(0) : 0L;
        }
    }

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context) {
            super(context, DB_NAME, null, DB_VERSION);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE loc_ping ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "vin TEXT NOT NULL,"
                    + "first_ts INTEGER NOT NULL,"
                    + "last_ts INTEGER NOT NULL,"
                    + "lat REAL NOT NULL,"
                    + "lng REAL NOT NULL,"
                    + "heading REAL,"
                    + "soc INTEGER,"
                    + "soc_first INTEGER,"
                    + "charging INTEGER,"
                    + "odo_km INTEGER,"
                    + "samples INTEGER NOT NULL DEFAULT 1,"
                    + "ts_source TEXT NOT NULL,"
                    + "source TEXT NOT NULL,"
                    + "recorded INTEGER NOT NULL)");
            db.execSQL("CREATE UNIQUE INDEX idx_ping_uniq ON loc_ping(vin, first_ts)");
            db.execSQL("CREATE INDEX idx_ping_time ON loc_ping(vin, last_ts DESC)");
            createRouteCacheTable(db);
            createBatterySampleTable(db);
        }

        private static void createRouteCacheTable(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS route_cache ("
                    + "cache_key TEXT PRIMARY KEY,"
                    + "points_blob TEXT NOT NULL,"
                    + "cached_at_sec INTEGER NOT NULL)");
        }

        private static void createBatterySampleTable(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS battery_sample ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "vin TEXT NOT NULL,"
                    + "ts INTEGER NOT NULL,"
                    + "soc INTEGER,"
                    + "charging INTEGER,"
                    + "charge_kw REAL,"
                    + "remaining_min INTEGER,"
                    + "odo_km INTEGER,"
                    + "range_km INTEGER)");
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_batt_uniq ON battery_sample(vin, ts)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_batt_time ON battery_sample(vin, ts DESC)");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE loc_ping ADD COLUMN heading REAL");
            }
            if (oldVersion < 3) {
                createRouteCacheTable(db);
            }
            if (oldVersion < 4 && !hasColumn(db, "loc_ping", "soc_first")) {
                db.execSQL("ALTER TABLE loc_ping ADD COLUMN soc_first INTEGER");
            }
            if (oldVersion < 5) {
                createBatterySampleTable(db);
            }
        }

        private static boolean hasColumn(SQLiteDatabase db, String table, String column) {
            try (Cursor c = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
                while (c.moveToNext()) {
                    if (column.equals(c.getString(1))) return true;
                }
            }
            return false;
        }
    }
}
