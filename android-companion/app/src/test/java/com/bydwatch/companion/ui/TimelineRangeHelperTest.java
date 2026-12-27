package com.bydwatch.companion.ui;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Calendar;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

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
        assertEquals(2, month.length);
        assertEquals(nowSec - 30L * 24L * 3600L, month[0]);
        assertEquals(nowSec, month[1]);
    }

    @Test
    public void threeHourPresetSubtractsThreeHoursFromNow() {
        TimeZone zone = TimeZone.getTimeZone("GMT+07:00");
        long nowSec = 1_800_000_000L;

        int preset = reflectPresetConstant("PRESET_LAST_3H");
        long[] range = TimelineRangeHelper.presetRangeSeconds(preset, nowSec, zone);

        assertEquals(2, range.length);
        assertEquals(nowSec - 3L * 3600L, range[0]);
        assertEquals(nowSec, range[1]);
    }

    @Test
    public void twelveHourPresetSubtractsTwelveHoursFromNow() {
        TimeZone zone = TimeZone.getTimeZone("GMT+07:00");
        long nowSec = 1_800_000_000L;

        int preset = reflectPresetConstant("PRESET_LAST_12H");
        long[] range = TimelineRangeHelper.presetRangeSeconds(preset, nowSec, zone);

        assertEquals(2, range.length);
        assertEquals(nowSec - 12L * 3600L, range[0]);
        assertEquals(nowSec, range[1]);
    }

    @Test
    public void threeDayPresetSubtractsThreeDaysFromNow() {
        TimeZone zone = TimeZone.getTimeZone("GMT+07:00");
        long nowSec = 1_800_000_000L;

        int preset = reflectPresetConstant("PRESET_LAST_3_DAYS");
        long[] range = TimelineRangeHelper.presetRangeSeconds(preset, nowSec, zone);

        assertEquals(2, range.length);
        assertEquals(nowSec - 3L * 24L * 3600L, range[0]);
        assertEquals(nowSec, range[1]);
    }

    @Test
    public void defaultPresetIsThreeHours() {
        TimeZone zone = TimeZone.getTimeZone("GMT+07:00");
        long nowSec = 1_800_000_000L;

        int threeHourPreset = reflectPresetConstant("PRESET_LAST_3H");
        int defaultPreset = reflectPresetConstant("DEFAULT_PRESET");
        assertEquals("DEFAULT_PRESET must equal PRESET_LAST_3H",
                threeHourPreset, defaultPreset);

        long[] range = TimelineRangeHelper.presetRangeSeconds(defaultPreset, nowSec, zone);
        assertEquals(2, range.length);
        assertEquals(nowSec - 3L * 3600L, range[0]);
        assertEquals(nowSec, range[1]);
    }

    @Test
    public void timelapseLookbackSecondsIsThreeHours() {
        long lookbackSeconds = reflectLongConstant(TimelapseActivity.class, "LOOKBACK_SECONDS");
        assertEquals("TimelapseActivity.LOOKBACK_SECONDS must be 3h (10800s)",
                3L * 3600L, lookbackSeconds);
    }

    private static int reflectPresetConstant(String name) {
        try {
            Field field = TimelineRangeHelper.class.getDeclaredField(name);
            assertTrue("TimelineRangeHelper." + name + " must be static",
                    Modifier.isStatic(field.getModifiers()));
            assertEquals("TimelineRangeHelper." + name + " must be an int constant",
                    int.class, field.getType());
            field.setAccessible(true);
            return field.getInt(null);
        } catch (NoSuchFieldException e) {
            fail("Missing TimelineRangeHelper." + name);
            return -1;
        } catch (IllegalAccessException | IllegalArgumentException e) {
            fail("Cannot read TimelineRangeHelper." + name + ": " + e.getMessage());
            return -1;
        }
    }

    private static long reflectLongConstant(Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            assertTrue(type.getSimpleName() + "." + name + " must be static",
                    Modifier.isStatic(field.getModifiers()));
            assertEquals(type.getSimpleName() + "." + name + " must be a long constant",
                    long.class, field.getType());
            field.setAccessible(true);
            return field.getLong(null);
        } catch (NoSuchFieldException e) {
            fail("Missing " + type.getSimpleName() + "." + name);
            return -1L;
        } catch (IllegalAccessException | IllegalArgumentException e) {
            fail("Cannot read " + type.getSimpleName() + "." + name + ": " + e.getMessage());
            return -1L;
        }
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
