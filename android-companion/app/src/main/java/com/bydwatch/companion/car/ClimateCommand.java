package com.bydwatch.companion.car;

import androidx.annotation.Nullable;

import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.protocol.WatchProtocol;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * The AC command the Android Auto panel applies. The payload mirrors the phone's AC popup exactly,
 * so both entry points share {@code BydRepository#handleWatchJson(String, Callback)}.
 *
 * <p>Manual AC has no Celsius thermostat: the cloud takes a 1..9 gear, so manual commands carry the
 * car's live gear, the drafted fan level and a 1..3 wind mode. Auto commands send the Celsius
 * setpoint only — including a gear would force the repository down the manual path.
 */
public final class ClimateCommand {

    /** True when the car runs the manual climate (gear + fan) instead of an automatic thermostat. */
    public final boolean manual;
    public final int tempC;
    /** 0 in auto mode, where no gear is sent. */
    public final int tempGear;
    /** 0 in auto mode, where no fan level is sent. */
    public final int fanLevel;
    /** 0 in auto mode, where no wind mode is sent. */
    public final int windMode;
    public final int acDurationMin;

    private ClimateCommand(boolean manual, int tempC, int tempGear, int fanLevel, int windMode,
                           int acDurationMin) {
        this.manual = manual;
        this.tempC = tempC;
        this.tempGear = tempGear;
        this.fanLevel = fanLevel;
        this.windMode = windMode;
        this.acDurationMin = acDurationMin;
    }

    /** Manual mode the way {@code BydRepository} decides it: the car's flag, else the detected one. */
    public static boolean manualMode(@Nullable VehicleStatus status, ConfigStore configStore) {
        if (status != null) return status.manualAc;
        return configStore.isDetectedManualAc();
    }

    public static ClimateCommand forApply(ClimateDraft draft, @Nullable VehicleStatus status,
                                          ConfigStore configStore) {
        int tempC = status != null
                && status.targetTempC >= WatchProtocol.MIN_TEMP_C
                && status.targetTempC <= WatchProtocol.MAX_TEMP_C
                ? status.targetTempC
                : clampTempC(configStore.getDefaultTempC());
        int durationMin = configStore.getDefaultAcDurationMinutes();

        if (!manualMode(status, configStore)) {
            return new ClimateCommand(false, tempC, 0, 0, 0, durationMin);
        }

        int gear = status != null
                && status.targetTempGear != null
                && status.targetTempGear >= ConfigStore.MIN_TEMP_GEAR
                && status.targetTempGear <= ConfigStore.MAX_TEMP_GEAR
                ? status.targetTempGear
                : clampGear(configStore.getDefaultTempGear());
        int windMode = status != null && status.windMode != null
                ? status.windMode
                : configStore.getDefaultWindMode();
        return new ClimateCommand(true, tempC, gear, ClimateDraft.clamp(draft.fanLevel()),
                normalizeWindMode(windMode), durationMin);
    }

    /** The same JSON shape the phone's AC popup sends for {@code ac_on}. */
    public JSONObject toJson(String commandId) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("id", commandId);
        json.put("action", WatchProtocol.ACTION_AC_ON);
        json.put("tempC", tempC);
        if (manual) {
            json.put("tempGear", tempGear);
            json.put("fanLevel", fanLevel);
            json.put("windMode", windMode);
        }
        json.put("acDurationMin", acDurationMin);
        return json;
    }

    private static int clampTempC(int tempC) {
        return Math.max(WatchProtocol.MIN_TEMP_C, Math.min(WatchProtocol.MAX_TEMP_C, tempC));
    }

    private static int clampGear(int gear) {
        return Math.max(ConfigStore.MIN_TEMP_GEAR, Math.min(ConfigStore.MAX_TEMP_GEAR, gear));
    }

    private static int normalizeWindMode(int windMode) {
        if (windMode == ConfigStore.WIND_MODE_BODY
                || windMode == ConfigStore.WIND_MODE_BODY_FEET
                || windMode == ConfigStore.WIND_MODE_FEET) {
            return windMode;
        }
        return ConfigStore.DEFAULT_WIND_MODE;
    }
}
