package com.bydwatch.companion.automation;

import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.protocol.WatchProtocol;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

/**
 * Immutable VIN-scoped climate pre-conditioning schedule.
 *
 * <p>Days bitmask uses bit 0 = Monday through bit 6 = Sunday ({@link #MASK_WEEKDAYS} = 0x1F,
 * {@link #MASK_ALL_DAYS} = 0x7F).
 */
public final class ClimateSchedule {

    public static final int MASK_MON = 1;
    public static final int MASK_TUE = 1 << 1;
    public static final int MASK_WED = 1 << 2;
    public static final int MASK_THU = 1 << 3;
    public static final int MASK_FRI = 1 << 4;
    public static final int MASK_SAT = 1 << 5;
    public static final int MASK_SUN = 1 << 6;
    public static final int MASK_WEEKDAYS = MASK_MON | MASK_TUE | MASK_WED | MASK_THU | MASK_FRI;
    public static final int MASK_WEEKENDS = MASK_SAT | MASK_SUN;
    public static final int MASK_ALL_DAYS = MASK_WEEKDAYS | MASK_WEEKENDS;

    public static final int DEFAULT_TEMP_C = 22;
    public static final int DEFAULT_DURATION_MIN = 15;
    public static final int DEFAULT_MIN_SOC = 30;

    public final String id;
    public final String vin;
    public final String name;
    public final int hour;
    public final int minute;
    public final int daysMask;
    public final int tempC;
    public final int durationMinutes;
    public final int minSocPercent;
    public final boolean pluggedInOnly;
    public final boolean notifyOnRun;
    public final boolean enabled;
    public final boolean manualAc;
    public final int tempGear;
    public final int fanLevel;
    public final int windMode;
    public final String zoneId;

    public ClimateSchedule(
            String id,
            String vin,
            String name,
            int hour,
            int minute,
            int daysMask,
            int tempC,
            int durationMinutes,
            int minSocPercent,
            boolean pluggedInOnly,
            boolean notifyOnRun,
            boolean enabled) {
        this(id, vin, name, hour, minute, daysMask, tempC, durationMinutes,
                minSocPercent, pluggedInOnly, notifyOnRun, enabled,
                false, ConfigStore.DEFAULT_TEMP_GEAR, ConfigStore.DEFAULT_FAN_LEVEL,
                ConfigStore.DEFAULT_WIND_MODE, "");
    }

    public ClimateSchedule(
            String id,
            String vin,
            String name,
            int hour,
            int minute,
            int daysMask,
            int tempC,
            int durationMinutes,
            int minSocPercent,
            boolean pluggedInOnly,
            boolean notifyOnRun,
            boolean enabled,
            boolean manualAc,
            int tempGear,
            int fanLevel,
            int windMode) {
        this(id, vin, name, hour, minute, daysMask, tempC, durationMinutes,
                minSocPercent, pluggedInOnly, notifyOnRun, enabled,
                manualAc, tempGear, fanLevel, windMode, "");
    }

    public ClimateSchedule(
            String id,
            String vin,
            String name,
            int hour,
            int minute,
            int daysMask,
            int tempC,
            int durationMinutes,
            int minSocPercent,
            boolean pluggedInOnly,
            boolean notifyOnRun,
            boolean enabled,
            boolean manualAc,
            int tempGear,
            int fanLevel,
            int windMode,
            String zoneId) {
        this.id = (id != null && !id.trim().isEmpty()) ? id.trim() : UUID.randomUUID().toString();
        this.vin = normalizeVin(vin);
        this.name = (name != null && !name.trim().isEmpty()) ? name.trim() : "Cabin Climate";
        this.hour = Math.max(0, Math.min(23, hour));
        this.minute = Math.max(0, Math.min(59, minute));
        this.daysMask = daysMask & MASK_ALL_DAYS;
        this.tempC = Math.max(WatchProtocol.MIN_TEMP_C, Math.min(WatchProtocol.MAX_TEMP_C, tempC));
        this.durationMinutes = ConfigStore.normalizeAcDurationMinutes(
                durationMinutes > 0 ? durationMinutes : DEFAULT_DURATION_MIN);
        this.minSocPercent = Math.max(0, Math.min(90, minSocPercent));
        this.pluggedInOnly = pluggedInOnly;
        this.notifyOnRun = notifyOnRun;
        this.enabled = enabled;
        this.manualAc = manualAc;
        this.tempGear = Math.max(ConfigStore.MIN_TEMP_GEAR, Math.min(ConfigStore.MAX_TEMP_GEAR, tempGear));
        this.fanLevel = Math.max(ConfigStore.MIN_FAN_LEVEL, Math.min(ConfigStore.MAX_FAN_LEVEL, fanLevel));
        this.windMode = normalizeWindMode(windMode);
        this.zoneId = zoneId != null ? zoneId.trim() : "";
    }

    public static int normalizeWindMode(int mode) {
        if (mode == ConfigStore.WIND_MODE_BODY
                || mode == ConfigStore.WIND_MODE_BODY_FEET
                || mode == ConfigStore.WIND_MODE_FEET) {
            return mode;
        }
        return ConfigStore.DEFAULT_WIND_MODE;
    }

    public static ClimateSchedule createDefault(String vin) {
        return createDefault(vin, false, DEFAULT_TEMP_C,
                ConfigStore.DEFAULT_TEMP_GEAR, ConfigStore.DEFAULT_FAN_LEVEL,
                ConfigStore.DEFAULT_WIND_MODE, DEFAULT_DURATION_MIN);
    }

    public static ClimateSchedule createDefault(
            String vin, boolean manualAc, int tempC, int tempGear, int fanLevel,
            int windMode, int durationMin) {
        return new ClimateSchedule(
                UUID.randomUUID().toString(),
                vin,
                "Workday Morning Cool",
                7,
                30,
                MASK_WEEKDAYS,
                tempC,
                durationMin,
                DEFAULT_MIN_SOC,
                false,
                true,
                true,
                manualAc,
                tempGear,
                fanLevel,
                windMode);
    }

    public ClimateSchedule withEnabled(boolean newEnabled) {
        return new ClimateSchedule(id, vin, name, hour, minute, daysMask, tempC,
                durationMinutes, minSocPercent, pluggedInOnly, notifyOnRun, newEnabled,
                manualAc, tempGear, fanLevel, windMode, zoneId);
    }

    public String formattedTime() {
        return String.format(Locale.US, "%02d:%02d", hour, minute);
    }

    public String daysSummary() {
        if (daysMask == 0) return "Once";
        if (daysMask == MASK_ALL_DAYS) return "Every day";
        if (daysMask == MASK_WEEKDAYS) return "Mon–Fri";
        if (daysMask == MASK_WEEKENDS) return "Sat–Sun";
        String[] labels = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            if ((daysMask & (1 << i)) != 0) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(labels[i]);
            }
        }
        return sb.toString();
    }

    /**
     * Returns the next trigger epoch millis strictly after {@code nowMs}, or {@code -1L} when
     * disabled. A {@code daysMask} of 0 runs once at the next occurrence of {@code hour:minute}.
     */
    public long nextTriggerMs(long nowMs, TimeZone timeZone) {
        if (!enabled) return -1L;
        TimeZone tz = timeZone != null ? timeZone : TimeZone.getDefault();
        Calendar cal = Calendar.getInstance(tz);
        cal.setTimeInMillis(nowMs);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        cal.set(Calendar.HOUR_OF_DAY, hour);
        cal.set(Calendar.MINUTE, minute);

        for (int offset = 0; offset <= 7; offset++) {
            if (cal.getTimeInMillis() > nowMs) {
                if (daysMask == 0 || (daysMask & dayMaskForCalendar(cal.get(Calendar.DAY_OF_WEEK))) != 0) {
                    return cal.getTimeInMillis();
                }
            }
            cal.add(Calendar.DAY_OF_YEAR, 1);
            cal.set(Calendar.HOUR_OF_DAY, hour);
            cal.set(Calendar.MINUTE, minute);
        }
        return -1L;
    }

    public static int dayMaskForCalendar(int calendarDayOfWeek) {
        switch (calendarDayOfWeek) {
            case Calendar.MONDAY: return MASK_MON;
            case Calendar.TUESDAY: return MASK_TUE;
            case Calendar.WEDNESDAY: return MASK_WED;
            case Calendar.THURSDAY: return MASK_THU;
            case Calendar.FRIDAY: return MASK_FRI;
            case Calendar.SATURDAY: return MASK_SAT;
            case Calendar.SUNDAY: return MASK_SUN;
            default: return 0;
        }
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("vin", vin);
        obj.put("name", name);
        obj.put("hour", hour);
        obj.put("minute", minute);
        obj.put("daysMask", daysMask);
        obj.put("tempC", tempC);
        obj.put("durationMinutes", durationMinutes);
        obj.put("minSocPercent", minSocPercent);
        obj.put("pluggedInOnly", pluggedInOnly);
        obj.put("notifyOnRun", notifyOnRun);
        obj.put("enabled", enabled);
        obj.put("manualAc", manualAc);
        obj.put("tempGear", tempGear);
        obj.put("fanLevel", fanLevel);
        obj.put("windMode", windMode);
        obj.put("zoneId", zoneId);
        return obj;
    }

    public static ClimateSchedule fromJson(JSONObject obj) {
        if (obj == null) return null;
        String id = obj.optString("id", "").trim();
        String vin = obj.optString("vin", "").trim();
        if (id.isEmpty() || vin.isEmpty()) return null;
        return new ClimateSchedule(
                id,
                vin,
                obj.optString("name", "Cabin Climate"),
                obj.optInt("hour", 7),
                obj.optInt("minute", 30),
                obj.optInt("daysMask", MASK_WEEKDAYS),
                obj.optInt("tempC", DEFAULT_TEMP_C),
                obj.optInt("durationMinutes", DEFAULT_DURATION_MIN),
                obj.optInt("minSocPercent", DEFAULT_MIN_SOC),
                obj.optBoolean("pluggedInOnly", false),
                obj.optBoolean("notifyOnRun", true),
                obj.optBoolean("enabled", true),
                obj.optBoolean("manualAc", false),
                obj.optInt("tempGear", ConfigStore.DEFAULT_TEMP_GEAR),
                obj.optInt("fanLevel", ConfigStore.DEFAULT_FAN_LEVEL),
                obj.optInt("windMode", ConfigStore.DEFAULT_WIND_MODE),
                obj.optString("zoneId", ""));
    }

    public static String normalizeVin(String raw) {
        return raw != null ? raw.trim().toUpperCase(Locale.US) : "";
    }
}
