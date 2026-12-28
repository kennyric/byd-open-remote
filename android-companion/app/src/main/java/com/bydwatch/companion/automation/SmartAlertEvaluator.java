package com.bydwatch.companion.automation;

import com.bydwatch.companion.model.UnitPreferences;
import com.bydwatch.companion.model.VehicleStatus;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java evaluator for VIN-scoped smart vehicle alerts.
 *
 * <p>Mutates the caller's {@link AlertState} snapshot in place so callers can persist cooldowns
 * and transition flags per vehicle across process restarts.
 */
public final class SmartAlertEvaluator {

    public static final long LOW_SOC_COOLDOWN_MS = 2L * 60L * 60L * 1000L;

    public enum AlertType {
        UNLOCKED,
        LOW_SOC,
        CHARGE_TARGET,
        OPENING,
        LOW_TPMS,
        GEOFENCE_ARRIVE,
        GEOFENCE_LEAVE,
        GEOFENCE_PLUG_IN
    }

    public static final class Alert {
        public final AlertType type;
        public final String vin;
        public final String zoneId;
        public final String title;
        public final String message;
        public final boolean offerLockAction;

        public Alert(AlertType type, String vin, String title, String message,
                     boolean offerLockAction) {
            this(type, vin, "", title, message, offerLockAction);
        }

        public Alert(AlertType type, String vin, String zoneId, String title, String message,
                     boolean offerLockAction) {
            this.type = type;
            this.vin = vin;
            this.zoneId = zoneId != null ? zoneId : "";
            this.title = title;
            this.message = message;
            this.offerLockAction = offerLockAction;
        }
    }

    public static final class AlertState {
        public long unlockedSinceMs;
        public boolean notifiedUnlocked;
        public boolean notifiedLowSoc;
        public long lastLowSocAlertMs;
        public boolean wasCharging;
        public boolean notifiedChargeTarget;
        public boolean notifiedOpening;
        public boolean notifiedLowTpms;
        public final Map<String, Boolean> insideZoneById = new HashMap<>();
        public final Set<String> parkedInsideZoneIds = new HashSet<>();
        public final Set<String> notifiedPlugInZoneIds = new HashSet<>();

        public JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("unlockedSinceMs", unlockedSinceMs);
            obj.put("notifiedUnlocked", notifiedUnlocked);
            obj.put("notifiedLowSoc", notifiedLowSoc);
            obj.put("lastLowSocAlertMs", lastLowSocAlertMs);
            obj.put("wasCharging", wasCharging);
            obj.put("notifiedChargeTarget", notifiedChargeTarget);
            obj.put("notifiedOpening", notifiedOpening);
            obj.put("notifiedLowTpms", notifiedLowTpms);
            JSONObject zonesObj = new JSONObject();
            for (Map.Entry<String, Boolean> entry : insideZoneById.entrySet()) {
                zonesObj.put(entry.getKey(), Boolean.TRUE.equals(entry.getValue()));
            }
            obj.put("insideZoneById", zonesObj);
            org.json.JSONArray parkedArr = new org.json.JSONArray();
            for (String zId : parkedInsideZoneIds) {
                parkedArr.put(zId);
            }
            obj.put("parkedInsideZoneIds", parkedArr);
            org.json.JSONArray plugInArr = new org.json.JSONArray();
            for (String zId : notifiedPlugInZoneIds) {
                plugInArr.put(zId);
            }
            obj.put("notifiedPlugInZoneIds", plugInArr);
            return obj;
        }

        public static AlertState fromJson(JSONObject obj) {
            AlertState s = new AlertState();
            if (obj == null) return s;
            s.unlockedSinceMs = obj.optLong("unlockedSinceMs", 0L);
            s.notifiedUnlocked = obj.optBoolean("notifiedUnlocked", false);
            s.lastLowSocAlertMs = obj.optLong("lastLowSocAlertMs", 0L);
            s.notifiedLowSoc = obj.optBoolean("notifiedLowSoc", s.lastLowSocAlertMs > 0L);
            s.wasCharging = obj.optBoolean("wasCharging", false);
            s.notifiedChargeTarget = obj.optBoolean("notifiedChargeTarget", false);
            s.notifiedOpening = obj.optBoolean("notifiedOpening", false);
            s.notifiedLowTpms = obj.optBoolean("notifiedLowTpms", false);
            JSONObject zonesObj = obj.optJSONObject("insideZoneById");
            if (zonesObj != null) {
                Iterator<String> keys = zonesObj.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    s.insideZoneById.put(k, zonesObj.optBoolean(k, false));
                }
            }
            org.json.JSONArray parkedArr = obj.optJSONArray("parkedInsideZoneIds");
            if (parkedArr != null) {
                for (int i = 0; i < parkedArr.length(); i++) {
                    String zId = parkedArr.optString(i, "").trim();
                    if (!zId.isEmpty()) s.parkedInsideZoneIds.add(zId);
                }
            }
            org.json.JSONArray plugInArr = obj.optJSONArray("notifiedPlugInZoneIds");
            if (plugInArr != null) {
                for (int i = 0; i < plugInArr.length(); i++) {
                    String zId = plugInArr.optString(i, "").trim();
                    if (!zId.isEmpty()) s.notifiedPlugInZoneIds.add(zId);
                }
            }
            return s;
        }
    }

    private SmartAlertEvaluator() {}

    public static List<Alert> evaluate(
            String vin,
            String carLabel,
            VehicleStatus status,
            SmartAlertSettings settings,
            AlertState state,
            long nowMs) {
        return evaluate(vin, carLabel, status, settings, Collections.emptyList(), state, nowMs);
    }

    public static List<Alert> evaluate(
            String vin,
            String carLabel,
            VehicleStatus status,
            SmartAlertSettings settings,
            List<GeofenceZone> zones,
            AlertState state,
            long nowMs) {
        List<Alert> alerts = new ArrayList<>();
        if (status == null || settings == null || state == null) return alerts;
        String safeVin = ClimateSchedule.normalizeVin(vin);
        String label = (carLabel != null && !carLabel.trim().isEmpty()) ? carLabel.trim() : "Vehicle";

        // 1. Unlocked too long while parked
        if (settings.unlockedEnabled && !status.vehicleOn && !status.locked) {
            long graceMs = settings.unlockedMinutes * 60L * 1000L;
            if (state.unlockedSinceMs <= 0L) {
                state.unlockedSinceMs = nowMs;
                state.notifiedUnlocked = false;
            } else if (!state.notifiedUnlocked && (nowMs - state.unlockedSinceMs) >= graceMs) {
                long mins = Math.max(settings.unlockedMinutes, (nowMs - state.unlockedSinceMs) / 60_000L);
                alerts.add(new Alert(
                        AlertType.UNLOCKED,
                        safeVin,
                        label + " left unlocked (" + mins + " min)",
                        "Tap Lock Now to secure your vehicle.",
                        true));
                state.notifiedUnlocked = true;
            }
        } else {
            state.unlockedSinceMs = 0L;
            state.notifiedUnlocked = false;
        }

        // 2. Low SoC: alert once until battery is charged back to/above threshold
        if (settings.lowSocEnabled) {
            if (status.soc >= settings.lowSocThreshold) {
                state.notifiedLowSoc = false;
                state.lastLowSocAlertMs = 0L;
            } else if (status.soc > 0 && !status.isCharging() && !state.notifiedLowSoc) {
                alerts.add(new Alert(
                        AlertType.LOW_SOC,
                        safeVin,
                        label + " low battery (" + status.soc + "%)",
                        "Below your " + settings.lowSocThreshold + "% threshold.",
                        false));
                state.notifiedLowSoc = true;
                state.lastLowSocAlertMs = nowMs;
            }
        } else {
            state.notifiedLowSoc = false;
            state.lastLowSocAlertMs = 0L;
        }

        // 3. Charge target reached or charging finished
        if (settings.chargeTargetEnabled) {
            if (status.isCharging()) {
                state.wasCharging = true;
                if (!state.notifiedChargeTarget && status.soc >= settings.chargeTargetPercent) {
                    alerts.add(new Alert(
                            AlertType.CHARGE_TARGET,
                            safeVin,
                            label + " reached " + status.soc + "%",
                            "Charge target (" + settings.chargeTargetPercent + "%) reached.",
                            false));
                    state.notifiedChargeTarget = true;
                }
            } else {
                if (state.wasCharging && !state.notifiedChargeTarget && status.soc >= settings.chargeTargetPercent) {
                    alerts.add(new Alert(
                            AlertType.CHARGE_TARGET,
                            safeVin,
                            label + " charging finished (" + status.soc + "%)",
                            "Battery reached your " + settings.chargeTargetPercent + "% target.",
                            false));
                }
                state.wasCharging = false;
                state.notifiedChargeTarget = false;
            }
        } else {
            state.wasCharging = status.isCharging();
            state.notifiedChargeTarget = false;
        }

        // 4. Doors / windows / trunk open while locked
        if (settings.openingsEnabled) {
            if (status.hasAnyOpening() && status.locked) {
                if (!state.notifiedOpening) {
                    StringBuilder detail = new StringBuilder();
                    if (status.doorsOpenCount > 0) detail.append("Doors: ").append(status.doorsOpenCount);
                    if (status.windowsOpenCount > 0) {
                        if (detail.length() > 0) detail.append(" · ");
                        detail.append("Windows: ").append(status.windowsOpenCount);
                    }
                    if (status.trunkOpen) {
                        if (detail.length() > 0) detail.append(" · ");
                        detail.append("Trunk open");
                    }
                    alerts.add(new Alert(
                            AlertType.OPENING,
                            safeVin,
                            label + ": Door or window open",
                            detail.length() > 0 ? detail.toString() : "Check doors, windows, or trunk.",
                            false));
                    state.notifiedOpening = true;
                }
            } else {
                state.notifiedOpening = false;
            }
        } else {
            state.notifiedOpening = false;
        }

        // 5. Low tire pressure using configurable threshold and car's pressure unit
        if (settings.tpmsEnabled) {
            Integer lowest = lowestTireKpa(status);
            if (lowest != null && lowest < settings.lowTpmsKpa) {
                if (!state.notifiedLowTpms) {
                    String unit = UnitPreferences.normalizePressureUnit(status.pressureUnit);
                    String msg = UnitPreferences.formatPressure(lowest, unit)
                            + " (below " + UnitPreferences.formatPressure(settings.lowTpmsKpa, unit)
                            + " threshold).";
                    alerts.add(new Alert(
                            AlertType.LOW_TPMS,
                            safeVin,
                            label + ": Low tire pressure",
                            msg,
                            false));
                    state.notifiedLowTpms = true;
                }
            } else {
                state.notifiedLowTpms = false;
            }
        } else {
            state.notifiedLowTpms = false;
        }

        // 6. Geofence transitions (parked-only arrive/leave) and zone plug-in reminders
        if (zones == null || zones.isEmpty()) {
            state.insideZoneById.clear();
            state.parkedInsideZoneIds.clear();
            state.notifiedPlugInZoneIds.clear();
        } else if (status.hasLocation()) {
            Set<String> activeZoneIds = new HashSet<>();
            boolean pluggedOrCharging = status.isCharging()
                    || status.chargingState == VehicleStatus.CHARGING_CONNECTED;
            String distLabel = UnitPreferences.formatDistance(status.rangeKm, status.distanceUnit);
            for (GeofenceZone zone : zones) {
                if (zone == null) continue;
                activeZoneIds.add(zone.id);
                boolean inside = zone.contains(status);
                Boolean wasInside = state.insideZoneById.get(zone.id);
                boolean wasParkedHere = state.parkedInsideZoneIds.contains(zone.id);
                state.insideZoneById.put(zone.id, inside);

                if (inside) {
                    if (!status.vehicleOn) {
                        if (wasInside == null) {
                            // First reading parked in zone: seed silently.
                            state.parkedInsideZoneIds.add(zone.id);
                        } else if (!wasParkedHere) {
                            // Arrived and parked (ignores cars merely passing through).
                            state.parkedInsideZoneIds.add(zone.id);
                            if (zone.notifyOnArrive) {
                                alerts.add(new Alert(
                                        AlertType.GEOFENCE_ARRIVE,
                                        safeVin,
                                        zone.id,
                                        label + " arrived at " + zone.name,
                                        "Battery " + status.soc + "% · " + distLabel,
                                        false));
                            }
                        }
                    }
                } else {
                    // Only emit leave if the car had actually parked here (not just passing by).
                    if (wasParkedHere) {
                        state.parkedInsideZoneIds.remove(zone.id);
                        if (zone.notifyOnLeave) {
                            alerts.add(new Alert(
                                    AlertType.GEOFENCE_LEAVE,
                                    safeVin,
                                    zone.id,
                                    label + " left " + zone.name,
                                    "Battery " + status.soc + "% · " + distLabel,
                                    false));
                        }
                    }
                }

                boolean shouldRemindPlugIn = zone.plugInReminderEnabled
                        && inside
                        && !status.vehicleOn
                        && !pluggedOrCharging
                        && status.soc > 0
                        && status.soc < zone.plugInMinSocPercent;
                if (shouldRemindPlugIn) {
                    if (!state.notifiedPlugInZoneIds.contains(zone.id)) {
                        alerts.add(new Alert(
                                AlertType.GEOFENCE_PLUG_IN,
                                safeVin,
                                zone.id,
                                label + ": Plug in at " + zone.name,
                                "Battery is " + status.soc + "% (below "
                                        + zone.plugInMinSocPercent + "% reminder).",
                                false));
                        state.notifiedPlugInZoneIds.add(zone.id);
                    }
                } else if (!inside || pluggedOrCharging || status.soc >= zone.plugInMinSocPercent) {
                    state.notifiedPlugInZoneIds.remove(zone.id);
                }
            }
            // Drop stale state entries for deleted zones.
            state.insideZoneById.keySet().retainAll(activeZoneIds);
            state.parkedInsideZoneIds.retainAll(activeZoneIds);
            state.notifiedPlugInZoneIds.retainAll(activeZoneIds);
        }

        return alerts;
    }

    public static Integer lowestTireKpa(VehicleStatus status) {
        if (status == null) return null;
        Integer[] tires = {status.tireLfKpa, status.tireRfKpa, status.tireLrKpa, status.tireRrKpa};
        Integer lowest = null;
        for (Integer kpa : tires) {
            if (kpa != null && kpa > 0) {
                if (lowest == null || kpa < lowest) {
                    lowest = kpa;
                }
            }
        }
        return lowest;
    }

    static boolean hasLowTpms(VehicleStatus status, int minKpa) {
        Integer lowest = lowestTireKpa(status);
        return lowest != null && lowest < minKpa;
    }
}
