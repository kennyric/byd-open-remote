package com.bydwatch.companion.model;

import com.bydwatch.companion.data.Ping;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class JourneyTimelineTest {

    private static JourneyTimeline.Point p(long ts, double lat, double lng) {
        return new JourneyTimeline.Point(ts, lat, lng);
    }

    @Test
    public void positionIsInterpolatedBetweenTwoPings() {
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                p(1000, 0.0, 0.0),
                p(1060, 0.0, 0.01)), 1800);

        double[] half = timeline.positionAt(1030);

        assertEquals(0.0, half[0], 1e-9);
        assertEquals(0.005, half[1], 1e-9);
    }

    @Test
    public void positionIsClampedOutsideTheRecordedWindow() {
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                p(1000, 1.0, 2.0),
                p(1060, 1.5, 2.5)), 1800);

        assertEquals(1.0, timeline.positionAt(0)[0], 1e-9);
        assertEquals(1.5, timeline.positionAt(99999)[0], 1e-9);
    }

    @Test
    public void aLongGapSplitsTheTimelineIntoLegsAndIsNotInterpolated() {
        List<JourneyTimeline.Point> points = Arrays.asList(
                p(1000, 0.0, 0.0),
                p(1060, 0.0, 0.01),
                // 1 hour later, 5 km away: a different leg.
                p(4660, 0.0, 0.05),
                p(4720, 0.0, 0.06));
        JourneyTimeline timeline = JourneyTimeline.of(points, 1800);

        assertEquals(2, timeline.legCount());
        assertEquals(0, timeline.legStart(0));
        assertEquals(2, timeline.legStart(1));
        assertTrue(timeline.connected(1));
        assertFalse(timeline.connected(2));

        // Mid-break: stay where the car was last seen, do not drift across the gap.
        double[] inside = timeline.positionAt(2800);
        assertEquals(0.0, inside[0], 1e-9);
        assertEquals(0.01, inside[1], 1e-9);

        assertEquals(0d, timeline.speedKmhAt(2800), 1e-9);
    }

    @Test
    public void distanceSkipsBrokenLegs() {
        List<JourneyTimeline.Point> points = Arrays.asList(
                p(1000, 0.0, 0.0),
                p(1060, 0.0, 0.01),     // ~1.1 km
                p(4660, 0.0, 0.05),     // break
                p(4720, 0.0, 0.06));    // ~1.1 km
        JourneyTimeline timeline = JourneyTimeline.of(points, 1800);

        double distanceKm = timeline.distanceMeters() / 1000d;

        assertEquals(2.2, distanceKm, 0.2);
    }

    @Test
    public void speedUsesTheBracketingPair() {
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                p(1000, 0.0, 0.0),
                p(1100, 0.0, 0.01)), 1800);

        // 0.01° of longitude at the equator ≈ 1113 m in 100 s ≈ 40 km/h.
        assertEquals(40.1, timeline.speedKmhAt(1050), 1.5);
    }

    @Test
    public void emptyTimelineIsHarmless() {
        JourneyTimeline timeline = JourneyTimeline.of(java.util.Collections.emptyList(), 1800);

        assertEquals(0, timeline.size());
        assertEquals(null, timeline.positionAt(1000));
        assertEquals(0d, timeline.speedKmhAt(1000), 1e-9);
        assertEquals(0L, timeline.durationSeconds());
    }

    @Test
    public void activeDurationSkipsGapsLongerThanThirtyMinutes() {
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                p(1000, 0.0, 0.0),
                p(1060, 0.0, 0.01),
                p(4660, 0.0, 0.05),
                p(4720, 0.0, 0.06)), 1800);

        assertEquals(120L, timeline.activeDurationSeconds());
        assertEquals(3720L, timeline.durationSeconds());
    }

    @Test
    public void playbackProgressSkipsTheGapBetweenLegs() {
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                p(1000, 0.0, 0.0),
                p(1060, 0.0, 0.01),
                p(4660, 0.0, 0.05),
                p(4720, 0.0, 0.06)), 1800);

        assertEquals(1000d, timeline.timestampAtPlaybackProgress(0d), 1e-6);
        assertEquals(1030d, timeline.timestampAtPlaybackProgress(0.25d), 1e-6);
        assertEquals(4690d, timeline.timestampAtPlaybackProgress(0.75d), 1e-6);
        assertEquals(4720d, timeline.timestampAtPlaybackProgress(1d), 1e-6);
    }

    @Test
    public void parkedArrivalFinishesTheJourneyInsteadOfDroppingTheDestination() {
        List<Ping> pings = Arrays.asList(
                new Ping(1000, 1000, 0.0, 0.0, null, 1),
                new Ping(1180, 1180, 0.0, 0.02, null, 1),
                // Parked at Home: reached at 1360, still there into the evening.
                new Ping(1360, 20000, 0.0, 0.05, null, 1));

        JourneyTimeline timeline = JourneyTimeline.fromPings(
                pings, 0, 25000, JourneyTimeline.DEFAULT_GAP_SECONDS);

        assertEquals(1, timeline.legCount());
        assertEquals(3, timeline.size());
        assertEquals(1360L, timeline.endTs());
        assertEquals(0.05, timeline.get(timeline.size() - 1).lng, 1e-9);
        assertEquals(0.05, timeline.positionAt(15000)[1], 1e-9);
    }

    @Test
    public void overnightParkingBridgesMorningDepartureWithoutMergingTheTrips() {
        List<Ping> pings = Arrays.asList(
                new Ping(1000, 1000, 0.0, 0.0, null, 1),
                new Ping(1180, 1180, 0.0, 0.02, null, 1),
                // Home, reached in the evening and not left until the next morning.
                new Ping(1360, 50000, 0.0, 0.04, null, 1),
                new Ping(50180, 50180, 0.1, 0.5, null, 1));

        JourneyTimeline full = JourneyTimeline.fromPings(
                pings, 0, 60000, JourneyTimeline.DEFAULT_GAP_SECONDS);

        assertEquals(2, full.legCount());
        assertEquals(0, full.legStart(0));
        // Leg 0 ends at Home when the car arrived, not many hours later.
        int eveningEnd = full.legStart(1) - 1;
        assertEquals(1360L, full.get(eveningEnd).ts);
        assertEquals(0.04, full.get(eveningEnd).lng, 1e-9);
        // Leg 1 starts at Home when the car left and reaches the morning destination.
        assertEquals(50000L, full.get(full.legStart(1)).ts);
        assertEquals(0.04, full.get(full.legStart(1)).lng, 1e-9);
        assertEquals(50180L, full.endTs());
        assertFalse(full.connected(full.legStart(1)));

        JourneyTimeline nextDay = JourneyTimeline.fromPings(
                pings, 40000, 60000, JourneyTimeline.DEFAULT_GAP_SECONDS);

        assertEquals(1, nextDay.legCount());
        assertEquals(0, nextDay.legStart(0));
        // Yesterday's arrival at 1360 is outside the window: the leg begins with the departure.
        assertEquals(50000L, nextDay.startTs());
        assertEquals(0.04, nextDay.get(0).lng, 1e-9);
        assertEquals(50180L, nextDay.endTs());
    }
}
