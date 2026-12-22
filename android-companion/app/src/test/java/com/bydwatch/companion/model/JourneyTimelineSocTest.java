package com.bydwatch.companion.model;

import com.bydwatch.companion.data.Ping;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * The parked-stay SOC regression: a row's later current reading must not be used as the arrival
 * value, and legacy rows without soc_first need the corroboration/short-stay rule.
 */
public class JourneyTimelineSocTest {

    @Test
    public void parkedStayLabelsArrivalWithSocFirstNotTheLaterReading() {
        JourneyTimeline timeline = timeline(
                new Ping(1_000L, 9_000L, 0d, 0d, null, 5, 52, 37),
                new Ping(9_100L, 9_100L, 0d, 0.01d, null, 1, 52, 52));

        assertEquals(3, timeline.size());
        assertEquals(Integer.valueOf(37), timeline.get(0).soc);
        assertNotEquals(Integer.valueOf(52), timeline.get(0).soc);
        assertEquals(Integer.valueOf(52), timeline.get(1).soc);
        assertEquals(Integer.valueOf(52), timeline.get(2).soc);
    }

    @Test
    public void departurePointUsesFinalObservedSocNotArrivalSoc() {
        JourneyTimeline timeline = timeline(
                new Ping(1_000L, 9_000L, 0d, 0d, null, 5, 52, 37),
                new Ping(9_100L, 9_100L, 0d, 0.01d, null, 1, 52, 52));

        assertEquals(Integer.valueOf(37), timeline.get(0).soc);
        assertEquals(Integer.valueOf(52), timeline.get(1).soc);
    }

    @Test
    public void overnightChargeDepartureAndFirstMovingLegStayAt100() {
        JourneyTimeline timeline = timeline(
                new Ping(1_000L, 50_000L, 0d, 0d, null, 5, 100, 55),
                new Ping(50_180L, 50_180L, 0.01d, 0d, null, 1, 100, 100));

        assertEquals(3, timeline.size());
        assertEquals(2, timeline.legCount());
        assertEquals(Integer.valueOf(55), timeline.get(0).soc);
        assertEquals(Integer.valueOf(100), timeline.get(1).soc);
        assertEquals(Integer.valueOf(100), timeline.get(2).soc);

        RoutedJourney journey = RoutedJourney.of(timeline, null);
        assertEquals(Integer.valueOf(100), journey.socAt(50_000L));
        assertEquals(Integer.valueOf(100), journey.socAt(50_090L));
    }

    @Test
    public void unknownFinalSocLeavesDepartureUnknownButKeepsArrival() {
        JourneyTimeline timeline = timeline(
                new Ping(1_000L, 9_000L, 0d, 0d, null, 5, 0, 55),
                new Ping(9_100L, 9_100L, 0d, 0.01d, null, 1, 0, 0));

        assertEquals(Integer.valueOf(55), timeline.get(0).soc);
        assertNull(timeline.get(1).soc);
        assertNull(timeline.get(2).soc);
    }

    @Test
    public void legacyStayWithoutAnySocKeepsDepartureUnknown() {
        JourneyTimeline timeline = timeline(
                new Ping(1_000L, 9_000L, 0d, 0d, null, 5),
                new Ping(9_100L, 9_100L, 0d, 0.01d, null, 1));

        assertNull(timeline.get(0).soc);
        assertNull(timeline.get(1).soc);
        assertNull(timeline.get(2).soc);
    }

    @Test
    public void legacyCorroboratedByNextRowReusesArrivalSoc() {
        JourneyTimeline timeline = timeline(
                new Ping(1_000L, 9_000L, 0d, 0d, null, 5, 52, null),
                new Ping(9_100L, 9_100L, 0d, 0.01d, null, 1, 52, null));

        assertEquals(Integer.valueOf(52), timeline.get(0).soc);
        assertEquals(Integer.valueOf(52), timeline.get(1).soc);
    }

    @Test
    public void legacyShortStayReusesArrivalSoc() {
        JourneyTimeline timeline = timeline(
                new Ping(1_000L, 1_008L, 0d, 0d, null, 2, 66, null),
                new Ping(1_100L, 1_100L, 0d, 0.01d, null, 1, 70, null));

        assertEquals(Integer.valueOf(66), timeline.get(0).soc);
        assertEquals(Integer.valueOf(66), timeline.get(1).soc);
    }

    @Test
    public void shortMergeSpanEightSecondsHasNoNull() {
        // The regression that made the HUD flicker: an 8 s, samples=2 merge.
        JourneyTimeline timeline = timeline(
                new Ping(1_000L, 1_008L, 0d, 0d, null, 2, 66, null),
                new Ping(1_100L, 1_100L, 0d, 0.01d, null, 1, 70, null));

        assertNotNull(timeline.get(0).soc);
        assertNotNull(timeline.get(1).soc);
    }

    @Test
    public void legacyLongFinalStayWithoutNextRowIsUnknown() {
        JourneyTimeline timeline = timeline(
                new Ping(1_000L, 1_000L, 0d, 0d, null, 1, 36, 36),
                new Ping(2_000L, 10_810L, 0d, 0.01d, null, 18, 52, null));

        assertNull(timeline.get(1).soc);
    }

    @Test
    public void socFirstWinsWhenPresent() {
        JourneyTimeline timeline = timeline(
                new Ping(1_000L, 9_000L, 0d, 0d, null, 5, 52, 37),
                new Ping(9_100L, 9_100L, 0d, 0.01d, null, 1, 52, null));

        assertEquals(Integer.valueOf(37), timeline.get(0).soc);
        assertEquals(Integer.valueOf(52), timeline.get(1).soc);
    }

    @Test
    public void normalMovingLegInterpolatesUnchanged() {
        JourneyTimeline timeline = timeline(
                new Ping(1_000L, 1_000L, 0d, 0d, null, 1, 71, 71),
                new Ping(2_000L, 2_000L, 0d, 0.01d, null, 1, 65, 65));
        RoutedJourney journey = RoutedJourney.of(timeline, null);

        assertEquals(Integer.valueOf(71), journey.socAt(1_000L));
        assertEquals(Integer.valueOf(68), journey.socAt(1_500L));
        assertEquals(Integer.valueOf(65), journey.socAt(2_000L));
    }

    private static JourneyTimeline timeline(Ping first, Ping second) {
        List<Ping> pings = Arrays.asList(first, second);
        return JourneyTimeline.fromPings(
                pings, 0L, Long.MAX_VALUE, JourneyTimeline.DEFAULT_GAP_SECONDS);
    }
}
