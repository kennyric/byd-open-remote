package com.bydwatch.companion.ui;

import org.junit.Test;

import java.util.Calendar;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TimelineRangeHelperTest {

    @Test
    public void todayStartsAtLocalMidnight() {
        TimeZone zone = TimeZone.getTimeZone("GMT+07:00");
        Calendar now = Calendar.getInstance(zone);
        now.set(2026, Calendar.MARCH, 15, 15, 30, 0);
        now.set(Calendar.MILLISECOND, 0);
        long nowSec = now.getTimeInMillis() / 1000L;

        long[] range = TimelineRangeHelper.presetRangeSeconds(
                TimelineRangeHelper.PRESET_TODAY, nowSec, zone);

        Calendar midnight = Calendar.getInstance(zone);
        midnight.set(2026, Calendar.MARCH, 15, 0, 0, 0);
        midnight.set(Calendar.MILLISECOND, 0);

        assertEquals(midnight.getTimeInMillis() / 1000L, range[0]);
        assertEquals(nowSec, range[1]);
    }

    @Test
    public void rollingPresetsSubtractTheirWindowFromNow() {
        TimeZone zone = TimeZone.getTimeZone("GMT+07:00");
        long nowSec = 1_800_000_000L;

        long[] day = TimelineRangeHelper.presetRangeSeconds(
                TimelineRangeHelper.PRESET_LAST_24H, nowSec, zone);
        assertEquals(nowSec - 24L * 3600L, day[0]);
        assertEquals(nowSec, day[1]);

        long[] week = TimelineRangeHelper.presetRangeSeconds(
                TimelineRangeHelper.PRESET_LAST_7_DAYS, nowSec, zone);
        assertEquals(nowSec - 7L * 24L * 3600L, week[0]);
        assertEquals(nowSec, week[1]);

        long[] month = TimelineRangeHelper.presetRangeSeconds(
                TimelineRangeHelper.PRESET_LAST_30_DAYS, nowSec, zone);
        assertEquals(nowSec - 30L * 24L * 3600L, month[0]);
        assertEquals(nowSec, month[1]);
    }

    @Test
    public void unknownPresetFallsBackToSevenDays() {
        TimeZone zone = TimeZone.getTimeZone("GMT+07:00");
        long nowSec = 1_800_000_000L;

        long[] range = TimelineRangeHelper.presetRangeSeconds(99, nowSec, zone);

        assertEquals(nowSec - 7L * 24L * 3600L, range[0]);
        assertEquals(nowSec, range[1]);
    }

    @Test
    public void aRangeNeedsAStartBeforeItsEnd() {
        assertTrue(TimelineRangeHelper.isValidRange(1000L, 2000L));
        assertFalse(TimelineRangeHelper.isValidRange(2000L, 2000L));
        assertFalse(TimelineRangeHelper.isValidRange(2000L, 1000L));
        assertFalse(TimelineRangeHelper.isValidRange(0L, 1000L));
    }
}
