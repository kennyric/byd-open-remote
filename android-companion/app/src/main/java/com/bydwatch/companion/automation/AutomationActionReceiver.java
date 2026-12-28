package com.bydwatch.companion.automation;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.UnitPreferences;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.protocol.WatchProtocol;

import org.json.JSONObject;

import java.util.UUID;

/**
 * Handles scheduled climate pre-conditioning alarms and actionable Smart Alert buttons.
 * All cloud commands flow through {@link BydRepository#handleWatchJson} so single-flight locking,
 * PIN verification, BLE fallback, and VIN scoping are reused verbatim.
 */
public class AutomationActionReceiver extends BroadcastReceiver {

    public static final String ACTION_RUN_SCHEDULE = "com.bydwatch.companion.action.RUN_SCHEDULE";
    public static final String ACTION_LOCK_FROM_ALERT = "com.bydwatch.companion.action.LOCK_FROM_ALERT";
    public static final String ACTION_DISMISS_ALERT = "com.bydwatch.companion.action.DISMISS_ALERT";

    public static final String EXTRA_SCHEDULE_ID = "schedule_id";
    public static final String EXTRA_VIN = "vin";
    public static final String EXTRA_NOTIF_ID = "notif_id";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || intent.getAction() == null) return;
        String action = intent.getAction();

        if (ACTION_DISMISS_ALERT.equals(action)) {
            int notifId = intent.getIntExtra(EXTRA_NOTIF_ID, -1);
            if (notifId >= 0) AutomationNotifier.cancel(context, notifId);
            return;
        }

        if (ACTION_LOCK_FROM_ALERT.equals(action)) {
            String vin = ClimateSchedule.normalizeVin(intent.getStringExtra(EXTRA_VIN));
            int notifId = intent.getIntExtra(EXTRA_NOTIF_ID, -1);
            if (notifId >= 0) AutomationNotifier.cancel(context, notifId);
            BydRepository repo = resolveRepo(context);
            if (repo == null || vin.isEmpty()) return;
            PendingResult pending = goAsync();
            try {
                String payload = new JSONObject()
                        .put("id", "auto-lock-" + UUID.randomUUID())
                        .put("action", WatchProtocol.ACTION_LOCK)
                        .put("vin", vin)
                        .toString();
                repo.handleWatchJson(payload, resp -> pending.finish());
            } catch (Exception e) {
                pending.finish();
            }
            return;
        }

        if (ACTION_RUN_SCHEDULE.equals(action)) {
            String scheduleId = intent.getStringExtra(EXTRA_SCHEDULE_ID);
            ClimateSchedule schedule = AutomationStore.getScheduleById(context, scheduleId);
            if (schedule == null || !schedule.enabled) {
                AutomationScheduler.reschedule(context);
                return;
            }
            if (schedule.daysMask == 0) {
                AutomationStore.saveSchedule(context, schedule.withEnabled(false));
            }
            BydRepository repo = resolveRepo(context);
            if (repo == null) {
                record(context, schedule, AutomationLogEntry.OUTCOME_FAILED, "Repository unavailable");
                AutomationScheduler.reschedule(context);
                return;
            }
            PendingResult pending = goAsync();
            runSchedule(context.getApplicationContext(), repo, schedule, () -> {
                AutomationScheduler.reschedule(context.getApplicationContext());
                pending.finish();
            });
        }
    }

    static void runSchedule(Context context, BydRepository repo,
                            ClimateSchedule schedule, Runnable done) {
        try {
            String statusPayload = new JSONObject()
                    .put("id", "auto-status-" + UUID.randomUUID())
                    .put("action", WatchProtocol.ACTION_STATUS)
                    .put("vin", schedule.vin)
                    .toString();
            repo.handleWatchJson(statusPayload, statusResp -> {
                VehicleStatus status = repo.getStatusForVin(schedule.vin);
                GeofenceZone zone = schedule.zoneId.isEmpty()
                        ? null : AutomationStore.getZoneById(context, schedule.zoneId);
                String skipReason = evaluateSkipReason(schedule, status, zone);
                if (skipReason != null) {
                    record(context, schedule, AutomationLogEntry.OUTCOME_SKIPPED, skipReason);
                    done.run();
                    return;
                }
                try {
                    BydWatchApp app = BydWatchApp.getInstance();
                    ConfigStore configStore = app != null ? app.getConfigStore() : null;
                    boolean useManual = schedule.manualAc
                            || (configStore != null && configStore.isManualAcModeForVin(schedule.vin));
                    String tempUnit = configStore != null
                            ? UnitPreferences.normalizeTempUnit(configStore.getTempUnit())
                            : UnitPreferences.TEMP_C;
                    JSONObject acObj = new JSONObject()
                            .put("id", "auto-ac-" + UUID.randomUUID())
                            .put("action", WatchProtocol.ACTION_AC_ON)
                            .put("vin", schedule.vin)
                            .put("acDurationMin", schedule.durationMinutes);
                    String successDetail;
                    if (useManual) {
                        acObj.put("acMode", "manual")
                                .put("tempGear", schedule.tempGear)
                                .put("fanLevel", schedule.fanLevel)
                                .put("windMode", schedule.windMode);
                        successDetail = "AC started (Lv " + schedule.tempGear
                                + ", Fan " + schedule.fanLevel + ") for "
                                + schedule.durationMinutes + " min";
                    } else {
                        acObj.put("acMode", "auto")
                                .put("tempC", schedule.tempC);
                        successDetail = "AC started at "
                                + UnitPreferences.formatTemp(schedule.tempC, tempUnit)
                                + " for " + schedule.durationMinutes + " min";
                    }
                    repo.handleWatchJson(acObj.toString(), acResp -> {
                        boolean ok = false;
                        String message = "Failed to start climate";
                        try {
                            JSONObject obj = new JSONObject(acResp);
                            ok = obj.optBoolean("ok", false);
                            message = obj.optString("msg", ok ? "Climate started" : message);
                        } catch (Exception ignored) {
                        }
                        if (ok) {
                            record(context, schedule, AutomationLogEntry.OUTCOME_RAN, successDetail);
                        } else {
                            record(context, schedule, AutomationLogEntry.OUTCOME_FAILED, message);
                        }
                        done.run();
                    });
                } catch (Exception e) {
                    record(context, schedule, AutomationLogEntry.OUTCOME_FAILED, e.getMessage());
                    done.run();
                }
            });
        } catch (Exception e) {
            record(context, schedule, AutomationLogEntry.OUTCOME_FAILED, e.getMessage());
            done.run();
        }
    }

    static String evaluateSkipReason(ClimateSchedule schedule, VehicleStatus status) {
        return evaluateSkipReason(schedule, status, null);
    }

    static String evaluateSkipReason(ClimateSchedule schedule, VehicleStatus status,
                                     GeofenceZone requiredZone) {
        if (schedule == null) return "Missing schedule";
        if (schedule.zoneId != null && !schedule.zoneId.isEmpty()) {
            if (requiredZone == null) {
                return "Skipped: assigned zone not found";
            }
            if (status == null || !status.hasLocation()) {
                return "Skipped: location unavailable for " + requiredZone.name;
            }
            if (!requiredZone.contains(status)) {
                return "Skipped: vehicle is outside " + requiredZone.name;
            }
        }
        if (status == null) return null; // Proceed when no cached status is available after check.
        if (status.vehicleOn) return "Skipped: vehicle is already on";
        if (schedule.minSocPercent > 0 && status.soc > 0 && status.soc < schedule.minSocPercent) {
            return "Skipped: battery " + status.soc + "% below " + schedule.minSocPercent + "% guard";
        }
        if (schedule.pluggedInOnly
                && status.chargingState != VehicleStatus.CHARGING_ACTIVE
                && status.chargingState != VehicleStatus.CHARGING_CONNECTED) {
            return "Skipped: vehicle is not plugged in";
        }
        return null;
    }

    private static void record(Context context, ClimateSchedule schedule,
                               String outcome, String detail) {
        AutomationStore.appendLog(context, new AutomationLogEntry(
                System.currentTimeMillis(), schedule.vin, schedule.name, outcome, detail));
        AutomationNotifier.postScheduleOutcome(context, schedule, outcome, detail);
    }

    private static BydRepository resolveRepo(Context context) {
        BydWatchApp app = BydWatchApp.getInstance();
        if (app == null && context.getApplicationContext() instanceof BydWatchApp) {
            app = (BydWatchApp) context.getApplicationContext();
        }
        return app != null ? app.getRepository() : null;
    }
}
