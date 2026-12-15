package com.bydwatch.companion.battery;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Downsampling and the range summary are pure, so they run on a plain JVM. */
public class BatteryHistoryTest {

    private static List<BatterySample> series(int count) {
        List<BatterySample> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(new BatterySample(i * 600L, 80 - (i % 20), 80, 1000 + i, 0, "test"));
        }
        return out;
    }

    @Test
    public void downsamplingKeepsAtMostFiveHundredPoints() {
        List<BatterySample> out = BatteryHistory.downsample(series(1000), 500);

        assertEquals(500, out.size());
    }

    @Test
    public void downsamplingKeepsTheLastPointOfEachBucket() {
        List<BatterySample> samples = series(1000);

        List<BatterySample> out = BatteryHistory.downsample(samples, 500);

        // Bucket size 2, so the second sample of each pair survives.
        assertEquals(samples.get(1).tsSec, out.get(0).tsSec);
        assertEquals(samples.get(3).tsSec, out.get(1).tsSec);
        assertEquals("the newest sample must survive", samples.get(999).tsSec,
                out.get(out.size() - 1).tsSec);
    }

    @Test
    public void downsamplingKeepsTheFinalPointEvenWhenItStartsANewBucket() {
        List<BatterySample> samples = series(1001);

        List<BatterySample> out = BatteryHistory.downsample(samples, 500);

        assertTrue(out.size() <= 500);
        assertEquals(samples.get(1000).tsSec, out.get(out.size() - 1).tsSec);
    }

    @Test
    public void smallSeriesIsReturnedUnchanged() {
        List<BatterySample> samples = series(20);

        assertEquals(20, BatteryHistory.downsample(samples, 500).size());
    }

    @Test
    public void theSummaryReportsCurrentMinMaxAndChangePerDay() {
        List<BatterySample> samples = new ArrayList<>();
        samples.add(new BatterySample(0L, 50, 50, null, 0, "a"));
        samples.add(new BatterySample(86_400L, 60, 60, null, 0, "a"));
        samples.add(new BatterySample(172_800L, 70, 70, null, 0, "a"));

        BatteryHistory.Summary summary = BatteryHistory.summarize(samples);

        assertEquals(Integer.valueOf(70), summary.current);
        assertEquals(Integer.valueOf(50), summary.min);
        assertEquals(Integer.valueOf(70), summary.max);
        assertEquals(10.0, summary.changePerDay, 1e-9);
    }

    @Test
    public void nullSocSamplesAreSkippedByTheSummary() {
        List<BatterySample> samples = new ArrayList<>();
        samples.add(new BatterySample(0L, null, null, null, 0, "a"));
        samples.add(new BatterySample(86_400L, 40, 40, null, 0, "a"));
        samples.add(new BatterySample(172_800L, null, null, null, 0, "a"));

        BatteryHistory.Summary summary = BatteryHistory.summarize(samples);

        assertEquals(Integer.valueOf(40), summary.current);
        assertEquals(Integer.valueOf(40), summary.min);
        assertEquals(Integer.valueOf(40), summary.max);
        assertEquals(0.0, summary.changePerDay, 1e-9);
    }

    @Test
    public void anEmptySeriesHasNoSummaryValues() {
        BatteryHistory.Summary summary = BatteryHistory.summarize(new ArrayList<>());

        assertNull(summary.current);
        assertNull(summary.min);
        assertNull(summary.max);
        assertEquals(0.0, summary.changePerDay, 1e-9);
    }
}
