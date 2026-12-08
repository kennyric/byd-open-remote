package com.bydwatch.companion.model;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ChargingScheduleTest {

    @Test
    public void parseReadsTheNormalSchedule() throws Exception {
        JSONObject home = new JSONObject("{"
                + "\"smartChargeDto\":{"
                + "\"startChargeTime\":\"22:30\","
                + "\"endChargeTime\":\"06:15\","
                + "\"chargeWay\":\"e\","
                + "\"status\":\"1\"}}");

        ChargingSchedule schedule = ChargingSchedule.parse(home);

        assertEquals(true, schedule.enabled());
        assertEquals("22:30", schedule.startHhMm());
        assertEquals("06:15", schedule.endHhMm());
        assertEquals("e", schedule.chargeWay());
        assertFalse(schedule.isUntilFull());
        assertEquals(ChargingSchedule.Repeat.DAILY, schedule.repeat());
    }

    @Test
    public void parseUnderstandsTheFullSentinel() throws Exception {
        JSONObject home = new JSONObject("{"
                + "\"smartChargeDto\":{"
                + "\"startChargeTime\":\"23:00\","
                + "\"endChargeTime\":\"full\","
                + "\"chargeWay\":\"s\","
                + "\"status\":\"0\"}}");

        ChargingSchedule schedule = ChargingSchedule.parse(home);

        assertTrue(schedule.isUntilFull());
        assertFalse(schedule.enabled());
        assertEquals(ChargingSchedule.Repeat.ONCE, schedule.repeat());
    }

    @Test
    public void parseReturnsNullWhenTheBlockIsAbsent() throws Exception {
        assertNull(ChargingSchedule.parse(new JSONObject("{}")));
        assertNull(ChargingSchedule.parse(null));
    }

    @Test
    public void wireMapsEnabledStatusAndZeroPaddedTimes() throws Exception {
        ChargingSchedule enabled = new ChargingSchedule(true, "07:05", "09:10",
                ChargingSchedule.chargeWayFor(ChargingSchedule.Repeat.ONCE));
        JSONObject wire = enabled.toWire();

        assertEquals("07:05", wire.getString("startChargeTime"));
        assertEquals("09:10", wire.getString("endChargeTime"));
        assertEquals("1", wire.getString("status"));
        assertEquals("s", wire.getString("chargeWay"));
        assertEquals("", wire.getString("timeZone"));

        JSONObject disabled = enabled.withEnabled(false).toWire();
        assertEquals("0", disabled.getString("status"));
        assertEquals("07:05", disabled.getString("startChargeTime"));
        assertEquals("09:10", disabled.getString("endChargeTime"));
    }

    @Test
    public void repeatMapsToTheWireChargeWay() {
        assertEquals("s", ChargingSchedule.chargeWayFor(ChargingSchedule.Repeat.ONCE));
        assertEquals("e", ChargingSchedule.chargeWayFor(ChargingSchedule.Repeat.DAILY));
        assertEquals("0,1,2,3,4",
                ChargingSchedule.chargeWayFor(ChargingSchedule.Repeat.WEEKDAYS));
        assertEquals(ChargingSchedule.Repeat.ONCE,
                ChargingSchedule.repeatFor("s"));
        assertEquals(ChargingSchedule.Repeat.DAILY,
                ChargingSchedule.repeatFor("e"));
        assertEquals(ChargingSchedule.Repeat.WEEKDAYS,
                ChargingSchedule.repeatFor("0,1,2,3,4"));
        assertEquals(ChargingSchedule.Repeat.CUSTOM,
                ChargingSchedule.repeatFor("0,2,4"));
        assertTrue(ChargingSchedule.isValidWeekdayWay("0,2,4"));
        assertFalse(ChargingSchedule.isValidWeekdayWay("s"));
    }

    @Test
    public void customDaysMapToWireIndicesWithMondayZeroAndAscendingOrder() {
        assertEquals("0,2,4", ChargingSchedule.weekdayWay(Arrays.asList(0, 2, 4)));
        assertEquals("0,2,4", ChargingSchedule.weekdayWay(Arrays.asList(4, 0, 2)));
        assertEquals("3", ChargingSchedule.weekdayWay(Arrays.asList(3)));
        assertEquals(Arrays.asList(0, 2, 4),
                ChargingSchedule.weekdaysFor("4,0,2"));
        assertTrue(ChargingSchedule.weekdaysFor("").isEmpty());
        assertTrue(ChargingSchedule.weekdaysFor("e").isEmpty());
    }

    @Test
    public void overnightWindowsAreDetected() {
        assertTrue(ChargingSchedule.wrapsPastMidnight("22:00", "06:00"));
        assertTrue(ChargingSchedule.wrapsPastMidnight("23:30", "00:15"));
        assertFalse(ChargingSchedule.wrapsPastMidnight("08:00", "17:00"));
        assertFalse(ChargingSchedule.wrapsPastMidnight("22:00", ChargingSchedule.END_FULL));
        assertEquals(5 * 60 + 30, ChargingSchedule.minutesOfDay("05:30", 0));
    }

    @Test
    public void timeValidationRejectsMalformedAndOutOfRangeValues() {
        assertTrue(ChargingSchedule.isValidTime("00:00"));
        assertTrue(ChargingSchedule.isValidTime("23:59"));
        assertTrue(ChargingSchedule.isValidTime("07:05"));
        assertFalse(ChargingSchedule.isValidTime("7:5"));
        assertFalse(ChargingSchedule.isValidTime("7:05"));
        assertFalse(ChargingSchedule.isValidTime("24:00"));
        assertFalse(ChargingSchedule.isValidTime("12:60"));
        assertFalse(ChargingSchedule.isValidTime(null));
        assertEquals("07:05", ChargingSchedule.formatTime(7, 5));
    }
}
