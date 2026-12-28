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
                // 30 min + 1 s later, but SOC did not rise: a new session starts.
                charge(90L * 60L + 1L, 40, 7.0),
                charge(120L * 60L + 1L, 50, 7.0));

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
    public void acVersusDcTariffIsChosenFromAveragePower() {
        List<BatteryPoint> acPoints = Arrays.asList(
                charge(0L, 20, 7.0),
                // One 13 kW spike: peak > 11 kW, but average is (7+13)/2 = 10 kW.
                charge(1800L, 30, 13.0));
        List<BatteryPoint> dcPoints = Arrays.asList(
                charge(0L, 20, 50.0),
                charge(1800L, 40, 60.0));

        BatteryStats.ChargeSession ac =
                BatteryStats.sessions(acPoints, 60f, 2f, 5f).get(0);
        BatteryStats.ChargeSession dc =
                BatteryStats.sessions(dcPoints, 60f, 2f, 5f).get(0);

        assertFalse(ac.dc);
        assertTrue(dc.dc);
        assertEquals(13.0, ac.peakKw, 1e-9);
        assertEquals(60.0, dc.peakKw, 1e-9);
        assertEquals(10.0, ac.avgKw, 1e-9);
        assertEquals(55.0, dc.avgKw, 1e-9);
        // Trapezoid: (7+13)/2 kW * 0.5 h = 5 kWh; (50+60)/2 * 0.5 h = 27.5 kWh.
        assertEquals(5.0 * 2.0, ac.costRp, 1e-9);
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
    public void consumptionDoesNotPairAcrossChargingSamples() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80, 1000),
                // Charging resets the baseline, so the pre-charge sample is never paired
                // with a post-charge sample.
                charge(500L, 75, 7.0),
                drive(1000L, 75, 1025),
                drive(1500L, 70, 1050));

        Double consumption = BatteryStats.consumptionKwhPer100Km(points, 60f);

        assertNotNull(consumption);
        // Only the post-charge pair counts: -(-5)/100 * 60 kWh over 25 km = 12 kWh/100km.
        assertEquals(12.0, consumption, 1e-9);
    }

    /**
     * Owner's 24h export (VIN LGXCE4CC2S2223128, 30.08 kWh pack): a 20 km morning drive,
     * 18 charging samples from 47% to 57%, a 7 h telemetry gap to 98% with odo +8 km, then a
     * 36 km drive down to 88% sampled every 30 min. Before the fix the charging samples left
     * {@code previous} on the pre-charge sample and produced -15.5 kWh/100 km.
     */
    private static List<BatteryPoint> owner24hPoints() {
        List<BatteryPoint> points = new ArrayList<>();
        points.add(drive(1797343200L, 55, 26115));      // 14:00:00Z
        points.add(drive(1797347782L, 47, 26135));      // 15:16:22Z
        long chargeStart = 1797348687L;                 // 15:31:27Z
        long chargeEnd = 1797353916L;                   // 16:58:36Z
        for (int i = 0; i < 18; i++) {
            long ts = chargeStart + (chargeEnd - chargeStart) * i / 17;
            int soc = 47 + (10 * i) / 17;
            points.add(point(ts, soc, VehicleStatus.CHARGING_ACTIVE, 2.1, 26135));
        }
        long ts = 1797378812L;                          // 23:53:32Z, 98%
        int soc = 98;
        int odo = 26143;
        points.add(drive(ts, soc, odo));
        int[] odoSteps = {4, 4, 4, 4, 4, 4, 3, 3, 3, 3};
        for (int step = 0; step < odoSteps.length; step++) {
            ts += 1800L;
            soc -= 1;
            odo += odoSteps[step];
            points.add(drive(ts, soc, odo));
        }
        return points;
    }

    @Test
    public void ownerExportConsumptionSkipsChargingGapAndUnloggedSocJump() {
        Double consumption =
                BatteryStats.consumptionKwhPer100Km(owner24hPoints(), 30.08f);

        assertNotNull(consumption);
        assertTrue("consumption must not be negative: " + consumption, consumption > 0.0);
        // 18% of 30.08 kWh = 5.4144 kWh over 56 km = 9.67 kWh/100km.
        assertEquals(9.67, consumption, 0.05);
    }

    @Test
    public void consumptionSkipsLegsWithIncreasedSocButAdvancesTheBaseline() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 50, 1000),
                drive(3600L, 55, 1010), // unlogged charging: skipped, but becomes baseline
                drive(7200L, 50, 1040));

        Double consumption = BatteryStats.consumptionKwhPer100Km(points, 60f);

        assertNotNull(consumption);
        // Only 55 -> 50 over 30 km counts: 3 kWh / 30 km = 10 kWh/100km.
        assertEquals(10.0, consumption, 1e-9);
    }

    @Test
    public void consumptionSkipsLegsLongerThanTwoHours() {
        List<BatteryPoint> exactlyTwoHours = Arrays.asList(
                drive(0L, 80, 1000),
                drive(2L * 3600L, 70, 1050));
        assertEquals(12.0,
                BatteryStats.consumptionKwhPer100Km(exactlyTwoHours, 60f), 1e-9);

        List<BatteryPoint> overTwoHours = Arrays.asList(
                drive(0L, 80, 1000),
                drive(2L * 3600L + 1L, 70, 1050));
        assertNull(BatteryStats.consumptionKwhPer100Km(overTwoHours, 60f));
    }

    @Test
    public void consumptionIsNullWhenAccumulatedEnergyIsNotPositive() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 50, 1000),
                drive(1800L, 50, 1020));

        assertNull(BatteryStats.consumptionKwhPer100Km(points, 60f));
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
    public void consumptionCountsShortActiveLegsWhereOdometerDidNotTick() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80, 1000),
                drive(180L, 79, 1000),   // 3 min, zero odo: 1% = 0.6 kWh
                drive(360L, 77, 1010),   // 10 km, -2%: 1.2 kWh
                drive(540L, 76, 1010),   // 3 min, zero odo: 1% = 0.6 kWh
                drive(720L, 74, 1020),   // 10 km, -2%: 1.2 kWh
                drive(900L, 73, 1020),   // 3 min, zero odo: 1% = 0.6 kWh
                drive(1080L, 72, 1025)); // 5 km, -1%: 0.6 kWh

        Double consumption = BatteryStats.consumptionKwhPer100Km(points, 60f);

        assertNotNull(consumption);
        // 4.8 kWh (including 1.8 kWh from the zero-odo 3-min legs) over 25 km = 19.2.
        // Without the zero-odo legs it would be 3.0 kWh / 25 km = 12.0.
        assertEquals(19.2, consumption, 1e-9);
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
    public void sevenDayExportChargingAcrossGapsFormsOneAcSessionWithSocEnergy() {
        List<BatteryPoint> points = Arrays.asList(
                charge(1797520848L, 55, 11.5),
                charge(1797524615L, 61, 11.5),
                charge(1797541023L, 92, 11.5),
                charge(1797545565L, 99, 11.5));

        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(points, 30.08f, 2050f, 2500f);

        assertEquals(1, sessions.size());
        BatteryStats.ChargeSession session = sessions.get(0);
        assertEquals(55, session.startSoc);
        assertEquals(99, session.endSoc);
        assertEquals(0.44 * 30.08, session.kwh, 1e-6);
        assertFalse(session.dc);
        assertFalse(session.endEstimated);
        assertFalse(session.hasPower);
        assertEquals(0.44 * 30.08 * 2050.0, session.costRp, 1e-3);
    }

    @Test
    public void ownerExportChargingSessionIsExtendedAcrossTheTelemetryGap() {
        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(owner24hPoints(), 30.08f, 2050f, 2500f);

        assertEquals(1, sessions.size());
        BatteryStats.ChargeSession session = sessions.get(0);
        assertTrue(session.endEstimated);
        assertEquals(1797348687L, session.startTs);
        assertEquals(1797378812L, session.endTs);
        assertEquals(47, session.startSoc);
        assertEquals(98, session.endSoc);
        assertFalse(session.hasPower);
        // Gap-extended energy comes from the extended dSOC, not the partial power integration.
        assertEquals(51.0 / 100.0 * 30.08, session.kwh, 1e-6);
        assertEquals((51.0 / 100.0 * 30.08) * 2050.0, session.costRp, 1e-3);
        assertNull(session.impliedCapacityKwh);
        assertEquals((1797378812L - 1797348687L) / 60.0, session.durationMin, 1e-9);
    }

    @Test
    public void estimatedExtensionWithOnlySocDeltaUsesTheExtendedSoc() {
        List<BatteryPoint> points = Arrays.asList(
                point(0L, 47, VehicleStatus.CHARGING_ACTIVE, null, 26135),
                point(1800L, 57, VehicleStatus.CHARGING_ACTIVE, null, 26135),
                drive(1800L + 7L * 3600L, 98, 26143));

        BatteryStats.ChargeSession session =
                BatteryStats.sessions(points, 30.08f, 2050f, 2500f).get(0);

        assertTrue(session.endEstimated);
        assertEquals(98, session.endSoc);
        assertEquals(1800L + 7L * 3600L, session.endTs);
        assertFalse(session.hasPower);
        assertEquals(51.0 / 100.0 * 30.08, session.kwh, 1e-6);
        assertEquals((51.0 / 100.0 * 30.08) * 2050.0, session.costRp, 1e-3);
        assertNull(session.impliedCapacityKwh);
    }

    @Test
    public void estimatedExtensionWithPowerSamplesIgnoresPartialIntegrationAndSkipsImpliedCapacity() {
        List<BatteryPoint> points = Arrays.asList(
                point(0L, 40, VehicleStatus.CHARGING_ACTIVE, 10.0, 26135),
                point(1800L, 50, VehicleStatus.CHARGING_ACTIVE, 10.0, 26135),
                drive(1800L + 7L * 3600L, 80, 26143));

        BatteryStats.ChargeSession session =
                BatteryStats.sessions(points, 60f, 2f, 5f).get(0);

        assertTrue(session.endEstimated);
        assertFalse(session.hasPower);
        // Partial power integration would be 5 kWh; extended dSOC says 40% of 60 kWh = 24 kWh.
        assertEquals(24.0, session.kwh, 1e-9);
        assertEquals(24.0 * 2.0, session.costRp, 1e-9);
        assertNull(session.impliedCapacityKwh);
    }

    @Test
    public void estimatedExtensionRequiresPositiveRatedCapacity() {
        List<BatteryPoint> points = Arrays.asList(
                point(0L, 40, VehicleStatus.CHARGING_ACTIVE, 10.0, 26135),
                point(1800L, 50, VehicleStatus.CHARGING_ACTIVE, 10.0, 26135),
                drive(1800L + 7L * 3600L, 80, 26143));

        assertTrue(BatteryStats.sessions(points, 0f, 2f, 5f).isEmpty());
        assertTrue(BatteryStats.sessions(points, -1f, 2f, 5f).isEmpty());
    }

    @Test
    public void chargingSessionIsNotExtendedWhenTheNextSampleIsUnclear() {
        // Gap is exactly MAX_CHARGING_GAP_SEC: only gaps strictly larger count.
        List<BatteryPoint> noBigGap = Arrays.asList(
                charge(0L, 47, 2.1),
                charge(1800L, 57, 2.1),
                drive(3600L, 98, 26143));
        BatteryStats.ChargeSession notExtended =
                BatteryStats.sessions(noBigGap, 30.08f, 2050f, 2500f).get(0);
        assertFalse(notExtended.endEstimated);
        assertEquals(1800L, notExtended.endTs);
        assertEquals(57, notExtended.endSoc);

        // Big gap but too much odometer movement: stays as-is.
        List<BatteryPoint> tooFar = Arrays.asList(
                charge(0L, 47, 2.1),
                charge(1800L, 57, 2.1),
                drive(1800L + 7L * 3600L, 98, 26160));
        BatteryStats.ChargeSession farNotExtended =
                BatteryStats.sessions(tooFar, 30.08f, 2050f, 2500f).get(0);
        assertFalse(farNotExtended.endEstimated);
        assertEquals(57, farNotExtended.endSoc);

        // Big gap but SOC did not increase: stays as-is.
        List<BatteryPoint> noGain = Arrays.asList(
                charge(0L, 47, 2.1),
                charge(1800L, 57, 2.1),
                drive(1800L + 7L * 3600L, 55, 26143));
        BatteryStats.ChargeSession noGainSession =
                BatteryStats.sessions(noGain, 30.08f, 2050f, 2500f).get(0);
        assertFalse(noGainSession.endEstimated);
        assertEquals(57, noGainSession.endSoc);

        // Big gap and higher SOC but unknown odometer: unclear, stays as-is.
        List<BatteryPoint> noOdo = Arrays.asList(
                charge(0L, 47, 2.1),
                charge(1800L, 57, 2.1),
                drive(1800L + 7L * 3600L, 98, null));
        BatteryStats.ChargeSession noOdoSession =
                BatteryStats.sessions(noOdo, 30.08f, 2050f, 2500f).get(0);
        assertFalse(noOdoSession.endEstimated);
        assertEquals(57, noOdoSession.endSoc);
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
        assertTrue(summary.discharges.isEmpty());
        assertNull(summary.consumption);
        assertNull(summary.rangeKm);
        assertNull(summary.healthPercent);
        assertNull(summary.cycles);
        assertEquals(0.0, summary.totalKwh, 1e-9);
        assertNull(summary.lastFullChargeTs);
    }

    @Test
    public void dischargesGroupNonChargingStretchesWithNetSocDrop() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80, 1000),
                drive(1800L, 72, 1020),
                drive(3600L, 75, 1030),
                charge(7200L, 70, 10.0),
                drive(9000L, 70, 1040),
                drive(10800L, 62, 1060),
                drive(12600L, 60, 1070));

        List<BatteryStats.DischargeSession> out =
                BatteryStats.discharges(points, 60f);

        assertEquals(2, out.size());
        BatteryStats.DischargeSession first = out.get(0);
        assertEquals(0L, first.startTs);
        assertEquals(3600L, first.endTs);
        assertEquals(80, first.startSoc);
        assertEquals(75, first.endSoc);
        assertEquals(5, first.socDrop);
        assertEquals(60.0, first.durationMin, 1e-9);
        assertEquals(3.0, first.kwh, 1e-9);

        BatteryStats.DischargeSession second = out.get(1);
        assertEquals(9000L, second.startTs);
        assertEquals(12600L, second.endTs);
        assertEquals(70, second.startSoc);
        assertEquals(60, second.endSoc);
        assertEquals(10, second.socDrop);
        assertEquals(60.0, second.durationMin, 1e-9);
        assertEquals(6.0, second.kwh, 1e-9);
    }

    @Test
    public void dischargesRequireNetDropAndIgnoreInvalidSocSamples() {
        List<BatteryPoint> noDrop = Arrays.asList(
                drive(0L, 60, 1000),
                drive(1800L, 70, 1010),
                drive(3600L, 65, 1020),
                charge(5400L, 64, 10.0),
                drive(7200L, 64, 1021),
                drive(9000L, 64, 1022));
        assertTrue(BatteryStats.discharges(noDrop, 60f).isEmpty());

        List<BatteryPoint> withInvalid = Arrays.asList(
                drive(0L, 80, 1000),
                point(1800L, null, VehicleStatus.CHARGING_NONE, null, 1005),
                drive(3600L, 70, 1010));
        List<BatteryStats.DischargeSession> out =
                BatteryStats.discharges(withInvalid, 60f);
        assertEquals(1, out.size());
        assertEquals(0L, out.get(0).startTs);
        assertEquals(3600L, out.get(0).endTs);
        assertEquals(10, out.get(0).socDrop);
        assertEquals(6.0, out.get(0).kwh, 1e-9);
    }

    @Test
    public void dischargesUseZeroKwhWithoutRatedCapacityAndAcceptNullInput() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80, 1000),
                drive(1800L, 70, 1010));

        List<BatteryStats.DischargeSession> noCapacity =
                BatteryStats.discharges(points, 0f);
        assertEquals(1, noCapacity.size());
        assertEquals(0.0, noCapacity.get(0).kwh, 1e-9);

        List<BatteryStats.DischargeSession> negativeCapacity =
                BatteryStats.discharges(points, -10f);
        assertEquals(1, negativeCapacity.size());
        assertEquals(0.0, negativeCapacity.get(0).kwh, 1e-9);

        assertTrue(BatteryStats.discharges(null, 60f).isEmpty());
        assertTrue(BatteryStats.discharges(new ArrayList<>(), 60f).isEmpty());
        assertEquals(1, BatteryStats.discharges(points, 60.0).size());
    }

    @Test
    public void summaryExposesDischargesNewestFirst() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 90, 1000),
                drive(1800L, 80, 1010),
                charge(3600L, 78, 10.0),
                drive(5400L, 78, 1020),
                drive(7200L, 70, 1030));

        BatteryStats.Summary summary = BatteryStats.summary(points, 60f, 2f, 5f);

        assertEquals(2, summary.discharges.size());
        assertEquals(5400L, summary.discharges.get(0).startTs);
        assertEquals(8, summary.discharges.get(0).socDrop);
        assertEquals(4.8, summary.discharges.get(0).kwh, 1e-9);
        assertEquals(0L, summary.discharges.get(1).startTs);
        assertEquals(10, summary.discharges.get(1).socDrop);
        assertEquals(6.0, summary.discharges.get(1).kwh, 1e-9);
    }

    @Test
    public void nearNonChargingFollowUpFiveMinutesExtendsNinetyNineToHundred() {
        List<BatteryPoint> points = Arrays.asList(
                point(1000L, 55, VehicleStatus.CHARGING_ACTIVE, null, 26200),
                point(5000L, 99, VehicleStatus.CHARGING_ACTIVE, null, 26200),
                point(5308L, 100, VehicleStatus.CHARGING_NONE, null, 26200));

        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(points, 30.08f, 2050f, 2500f);

        assertEquals(1, sessions.size());
        BatteryStats.ChargeSession session = sessions.get(0);
        assertEquals(55, session.startSoc);
        assertEquals(100, session.endSoc);
        assertEquals(5308L, session.endTs);
        assertFalse(session.endEstimated);
        assertFalse(session.hasPower);
        assertEquals(0.45 * 30.08, session.kwh, 1e-6);
    }

    @Test
    public void nearNonChargingFollowUpTenMinutesExtendsNinetyNineToHundred() {
        List<BatteryPoint> connectedFollowUp = Arrays.asList(
                point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 26250),
                point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 26250),
                point(2427L, 100, VehicleStatus.CHARGING_CONNECTED, null, 26250));

        List<BatteryStats.ChargeSession> connectedSessions =
                BatteryStats.sessions(connectedFollowUp, 60f, 2f, 5f);

        assertEquals(1, connectedSessions.size());
        BatteryStats.ChargeSession connected = connectedSessions.get(0);
        assertEquals(100, connected.endSoc);
        assertEquals(2427L, connected.endTs);
        assertFalse(connected.endEstimated);
        assertTrue(connected.hasPower);
        assertEquals(3.5, connected.kwh, 1e-9);

        List<BatteryPoint> noneFollowUp = Arrays.asList(
                point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 26250),
                point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 26250),
                point(2427L, 100, VehicleStatus.CHARGING_NONE, null, 26250));

        List<BatteryStats.ChargeSession> noneSessions =
                BatteryStats.sessions(noneFollowUp, 60f, 2f, 5f);

        assertEquals(1, noneSessions.size());
        BatteryStats.ChargeSession none = noneSessions.get(0);
        assertEquals(100, none.endSoc);
        assertEquals(2427L, none.endTs);
        assertFalse(none.endEstimated);
        assertTrue(none.hasPower);
        assertEquals(3.5, none.kwh, 1e-9);
    }

    @Test
    public void nearNonChargingFollowUpWithZeroRatedCapacityKeepsPoweredSessionVisibleAtHundred() {
        List<BatteryPoint> points = Arrays.asList(
                point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                point(2108L, 100, VehicleStatus.CHARGING_NONE, null, 1000));

        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(points, 0f, 2f, 5f);

        assertEquals(1, sessions.size());
        BatteryStats.ChargeSession session = sessions.get(0);
        assertEquals(100, session.endSoc);
        assertEquals(2108L, session.endTs);
        assertTrue(session.hasPower);
        assertEquals(3.5, session.kwh, 1e-9);
        assertFalse(session.endEstimated);
    }

    @Test
    public void nearNonChargingFollowUpDoesNotExtendInvalidOrAmbiguousEndpoints() {
        List<List<BatteryPoint>> negativeCases = Arrays.asList(
                // Same SOC
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(2108L, 99, VehicleStatus.CHARGING_NONE, null, 1000)),
                // Lower SOC
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(2108L, 98, VehicleStatus.CHARGING_NONE, null, 1000)),
                // Invalid SOC: 0
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(2108L, 0, VehicleStatus.CHARGING_NONE, null, 1000)),
                // Invalid SOC: 101
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(2108L, 101, VehicleStatus.CHARGING_NONE, null, 1000)),
                // Invalid SOC: null
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(2108L, null, VehicleStatus.CHARGING_NONE, null, 1000)),
                // Unknown charging state: -1
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(2108L, 100, VehicleStatus.CHARGING_UNKNOWN, null, 1000)),
                // Unknown charging state: null
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(2108L, 100, null, null, 1000)),
                // Missing odometer on last charging point
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, null),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, null),
                        point(2108L, 100, VehicleStatus.CHARGING_NONE, null, 1000)),
                // Missing odometer on follow-up point
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(2108L, 100, VehicleStatus.CHARGING_NONE, null, null)),
                // Missing odometer on both
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, null),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, null),
                        point(2108L, 100, VehicleStatus.CHARGING_NONE, null, null)),
                // Odometer increased
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(2108L, 100, VehicleStatus.CHARGING_NONE, null, 1001)),
                // Odometer decreased
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(2108L, 100, VehicleStatus.CHARGING_NONE, null, 999)),
                // Non-positive gap: 0s
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 100, VehicleStatus.CHARGING_NONE, null, 1000)),
                // Non-positive gap: -10s
                Arrays.asList(
                        point(0L, 80, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1800L, 99, VehicleStatus.CHARGING_ACTIVE, 7.0, 1000),
                        point(1790L, 100, VehicleStatus.CHARGING_NONE, null, 1000)));

        for (int i = 0; i < negativeCases.size(); i++) {
            List<BatteryStats.ChargeSession> sessions =
                    BatteryStats.sessions(negativeCases.get(i), 60f, 2f, 5f);
            assertEquals("case " + i + " session count", 1, sessions.size());
            BatteryStats.ChargeSession session = sessions.get(0);
            assertEquals("case " + i + " endSoc", 99, session.endSoc);
            assertEquals("case " + i + " endTs", 1800L, session.endTs);
            assertFalse("case " + i + " endEstimated", session.endEstimated);
        }
    }

    @Test
    public void dischargesComputeDistanceAndEstimatedConsumptionFromMonotonicOdometer() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 100, 1000),
                drive(1800L, 92, 1020),
                drive(3600L, 85, 1040),
                charge(5400L, 85, 10.0),
                drive(7200L, 90, null),
                drive(8000L, 88, 1000),
                drive(8800L, 85, 0),
                drive(9600L, 83, null),
                drive(10400L, 80, 1025),
                drive(11200L, 78, -5));

        List<BatteryStats.DischargeSession> out =
                BatteryStats.discharges(points, 60f);

        assertEquals(2, out.size());

        BatteryStats.DischargeSession first = out.get(0);
        assertEquals(Integer.valueOf(40), first.distanceKm);
        assertEquals(9.0, first.kwh, 1e-9);
        assertNotNull(first.estimatedKwhPer100Km);
        assertEquals(22.5, first.estimatedKwhPer100Km, 1e-9);

        BatteryStats.DischargeSession second = out.get(1);
        assertEquals(Integer.valueOf(25), second.distanceKm);
        assertEquals(7.2, second.kwh, 1e-9);
        assertNotNull(second.estimatedKwhPer100Km);
        assertEquals(28.8, second.estimatedKwhPer100Km, 1e-9);
    }

    @Test
    public void dischargesHandleZeroDistanceParkedDrainWithoutConsumption() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80, 1000),
                drive(1800L, 75, 1000));

        List<BatteryStats.DischargeSession> out =
                BatteryStats.discharges(points, 60f);

        assertEquals(1, out.size());
        BatteryStats.DischargeSession session = out.get(0);
        assertEquals(Integer.valueOf(0), session.distanceKm);
        assertEquals(3.0, session.kwh, 1e-9);
        assertNull(session.estimatedKwhPer100Km);
    }

    @Test
    public void dischargesLeaveDistanceAndConsumptionNullWhenOdometerMissingOrSingleSample() {
        List<List<BatteryPoint>> cases = Arrays.asList(
                // All null odometers
                Arrays.asList(drive(0L, 80, null), drive(1800L, 70, null)),
                // Non-positive odometers
                Arrays.asList(drive(0L, 80, 0), drive(1800L, 70, 0)),
                Arrays.asList(drive(0L, 80, -10), drive(1800L, 70, 0)),
                // Single valid odometer (start only)
                Arrays.asList(drive(0L, 80, 1000), drive(1800L, 70, null)),
                // Single valid odometer (end only)
                Arrays.asList(drive(0L, 80, null), drive(1800L, 70, 1000)));

        for (int i = 0; i < cases.size(); i++) {
            List<BatteryStats.DischargeSession> out =
                    BatteryStats.discharges(cases.get(i), 60f);
            assertEquals("case " + i + " size", 1, out.size());
            assertNull("case " + i + " distanceKm", out.get(0).distanceKm);
            assertNull("case " + i + " estimatedKwhPer100Km", out.get(0).estimatedKwhPer100Km);
        }
    }

    @Test
    public void dischargesLeaveDistanceAndConsumptionNullWhenOdometerDecreases() {
        List<List<BatteryPoint>> cases = Arrays.asList(
                // Strictly decreasing
                Arrays.asList(drive(0L, 80, 1050), drive(1800L, 70, 1040)),
                // Non-monotonic dip in middle even though end > start
                Arrays.asList(
                        drive(0L, 80, 1000),
                        drive(600L, 76, 1050),
                        drive(1200L, 73, 1020),
                        drive(1800L, 70, 1060)));

        for (int i = 0; i < cases.size(); i++) {
            List<BatteryStats.DischargeSession> out =
                    BatteryStats.discharges(cases.get(i), 60f);
            assertEquals("case " + i + " size", 1, out.size());
            assertNull("case " + i + " distanceKm", out.get(0).distanceKm);
            assertNull("case " + i + " estimatedKwhPer100Km", out.get(0).estimatedKwhPer100Km);
        }
    }

    @Test
    public void dischargesKeepDistanceButOmitEstimatedConsumptionWhenCapacityUnset() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 100, 1000),
                drive(1800L, 85, 1040));

        List<BatteryStats.DischargeSession> zeroCapacity =
                BatteryStats.discharges(points, 0f);
        assertEquals(1, zeroCapacity.size());
        assertEquals(Integer.valueOf(40), zeroCapacity.get(0).distanceKm);
        assertEquals(0.0, zeroCapacity.get(0).kwh, 1e-9);
        assertNull(zeroCapacity.get(0).estimatedKwhPer100Km);

        List<BatteryStats.DischargeSession> negativeCapacity =
                BatteryStats.discharges(points, -10f);
        assertEquals(1, negativeCapacity.size());
        assertEquals(Integer.valueOf(40), negativeCapacity.get(0).distanceKm);
        assertEquals(0.0, negativeCapacity.get(0).kwh, 1e-9);
        assertNull(negativeCapacity.get(0).estimatedKwhPer100Km);
    }

    @Test
    public void ownerDec2026ExportDetectsUnloggedChargesAndSplitsDischarges() {
        // Real timestamps/SOC/odometer from the owner's 22-28 Dec export (30.08 kWh pack).
        List<BatteryPoint> points = Arrays.asList(
                // 22 Dec unlogged charge (+17%, 0 km)
                drive(1797964591L, 51, 19843),
                drive(1797976914L, 68, 19843),
                // Drive down to 34%
                drive(1797986836L, 68, 19843),
                drive(1797987354L, 45, 19866),
                drive(1798017232L, 34, 19912),
                // 23 Dec observed AC charge (23% -> 99% active, then 100% within 9 min)
                point(1798026869L, 23, VehicleStatus.CHARGING_ACTIVE, null, 19923),
                point(1798063300L, 99, VehicleStatus.CHARGING_ACTIVE, null, 19923),
                drive(1798063819L, 100, 19923),
                // 24 Dec driving with small regen bounces (48 -> 49 -> 50 -> 49 -> 50)
                drive(1798097863L, 48, 20031),
                drive(1798098181L, 49, 20036),
                drive(1798098571L, 50, 20040),
                drive(1798098865L, 49, 20040),
                drive(1798100203L, 50, 20048),
                drive(1798148848L, 39, 20102),
                // 24-25 Dec unlogged DC charge inside 4h 17m poll gap (+56%, +15 km)
                drive(1798164270L, 95, 20117),
                // 25-28 Dec drive and parked LFP rebound (43 -> 49, +6%)
                drive(1798400858L, 43, 20263),
                drive(1798415058L, 49, 20263),
                drive(1798422229L, 49, 20263));

        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(points, 30.08f, 2050f, 2500f);

        assertEquals(3, sessions.size());

        BatteryStats.ChargeSession first = sessions.get(0);
        assertEquals(51, first.startSoc);
        assertEquals(68, first.endSoc);
        assertTrue(first.inferred);
        assertFalse(first.dc);
        assertTrue(first.endEstimated);
        assertFalse(first.hasPower);
        assertEquals(0.17 * 30.08, first.kwh, 1e-6);

        BatteryStats.ChargeSession second = sessions.get(1);
        assertEquals(23, second.startSoc);
        assertEquals(100, second.endSoc);
        assertFalse(second.inferred);
        assertFalse(second.dc);
        assertFalse(second.endEstimated);

        BatteryStats.ChargeSession third = sessions.get(2);
        assertEquals(1798148848L, third.startTs);
        assertEquals(1798164270L, third.endTs);
        assertEquals(39, third.startSoc);
        assertEquals(95, third.endSoc);
        assertTrue(third.inferred);
        assertFalse(third.dc);
        assertTrue(third.endEstimated);
        assertFalse(third.hasPower);
        assertEquals(0.56 * 30.08, third.kwh, 1e-6);

        List<BatteryStats.DischargeSession> discharges =
                BatteryStats.discharges(points, 30.08f);

        assertEquals(3, discharges.size());

        assertEquals(68, discharges.get(0).startSoc);
        assertEquals(34, discharges.get(0).endSoc);
        assertEquals(Integer.valueOf(69), discharges.get(0).distanceKm);

        assertEquals(100, discharges.get(1).startSoc);
        assertEquals(39, discharges.get(1).endSoc);
        assertEquals(Integer.valueOf(179), discharges.get(1).distanceKm);
        assertEquals(10.25, discharges.get(1).estimatedKwhPer100Km, 0.05);

        assertEquals(95, discharges.get(2).startSoc);
        assertEquals(49, discharges.get(2).endSoc);
        assertEquals(Integer.valueOf(146), discharges.get(2).distanceKm);
        assertEquals(9.48, discharges.get(2).estimatedKwhPer100Km, 0.05);
    }

    @Test
    public void shortGapInferredChargeAboveElevenKwIsClassifiedAsDcFast() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 39, 20102),
                drive(35L * 60L, 95, 20102));

        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(points, 30.08f, 2000f, 3000f);

        assertEquals(1, sessions.size());
        BatteryStats.ChargeSession session = sessions.get(0);
        double expectedKwh = 0.56 * 30.08;
        assertTrue(session.inferred);
        assertTrue(session.dc);
        assertTrue(session.endEstimated);
        assertFalse(session.hasPower);
        assertEquals(expectedKwh, session.kwh, 1e-6);
        assertTrue(session.avgKw > 11.0);
        assertEquals(expectedKwh * 3000.0, session.costRp, 1e-3);
    }

    @Test
    public void multiStepNonChargingRiseMergesIntoOneSessionAndSkipsInteriorInDischarges() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 50, 1000),
                drive(600L, 39, 1000),
                drive(1200L, 65, 1000),
                drive(1800L, 95, 1000),
                drive(3600L, 80, 1020));

        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(points, 30.08f, 2000f, 3000f);

        assertEquals(1, sessions.size());
        BatteryStats.ChargeSession session = sessions.get(0);
        assertEquals(600L, session.startTs);
        assertEquals(1800L, session.endTs);
        assertEquals(39, session.startSoc);
        assertEquals(95, session.endSoc);
        assertTrue(session.inferred);
        assertTrue(session.dc);

        List<BatteryStats.DischargeSession> discharges =
                BatteryStats.discharges(points, 30.08f);

        assertEquals(2, discharges.size());
        assertEquals(50, discharges.get(0).startSoc);
        assertEquals(39, discharges.get(0).endSoc);
        assertEquals(600L, discharges.get(0).endTs);
        assertEquals(95, discharges.get(1).startSoc);
        assertEquals(80, discharges.get(1).endSoc);
        assertEquals(1800L, discharges.get(1).startTs);
    }

    @Test
    public void smallEarlierReboundIsNotMergedAcrossGapIntoLaterCharge() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 43, 1000),
                drive(4L * 3600L, 49, 1000),
                drive(8L * 3600L, 95, 1000));

        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(points, 30.08f, 2000f, 3000f);

        assertEquals(1, sessions.size());
        BatteryStats.ChargeSession session = sessions.get(0);
        assertEquals(4L * 3600L, session.startTs);
        assertEquals(8L * 3600L, session.endTs);
        assertEquals(49, session.startSoc);
        assertEquals(95, session.endSoc);
        assertTrue(session.inferred);
    }

    @Test
    public void adjacentGapSeparatedInferredChargesStaySeparateAndSplitDischarges() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 20, 1000),
                drive(4L * 3600L, 50, 1000),
                drive(10L * 3600L, 85, 1000),
                drive(12L * 3600L, 70, 1030));

        List<BatteryStats.ChargeSession> sessions =
                BatteryStats.sessions(points, 60f, 2000f, 3000f);

        assertEquals(2, sessions.size());
        assertEquals(20, sessions.get(0).startSoc);
        assertEquals(50, sessions.get(0).endSoc);
        assertEquals(50, sessions.get(1).startSoc);
        assertEquals(85, sessions.get(1).endSoc);

        List<BatteryStats.DischargeSession> discharges =
                BatteryStats.discharges(points, 60f);

        assertEquals(1, discharges.size());
        assertEquals(85, discharges.get(0).startSoc);
        assertEquals(70, discharges.get(0).endSoc);
        assertEquals(10L * 3600L, discharges.get(0).startTs);
        assertEquals(12L * 3600L, discharges.get(0).endTs);
    }

    @Test
    public void zeroOrNegativeCapacityOmitsInferredSessionButStillSplitsDischarges() {
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80, 1000),
                drive(3600L, 39, 1050),
                drive(5L * 3600L, 95, 1065),
                drive(8L * 3600L, 70, 1100));

        assertTrue(BatteryStats.sessions(points, 0f, 2000f, 3000f).isEmpty());
        assertTrue(BatteryStats.sessions(points, -5f, 2000f, 3000f).isEmpty());

        List<BatteryStats.DischargeSession> discharges =
                BatteryStats.discharges(points, 0f);
        assertEquals(2, discharges.size());
        assertEquals(80, discharges.get(0).startSoc);
        assertEquals(39, discharges.get(0).endSoc);
        assertEquals(95, discharges.get(1).startSoc);
        assertEquals(70, discharges.get(1).endSoc);
    }
}
