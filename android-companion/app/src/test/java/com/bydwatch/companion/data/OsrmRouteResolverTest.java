package com.bydwatch.companion.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.bydwatch.companion.model.LocationMath;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Endpoint bearings make OSRM leave and arrive the way the car was facing. When the car was parked,
 * that "facing" is just where it was left, which used to produce alley loops and wrong-street snaps.
 */
public class OsrmRouteResolverTest {

    private static final double LAT = -6.2000;
    private static final double LNG = 106.8000;
    private static final double LAT_METERS_PER_DEGREE = 111_320d;
    private static final double LNG_METERS_PER_DEGREE = 110_700d;

    /** A point south/east of the origin, in metres. */
    private static double[] at(double northMeters, double eastMeters) {
        return new double[]{
                LAT + northMeters / LAT_METERS_PER_DEGREE,
                LNG + eastMeters / LNG_METERS_PER_DEGREE};
    }

    /** Offsets of the trip end used by most cases: 280 m due south of the start. */
    private static final double[] END = at(-280d, 0d);

    private static List<double[]> route(double[]... points) {
        List<double[]> list = new ArrayList<>(points.length);
        Collections.addAll(list, points);
        return list;
    }

    /** A ~877 m zig-zag through side streets that still starts and ends on the two fixes. */
    private static List<double[]> alleyDetour() {
        return route(
                at(0d, 0d),
                at(-70d, 207.8d),
                at(-140d, 0d),
                at(-210d, 207.8d),
                END);
    }

    /** The plausible ~320 m road route between the same two fixes. */
    private static List<double[]> roadRoute() {
        return route(
                at(0d, 0d),
                at(-110d, 50d),
                at(-210d, -30d),
                END);
    }

    @Test
    public void flagsMissingAndDegenerateBearingRoutes() {
        assertTrue(OsrmRouteResolver.shouldCheckUnconstrained(
                null, LAT, LNG, END[0], END[1]));
        assertTrue(OsrmRouteResolver.shouldCheckUnconstrained(
                new ArrayList<>(), LAT, LNG, END[0], END[1]));
        assertTrue(OsrmRouteResolver.shouldCheckUnconstrained(
                route(at(0d, 0d)), LAT, LNG, END[0], END[1]));
    }

    @Test
    public void flagsMassiveAlleyDetourAgainstStraightLine() {
        List<double[]> detour = alleyDetour();
        double straight = LocationMath.distanceMeters(LAT, LNG, END[0], END[1]);

        assertTrue("fixture measures the reported 877 m detour, was "
                + OsrmRouteResolver.polylineMeters(detour),
                OsrmRouteResolver.polylineMeters(detour) > 850d);
        assertTrue("straight line is about 280 m, was " + straight, straight > 270d && straight < 290d);
        assertTrue(OsrmRouteResolver.shouldCheckUnconstrained(detour, LAT, LNG, END[0], END[1]));
    }

    @Test
    public void flagsDistantEndpointSnapEvenWhenLengthIsPlausible() {
        // The router could not start at the car: it snapped 150 m away, so the drive would be
        // drawn from the wrong street even though the total length looks fine.
        List<double[]> snapped = route(at(-150d, 0d), END);

        assertTrue(OsrmRouteResolver.maxEndpointDriftMeters(snapped, LAT, LNG, END[0], END[1]) > 120d);
        assertTrue(OsrmRouteResolver.shouldCheckUnconstrained(snapped, LAT, LNG, END[0], END[1]));
    }

    @Test
    public void acceptsNormalHighwayRouteConstrainedByBearings() {
        double[] tripEnd = at(-1000d, 0d);
        List<double[]> highway = route(at(0d, 0d), at(-500d, 20d), tripEnd);

        assertFalse(OsrmRouteResolver.shouldCheckUnconstrained(highway, LAT, LNG, tripEnd[0], tripEnd[1]));
    }

    @Test
    public void prefersUnconstrainedRouteOverAlleyLoop() {
        List<double[]> bearingRoute = alleyDetour();
        List<double[]> plainRoute = roadRoute();

        assertTrue(OsrmRouteResolver.polylineMeters(plainRoute) < 400d);
        assertSame(plainRoute, OsrmRouteResolver.choosePreferredRoute(
                bearingRoute, plainRoute, LAT, LNG, END[0], END[1]));
    }

    @Test
    public void prefersUnconstrainedRouteWhenBearingsSnapTheEndpoint() {
        // Bearings pushed the start 180 m away; the plain route is not much shorter but it does
        // begin where the car actually was.
        double[] tripEnd = END;
        List<double[]> bearingRoute = route(at(180d, 0d), tripEnd);
        List<double[]> plainRoute = route(
                at(0d, 0d),
                at(-130d, 90d),
                at(-260d, -60d),
                tripEnd);

        double bearingDist = OsrmRouteResolver.polylineMeters(bearingRoute);
        double plainDist = OsrmRouteResolver.polylineMeters(plainRoute);
        assertTrue("plain route is not dramatically shorter", plainDist >= bearingDist * 0.85d);
        assertTrue(OsrmRouteResolver.maxEndpointDriftMeters(
                bearingRoute, LAT, LNG, tripEnd[0], tripEnd[1]) > 120d);
        assertSame(plainRoute, OsrmRouteResolver.choosePreferredRoute(
                bearingRoute, plainRoute, LAT, LNG, tripEnd[0], tripEnd[1]));
    }

    @Test
    public void keepsBearingRouteWhenUnconstrainedIsNoBetter() {
        double[] tripEnd = at(-300d, 0d);
        List<double[]> bearingRoute = route(at(0d, 0d), at(-150d, 30d), tripEnd);
        List<double[]> plainRoute = route(at(0d, 0d), at(-145d, 10d), tripEnd);

        assertSame(bearingRoute, OsrmRouteResolver.choosePreferredRoute(
                bearingRoute, plainRoute, LAT, LNG, tripEnd[0], tripEnd[1]));
    }

    @Test
    public void rescuesNoRouteWithTheUnconstrainedRoute() {
        List<double[]> plainRoute = roadRoute();

        assertSame(plainRoute, OsrmRouteResolver.choosePreferredRoute(
                null, plainRoute, LAT, LNG, END[0], END[1]));
    }

    @Test
    public void rejectsUnconstrainedRouteThatSnapsFarFromTheFixes() {
        List<double[]> snapped = route(at(210d, 0d), at(-80d, 0d));

        assertNull(OsrmRouteResolver.choosePreferredRoute(
                null, snapped, LAT, LNG, END[0], END[1]));
    }

    @Test
    public void fallsBackToTheBearingRouteWhenUnconstrainedFailed() {
        List<double[]> bearingRoute = roadRoute();

        assertSame(bearingRoute, OsrmRouteResolver.choosePreferredRoute(
                bearingRoute, null, LAT, LNG, END[0], END[1]));
        assertSame(bearingRoute, OsrmRouteResolver.choosePreferredRoute(
                bearingRoute, route(at(0d, 0d)), LAT, LNG, END[0], END[1]));
    }

    @Test
    public void flagsRateLimitAndServerErrorsAsRetryable() {
        assertTrue(OsrmRouteResolver.isRetryableStatus(429));
        assertTrue(OsrmRouteResolver.isRetryableStatus(500));
        assertTrue(OsrmRouteResolver.isRetryableStatus(503));

        assertFalse(OsrmRouteResolver.isRetryableStatus(200));
        assertFalse(OsrmRouteResolver.isRetryableStatus(400));
        assertFalse(OsrmRouteResolver.isRetryableStatus(404));
    }

    @Test
    public void parseMultiLegConcatenatesStepsAndDeduplicatesBoundaryVertices() {
        String json = "{\"routes\":[{\"legs\":["
                + "{\"steps\":["
                + "{\"geometry\":{\"coordinates\":[[106.80,-6.20],[106.81,-6.21]]}},"
                + "{\"geometry\":{\"coordinates\":[[106.81,-6.21],[106.82,-6.22]]}}"
                + "]},"
                + "{\"steps\":["
                + "{\"geometry\":{\"coordinates\":[[106.82,-6.22],[106.83,-6.23],[106.84,-6.24]]}}"
                + "]}"
                + "]}]}";

        List<List<double[]>> parsed = OsrmRouteResolver.parseMultiLeg(json, 2);

        assertNotNull(parsed);
        assertEquals(2, parsed.size());

        // The shared vertex between the two steps belongs to the leg once, not twice.
        assertEquals(3, parsed.get(0).size());
        assertEquals(-6.20d, parsed.get(0).get(0)[0], 1e-9d);
        assertEquals(106.80d, parsed.get(0).get(0)[1], 1e-9d);
        assertEquals(-6.21d, parsed.get(0).get(1)[0], 1e-9d);
        assertEquals(106.81d, parsed.get(0).get(1)[1], 1e-9d);
        assertEquals(-6.22d, parsed.get(0).get(2)[0], 1e-9d);
        assertEquals(106.82d, parsed.get(0).get(2)[1], 1e-9d);

        assertEquals(3, parsed.get(1).size());
        assertEquals(-6.22d, parsed.get(1).get(0)[0], 1e-9d);
        assertEquals(106.82d, parsed.get(1).get(0)[1], 1e-9d);
        assertEquals(-6.24d, parsed.get(1).get(2)[0], 1e-9d);
        assertEquals(106.84d, parsed.get(1).get(2)[1], 1e-9d);
    }

    @Test
    public void parseMultiLegReturnsNullOnLegCountMismatchOrMalformedJson() {
        String oneLeg = "{\"routes\":[{\"legs\":[{\"steps\":["
                + "{\"geometry\":{\"coordinates\":[[106.80,-6.20],[106.81,-6.21]]}}"
                + "]}]}]}";

        assertNull(OsrmRouteResolver.parseMultiLeg(oneLeg, 2));
        assertNull(OsrmRouteResolver.parseMultiLeg("not json", 1));
        assertNull(OsrmRouteResolver.parseMultiLeg(null, 1));
        assertNull(OsrmRouteResolver.parseMultiLeg(oneLeg, 0));
    }

    @Test
    public void retryDelayMsUsesExponentialBackoffAndRespectsClampedRetryAfter() {
        assertEquals(500L, OsrmRouteResolver.retryDelayMs(1, null));
        assertEquals(1500L, OsrmRouteResolver.retryDelayMs(2, null));

        assertEquals(300L, OsrmRouteResolver.retryDelayMs(1, "0.1"));
        assertEquals(2000L, OsrmRouteResolver.retryDelayMs(1, "2"));
        assertEquals(5000L, OsrmRouteResolver.retryDelayMs(1, "120"));
        assertEquals(1500L, OsrmRouteResolver.retryDelayMs(2, "invalid-http-date"));
    }
}
