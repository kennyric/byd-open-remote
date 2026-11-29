package com.bydwatch.companion.model;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class RoutedJourneyTest {

    private static JourneyTimeline timeline(long t0, long t1) {
        return JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(t0, 0d, 0d),
                new JourneyTimeline.Point(t1, 0d, 0.01)), 1800);
    }

    /** A road that bends at 0.003° instead of running straight to 0.01°. */
    private static List<double[]> bentRoute() {
        return Arrays.asList(new double[]{0d, 0d}, new double[]{0d, 0.003}, new double[]{0d, 0.01});
    }

    @Test
    public void theCarFollowsTheRoadNotTheStraightLine() {
        RoutedJourney journey = RoutedJourney.of(timeline(1000, 1060),
                Collections.singletonList(bentRoute()));

        // 30 seconds in, the straight line would be at lng 0.005. Uniform progress along the road
        // puts it at 0.005 too - so the real proof is the halfway point of the *first* bend.
        double[] atTenSeconds = journey.positionAt(1010);

        assertEquals(0d, atTenSeconds[0], 1e-9);
        assertTrue("should be between the start and the bend",
                atTenSeconds[1] > 0d && atTenSeconds[1] < 0.01);
    }

    @Test
    public void positionInterpolatesByDistanceAlongThePolyline() {
        RoutedJourney journey = RoutedJourney.of(timeline(1000, 1060),
                Collections.singletonList(bentRoute()));

        double[] end = journey.positionAt(1060);

        assertEquals(0d, end[0], 1e-9);
        assertEquals(0.01, end[1], 1e-9);
    }

    @Test
    public void partialTrailStopsWhereTheCarIsNow() {
        RoutedJourney journey = RoutedJourney.of(timeline(1000, 1060),
                Collections.singletonList(bentRoute()));

        List<List<RoutedJourney.Vertex>> half = journey.partialLegsAt(1030);

        assertEquals(1, half.size());
        RoutedJourney.Vertex last = half.get(0).get(half.get(0).size() - 1);
        assertEquals(0d, last.lat, 1e-9);
        assertEquals(0.005, last.lng, 1e-4);
    }

    @Test
    public void withoutRoadDataTheLegFallsBackToAStraightLine() {
        RoutedJourney journey = RoutedJourney.of(timeline(1000, 1060),
                Collections.singletonList(null));

        double[] middle = journey.positionAt(1030);

        assertEquals(0d, middle[0], 1e-9);
        assertEquals(0.005, middle[1], 1e-4);
    }

    @Test
    public void aBreakInTheRecordIsNotBridged() {
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(1000, 0d, 0d),
                new JourneyTimeline.Point(1060, 0d, 0.01),
                new JourneyTimeline.Point(4660, 0d, 0.05),
                new JourneyTimeline.Point(4720, 0d, 0.06)), 1800);

        RoutedJourney journey = RoutedJourney.of(timeline,
                Arrays.asList(bentRoute(), null, null));

        assertEquals(2, journey.legCount());
        assertEquals(2, journey.partialLegsAt(4700).size());
    }

    @Test
    public void speedIsDistanceOverTheLegWindow() {
        RoutedJourney journey = RoutedJourney.of(timeline(1000, 1060),
                Collections.singletonList(bentRoute()));

        // 0.01° of longitude at the equator ≈ 1113 m over 60 s ≈ 67 km/h.
        assertEquals(66.8, journey.speedKmhAt(1030), 1.5);
    }

    @Test
    public void fractionalTimestampsInterpolateBetweenWholeSeconds() {
        RoutedJourney journey = RoutedJourney.of(timeline(1000, 1060),
                Collections.singletonList(bentRoute()));

        double[] before = journey.positionAt(1000);
        double[] after = journey.positionAt(1001);
        double[] halfway = journey.positionAt(1000.5);

        assertEquals((before[1] + after[1]) / 2d, halfway[1], 1e-9);
        assertEquals(before[0], halfway[0], 1e-9);
        assertTrue("should sit strictly between the two whole seconds",
                halfway[1] > before[1] && halfway[1] < after[1]);
    }

    @Test
    public void distanceAtAMomentGrowsFromZeroToTheWholeRoute() {
        RoutedJourney journey = RoutedJourney.of(timeline(1000, 1060),
                Collections.singletonList(bentRoute()));

        assertEquals(0d, journey.distanceMetersAt(1000), 1e-6);
        assertEquals(journey.distanceMeters() / 2d, journey.distanceMetersAt(1030), 0.001);
        assertEquals(journey.distanceMeters(), journey.distanceMetersAt(1060), 1e-6);
    }

    @Test
    public void endpointsAreTheFirstAndLastVerticesOfTheTrail() {
        RoutedJourney journey = RoutedJourney.of(timeline(1000, 1060),
                Collections.singletonList(bentRoute()));

        double[] start = journey.startPoint();
        double[] end = journey.endPoint();

        assertEquals(0d, start[0], 1e-9);
        assertEquals(0d, start[1], 1e-9);
        assertEquals(0d, end[0], 1e-9);
        assertEquals(0.01, end[1], 1e-9);
    }

    @Test
    public void playbackProgressFollowsTheJourneyLinearlyWhenThereIsOneLeg() {
        RoutedJourney journey = RoutedJourney.of(timeline(1000, 1060),
                Collections.singletonList(bentRoute()));

        assertEquals(1000d, journey.timestampAtPlaybackProgress(0d), 1e-6);
        assertEquals(1030d, journey.timestampAtPlaybackProgress(0.5d), 1e-6);
        assertEquals(1060d, journey.timestampAtPlaybackProgress(1d), 1e-6);
    }

    @Test
    public void playbackProgressSkipsTheParkedGapBetweenTwoTrips() {
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(1000, 0d, 0d),
                new JourneyTimeline.Point(1060, 0d, 0.01),
                new JourneyTimeline.Point(260200, 0d, 0.05),
                new JourneyTimeline.Point(260260, 0d, 0.06)), 1800);
        RoutedJourney journey = RoutedJourney.of(timeline, Arrays.asList(bentRoute(), null, null));

        assertEquals(2, journey.legCount());
        // Halfway through the second drive would be 259230 if the gap were included: prove it never is.
        assertEquals(1030d, journey.timestampAtPlaybackProgress(0.25d), 1e-6);
        assertEquals(260230d, journey.timestampAtPlaybackProgress(0.75d), 1e-6);
    }

    @Test
    public void activeDurationExcludesTheParkedGap() {
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(1000, 0d, 0d),
                new JourneyTimeline.Point(1060, 0d, 0.01),
                new JourneyTimeline.Point(260200, 0d, 0.05),
                new JourneyTimeline.Point(260260, 0d, 0.06)), 1800);
        RoutedJourney journey = RoutedJourney.of(timeline, Arrays.asList(bentRoute(), null, null));

        assertEquals(120L, journey.activeDurationSeconds());
        assertEquals(259260L, journey.durationSeconds());
    }

    @Test
    public void trailLegsAssignTripIndicesAndMonotonicProgressAcrossAParkedBreak() {
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(1000, 0d, 0d),
                new JourneyTimeline.Point(1060, 0d, 0.01),
                new JourneyTimeline.Point(4660, 0d, 0.05),
                new JourneyTimeline.Point(4720, 0d, 0.06)), 1800);
        RoutedJourney journey = RoutedJourney.of(timeline, Arrays.asList(bentRoute(), null, null));

        List<RoutedJourney.TrailLeg> legs = journey.partialTrailLegsAt(4700);

        assertEquals(2, legs.size());
        assertEquals(0, legs.get(0).tripIndex);
        assertEquals(1, legs.get(1).tripIndex);
        for (RoutedJourney.TrailLeg leg : legs) {
            assertEquals(leg.vertices.size(), leg.vertexProgress.length);
            float previous = -1f;
            for (float p : leg.vertexProgress) {
                assertTrue("progress must stay inside [0, 1], was " + p, p >= 0f && p <= 1f);
                assertTrue("progress must not run backwards, was " + p, p >= previous);
                previous = p;
            }
        }
        // The second leg resumes where the first left off, not back at zero.
        assertTrue("second trip should start past the first trip's end",
                legs.get(1).vertexProgress[0] >= legs.get(0).vertexProgress[
                        legs.get(0).vertexProgress.length - 1]);
    }

    @Test
    public void parkedStopsAppearOnlyAfterTheBreakIsPassed() {
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(1000, 0d, 0d),
                new JourneyTimeline.Point(1060, 0d, 0.01),
                new JourneyTimeline.Point(4660, 0d, 0.05),
                new JourneyTimeline.Point(4720, 0d, 0.06)), 1800);
        RoutedJourney journey = RoutedJourney.of(timeline, Arrays.asList(bentRoute(), null, null));

        assertTrue("a break still ahead must not be marked", journey.parkedStopsAt(1030).isEmpty());
        assertTrue("a break still ahead must not be marked", journey.parkedStopsAt(1059).isEmpty());

        List<double[]> stops = journey.parkedStopsAt(4700);
        assertEquals(1, stops.size());
        assertEquals(0d, stops.get(0)[0], 1e-9);
        assertEquals(0.01, stops.get(0)[1], 1e-9);
    }

    @Test
    public void bearingFollowsTheDirectionOfTravel() {
        RoutedJourney east = RoutedJourney.of(timeline(1000, 1060),
                Collections.singletonList(bentRoute()));
        assertEquals(90d, east.bearingAt(1030, -1d), 0.5d);

        JourneyTimeline northwards = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(1000, 0d, 0d),
                new JourneyTimeline.Point(1060, 0.01, 0d)), 1800);
        RoutedJourney north = RoutedJourney.of(northwards, Collections.singletonList(null));

        assertEquals(0d, north.bearingAt(1030, -1d), 0.5d);
    }

    @Test
    public void bearingWorksBeforeTheFirstAndAfterTheLastPing() {
        RoutedJourney journey = RoutedJourney.of(timeline(1000, 1060),
                Collections.singletonList(bentRoute()));

        assertEquals(90d, journey.bearingAt(0, 77d), 0.5d);
        assertEquals(90d, journey.bearingAt(5000, 77d), 0.5d);
    }

    @Test
    public void bearingNeverBridgesAParkedBreak() {
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(1000, 0d, 0d),
                new JourneyTimeline.Point(1060, 0d, 0.01),
                new JourneyTimeline.Point(4660, 0d, 0.05),
                new JourneyTimeline.Point(4720, 0d, 0.06)), 1800);
        RoutedJourney journey = RoutedJourney.of(timeline, Arrays.asList(bentRoute(), null, null));

        // Both drives run east; a sample taken across the parked gap would point north.
        assertEquals(90d, journey.bearingAt(4700, -1d), 0.5d);
        assertEquals(0, journey.tripIndexAt(1030));
        assertEquals(1, journey.tripIndexAt(4700));
    }

    @Test
    public void aParkedLegKeepsTheFallbackHeading() {
        JourneyTimeline parked = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(1000, 0d, 0d),
                new JourneyTimeline.Point(1060, 0d, 0d)), 1800);
        RoutedJourney journey = RoutedJourney.of(parked, Collections.singletonList(null));

        assertEquals(123d, journey.bearingAt(1030, 123d), 1e-9);
    }

    @Test
    public void anEmptyJourneyFallsBackToTheGivenHeading() {
        RoutedJourney journey = RoutedJourney.of(
                JourneyTimeline.of(Collections.<JourneyTimeline.Point>emptyList(), 1800), null);

        assertEquals(42d, journey.bearingAt(0, 42d), 1e-9);
        assertEquals(0, journey.tripIndexAt(0));
    }
}
