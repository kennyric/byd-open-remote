package com.bydwatch.companion.automation;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Single entry in the local automation execution history.
 */
public final class AutomationLogEntry {

    public static final String OUTCOME_RAN = "RAN";
    public static final String OUTCOME_SKIPPED = "SKIPPED";
    public static final String OUTCOME_FAILED = "FAILED";

    public final long timestampMs;
    public final String vin;
    public final String scheduleName;
    public final String outcome;
    public final String detail;

    public AutomationLogEntry(long timestampMs, String vin, String scheduleName,
                              String outcome, String detail) {
        this.timestampMs = timestampMs;
        this.vin = ClimateSchedule.normalizeVin(vin);
        this.scheduleName = scheduleName != null ? scheduleName : "";
        this.outcome = outcome != null ? outcome : OUTCOME_FAILED;
        this.detail = detail != null ? detail : "";
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("ts", timestampMs);
        obj.put("vin", vin);
        obj.put("name", scheduleName);
        obj.put("outcome", outcome);
        obj.put("detail", detail);
        return obj;
    }

    public static AutomationLogEntry fromJson(JSONObject obj) {
        if (obj == null) return null;
        return new AutomationLogEntry(
                obj.optLong("ts", 0L),
                obj.optString("vin", ""),
                obj.optString("name", ""),
                obj.optString("outcome", OUTCOME_FAILED),
                obj.optString("detail", ""));
    }
}
