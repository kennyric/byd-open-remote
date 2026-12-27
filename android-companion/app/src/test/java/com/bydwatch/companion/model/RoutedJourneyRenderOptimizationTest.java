package com.bydwatch.companion.model;

import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * Contract tests for the {@link RoutedJourney} render optimization:
 * <ol>
 *   <li>completed {@link RoutedJourney.TrailLeg} progress data is reused across repeated
 *       {@link RoutedJourney#partialTrailLegsAt(double)} calls;</li>
 *   <li>a cumulative active-span {@code double[]} index is constructed once and reused;</li>
 *   <li>{@link RoutedJourney#timestampAtPlaybackProgress(double)} matches the existing linear
 *       formula exactly at boundaries, clamped/out-of-range inputs, and zero-duration connected
 *       legs;</li>
 *   <li>{@link RoutedJourney#speedKmhAt(double)} preserves first-match semantics at leg ends,
 *       parked gaps, and non-finite inputs, while preserving trip breaks.</li>
 * </ol>
 */
public class RoutedJourneyRenderOptimizationTest {

    private static final int FIXTURE_EDGE_COUNT = 387;
    private static final int FIXTURE_TRIP_COUNT = 33;
    private static final long BASE_TS = 1_700_000_000L;
    private static final long BREAK_GAP_SECONDS = JourneyTimeline.DEFAULT_GAP_SECONDS + 600L;

    @Test
    public void completedTrailLegProgressDataIsReusedAcrossRepeatedCallsAndPreservesTripBreaks() {
        Fixture fixture = buildLargeFixture();
        RoutedJourney journey = fixture.journey;

        assertEquals(FIXTURE_EDGE_COUNT, journey.legCount());
        assertEquals(FIXTURE_TRIP_COUNT - 1, journey.parkedStopsAt(journey.endTs()).size());

        List<RoutedJourney.TrailLeg> first = journey.partialTrailLegsAt(journey.endTs());
        List<RoutedJourney.TrailLeg> second = journey.partialTrailLegsAt(journey.endTs());

        assertEquals(FIXTURE_EDGE_COUNT, first.size());
        assertEquals(FIXTURE_EDGE_COUNT, second.size());

        double[] activeStarts = new double[FIXTURE_EDGE_COUNT];
        double[] activeEnds = new double[FIXTURE_EDGE_COUNT];
        double totalActive = fixture.cumulativeInclusive[FIXTURE_EDGE_COUNT - 1];
        double accum = 0d;
        for (int i = 0; i < FIXTURE_EDGE_COUNT; i++) {
            double span = fixture.spans[i];
            activeStarts[i] = accum / totalActive;
            activeEnds[i] = (accum + span) / totalActive;
            accum += span;
        }

        int distinctTrips = 0;
        int prevTrip = -1;
        for (int i = 0; i < FIXTURE_EDGE_COUNT; i++) {
            RoutedJourney.TrailLeg a = first.get(i);
            RoutedJourney.TrailLeg b = second.get(i);
            assertSame("Completed TrailLeg vertexProgress array must be reused for leg " + i,
                    a.vertexProgress, b.vertexProgress);
            assertSame("Completed TrailLeg vertices list must be reused for leg " + i,
                    a.vertices, b.vertices);
            assertEquals("Unexpected tripIndex for leg " + i, fixture.expectedTripIndices[i],
                    a.tripIndex);
            assertEquals("Repeated call must keep tripIndex for leg " + i, a.tripIndex,
                    b.tripIndex);

            if (a.tripIndex != prevTrip) {
                assertEquals(prevTrip + 1, a.tripIndex);
                distinctTrips++;
                prevTrip = a.tripIndex;
            }

            float[] expectedProgress = expectedFullVertexProgress(
                    a.vertices, activeStarts[i], activeEnds[i]);
            assertArrayEquals("vertexProgress mismatch for leg " + i,
                    expectedProgress, a.vertexProgress, 0f);
        }
        assertEquals(FIXTURE_TRIP_COUNT, distinctTrips);

        // Mid-journey call must reuse completed legs' progress arrays and preserve trip breaks.
        int activeLegIndex = 200;
        RoutedJourney.LegInfo activeLeg = fixture.legInfos.get(activeLegIndex);
        double midTs = activeLeg.t0 + (activeLeg.t1 - activeLeg.t0) * 0.5d;
        List<RoutedJourney.TrailLeg> partial = journey.partialTrailLegsAt(midTs);

        assertEquals(activeLegIndex + 1, partial.size());
        for (int i = 0; i < activeLegIndex; i++) {
            assertSame("Completed prefix leg " + i + " must reuse cached vertexProgress",
                    first.get(i).vertexProgress, partial.get(i).vertexProgress);
            assertEquals(fixture.expectedTripIndices[i], partial.get(i).tripIndex);
        }
        RoutedJourney.TrailLeg inProgress = partial.get(activeLegIndex);
        assertEquals(fixture.expectedTripIndices[activeLegIndex], inProgress.tripIndex);
        assertTrue(inProgress.vertexProgress.length >= 2);
        assertEquals((float) activeStarts[activeLegIndex], inProgress.vertexProgress[0], 0f);
        double expectedMidProgress = activeStarts[activeLegIndex]
                + (activeEnds[activeLegIndex] - activeStarts[activeLegIndex]) * 0.5d;
        assertEquals((float) expectedMidProgress,
                inProgress.vertexProgress[inProgress.vertexProgress.length - 1], 0f);
    }

    @Test
    public void zeroLengthCompletedLegReusesProgressAndMatchesFallbackEndpoints() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        points.add(new JourneyTimeline.Point(1000L, -6.2000d, 106.8000d));
        points.add(new JourneyTimeline.Point(1030L, -6.2000d, 106.8000d));
        points.add(new JourneyTimeline.Point(1090L, -6.2050d, 106.8050d));

        List<List<double[]>> routes = new ArrayList<>();
        List<double[]> stationary = new ArrayList<>();
        stationary.add(new double[]{-6.2000d, 106.8000d});
        stationary.add(new double[]{-6.2000d, 106.8000d});
        stationary.add(new double[]{-6.2000d, 106.8000d});
        routes.add(stationary);
        routes.add(null);

        RoutedJourney journey = RoutedJourney.of(
                JourneyTimeline.of(points, JourneyTimeline.DEFAULT_GAP_SECONDS), routes);

        List<RoutedJourney.TrailLeg> first = journey.partialTrailLegsAt(journey.endTs());
        List<RoutedJourney.TrailLeg> second = journey.partialTrailLegsAt(journey.endTs());

        assertEquals(2, first.size());
        assertSame("Zero-length completed TrailLeg vertexProgress must be reused",
                first.get(0).vertexProgress, second.get(0).vertexProgress);
        assertSame("Subsequent completed TrailLeg vertexProgress must be reused",
                first.get(1).vertexProgress, second.get(1).vertexProgress);

        float[] expectedZeroLen = new float[]{0f, 30f / 90f, 30f / 90f};
        assertArrayEquals(expectedZeroLen, first.get(0).vertexProgress, 0f);
    }

    @Test
    public void cumulativeActiveSpanIndexIsConstructedOnceAndReused()
            throws IllegalAccessException {
        Fixture fixture = buildLargeFixture();
        RoutedJourney journey = fixture.journey;

        Field indexField = findCumulativeActiveSpanIndexField(
                journey, fixture.cumulativeExclusive, fixture.cumulativeInclusive);
        assertNotNull(
                "Expected RoutedJourney to declare a cumulative active-span double[] index field "
                        + "matching the legs' cumulative Math.max(1d, t1 - t0) spans (length "
                        + FIXTURE_EDGE_COUNT + " or " + (FIXTURE_EDGE_COUNT + 1)
                        + "), but none was found.",
                indexField);

        double[] initial = (double[]) indexField.get(journey);
        assertNotNull("Cumulative active-span index '" + indexField.getName()
                + "' must be initialized during construction.", initial);

        // Exercise progress mapping, speed lookup, and trail building across repeated calls.
        journey.timestampAtPlaybackProgress(-0.5d);
        journey.timestampAtPlaybackProgress(0d);
        journey.timestampAtPlaybackProgress(0.25d);
        journey.timestampAtPlaybackProgress(0.5d);
        journey.timestampAtPlaybackProgress(0.75d);
        journey.timestampAtPlaybackProgress(1d);
        journey.timestampAtPlaybackProgress(1.5d);
        journey.speedKmhAt(journey.startTs());
        journey.speedKmhAt(journey.endTs());
        journey.partialTrailLegsAt(journey.endTs());
        journey.partialTrailLegsAt(journey.endTs());

        double[] afterLookups = (double[]) indexField.get(journey);
        assertSame(
                "Cumulative active-span index field '" + indexField.getName()
                        + "' must be constructed once and reused across repeated lookups.",
                initial, afterLookups);
    }

    @Test
    public void timestampAtPlaybackProgressMatchesLinearFormulaOnLargeFixture() {
        Fixture fixture = buildLargeFixture();
        RoutedJourney journey = fixture.journey;
        List<RoutedJourney.LegInfo> legs = fixture.legInfos;
        double totalActive = fixture.cumulativeInclusive[FIXTURE_EDGE_COUNT - 1];

        double[] clampedInputs = {
                Double.NEGATIVE_INFINITY, -Double.MAX_VALUE, -10d, -0.001d, -Double.MIN_VALUE,
                0d, 1d, 1.001d, 10d, Double.MAX_VALUE, Double.POSITIVE_INFINITY
        };
        for (double p : clampedInputs) {
            assertEquals("Clamped/boundary mismatch at progress=" + p,
                    expectedTimestampAtPlaybackProgress(legs, p),
                    journey.timestampAtPlaybackProgress(p),
                    0d);
        }

        double accum = 0d;
        for (int i = 0; i < legs.size(); i++) {
            double span = fixture.spans[i];
            double startP = accum / totalActive;
            double midP = (accum + span * 0.5d) / totalActive;
            double endP = (accum + span) / totalActive;

            double[] samples = {
                    startP,
                    startP > 0d ? Math.nextDown(startP) : 0d,
                    startP < 1d ? Math.nextUp(startP) : 1d,
                    midP,
                    endP > 0d ? Math.nextDown(endP) : 0d,
                    endP,
                    endP < 1d ? Math.nextUp(endP) : 1d
            };
            for (double p : samples) {
                assertEquals("Linear formula mismatch near leg " + i + " at progress=" + p,
                        expectedTimestampAtPlaybackProgress(legs, p),
                        journey.timestampAtPlaybackProgress(p),
                        0d);
            }
            accum += span;
        }
    }

    @Test
    public void timestampAtPlaybackProgressMatchesLinearFormulaForZeroDurationConnectedLegs() {
        SpeedBoundaryFixture fixture = buildSpeedAndZeroDurationFixture();
        RoutedJourney journey = fixture.journey;
        List<RoutedJourney.LegInfo> legs = journey.legs();

        assertEquals(6, legs.size());
        // Spans: 1 (zero), 60, 1 (zero), 120, 50, 1 (zero) => totalActive = 233.
        double totalActive = 233d;

        double[] extraInputs = {
                Double.NEGATIVE_INFINITY, -1d, -1e-9d, 0d, 1d, 1d + 1e-9d, 2d,
                Double.POSITIVE_INFINITY
        };
        for (double p : extraInputs) {
            assertEquals("Zero-duration fixture mismatch at progress=" + p,
                    expectedTimestampAtPlaybackProgress(legs, p),
                    journey.timestampAtPlaybackProgress(p),
                    0d);
        }

        for (int unit = 0; unit <= (int) totalActive; unit++) {
            double boundary = unit / totalActive;
            double half = Math.min(1d, (unit + 0.5d) / totalActive);
            assertEquals("Boundary mismatch at unit=" + unit,
                    expectedTimestampAtPlaybackProgress(legs, boundary),
                    journey.timestampAtPlaybackProgress(boundary),
                    0d);
            assertEquals("Half-unit mismatch at unit=" + unit,
                    expectedTimestampAtPlaybackProgress(legs, half),
                    journey.timestampAtPlaybackProgress(half),
                    0d);
            if (boundary > 0d) {
                double below = Math.nextDown(boundary);
                assertEquals("Just-below boundary mismatch at unit=" + unit,
                        expectedTimestampAtPlaybackProgress(legs, below),
                        journey.timestampAtPlaybackProgress(below),
                        0d);
            }
            if (boundary < 1d) {
                double above = Math.nextUp(boundary);
                assertEquals("Just-above boundary mismatch at unit=" + unit,
                        expectedTimestampAtPlaybackProgress(legs, above),
                        journey.timestampAtPlaybackProgress(above),
                        0d);
            }
        }

        // Zero-duration connected legs stay in the same trip; the parked break advances tripIndex.
        assertEquals(0, legs.get(0).tripIndex);
        assertEquals(0, legs.get(1).tripIndex);
        assertEquals(0, legs.get(2).tripIndex);
        assertEquals(0, legs.get(3).tripIndex);
        assertEquals(1, legs.get(4).tripIndex);
        assertEquals(1, legs.get(5).tripIndex);
        assertEquals(1, journey.parkedStopsAt(journey.endTs()).size());
    }

    @Test
    public void timestampAtPlaybackProgressHandlesEmptyAndSingleLegJourneys() {
        RoutedJourney empty = RoutedJourney.of(
                JourneyTimeline.of(Collections.emptyList(), JourneyTimeline.DEFAULT_GAP_SECONDS),
                Collections.emptyList());

        for (double p : new double[]{Double.NEGATIVE_INFINITY, -1d, 0d, 0.5d, 1d, 2d,
                Double.POSITIVE_INFINITY}) {
            assertEquals(0d, empty.timestampAtPlaybackProgress(p), 0d);
            assertEquals(0d, empty.speedKmhAt(p), 0d);
        }
        assertEquals(0d, empty.speedKmhAt(Double.NaN), 0d);

        List<JourneyTimeline.Point> normalPoints = new ArrayList<>();
        normalPoints.add(new JourneyTimeline.Point(500L, -6.20d, 106.80d));
        normalPoints.add(new JourneyTimeline.Point(560L, -6.21d, 106.81d));
        RoutedJourney single = RoutedJourney.of(
                JourneyTimeline.of(normalPoints, JourneyTimeline.DEFAULT_GAP_SECONDS), null);

        assertEquals(500d, single.timestampAtPlaybackProgress(Double.NEGATIVE_INFINITY), 0d);
        assertEquals(500d, single.timestampAtPlaybackProgress(-1d), 0d);
        assertEquals(500d, single.timestampAtPlaybackProgress(0d), 0d);
        assertEquals(515d, single.timestampAtPlaybackProgress(0.25d), 0d);
        assertEquals(560d, single.timestampAtPlaybackProgress(1d), 0d);
        assertEquals(560d, single.timestampAtPlaybackProgress(2d), 0d);
        assertEquals(560d, single.timestampAtPlaybackProgress(Double.POSITIVE_INFINITY), 0d);

        List<JourneyTimeline.Point> zeroPoints = new ArrayList<>();
        zeroPoints.add(new JourneyTimeline.Point(700L, -6.20d, 106.80d));
        zeroPoints.add(new JourneyTimeline.Point(700L, -6.21d, 106.81d));
        RoutedJourney singleZero = RoutedJourney.of(
                JourneyTimeline.of(zeroPoints, JourneyTimeline.DEFAULT_GAP_SECONDS), null);

        assertEquals(700d, singleZero.timestampAtPlaybackProgress(-1d), 0d);
        assertEquals(700d, singleZero.timestampAtPlaybackProgress(0d), 0d);
        assertEquals(700d, singleZero.timestampAtPlaybackProgress(0.5d), 0d);
        assertEquals(700d, singleZero.timestampAtPlaybackProgress(1d), 0d);
        assertEquals(700d, singleZero.timestampAtPlaybackProgress(2d), 0d);
    }

    @Test
    public void speedKmhAtPreservesFirstMatchSemanticsAtEndsGapsAndNonFiniteInputs() {
        SpeedBoundaryFixture fixture = buildSpeedAndZeroDurationFixture();
        RoutedJourney journey = fixture.journey;
        double[] s = fixture.expectedSpeeds;

        // Sanity: all 6 leg speeds are distinct so first-match assertions are unambiguous.
        for (int i = 0; i < s.length; i++) {
            for (int j = i + 1; j < s.length; j++) {
                assertTrue("Fixture speeds " + i + " and " + j + " must differ",
                        Math.abs(s[i] - s[j]) > 1d);
            }
        }

        // Before start and at leg 0's end (touching leg 1's start) -> leg 0 (first match).
        assertEquals(s[0], journey.speedKmhAt(-100d), 0d);
        assertEquals(s[0], journey.speedKmhAt(999d), 0d);
        assertEquals(s[0], journey.speedKmhAt(1000d), 0d);

        // Inside leg 1 and at leg 1's end (touching zero-duration leg 2 and leg 3) -> leg 1.
        assertEquals(s[1], journey.speedKmhAt(Math.nextUp(1000d)), 0d);
        assertEquals(s[1], journey.speedKmhAt(1030d), 0d);
        assertEquals(s[1], journey.speedKmhAt(1060d), 0d);

        // Strictly after 1060 skips both leg 1 and zero-duration leg 2 -> matches leg 3.
        assertEquals(s[3], journey.speedKmhAt(Math.nextUp(1060d)), 0d);
        assertEquals(s[3], journey.speedKmhAt(1180d), 0d);

        // Inside the parked gap (1180 < ts < 4000) -> next leg (leg 4), not 0.
        assertEquals(s[4], journey.speedKmhAt(Math.nextUp(1180d)), 0d);
        assertEquals(s[4], journey.speedKmhAt(1181d), 0d);
        assertEquals(s[4], journey.speedKmhAt(2500d), 0d);
        assertEquals(s[4], journey.speedKmhAt(3999d), 0d);

        // Leg 4 through its end (touching trailing zero-duration leg 5) -> leg 4 (first match).
        assertEquals(s[4], journey.speedKmhAt(4000d), 0d);
        assertEquals(s[4], journey.speedKmhAt(4025d), 0d);
        assertEquals(s[4], journey.speedKmhAt(4050d), 0d);

        // Past the final leg -> 0.
        assertEquals(0d, journey.speedKmhAt(Math.nextUp(4050d)), 0d);
        assertEquals(0d, journey.speedKmhAt(4051d), 0d);

        // Non-finite inputs match the existing `if (ts > leg.t1) continue;` scan semantics.
        assertEquals(s[0], journey.speedKmhAt(Double.NEGATIVE_INFINITY), 0d);
        assertEquals(0d, journey.speedKmhAt(Double.POSITIVE_INFINITY), 0d);
        assertEquals(s[0], journey.speedKmhAt(Double.NaN), 0d);
    }

    @Test
    public void speedKmhAtMatchesLinearScanOnLargeFixtureAcrossBoundariesBreaksAndNonFiniteInputs() {
        Fixture fixture = buildLargeFixture();
        RoutedJourney journey = fixture.journey;
        List<RoutedJourney.LegInfo> legs = fixture.legInfos;

        assertEquals(fixture.expectedSpeeds[0], journey.speedKmhAt(Double.NEGATIVE_INFINITY), 0d);
        assertEquals(fixture.expectedSpeeds[0], journey.speedKmhAt(Double.NaN), 0d);
        assertEquals(0d, journey.speedKmhAt(Double.POSITIVE_INFINITY), 0d);
        assertEquals(fixture.expectedSpeeds[0], journey.speedKmhAt(journey.startTs() - 10d), 0d);
        assertEquals(0d, journey.speedKmhAt(journey.endTs() + 10d), 0d);

        for (int i = 0; i < legs.size(); i++) {
            RoutedJourney.LegInfo leg = legs.get(i);
            assertEquals("Speed at leg " + i + " end must keep first-match semantics",
                    fixture.expectedSpeeds[i], journey.speedKmhAt(leg.t1), 0d);
            assertEquals("Speed at leg " + i + " midpoint mismatch",
                    fixture.expectedSpeeds[i],
                    journey.speedKmhAt(leg.t0 + (leg.t1 - leg.t0) * 0.5d),
                    0d);
            if (i + 1 < legs.size()) {
                RoutedJourney.LegInfo next = legs.get(i + 1);
                if (next.t0 > leg.t1) {
                    double gapMid = leg.t1 + (next.t0 - leg.t1) * 0.5d;
                    assertEquals("Speed inside parked gap after leg " + i + " must match next leg",
                            fixture.expectedSpeeds[i + 1], journey.speedKmhAt(gapMid), 0d);
                    assertEquals("tripIndex inside parked gap must stay aligned with next leg",
                            fixture.expectedTripIndices[i + 1], journey.tripIndexAt(gapMid));
                }
            }
        }
    }

    private static double expectedTimestampAtPlaybackProgress(List<RoutedJourney.LegInfo> legs,
                                                              double progress) {
        if (legs.isEmpty()) return 0d;
        double p = Math.max(0d, Math.min(1d, progress));
        if (legs.size() == 1) {
            RoutedJourney.LegInfo only = legs.get(0);
            return only.t0 + (only.t1 - only.t0) * p;
        }
        double totalActive = 0d;
        double[] spans = new double[legs.size()];
        for (int i = 0; i < legs.size(); i++) {
            RoutedJourney.LegInfo leg = legs.get(i);
            spans[i] = Math.max(1d, leg.t1 - leg.t0);
            totalActive += spans[i];
        }
        if (totalActive <= 0d) return legs.get(0).t0;
        double target = p * totalActive;
        double accum = 0d;
        for (int i = 0; i < legs.size(); i++) {
            RoutedJourney.LegInfo leg = legs.get(i);
            if (target <= accum + spans[i] || i == legs.size() - 1) {
                double f = Math.max(0d, Math.min(1d, (target - accum) / spans[i]));
                return leg.t0 + (leg.t1 - leg.t0) * f;
            }
            accum += spans[i];
        }
        return legs.get(legs.size() - 1).t1;
    }

    private static float[] expectedFullVertexProgress(List<RoutedJourney.Vertex> vertices,
                                                      double activeStart, double activeEnd) {
        int count = vertices.size();
        double[] cumulative = new double[count];
        double total = 0d;
        for (int i = 1; i < count; i++) {
            RoutedJourney.Vertex a = vertices.get(i - 1);
            RoutedJourney.Vertex b = vertices.get(i);
            total += LocationMath.distanceMeters(a.lat, a.lng, b.lat, b.lng);
            cumulative[i] = total;
        }
        float[] progress = new float[count];
        for (int i = 0; i < count; i++) {
            if (total <= 0d) {
                progress[i] = (float) (i == 0 ? activeStart : activeEnd);
            } else {
                double distFrac = Math.max(0d, Math.min(1d, cumulative[i] / total));
                progress[i] = (float) (activeStart + (activeEnd - activeStart) * distFrac);
            }
        }
        return progress;
    }

    private static Field findCumulativeActiveSpanIndexField(RoutedJourney journey,
                                                           double[] expectedExclusive,
                                                           double[] expectedInclusive)
            throws IllegalAccessException {
        for (Field field : RoutedJourney.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) continue;
            if (field.getType() != double[].class) continue;
            field.setAccessible(true);
            double[] value = (double[]) field.get(journey);
            if (value == null) continue;
            if (matchesWithin(value, expectedInclusive, 1e-9d)
                    || matchesWithin(value, expectedExclusive, 1e-9d)) {
                return field;
            }
        }
        return null;
    }

    private static boolean matchesWithin(double[] actual, double[] expected, double tol) {
        if (actual.length != expected.length) return false;
        for (int i = 0; i < actual.length; i++) {
            if (Math.abs(actual[i] - expected[i]) > tol) return false;
        }
        return true;
    }

    private static double polylineMeters(List<double[]> geometry) {
        double total = 0d;
        for (int i = 1; i < geometry.size(); i++) {
            double[] a = geometry.get(i - 1);
            double[] b = geometry.get(i);
            total += LocationMath.distanceMeters(a[0], a[1], b[0], b[1]);
        }
        return total;
    }

    private static Fixture buildLargeFixture() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        List<List<double[]>> routes = new ArrayList<>();
        double[] spans = new double[FIXTURE_EDGE_COUNT];
        double[] cumulativeInclusive = new double[FIXTURE_EDGE_COUNT];
        double[] cumulativeExclusive = new double[FIXTURE_EDGE_COUNT + 1];
        double[] expectedSpeeds = new double[FIXTURE_EDGE_COUNT];
        int[] expectedTripIndices = new int[FIXTURE_EDGE_COUNT];

        long ts = BASE_TS;
        double lat = -6.2000d;
        double lng = 106.8000d;
        int edgeIndex = 0;
        double accum = 0d;

        for (int trip = 0; trip < FIXTURE_TRIP_COUNT; trip++) {
            int edgesInTrip = 11 + (trip < 24 ? 1 : 0);
            if (trip > 0) {
                ts += BREAK_GAP_SECONDS;
                lat += 0.0150d;
                lng += 0.0120d;
                routes.add(null); // disconnected break between trips
            }
            points.add(new JourneyTimeline.Point(ts, lat, lng));

            for (int e = 0; e < edgesInTrip; e++) {
                long duration = 20L + ((edgeIndex * 17L) % 90L);
                int vertexCount = 3 + (edgeIndex % 4);
                double dLat = 0.0004d + (edgeIndex % 5) * 0.00015d;
                double dLng = 0.0003d + (edgeIndex % 7) * 0.00010d;

                List<double[]> geometry = new ArrayList<>(vertexCount);
                for (int v = 0; v < vertexCount; v++) {
                    double frac = v / (double) (vertexCount - 1);
                    double wiggle = (v > 0 && v < vertexCount - 1) ? 0.00008d * ((v % 2 == 0) ? 1d : -1d) : 0d;
                    geometry.add(new double[]{lat + dLat * frac + wiggle, lng + dLng * frac});
                }

                ts += duration;
                lat += dLat;
                lng += dLng;
                points.add(new JourneyTimeline.Point(ts, lat, lng));
                routes.add(geometry);

                double span = Math.max(1d, duration);
                spans[edgeIndex] = span;
                accum += span;
                cumulativeInclusive[edgeIndex] = accum;
                cumulativeExclusive[edgeIndex + 1] = accum;
                expectedSpeeds[edgeIndex] = polylineMeters(geometry) / span * 3.6d;
                expectedTripIndices[edgeIndex] = trip;
                edgeIndex++;
            }
        }

        assertEquals(FIXTURE_EDGE_COUNT, edgeIndex);
        JourneyTimeline timeline = JourneyTimeline.of(points, JourneyTimeline.DEFAULT_GAP_SECONDS);
        assertEquals(FIXTURE_TRIP_COUNT, timeline.legCount());
        RoutedJourney journey = RoutedJourney.of(timeline, routes);

        return new Fixture(journey, journey.legs(), spans, cumulativeExclusive,
                cumulativeInclusive, expectedSpeeds, expectedTripIndices);
    }

    private static SpeedBoundaryFixture buildSpeedAndZeroDurationFixture() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        List<List<double[]>> routes = new ArrayList<>();

        double[][] coords = {
                {-6.2000d, 106.8000d},
                {-6.2002d, 106.8000d}, // leg 0: [1000, 1000], span 1s, ~22 m
                {-6.2022d, 106.8000d}, // leg 1: [1000, 1060], span 60s, ~222 m
                {-6.2023d, 106.8000d}, // leg 2: [1060, 1060], span 1s, ~11 m
                {-6.2113d, 106.8000d}, // leg 3: [1060, 1180], span 120s, ~1000 m
                {-6.2500d, 106.8500d}, // parked break to trip 1 start at 4000
                {-6.2555d, 106.8500d}, // leg 4: [4000, 4050], span 50s, ~611 m
                {-6.2558d, 106.8500d}  // leg 5: [4050, 4050], span 1s, ~33 m
        };
        long[] timestamps = {1000L, 1000L, 1060L, 1060L, 1180L, 4000L, 4050L, 4050L};
        double[] expectedSpeeds = new double[6];

        for (int i = 0; i < timestamps.length; i++) {
            points.add(new JourneyTimeline.Point(timestamps[i], coords[i][0], coords[i][1]));
        }

        int legIdx = 0;
        for (int i = 1; i < timestamps.length; i++) {
            long gap = timestamps[i] - timestamps[i - 1];
            if (gap > JourneyTimeline.DEFAULT_GAP_SECONDS) {
                routes.add(null);
                continue;
            }
            List<double[]> geometry = new ArrayList<>(2);
            geometry.add(new double[]{coords[i - 1][0], coords[i - 1][1]});
            geometry.add(new double[]{coords[i][0], coords[i][1]});
            routes.add(geometry);
            double span = Math.max(1d, gap);
            expectedSpeeds[legIdx++] = polylineMeters(geometry) / span * 3.6d;
        }

        JourneyTimeline timeline = JourneyTimeline.of(points, JourneyTimeline.DEFAULT_GAP_SECONDS);
        RoutedJourney journey = RoutedJourney.of(timeline, routes);
        return new SpeedBoundaryFixture(journey, expectedSpeeds);
    }

    private static final class Fixture {
        final RoutedJourney journey;
        final List<RoutedJourney.LegInfo> legInfos;
        final double[] spans;
        final double[] cumulativeExclusive;
        final double[] cumulativeInclusive;
        final double[] expectedSpeeds;
        final int[] expectedTripIndices;

        Fixture(RoutedJourney journey, List<RoutedJourney.LegInfo> legInfos, double[] spans,
                double[] cumulativeExclusive, double[] cumulativeInclusive,
                double[] expectedSpeeds, int[] expectedTripIndices) {
            this.journey = journey;
            this.legInfos = legInfos;
            this.spans = spans;
            this.cumulativeExclusive = cumulativeExclusive;
            this.cumulativeInclusive = cumulativeInclusive;
            this.expectedSpeeds = expectedSpeeds;
            this.expectedTripIndices = expectedTripIndices;
        }
    }

    private static final class SpeedBoundaryFixture {
        final RoutedJourney journey;
        final double[] expectedSpeeds;

        SpeedBoundaryFixture(RoutedJourney journey, double[] expectedSpeeds) {
            this.journey = journey;
            this.expectedSpeeds = expectedSpeeds;
        }
    }
}
