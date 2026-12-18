package com.bydwatch.companion.battery;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Pure JVM checks for the merged battery activity list and day/time formatting. */
public class BatteryHistoryListTest {

    private static final Locale LOCALE = Locale.US;
    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");

    private Locale previousLocale;
    private TimeZone previousZone;

    @Before
    public void setUp() {
        previousLocale = Locale.getDefault();
        previousZone = TimeZone.getDefault();
        Locale.setDefault(LOCALE);
        TimeZone.setDefault(UTC);
    }

    @After
    public void tearDown() {
        Locale.setDefault(previousLocale);
        TimeZone.setDefault(previousZone);
    }

    private static long ts(int year, int month, int day, int hour, int minute) {
        Calendar calendar = Calendar.getInstance(UTC, LOCALE);
        calendar.clear();
        calendar.set(year, month - 1, day, hour, minute, 0);
        return calendar.getTimeInMillis() / 1000L;
    }

    private static BatteryStats.ChargeSession charge(long startTs, long endTs, int startSoc,
                                                     int endSoc, double kwh, double costRp) {
        return new BatteryStats.ChargeSession(startTs, endTs, startSoc, endSoc, kwh,
                (endTs - startTs) / 60.0, 7.0, 7.0, costRp, false, true, false, null);
    }

    private static BatteryStats.DischargeSession discharge(long startTs, long endTs,
                                                           int startSoc, int endSoc) {
        return new BatteryStats.DischargeSession(startTs, endTs, startSoc, endSoc,
                startSoc - endSoc, (endTs - startTs) / 60.0,
                (startSoc - endSoc) / 100.0 * 60.0);
    }

    @Test
    public void mergeOrdersChargesAndDischargesNewestFirstByEndTs() {
        long day15Morning = ts(2026, 12, 15, 10, 0);
        long day15Evening = ts(2026, 12, 15, 20, 0);
        long day16Morning = ts(2026, 12, 16, 8, 0);
        long day16Noon = ts(2026, 12, 16, 12, 0);

        List<BatteryStats.ChargeSession> charges = Arrays.asList(
                charge(day15Morning - 3600L, day15Morning, 40, 50, 6.0, 12000),
                charge(day16Morning - 3600L, day16Morning, 60, 80, 12.0, 24000));
        List<BatteryStats.DischargeSession> discharges = Arrays.asList(
                discharge(day15Evening - 3600L, day15Evening, 78, 70),
                discharge(day16Noon - 3600L, day16Noon, 80, 60));

        List<BatteryHistoryList.Row> rows = BatteryHistoryList.merge(charges, discharges);

        assertEquals(4, rows.size());
        assertEquals(day16Noon, rows.get(0).endTs());
        assertFalse(rows.get(0).isCharge());
        assertEquals(day16Morning, rows.get(1).endTs());
        assertTrue(rows.get(1).isCharge());
        assertEquals(day15Evening, rows.get(2).endTs());
        assertFalse(rows.get(2).isCharge());
        assertEquals(day15Morning, rows.get(3).endTs());
        assertTrue(rows.get(3).isCharge());
    }

    @Test
    public void groupsRowsUnderDayHeadersUsingEndTsDay() {
        long now = ts(2026, 12, 16, 13, 0);
        // Starts on the previous day but ends today: header must follow endTs.
        long crossDayStart = ts(2026, 12, 15, 22, 31);
        long todayEnd = ts(2026, 12, 16, 6, 53);
        long todayEarlierEnd = ts(2026, 12, 16, 2, 0);
        long yesterdayEnd = ts(2026, 12, 15, 20, 0);
        long yesterdayEarlierEnd = ts(2026, 12, 15, 10, 0);
        long twoDaysAgoEnd = ts(2026, 12, 14, 9, 0);

        List<BatteryHistoryList.Row> rows = BatteryHistoryList.merge(
                Arrays.asList(
                        charge(yesterdayEarlierEnd - 3600L, yesterdayEarlierEnd, 30, 40, 6.0, 0),
                        charge(todayEarlierEnd - 3600L, todayEarlierEnd, 40, 50, 6.0, 0)),
                Arrays.asList(
                        discharge(crossDayStart, todayEnd, 80, 70),
                        discharge(yesterdayEnd - 3600L, yesterdayEnd, 80, 75),
                        discharge(twoDaysAgoEnd - 3600L, twoDaysAgoEnd, 70, 60)));

        List<BatteryHistoryList.DaySection> sections = BatteryHistoryList.groupByDay(
                rows, now * 1000L, LOCALE, "Today · %1$s", "Yesterday · %1$s");

        assertEquals(3, sections.size());
        assertEquals("Today · Wed", sections.get(0).label);
        assertEquals(2, sections.get(0).rows.size());
        assertEquals(todayEnd, sections.get(0).rows.get(0).endTs());
        assertEquals("Yesterday · Tue", sections.get(1).label);
        assertEquals(2, sections.get(1).rows.size());
        assertEquals("Mon 14 Dec", sections.get(2).label);
        assertEquals(1, sections.get(2).rows.size());
    }

    @Test
    public void timeRangeUsesWeekdaysOnlyWhenCrossingDays() {
        long start = ts(2026, 12, 15, 6, 53);
        long sameDayEnd = ts(2026, 12, 15, 17, 42);
        long overnightStart = ts(2026, 12, 15, 22, 31);
        long overnightEnd = ts(2026, 12, 16, 6, 53);

        String same = BatteryHistoryList.formatTimeRange(
                start, sameDayEnd, false, LOCALE,
                "%1$s → %2$s", "%1$s → ~%2$s",
                "%1$s %2$s → %3$s %4$s", "%1$s %2$s → ~%3$s %4$s");
        assertEquals("06:53 → 17:42", same);

        String sameEstimated = BatteryHistoryList.formatTimeRange(
                start, sameDayEnd, true, LOCALE,
                "%1$s → %2$s", "%1$s → ~%2$s",
                "%1$s %2$s → %3$s %4$s", "%1$s %2$s → ~%3$s %4$s");
        assertEquals("06:53 → ~17:42", sameEstimated);

        String cross = BatteryHistoryList.formatTimeRange(
                overnightStart, overnightEnd, false, LOCALE,
                "%1$s → %2$s", "%1$s → ~%2$s",
                "%1$s %2$s → %3$s %4$s", "%1$s %2$s → ~%3$s %4$s");
        assertEquals("Tue 22:31 → Wed 06:53", cross);

        String crossEstimated = BatteryHistoryList.formatTimeRange(
                overnightStart, overnightEnd, true, LOCALE,
                "%1$s → %2$s", "%1$s → ~%2$s",
                "%1$s %2$s → %3$s %4$s", "%1$s %2$s → ~%3$s %4$s");
        assertEquals("Tue 22:31 → ~Wed 06:53", crossEstimated);
    }
}
