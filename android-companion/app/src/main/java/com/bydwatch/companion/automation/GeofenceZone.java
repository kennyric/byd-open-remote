package com.bydwatch.companion.automation;

import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.VehicleStatus;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

/**
 * Immutable saved geofence zone (e.g. Home, Office) shared across vehicles.
 *
 * <p>Evaluated purely against BYD Cloud vehicle GPS coordinates in {@link VehicleStatus} so no
 * background phone location permission is required.
 */
public final class GeofenceZone {

    public static final int MIN_RADIUS_METERS = 50;
    public static final int MAX_RADIUS_METERS = 2000;
    public static final int DEFAULT_RADIUS_METERS = 200;

    public static final int MIN_PLUGIN_SOC = 10;
    public static final int MAX_PLUGIN_SOC = 90;
    public static final int DEFAULT_PLUGIN_SOC = 50;

    public final String id;
    public final String name;
    public final double latitude;
    public final double longitude;
    public final int radiusMeters;
    public final boolean notifyOnArrive;
    public final boolean notifyOnLeave;
    public final boolean plugInReminderEnabled;
    public final int plugInMinSocPercent;

    public GeofenceZone(
            String id,
            String name,
            double latitude,
            double longitude,
            int radiusMeters,
            boolean notifyOnArrive,
            boolean notifyOnLeave,
            boolean plugInReminderEnabled,
            int plugInMinSocPercent) {
        this.id = (id != null && !id.trim().isEmpty()) ? id.trim() : UUID.randomUUID().toString();
        this.name = (name != null && !name.trim().isEmpty()) ? name.trim() : "Zone";
        this.latitude = latitude;
        this.longitude = longitude;
        this.radiusMeters = clampRadius(radiusMeters);
        this.notifyOnArrive = notifyOnArrive;
        this.notifyOnLeave = notifyOnLeave;
        this.plugInReminderEnabled = plugInReminderEnabled;
        this.plugInMinSocPercent = clampPlugInSoc(plugInMinSocPercent);
    }

    public static int clampRadius(int meters) {
        return Math.max(MIN_RADIUS_METERS, Math.min(MAX_RADIUS_METERS, meters));
    }

    public static int clampPlugInSoc(int percent) {
        return Math.max(MIN_PLUGIN_SOC, Math.min(MAX_PLUGIN_SOC, percent));
    }

    public static GeofenceZone createDefault(String name, double latitude, double longitude) {
        return new GeofenceZone(
                UUID.randomUUID().toString(),
                name,
                latitude,
                longitude,
                DEFAULT_RADIUS_METERS,
                true,
                true,
                true,
                DEFAULT_PLUGIN_SOC);
    }

    public boolean anyAlertEnabled() {
        return notifyOnArrive || notifyOnLeave || plugInReminderEnabled;
    }

    public boolean contains(double lat, double lng) {
        if (!VehicleStatus.isValidCoordinates(lat, lng)) return false;
        if (!VehicleStatus.isValidCoordinates(latitude, longitude)) return false;
        return LocationMath.distanceMeters(latitude, longitude, lat, lng) <= radiusMeters;
    }

    public boolean contains(VehicleStatus status) {
        if (status == null || !status.hasLocation()) return false;
        return contains(status.latitude, status.longitude);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("name", name);
        obj.put("latitude", latitude);
        obj.put("longitude", longitude);
        obj.put("radiusMeters", radiusMeters);
        obj.put("notifyOnArrive", notifyOnArrive);
        obj.put("notifyOnLeave", notifyOnLeave);
        obj.put("plugInReminderEnabled", plugInReminderEnabled);
        obj.put("plugInMinSocPercent", plugInMinSocPercent);
        return obj;
    }

    public static GeofenceZone fromJson(JSONObject obj) {
        if (obj == null) return null;
        String id = obj.optString("id", "").trim();
        String name = obj.optString("name", "").trim();
        if (id.isEmpty() || name.isEmpty()) return null;
        if (!obj.has("latitude") || !obj.has("longitude")) return null;
        double lat = obj.optDouble("latitude", Double.NaN);
        double lng = obj.optDouble("longitude", Double.NaN);
        if (!VehicleStatus.isValidCoordinates(lat, lng)) return null;
        return new GeofenceZone(
                id,
                name,
                lat,
                lng,
                obj.optInt("radiusMeters", DEFAULT_RADIUS_METERS),
                obj.optBoolean("notifyOnArrive", true),
                obj.optBoolean("notifyOnLeave", true),
                obj.optBoolean("plugInReminderEnabled", false),
                obj.optInt("plugInMinSocPercent", DEFAULT_PLUGIN_SOC));
    }
}
