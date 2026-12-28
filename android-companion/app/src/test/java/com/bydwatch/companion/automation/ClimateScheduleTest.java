package com.bydwatch.companion.automation;

import org.junit.Test;

import java.util.Arrays;
import java.util.Calendar;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ClimateScheduleTest {

    @Test
    public void nextTriggerSkipsWeekendForWeekdaysSchedule() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        Calendar friEvening = Calendar.getInstance(utc);
        friEvening.set(2026, Calendar.DECEMBER, 25, 18, 0, 0);
        friEvening.set(Calendar.MILLISECOND, 0);

        ClimateSchedule sched = new ClimateSchedule(
                "s1", "VIN123", "Morning Cool", 7, 30,
                ClimateSchedule.MASK_WEEKDAYS, 22, 15, 30, false, true, true);

        long nextMs = sched.nextTriggerMs(friEvening.getTimeInMillis(), utc);
        Calendar next = Calendar.getInstance(utc);
        next.setTimeInMillis(nextMs);

        assertEquals(Calendar.MONDAY, next.get(Calendar.DAY_OF_WEEK));
        assertEquals(7, next.get(Calendar.HOUR_OF_DAY));
        assertEquals(30, next.get(Calendar.MINUTE));
        assertEquals("Mon–Fri", sched.daysSummary());
    }

    @Test
    public void jsonRoundTripPreservesFields() throws Exception {
        ClimateSchedule original = new ClimateSchedule(
                "id-1", "vinabc", "Workday", 6, 45,
                ClimateSchedule.MASK_MON | ClimateSchedule.MASK_WED,
                21, 15, 35, true, false, true);
        ClimateSchedule parsed = ClimateSchedule.fromJson(original.toJson());
        assertNotNull(parsed);
        assertEquals("id-1", parsed.id);
        assertEquals("VINABC", parsed.vin);
        assertEquals("Workday", parsed.name);
        assertEquals(6, parsed.hour);
        assertEquals(45, parsed.minute);
        assertEquals(21, parsed.tempC);
        assertEquals(35, parsed.minSocPercent);
        assertTrue(parsed.pluggedInOnly);
        assertEquals("Mon, Wed", parsed.daysSummary());
    }

    @Test
    public void schedulerPicksEarliestEnabledSchedule() {
        TimeZone utc = TimeZone.getTimeZone("UTC");
        Calendar now = Calendar.getInstance(utc);
        now.set(2026, Calendar.DECEMBER, 28, 6, 0, 0);
        now.set(Calendar.MILLISECOND, 0);

        ClimateSchedule disabledEarly = new ClimateSchedule(
                "a", "VIN1", "Disabled", 6, 15, ClimateSchedule.MASK_ALL_DAYS, 22, 15, 30, false, true, false);
        ClimateSchedule later = new ClimateSchedule(
                "b", "VIN1", "Later", 8, 0, ClimateSchedule.MASK_ALL_DAYS, 22, 15, 30, false, true, true);
        ClimateSchedule sooner = new ClimateSchedule(
                "c", "VIN2", "Sooner", 7, 0, ClimateSchedule.MASK_ALL_DAYS, 21, 15, 30, false, true, true);

        AutomationScheduler.NextRun next = AutomationScheduler.findNextRun(
                Arrays.asList(disabledEarly, later, sooner), now.getTimeInMillis(), utc);
        assertNotNull(next);
        assertEquals("c", next.schedule.id);
    }

    @Test
    public void manualAcScheduleRoundTripAndWithEnabledPreserveFields() throws Exception {
        ClimateSchedule original = new ClimateSchedule(
                "m-1", "VIN1", "Atto 1 Cool", 8, 15,
                ClimateSchedule.MASK_WEEKDAYS, 22, 15, 30, false, true, true,
                true, 2, 6, 2);
        ClimateSchedule parsed = ClimateSchedule.fromJson(original.toJson());
        assertNotNull(parsed);
        assertTrue(parsed.manualAc);
        assertEquals(2, parsed.tempGear);
        assertEquals(6, parsed.fanLevel);
        assertEquals(2, parsed.windMode);

        ClimateSchedule disabled = parsed.withEnabled(false);
        assertTrue(disabled.manualAc);
        assertEquals(2, disabled.tempGear);
        assertEquals(6, disabled.fanLevel);
        assertEquals(2, disabled.windMode);
        assertEquals(false, disabled.enabled);
    }
}
