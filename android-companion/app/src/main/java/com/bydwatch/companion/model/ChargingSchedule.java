package com.bydwatch.companion.model;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * Immutable smart-charging schedule from BYD's smartCharge home page.
 *
 * <p>Wire contract (pyBYD): {@code startChargeTime}/{@code endChargeTime} are zero-padded
 * {@code HH:MM}, except the end sentinel {@code "full"}; {@code chargeWay} is {@code "s"}
 * (once), {@code "e"} (every day) or comma-separated weekday indices with 0 = Monday; and
 * {@code status} is {@code "1"} when enabled, {@code "0"} when disabled.
 */
public final class ChargingSchedule {

    public static final String END_FULL = "full";
    public static final String WAY_ONCE = "s";
    public static final String WAY_DAILY = "e";
    public static final String WAY_WEEKDAYS = "0,1,2,3,4";

    public enum Repeat {
        ONCE, DAILY, WEEKDAYS, CUSTOM
    }

    private final boolean enabled;
    private final String startHhMm;
    private final String endHhMm;
    private final String chargeWay;

    public ChargingSchedule(boolean enabled, String startHhMm, String endHhMm, String chargeWay) {
        this.enabled = enabled;
        this.startHhMm = startHhMm;
        this.endHhMm = endHhMm;
        this.chargeWay = chargeWay;
    }

    public boolean enabled() {
        return enabled;
    }

    public String startHhMm() {
        return startHhMm;
    }

    public String endHhMm() {
        return endHhMm;
    }

    public String chargeWay() {
        return chargeWay;
    }

    public boolean isUntilFull() {
        return END_FULL.equalsIgnoreCase(endHhMm);
    }

    public Repeat repeat() {
        return repeatFor(chargeWay);
    }

    public String repeatLabel() {
        return repeatLabelFor(repeat());
    }

    public ChargingSchedule withEnabled(boolean newEnabled) {
        return new ChargingSchedule(newEnabled, startHhMm, endHhMm, chargeWay);
    }

    public ChargingSchedule withTimes(String start, String end) {
        return new ChargingSchedule(enabled, start, end, chargeWay);
    }

    public ChargingSchedule withRepeat(Repeat repeat) {
        return new ChargingSchedule(enabled, startHhMm, endHhMm, chargeWayFor(repeat));
    }

    /** Wire body for saveOrUpdate, without the outer envelope. */
    public JSONObject toWire() {
        JSONObject inner = new JSONObject();
        try {
            inner.put("startChargeTime", startHhMm);
            inner.put("endChargeTime", endHhMm);
            inner.put("chargeWay", chargeWay);
            inner.put("status", enabled ? "1" : "0");
            inner.put("timeZone", "");
        } catch (Exception ignored) {
            // Values are primitives; this cannot fail.
        }
        return inner;
    }

    /** Reads smartChargeDto, returning null when the block is absent. */
    public static ChargingSchedule parse(JSONObject homePage) {
        if (homePage == null) return null;
        JSONObject dto = homePage.optJSONObject("smartChargeDto");
        if (dto == null) {
            JSONObject data = homePage.optJSONObject("data");
            if (data != null) dto = data.optJSONObject("smartChargeDto");
        }
        if (dto == null) return null;

        String start = dto.optString("startChargeTime", "00:00");
        String end = dto.optString("endChargeTime", END_FULL);
        String way = dto.optString("chargeWay", WAY_ONCE);
        boolean enabled = "1".equals(dto.optString("status", "0"));
        return new ChargingSchedule(enabled, start, end, way);
    }

    /** Strict 24-hour, zero-padded HH:MM. Rejects "7:5", "24:00" and "12:60". */
    public static boolean isValidTime(String value) {
        return value != null && value.matches("^([01]\\d|2[0-3]):[0-5]\\d$");
    }

    public static String chargeWayFor(Repeat repeat) {
        if (repeat == Repeat.DAILY) return WAY_DAILY;
        if (repeat == Repeat.WEEKDAYS) return WAY_WEEKDAYS;
        if (repeat == Repeat.ONCE) return WAY_ONCE;
        // Custom days are built from the selected weekdays with weekdayWay().
        return WAY_ONCE;
    }

    /** Canonical wire list for custom days: 0 = Monday, ascending, comma separated. */
    public static String weekdayWay(Collection<Integer> weekdays) {
        TreeSet<Integer> sorted = new TreeSet<>();
        if (weekdays != null) {
            for (Integer day : weekdays) {
                if (day != null && day >= 0 && day <= 6) sorted.add(day);
            }
        }
        StringBuilder out = new StringBuilder();
        for (int day : sorted) {
            if (out.length() > 0) out.append(',');
            out.append(day);
        }
        return out.toString();
    }

    /** Parses a weekday wire list into ascending 0 = Monday indices. */
    public static List<Integer> weekdaysFor(String chargeWay) {
        List<Integer> days = new ArrayList<>();
        if (chargeWay == null) return days;
        String clean = chargeWay.trim();
        if (clean.isEmpty() || WAY_ONCE.equals(clean) || WAY_DAILY.equals(clean)) return days;
        TreeSet<Integer> sorted = new TreeSet<>();
        for (String part : clean.split(",")) {
            try {
                int day = Integer.parseInt(part.trim());
                if (day >= 0 && day <= 6) sorted.add(day);
            } catch (NumberFormatException ignored) {
                // Ignore malformed fragments; an empty result is treated as not custom.
            }
        }
        days.addAll(sorted);
        return days;
    }

    public static boolean isValidWeekdayWay(String chargeWay) {
        return !weekdaysFor(chargeWay).isEmpty();
    }

    /** Minutes since midnight for a valid HH:MM, otherwise {@code fallback}. */
    public static int minutesOfDay(String hhmm, int fallback) {
        if (!isValidTime(hhmm)) return fallback;
        return Integer.parseInt(hhmm.substring(0, 2)) * 60
                + Integer.parseInt(hhmm.substring(3, 5));
    }

    /** True when the end time is on the following day (end &lt; start). */
    public static boolean wrapsPastMidnight(String start, String end) {
        if (END_FULL.equals(end)) return false;
        if (!isValidTime(start) || !isValidTime(end)) return false;
        return minutesOfDay(end, 0) < minutesOfDay(start, 0);
    }

    public static Repeat repeatFor(String chargeWay) {
        if (chargeWay == null) return Repeat.ONCE;
        String clean = chargeWay.trim();
        if (WAY_DAILY.equals(clean)) return Repeat.DAILY;
        if (WAY_ONCE.equals(clean)) return Repeat.ONCE;
        if (isValidWeekdayWay(clean)) {
            return WAY_WEEKDAYS.equals(clean) ? Repeat.WEEKDAYS : Repeat.CUSTOM;
        }
        return Repeat.ONCE;
    }

    public static String repeatLabelFor(Repeat repeat) {
        if (repeat == Repeat.DAILY) return "Every day";
        if (repeat == Repeat.WEEKDAYS) return "Weekdays";
        if (repeat == Repeat.ONCE) return "Once";
        return "Custom days";
    }

    /** Formats a time picker result as zero-padded HH:MM. */
    public static String formatTime(int hour, int minute) {
        return String.format(Locale.US, "%02d:%02d",
                Math.max(0, Math.min(23, hour)), Math.max(0, Math.min(59, minute)));
    }
}
