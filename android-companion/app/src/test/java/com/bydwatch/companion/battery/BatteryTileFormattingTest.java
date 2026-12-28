package com.bydwatch.companion.battery;

import android.content.Context;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import static org.junit.Assert.assertEquals;

/** Formatting checks for the four measured-fact battery tiles. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BatteryTileFormattingTest {

    private Locale previousLocale;
    private TimeZone previousZone;

    @Before
    public void setUp() {
        previousLocale = Locale.getDefault();
        previousZone = TimeZone.getDefault();
        Locale.setDefault(Locale.US);
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    }

    @After
    public void tearDown() {
        Locale.setDefault(previousLocale);
        TimeZone.setDefault(previousZone);
    }

    private static Context context() {
        return RuntimeEnvironment.getApplication();
    }

    private static BatteryStats.ChargeSession charge(long startTs, long endTs, int startSoc,
                                                     int endSoc, double kwh, double costRp,
                                                     boolean dc, boolean estimated) {
        return new BatteryStats.ChargeSession(startTs, endTs, startSoc, endSoc, kwh,
                (endTs - startTs) / 60.0, 7.321, 7.0, costRp, dc,
                !estimated, estimated, null);
    }

    private static BatteryStats.Summary summary(List<BatteryStats.ChargeSession> sessions,
                                                 double totalKwh, Long lastFullTs) {
        return new BatteryStats.Summary(sessions,
                Collections.<BatteryStats.DischargeSession>emptyList(),
                null, null, null, null, totalKwh, lastFullTs);
    }

    private static long ts(int year, int month, int day, int hour, int minute) {
        Calendar calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        calendar.clear();
        calendar.set(year, month - 1, day, hour, minute, 0);
        return calendar.getTimeInMillis() / 1000L;
    }

    @Test
    public void energyTileFormatsTotalCountAndCostAndOmitsZeroCost() {
        BatteryStats.ChargeSession one = charge(0L, 3600L, 47, 98, 15.3,
                31449.0, false, false);
        BatteryStats.Summary oneSummary = summary(
                Collections.singletonList(one), 15.3, null);

        assertEquals("15.3", BatteryActivity.formatEnergyValue(oneSummary.totalKwh));
        assertEquals("kWh · 1 charge · Rp 31.449",
                BatteryActivity.formatEnergyCaption(context(), oneSummary));

        BatteryStats.ChargeSession zeroOne = charge(0L, 3600L, 47, 98, 15.3,
                0.0, false, false);
        BatteryStats.ChargeSession zeroTwo = charge(4000L, 7600L, 40, 60, 6.0,
                0.0, false, false);
        BatteryStats.Summary twoSummary = summary(
                Arrays.asList(zeroOne, zeroTwo), 21.3, null);
        assertEquals("kWh · 2 charges",
                BatteryActivity.formatEnergyCaption(context(), twoSummary));

        BatteryStats.Summary empty = summary(Collections.emptyList(), 0.0, null);
        assertEquals("no charges in this range",
                BatteryActivity.formatEnergyCaption(context(), empty));
    }

    @Test
    public void lastChargeTileUsesNewestSessionTypeDurationAndSocSwing() {
        // Newest first: AC 8h 22m, 47% -> 98%, +15.3 kWh.
        BatteryStats.ChargeSession newest = charge(0L, 502L * 60L, 47, 98, 15.3,
                31449.0, false, false);
        BatteryStats.ChargeSession older = charge(25200L, 32400L, 20, 50, 18.0,
                36000.0, true, false);
        BatteryStats.Summary acSummary = summary(
                Arrays.asList(newest, older), 33.3, null);

        assertEquals("8h 22m", BatteryActivity.formatLastChargeValue(context(), acSummary));
        assertEquals("AC · 47% → 98% · +15.3 kWh",
                BatteryActivity.formatLastChargeCaption(context(), acSummary));

        BatteryStats.ChargeSession dcNewest = charge(0L, 75L * 60L, 40, 70, 18.0,
                36000.0, true, false);
        BatteryStats.Summary dcSummary = summary(
                Collections.singletonList(dcNewest), 18.0, null);
        assertEquals("1h 15m", BatteryActivity.formatLastChargeValue(context(), dcSummary));
        assertEquals("DC fast · 40% → 70% · +18.0 kWh",
                BatteryActivity.formatLastChargeCaption(context(), dcSummary));

        BatteryStats.Summary empty = summary(Collections.emptyList(), 0.0, null);
        assertEquals("—", BatteryActivity.formatLastChargeValue(context(), empty));
        assertEquals("no charges in this range",
                BatteryActivity.formatLastChargeCaption(context(), empty));
    }

    @Test
    public void lastChargeTileFormatsInferredEstimatedAndInferredDcSessions() {
        BatteryStats.ChargeSession inferredUnknown = new BatteryStats.ChargeSession(
                0L, 257L * 60L, 39, 95, 16.84, 257.0, 3.93, 0.0, 34522.0,
                false, false, true, null, true);
        BatteryStats.Summary unknownSummary = summary(
                Collections.singletonList(inferredUnknown), 16.84, null);

        assertEquals("~4h 17m", BatteryActivity.formatLastChargeValue(context(), unknownSummary));
        assertEquals("Est. · 39% → 95% · +16.8 kWh",
                BatteryActivity.formatLastChargeCaption(context(), unknownSummary));

        BatteryStats.ChargeSession inferredDc = new BatteryStats.ChargeSession(
                0L, 35L * 60L, 39, 95, 16.84, 35.0, 28.87, 0.0, 50520.0,
                true, false, true, null, true);
        BatteryStats.Summary dcSummary = summary(
                Collections.singletonList(inferredDc), 16.84, null);

        assertEquals("~35 min", BatteryActivity.formatLastChargeValue(context(), dcSummary));
        assertEquals("DC fast · 39% → 95% · +16.8 kWh",
                BatteryActivity.formatLastChargeCaption(context(), dcSummary));
    }

    @Test
    public void lastFullTileFormatsDateAndTimeOrNone() {
        long fullTs = ts(2026, 12, 15, 6, 53);
        Context context = context();

        assertEquals("15 Dec", BatteryActivity.formatLastFullValue(context, fullTs));
        assertEquals("06:53", BatteryActivity.formatLastFullCaption(context, fullTs));
        assertEquals("—", BatteryActivity.formatLastFullValue(context, null));
        assertEquals("none in this range",
                BatteryActivity.formatLastFullCaption(context, null));
    }
}
