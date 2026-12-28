package com.bydwatch.companion.automation;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Per-vehicle Smart Alert configuration evaluated on status refreshes and periodic background polls.
 */
public final class SmartAlertSettings {

    public static final int DEFAULT_UNLOCKED_MINUTES = 10;
    public static final int DEFAULT_LOW_SOC_THRESHOLD = 20;
    public static final int DEFAULT_CHARGE_TARGET = 80;
    public static final int DEFAULT_LOW_TPMS_KPA = 210;
    public static final int MIN_LOW_TPMS_KPA = 150;
    public static final int MAX_LOW_TPMS_KPA = 280;

    public final boolean unlockedEnabled;
    public final int unlockedMinutes;
    public final boolean lowSocEnabled;
    public final int lowSocThreshold;
    public final boolean chargeTargetEnabled;
    public final int chargeTargetPercent;
    public final boolean openingsEnabled;
    public final boolean tpmsEnabled;
    public final int lowTpmsKpa;

    public SmartAlertSettings(
            boolean unlockedEnabled,
            int unlockedMinutes,
            boolean lowSocEnabled,
            int lowSocThreshold,
            boolean chargeTargetEnabled,
            int chargeTargetPercent,
            boolean openingsEnabled) {
        this(unlockedEnabled, unlockedMinutes, lowSocEnabled, lowSocThreshold,
                chargeTargetEnabled, chargeTargetPercent, openingsEnabled,
                openingsEnabled, DEFAULT_LOW_TPMS_KPA);
    }

    public SmartAlertSettings(
            boolean unlockedEnabled,
            int unlockedMinutes,
            boolean lowSocEnabled,
            int lowSocThreshold,
            boolean chargeTargetEnabled,
            int chargeTargetPercent,
            boolean openingsEnabled,
            boolean tpmsEnabled,
            int lowTpmsKpa) {
        this.unlockedEnabled = unlockedEnabled;
        this.unlockedMinutes = normalizeUnlockedMinutes(unlockedMinutes);
        this.lowSocEnabled = lowSocEnabled;
        this.lowSocThreshold = Math.max(10, Math.min(50, lowSocThreshold));
        this.chargeTargetEnabled = chargeTargetEnabled;
        this.chargeTargetPercent = Math.max(50, Math.min(100, chargeTargetPercent));
        this.openingsEnabled = openingsEnabled;
        this.tpmsEnabled = tpmsEnabled;
        this.lowTpmsKpa = Math.max(MIN_LOW_TPMS_KPA, Math.min(MAX_LOW_TPMS_KPA, lowTpmsKpa));
    }

    public static SmartAlertSettings defaults() {
        return new SmartAlertSettings(
                false,
                DEFAULT_UNLOCKED_MINUTES,
                false,
                DEFAULT_LOW_SOC_THRESHOLD,
                false,
                DEFAULT_CHARGE_TARGET,
                false,
                false,
                DEFAULT_LOW_TPMS_KPA);
    }

    public static int normalizeUnlockedMinutes(int minutes) {
        if (minutes <= 5) return 5;
        if (minutes <= 10) return 10;
        return 30;
    }

    public boolean anyEnabled() {
        return unlockedEnabled || lowSocEnabled || chargeTargetEnabled || openingsEnabled || tpmsEnabled;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("unlockedEnabled", unlockedEnabled);
        obj.put("unlockedMinutes", unlockedMinutes);
        obj.put("lowSocEnabled", lowSocEnabled);
        obj.put("lowSocThreshold", lowSocThreshold);
        obj.put("chargeTargetEnabled", chargeTargetEnabled);
        obj.put("chargeTargetPercent", chargeTargetPercent);
        obj.put("openingsEnabled", openingsEnabled);
        obj.put("tpmsEnabled", tpmsEnabled);
        obj.put("lowTpmsKpa", lowTpmsKpa);
        return obj;
    }

    public static SmartAlertSettings fromJson(JSONObject obj) {
        if (obj == null) return defaults();
        boolean openings = obj.optBoolean("openingsEnabled", false);
        return new SmartAlertSettings(
                obj.optBoolean("unlockedEnabled", false),
                obj.optInt("unlockedMinutes", DEFAULT_UNLOCKED_MINUTES),
                obj.optBoolean("lowSocEnabled", false),
                obj.optInt("lowSocThreshold", DEFAULT_LOW_SOC_THRESHOLD),
                obj.optBoolean("chargeTargetEnabled", false),
                obj.optInt("chargeTargetPercent", DEFAULT_CHARGE_TARGET),
                openings,
                obj.optBoolean("tpmsEnabled", openings),
                obj.optInt("lowTpmsKpa", DEFAULT_LOW_TPMS_KPA));
    }
}
