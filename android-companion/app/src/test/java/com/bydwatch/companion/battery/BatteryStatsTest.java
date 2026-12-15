package com.bydwatch.companion.battery;

import com.bydwatch.companion.model.VehicleStatus;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Battery statistics engine, pure JVM. */
public class BatteryStatsTest {

    private static BatteryPoint point(long ts, Integer soc, Integer charging, Double kw,
                                      Integer odo) {
        return new BatteryPoint(ts, soc, charging, kw, null, odo, null);
    }

    private static BatteryPoint charge(long ts, Integer soc, Double kw) {
        return point(ts, soc, VehicleStatus.CHARGING_ACTIVE, kw, null);
    }

    private static BatteryPoint drive(long ts, Integer soc, Integer odo) {
        return point(ts, soc, VehicleStatus.CHARGING_NONE, null, odo);
    }

    @Test
    public void sessionsSplitAtAGapOverThirtyMinutesAndKeepExactlyThirtyInOne() {
        List<BatteryPoint> points = Arrays.asList(
                charge(0L, 20, 7.0),
                charge(30L * 60L, 30, 7.0),
                // Exactly 30 min from the previous sample: still the same session.
                charge(60L * 60L, 40, 7.0),
                // 30 min + 1 s later: a new session starts.
                charge(90L * 60L + 1L, 50, 7.0),
                charge(120L * 60L + 1L, 60, 7.0));

        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(points, 60f, 2f, 5f);

        assertEquals(2, sessions.size());
        assertEquals(0L, sessions.get(0).startTs);
        assertEquals(60L * 60L, sessions.get(0).endTs);
        assertEquals(90L * 60L + 1L, sessions.get(1).startTs);
        assertEquals(120L * 60L + 1L, sessions.get(1).endTs);
    }

    @Test
    public void aNonChargingSampleEndsTheSession() {
        List<BatteryPoint> points = Arrays.asList(
                charge(0L, 20, 7.0),
                charge(600L, 30, 7.0),
                drive(1200L, 31, 1000),
                charge(1800L, 32, 7.0),
                charge(2400L, 40, 7.0));

        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(points, 60f, 2f, 5f);

        assertEquals(2, sessions.size());
        assertEquals(600L, sessions.get(0).endTs);
        assertEquals(1800L, sessions.get(1).startTs);
    }

    @Test
    public void acVersusDcTariffIsChosenFromPeakPower() {
        List<BatteryPoint> acPoints = Arrays.asList(
                charge(0L, 20, 7.0),
                charge(1800L, 30, 10.0));
        List<BatteryPoint> dcPoints = Arrays.asList(
                charge(0L, 20, 50.0),
                charge(1800L, 40, 60.0));

        BatteryStats.ChargeSession ac =
                BatteryStats.sessions(acPoints, 60f, 2f, 5f).get(0);
        BatteryStats.ChargeSession dc =
                BatteryStats.sessions(dcPoints, 60f, 2f, 5f).get(0);

        assertFalse(ac.dc);
        assertTrue(dc.dc);
        assertEquals(10.0, ac.peakKw, 1e-9);
        assertEquals(60.0, dc.peakKw, 1e-9);
        // Trapezoid: (7+10)/2 kW * 0.5 h = 4.25 kWh; (50+60)/2 * 0.5 h = 27.5 kWh.
        assertEquals(4.25 * 2.0, ac.costRp, 1e-9);
        assertEquals(27.5 * 5.0, dc.costRp, 1e-9);
    }

    @Test
    public void powerIntegrationBeatsSocDelta() {
        // 10 kW for 30 min = 5 kWh. SOC delta 20 -> 40 on a 60 kWh pack would say 12 kWh.
        List<BatteryPoint> points = Arrays.asList(
                charge(0L, 20, 10.0),
                charge(1800L, 40, 10.0));

        BatteryStats.ChargeSession session =
                BatteryStats.sessions(points, 60f, 2f, 5f).get(0);

        assertTrue(session.hasPower);
        assertEquals(5.0, session.kwh, 1e-9);
        assertEquals(30.0, session.durationMin, 1e-9);
        assertEquals(10.0, session.avgKw, 1e-9);
        assertEquals(5.0 * 2.0, session.costRp, 1e-9);
    }

    @Test
    public void withoutPowerTheSocDeltaTimesRatedCapacityIsUsed() {
        List<BatteryPoint> points = Arrays.asList(
                charge(0L, 20, null),
                charge(1800L, 40, null));

        BatteryStats.ChargeSession session =
                BatteryStats.sessions(points, 60f, 2f, 5f).get(0);

        assertFalse(session.hasPower);
        assertEquals(12.0, session.kwh, 1e-9);
        assertEquals(0.0, session.peakKw, 1e-9);
        assertFalse(session.dc);
        assertEquals(12.0 * 2.0, session.costRp, 1e-9);
    }

    @Test
    public void consumptionIgnoresChargingSamples() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80, 1000),
                // Charging in the middle must not contribute its SOC gain or be paired.
                charge(500L, 75, 7.0),
                drive(1000L, 70, 1050));

        Double consumption = BatteryStats.consumptionKwhPer100Km(points, 60f);

        assertNotNull(consumption);
        // -(-10)/100 * 60 kWh over 50 km = 12 kWh/100km.
        assertEquals(12.0, consumption, 1e-9);
    }

    @Test
    public void consumptionIgnoresZeroSocSamples() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80, 1000),
                drive(1000L, 70, 1050),
                drive(2000L, 0, 1100));

        Double consumption = BatteryStats.consumptionKwhPer100Km(points, 60f);

        assertNotNull(consumption);
        // 80 -> 70 over 50 km = 6 kWh -> 12 kWh/100km; the 0 SOC sample is ignored.
        assertEquals(12.0, consumption, 1e-9);
    }

    @Test
    public void consumptionIgnoresSocOverHundredSamples() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80, 1000),
                drive(1000L, 70, 1050),
                drive(2000L, 101, 1100));

        Double consumption = BatteryStats.consumptionKwhPer100Km(points, 60f);

        assertNotNull(consumption);
        assertEquals(12.0, consumption, 1e-9);
    }

    @Test
    public void consumptionNeedsAtLeastFiveKm() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80, 1000),
                drive(1000L, 78, 1004));

        assertNull(BatteryStats.consumptionKwhPer100Km(points, 60f));
    }

    @Test
    public void consumptionSkipsPairsWithUnknownFieldsOrTooSmallOdoDelta() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80, 1000),
                drive(500L, 75, 1040),
                drive(1000L, 70, 1040), // no odometer movement
                drive(1500L, 60, 1090),
                point(2000L, null, VehicleStatus.CHARGING_NONE, null, 1100));

        Double consumption = BatteryStats.consumptionKwhPer100Km(points, 60f);
        // Pairs: 40 km at -5 SOC = 3 kWh; zero-odo pair skipped; 50 km at -10 SOC = 6 kWh;
        // last pair has null SOC. Total 9 kWh over 90 km = 10 kWh/100km.
        assertEquals(10.0, consumption, 1e-9);
    }

    @Test
    public void healthRequiresPowerAndSocDeltaOfAtLeastThirty() {
        List<BatteryPoint> smallDelta = Arrays.asList(
                charge(0L, 40, 10.0),
                charge(1800L, 50, 10.0));
        BatteryStats.ChargeSession noImplied =
                BatteryStats.sessions(smallDelta, 50f, 2f, 5f).get(0);
        assertNull(noImplied.impliedCapacityKwh);

        List<BatteryPoint> bigDelta = Arrays.asList(
                charge(0L, 50, 10.0),
                charge(1800L, 60, 10.0),
                charge(3600L, 70, 10.0),
                charge(5400L, 80, 10.0));
        BatteryStats.ChargeSession implied =
                BatteryStats.sessions(bigDelta, 50f, 2f, 5f).get(0);

        assertTrue(implied.hasPower);
        assertEquals(15.0, implied.kwh, 1e-9);
        assertEquals(50.0, implied.impliedCapacityKwh, 1e-9);
        assertEquals(100.0, BatteryStats.healthPercent(
                Collections.singletonList(implied.impliedCapacityKwh), 50f), 1e-9);
    }

    @Test
    public void healthWithoutPowerEstimatesIsNull() {
        List<BatteryPoint> noPower = Arrays.asList(
                charge(0L, 10, null),
                charge(1800L, 90, null));
        BatteryStats.ChargeSession session =
                BatteryStats.sessions(noPower, 50f, 2f, 5f).get(0);
        assertNull(session.impliedCapacityKwh);
        assertNull(BatteryStats.healthPercent(Collections.emptyList(), 50f));
        assertNull(BatteryStats.healthPercent(null, 50f));
    }

    @Test
    public void healthPercentAveragesEstimatesAndRejectsInvalidInput() {
        assertEquals(95.0, BatteryStats.healthPercent(
                Arrays.asList(57.0, 57.0), 60f), 1e-9);
        assertEquals(95.0, BatteryStats.healthPercent(
                Arrays.asList(57.0, null, 0.0, 57.0), 60f), 1e-9);
        assertNull(BatteryStats.healthPercent(Arrays.asList(null, 0.0), 60f));
        assertNull(BatteryStats.healthPercent(Arrays.asList(57.0), 0f));
    }

    @Test
    public void sessionsWithUnknownSocAreSkipped() {
        List<BatteryPoint> points = Arrays.asList(
                charge(0L, null, 10.0),
                charge(1800L, 40, 10.0),
                point(2000L, 45, VehicleStatus.CHARGING_NONE, null, null),
                charge(3000L, 50, 10.0),
                charge(4800L, null, 10.0),
                point(5000L, 55, VehicleStatus.CHARGING_NONE, null, null),
                charge(6000L, 60, 10.0),
                charge(7800L, 70, 10.0));

        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(points, 60f, 2f, 5f);

        assertEquals(1, sessions.size());
        assertEquals(6000L, sessions.get(0).startTs);
        assertEquals(60, sessions.get(0).startSoc);
        assertEquals(70, sessions.get(0).endSoc);
    }

    @Test
    public void nullsAndEmptyInput() {
        assertTrue(BatteryStats.sessions(null, 60f, 2f, 5f).isEmpty());
        assertTrue(BatteryStats.sessions(new ArrayList<>(), 60f, 2f, 5f).isEmpty());
        assertNull(BatteryStats.consumptionKwhPer100Km(null, 60f));
        assertNull(BatteryStats.consumptionKwhPer100Km(new ArrayList<>(), 60f));
        assertNull(BatteryStats.consumptionKwhPer100Km(
                Collections.singletonList(drive(0L, 50, 1000)), 0f));
        assertNull(BatteryStats.lastFullChargeTs(null));
        assertNull(BatteryStats.lastFullChargeTs(new ArrayList<>()));
        assertNull(BatteryStats.estimatedRangeKm(0, 15.0, 60.0));
        assertNull(BatteryStats.estimatedRangeKm(50, null, 60.0));
        assertNull(BatteryStats.estimatedRangeKm(50, 0.0, 60.0));
        assertNull(BatteryStats.estimatedRangeKm(50, 15.0, 0.0));
        assertNull(BatteryStats.equivalentCycles(0.0, 60.0));
        assertNull(BatteryStats.equivalentCycles(100.0, 0.0));
    }

    @Test
    public void estimatedRangeAndCyclesUseSimpleFormulas() {
        // 50% of 60 kWh = 30 kWh; at 15 kWh/100km -> 200 km.
        assertEquals(200.0, BatteryStats.estimatedRangeKm(50, 15.0, 60.0), 1e-9);
        assertEquals(1.5, BatteryStats.equivalentCycles(90.0, 60.0), 1e-9);
    }

    @Test
    public void lastFullChargeIsTheLastSampleAtOrAboveHundred() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 100, 100),
                drive(100L, 99, 101),
                point(200L, 100, VehicleStatus.CHARGING_CONNECTED, null, 102),
                drive(300L, 80, 103));

        assertEquals(Long.valueOf(200L), BatteryStats.lastFullChargeTs(points));
        assertNull(BatteryStats.lastFullChargeTs(Arrays.asList(
                drive(0L, 99, 100), drive(100L, null, 101))));
    }

    @Test
    public void summaryIsNewestFirstWithTotalsConsumptionRangeHealthAndCycles() {
        List<BatteryPoint> points = new ArrayList<>();
        // First session: AC, 2 samples 30 min apart, 10 kW -> 5 kWh, SOC 20 -> 50 (delta 30).
        points.add(charge(0L, 20, 10.0));
        points.add(charge(1800L, 50, 10.0));
        // Driving: 100 km, 60 kWh pack, SOC drops 40 -> 30 -> 6 kWh -> 6 kWh/100km.
        points.add(drive(3600L, 40, 1000));
        points.add(drive(7200L, 30, 1100));
        // Second session (newer), DC, 20 kW for 30 min -> 10 kWh, SOC 60 -> 85 (delta 25).
        points.add(charge(9000L, 60, 20.0));
        points.add(charge(10800L, 85, 20.0));
        // Last sample SOC 50 for the range estimate; same odometer so no consumption pair.
        points.add(drive(12000L, 50, 1100));

        BatteryStats.Summary summary = BatteryStats.summary(points, 60f, 2f, 5f);

        assertEquals(2, summary.sessions.size());
        assertEquals(9000L, summary.sessions.get(0).startTs);
        assertEquals(0L, summary.sessions.get(1).startTs);
        assertEquals(15.0, summary.totalKwh, 1e-9);
        assertEquals(0.25, summary.cycles, 1e-9);
        assertEquals(6.0, summary.consumption, 1e-9);
        // Range from last SOC 50: 50% of 60 kWh = 30 kWh / 6 kWh/100km -> 500 km.
        assertEquals(500.0, summary.rangeKm, 1e-9);
        // Only the first session has power and delta >= 30: 5 kWh / 0.30 = 16.667,
        // health = 16.667 / 60 * 100.
        assertEquals((5.0 / 0.30) / 60.0 * 100.0, summary.healthPercent, 1e-9);
        assertNull(summary.lastFullChargeTs);
    }

    @Test
    public void emptySummaryHasNullStatistics() {
        BatteryStats.Summary summary =
                BatteryStats.summary(new ArrayList<>(), 60f, 2f, 5f);

        assertTrue(summary.sessions.isEmpty());
        assertNull(summary.consumption);
        assertNull(summary.rangeKm);
        assertNull(summary.healthPercent);
        assertNull(summary.cycles);
        assertEquals(0.0, summary.totalKwh, 1e-9);
        assertNull(summary.lastFullChargeTs);
    }
}
