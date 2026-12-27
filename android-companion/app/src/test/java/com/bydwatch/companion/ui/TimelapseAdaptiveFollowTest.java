package com.bydwatch.companion.ui;

import android.content.Context;
import android.graphics.RectF;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;

import com.bydwatch.companion.R;
import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.RoutedJourney;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(qualifiers = "en")
public class TimelapseAdaptiveFollowTest {
    private static final int FPS = TimelapseExporter.FPS;
    private static final int FRAMES = 15 * FPS;
    private static final double EPS = 1e-8;
    private static final double PIXEL_EPS = 0.001d;
    private static final int W = TimelapseExporter.WIDTH;
    private static final int H = TimelapseExporter.HEIGHT;
    private static final double ANCHOR_X = 0.50d * W;
    private static final double ANCHOR_Y = 0.43d * H;
    private static final double SAFE_LEFT = 0.14d * W;
    private static final double SAFE_RIGHT = 0.86d * W;
    private static final double SAFE_TOP = 0.18d * H;
    private static final double SAFE_BOTTOM = 0.66d * H;
    private static final long SEVEN_DAYS = 7L * 24 * 60 * 60;
    private static final int SYNTHETIC_TRIPS = 38;
    private static final long SYNTHETIC_ACTIVE_SECONDS = 90_247L;
    private static final FollowCamera.PlannerConfig CALMER =
            FollowCamera.DEFAULT_CONFIG.withCalmerFollow(true);
    private static final TimelapseExporter.ChromeLayout CHROME =
            TimelapseExporter.chromeLayout(TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT);

    @Test
    public void shorterExportOfSameTripWidensAndSmoothsMore() {
        RoutedJourney trip = straight(0.009d, 2080L);
        FollowCamera.Plan shortLow = plan(trip, FRAMES, CALMER);
        FollowCamera.Plan longLow = plan(trip, 60 * FPS, CALMER);
        double shortRamp = speedRamp(trip.activeDurationSeconds(), FRAMES);
        double longRamp = speedRamp(trip.activeDurationSeconds(), 60 * FPS);
        assertProfile(shortLow, cappedSpeedFloor(shortRamp), 1d + 7d * shortRamp);
        assertProfile(longLow, cappedSpeedFloor(longRamp), 1d + 7d * longRamp);

        List<JourneyTimeline.Point> sustainedPoints = new ArrayList<>();
        addPeriodicLegs(sustainedPoints, 0L, 2080L, 104L, 0d, 0.30d);
        RoutedJourney sustained = fromPoints(sustainedPoints);
        FollowCamera.Plan shortHigh = planWithRetry(sustained, FRAMES);
        FollowCamera.Plan longHigh = planWithRetry(sustained, 60 * FPS);
        double shortP90 = percentile(frameDistances(sustained, FRAMES, true), 0.90d);
        double longP90 = percentile(frameDistances(sustained, 60 * FPS, true), 0.90d);
        double rawShortZoom = rawZoomScale(shortP90, 8d);
        double expectedShortZoom = expectedZoomScale(shortP90, 8d, shortRamp);
        assertTrue("15s must have higher sampled p90 than 60s", shortP90 > longP90);
        assertTrue("uncapped short sustained zoom must be between 1 and 8: " + rawShortZoom,
                rawShortZoom > 1d && rawShortZoom < 8d);
        assertTrue("15s must be wider than 60s", shortHigh.frameViewports[0].zoom
                < longHigh.frameViewports[0].zoom);
        assertProfile(shortHigh, expectedShortZoom, 8d);
        assertProfile(longHigh, expectedZoomScale(longP90, 8d, longRamp), 8d);
    }

    @Test
    public void fartherRouteAtSameActiveDurationAdaptsToFasterFrameMotion() {
        RoutedJourney slow = straight(0.002d, 130L);
        RoutedJourney moderate = straight(0.08d, 130L);
        List<JourneyTimeline.Point> fastPoints = new ArrayList<>();
        addAlternatingLegs(fastPoints, 0, 130, 0d, 0.050d);
        RoutedJourney fast = fromPoints(fastPoints);
        assertEquals(slow.activeDurationSeconds(), moderate.activeDurationSeconds());
        assertEquals(slow.activeDurationSeconds(), fast.activeDurationSeconds());

        double moderateComfort = percentile(frameDistances(moderate, FRAMES, true), 0.90d) / 20d;
        assertTrue("moderate fixture must be motion limited on comfort scale",
                moderateComfort > 1d && moderateComfort < 8d);
        double fastP90 = percentile(frameDistances(fast, FRAMES, true), 0.90d);
        double rawFastZoom = rawZoomScale(fastP90, 8d);
        double expectedFastZoom = expectedZoomScale(fastP90, 8d, 0d);
        assertTrue("uncapped fast fixture must be motion limited on zoom scale: " + rawFastZoom,
                rawFastZoom > 1d && rawFastZoom < 8d);

        FollowCamera.Plan slowPlan = plan(slow, FRAMES, CALMER);
        FollowCamera.Plan moderatePlan = plan(moderate, FRAMES, CALMER);
        FollowCamera.Plan fastPlan = plan(fast, FRAMES, CALMER);
        assertProfile(slowPlan, 1d, 1d);
        assertProfile(moderatePlan, 1d, moderateComfort);
        assertProfile(fastPlan, expectedFastZoom, 8d);
        assertEquals(FollowCamera.CALMER_FOLLOW_ZOOM, slowPlan.frameViewports[0].zoom, EPS);
        assertEquals(FollowCamera.CALMER_FOLLOW_ZOOM, moderatePlan.frameViewports[0].zoom, EPS);
        assertEquals("zoom must use actual sampled motion", zoomFor(expectedFastZoom),
                fastPlan.frameViewports[0].zoom, 1e-4);
    }

    @Test
    public void sevenDayRangeCanSelectFifteenSecondsWithoutTripJumpsWideningFollow() {
        long sevenDays = 7L * 24 * 60 * 60;
        int trips = 56;
        long tripSeconds = 26L;
        List<JourneyTimeline.Point> points = new ArrayList<>();
        for (int i = 0; i < trips; i++) {
            long start = (sevenDays - tripSeconds) * i / (trips - 1);
            double lng = i % 2 == 0 ? 0d : 0.019d;
            addLegs(points, start, start + tripSeconds, lng, lng + 0.001d);
        }
        RoutedJourney trip = fromPoints(points);
        assertEquals(sevenDays, points.get(points.size() - 1).ts - points.get(0).ts);
        assertEquals(trips * tripSeconds, trip.activeDurationSeconds());
        List<Double> allPairs = frameDistances(trip, FRAMES, false);
        List<Double> withinTrip = frameDistances(trip, FRAMES, true);
        assertEquals(trips - 1, allPairs.size() - withinTrip.size());
        assertTrue("p90 alone must not hide the unfiltered trip jumps",
                percentile(allPairs, 0.90d) > 64d * 20d);
        assertTrue("within-trip motion must not dominate the temporal scale",
                percentile(withinTrip, 0.90d) < 20d);
        double ramp = speedRamp(trip.activeDurationSeconds(), FRAMES);
        double temporalScale = 1d + 7d * ramp;
        double temporalZoom = cappedSpeedFloor(ramp);
        assertTrue(temporalScale > 1d && temporalScale < 8d);

        Context themed = new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_BydWatch);
        View dialog = LayoutInflater.from(themed).inflate(R.layout.dialog_timelapse_export, null);
        TimelapseActivity.bindExportDialog(dialog, trip, FollowCamera.Mode.FOLLOW, true);
        View preset15 = dialog.findViewById(R.id.btnPreset15s);
        EditText input = dialog.findViewById(R.id.etExportDurationSeconds);
        assertTrue(preset15.isEnabled());
        assertTrue(preset15.performClick());
        assertTrue(preset15.isSelected());
        assertEquals(Integer.valueOf(15), TimelapseActivity.parseCustomExportSeconds(input.getText().toString()));

        TimelapseActivity.FollowPlanResolution resolution = TimelapseActivity.planFollowWithAutoOverride(
                trip, FRAMES, FPS, CALMER, false, CHROME);
        FollowCamera.Plan result = requirePlan(resolution.result);
        assertEquals("trip jumps must not increase the temporal comfort scale", temporalScale,
                result.profile.comfortScale, EPS);
        assertEquals("trip jumps must not widen zoom beyond the capped speed floor",
                temporalZoom, result.profile.scale, EPS);
        assertProfile(result, temporalZoom, temporalScale);
        assertEquals(zoomFor(temporalZoom), result.frameViewports[0].zoom, EPS);
    }

    @Test
    public void sevenDayThirtyEightTripExportKeepsFifteenSecondsSelectableAndCapsCalmerFollow() {
        List<JourneyTimeline.Point> points = syntheticSevenDayPoints(0.019d);
        long firstTimestamp = points.get(0).ts;
        long lastTimestamp = points.get(points.size() - 1).ts;
        RoutedJourney trip = fromPoints(points);
        assertEquals(SEVEN_DAYS, lastTimestamp - firstTimestamp);
        assertEquals(0, trip.tripIndexAt(firstTimestamp));
        assertEquals(SYNTHETIC_TRIPS - 1, trip.tripIndexAt(lastTimestamp));
        assertEquals(SYNTHETIC_ACTIVE_SECONDS, trip.activeDurationSeconds());

        Context themed = new ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_BydWatch);
        View dialog = LayoutInflater.from(themed).inflate(R.layout.dialog_timelapse_export, null);
        TimelapseActivity.bindExportDialog(dialog, trip, FollowCamera.Mode.FOLLOW, true);
        View preset15 = dialog.findViewById(R.id.btnPreset15s);
        EditText input = dialog.findViewById(R.id.etExportDurationSeconds);
        assertTrue(preset15.isEnabled());
        assertTrue(preset15.performClick());
        assertTrue(preset15.isSelected());
        Integer selectedSeconds = TimelapseActivity.parseCustomExportSeconds(input.getText().toString());
        assertEquals(Integer.valueOf(15), selectedSeconds);

        TimelapseActivity.FollowPlanResolution resolution = TimelapseActivity.planFollowWithAutoOverride(
                trip, selectedSeconds * FPS, FPS, CALMER, false, CHROME);
        FollowCamera.Plan result = requirePlan(resolution.result);
        assertNotNull("Calmer Follow plan must retain its profile", result.profile);
        double ramp = speedRamp(trip.activeDurationSeconds(), FRAMES);
        double comfortScale = 1d + 7d * ramp;
        assertEquals("Calmer Follow comfort scale for the seven-day 15-second export", comfortScale,
                result.profile.comfortScale, EPS);
        assertEquals("low within-trip motion uses the capped speed floor", 1.5d,
                result.profile.scale, EPS);
        assertEquals("Calmer Follow span in meters", 4_950d, result.profile.spanMeters, EPS);
        assertProfile(result, 1.5d, comfortScale);
    }

    @Test
    public void sevenDayThirtyEightTripSustainedMotionUsesMotionLimitedZoom() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        for (int i = 0; i < SYNTHETIC_TRIPS; i++) {
            long tripSeconds = SYNTHETIC_ACTIVE_SECONDS / SYNTHETIC_TRIPS
                    + (i < SYNTHETIC_ACTIVE_SECONDS % SYNTHETIC_TRIPS ? 1L : 0L);
            long start = (SEVEN_DAYS - SYNTHETIC_ACTIVE_SECONDS / SYNTHETIC_TRIPS)
                    * i / (SYNTHETIC_TRIPS - 1);
            double startLng = 0d;
            addLegs(points, start, start + tripSeconds, startLng, startLng + 0.16d);
        }
        RoutedJourney trip = fromPoints(points);
        assertEquals(SEVEN_DAYS, points.get(points.size() - 1).ts - points.get(0).ts);
        assertEquals(SYNTHETIC_ACTIVE_SECONDS, trip.activeDurationSeconds());
        List<Double> withinTrip = frameDistances(trip, FRAMES, true);
        double p90Meters = percentile(withinTrip, 0.90d);
        assertTrue("within-trip p90 must be sustained route motion: " + p90Meters,
                p90Meters > 1000d && p90Meters < 3000d);

        double ramp = speedRamp(trip.activeDurationSeconds(), FRAMES);
        double comfortScale = Math.min(8d, Math.max(1d + 7d * ramp, p90Meters / 20d));
        assertEquals(8d, comfortScale, EPS);
        double originAlpha = Math.max(0.08d, Math.min(0.22d, 0.22d / Math.sqrt(comfortScale)));
        double headingAlpha = Math.max(0.04d, 0.25d / Math.sqrt(comfortScale));
        double headingMaxStepDeg = Math.max(1d, 5d / Math.sqrt(comfortScale));
        double rawScale = rawZoomScale(p90Meters, comfortScale);
        double expectedScale = expectedZoomScale(p90Meters, comfortScale, ramp);
        assertTrue("uncapped motion zoom must be between 1 and 8: " + rawScale,
                rawScale > 1d && rawScale < 8d);

        FollowCamera.Plan result = plan(trip, FRAMES, CALMER);
        assertEquals("comfort scale must remain capped at 8", comfortScale,
                result.profile.comfortScale, EPS);
        assertEquals("motion-limited zoom scale; p90Meters=" + p90Meters,
                expectedScale, result.profile.scale, 1e-4);
        assertEquals("motion-limited view span", 3300d * expectedScale, result.profile.spanMeters, 1e-4);
        assertEquals("frame viewport zoom must match motion-limited zoom", zoomFor(expectedScale),
                result.frameViewports[0].zoom, 1e-4);
        assertEquals("origin smoothing must remain tied to comfort scale", originAlpha,
                result.profile.originAlpha, EPS);
        assertEquals("heading smoothing must remain tied to comfort scale", headingAlpha,
                result.profile.headingAlpha, EPS);
        assertEquals("heading turn cap must remain tied to comfort scale", headingMaxStepDeg,
                result.profile.headingMaxStepDeg, EPS);
    }
    @Test
    public void motionProfileSeparatesZoomScaleFromComfortScale() {
        double expectedHeadingAlpha = Math.max(0.04d, 0.25d / Math.sqrt(8d));
        double expectedHeadingStep = Math.max(1d, 5d / Math.sqrt(8d));

        FollowCamera.MotionProfile sustained =
                FollowCamera.MotionProfile.calmer(90_247L, 390, 30, 1_844.6d);
        assertEquals(8d, sustained.comfortScale, EPS);
        assertEquals(0.08d, sustained.originAlpha, EPS);
        assertEquals(expectedHeadingAlpha, sustained.headingAlpha, EPS);
        assertEquals(expectedHeadingStep, sustained.headingMaxStepDeg, EPS);
        assertEquals(1.5d, sustained.scale, 1e-9);
        assertEquals(4_950d, sustained.spanMeters, 1e-6);
        assertEquals(zoomFor(1.5d), sustained.zoom, 1e-9);
        assertEquals(worldPixels(sustained.zoom), sustained.worldSizePx, 1e-4);

        FollowCamera.MotionProfile zeroMotion =
                FollowCamera.MotionProfile.calmer(90_247L, 390, 30, 0d);
        double zeroComfort = 1d + 7d * speedRamp(90_247L, FRAMES);
        assertEquals(1.5d, zeroMotion.scale, EPS);
        assertEquals(4_950d, zeroMotion.spanMeters, EPS);
        assertEquals(zoomFor(1.5d), zeroMotion.zoom, EPS);
        assertEquals(zeroComfort, zeroMotion.comfortScale, EPS);
        assertEquals(cameraAlpha(zeroComfort), zeroMotion.originAlpha, EPS);
        assertEquals(Math.max(0.04d, 0.25d / Math.sqrt(zeroComfort)), zeroMotion.headingAlpha, EPS);
        assertEquals(Math.max(1d, 5d / Math.sqrt(zeroComfort)), zeroMotion.headingMaxStepDeg, EPS);

        FollowCamera.MotionProfile lowMotion =
                FollowCamera.MotionProfile.calmer(2080L, 390, 30, 5d);
        double lowComfort = 1d + 7d * speedRamp(2080L, FRAMES);
        assertEquals(1.5d, lowMotion.scale, EPS);
        assertEquals(4_950d, lowMotion.spanMeters, EPS);
        assertEquals(lowComfort, lowMotion.comfortScale, EPS);
        assertEquals(0.22d / Math.sqrt(lowComfort), lowMotion.originAlpha, EPS);

        FollowCamera.MotionProfile extremeMotion =
                FollowCamera.MotionProfile.calmer(130L, 390, 30, 10_000d);
        assertEquals(1.5d, extremeMotion.scale, EPS);
        assertEquals(4_950d, extremeMotion.spanMeters, EPS);
        assertEquals(8d, extremeMotion.comfortScale, EPS);

        FollowCamera.MotionProfile uncappedMotion =
                FollowCamera.MotionProfile.calmer(130L, 390, 30, 1_100d);
        assertEquals(1.2d, uncappedMotion.scale, EPS);
        assertEquals(3_960d, uncappedMotion.spanMeters, EPS);
        assertEquals(8d, uncappedMotion.comfortScale, EPS);
        assertEquals(0.08d, uncappedMotion.originAlpha, EPS);
        assertEquals(expectedHeadingAlpha, uncappedMotion.headingAlpha, EPS);
        assertEquals(expectedHeadingStep, uncappedMotion.headingMaxStepDeg, EPS);

        FollowCamera.Plan stationaryPlan = plan(straight(0d, 2080L), FRAMES, CALMER);
        assertProfile(stationaryPlan, 1.5d, lowComfort);
    }

    @Test
    public void calmerFollowPansLessThanTheRawCarTargetWithinATrip() {
        RoutedJourney trip = diagonalTrip();
        FollowCamera.Plan result = plan(trip, FRAMES, CALMER);
        int frame = 6; // Early enough that the EMA has not caught up to constant-speed motion.
        assertEquals(0, trip.tripIndexAt(frameTimestamp(trip, frame - 1)));
        assertEquals(0, trip.tripIndexAt(frameTimestamp(trip, frame)));
        FollowCamera.Viewport before = result.frameViewports[frame - 1];
        FollowCamera.Viewport after = result.frameViewports[frame];
        assertEquals("within-trip pan must not come from a zoom change", before.zoom, after.zoom, EPS);
        double world = worldPixels(before.zoom);
        double[] previousCar = carPixels(trip.positionAt(frameTimestamp(trip, frame - 1)), world);
        double[] currentCar = carPixels(trip.positionAt(frameTimestamp(trip, frame)), world);
        // At fixed zoom the constant anchor offset cancels out of the raw target's pan.
        double rawDx = currentCar[0] - previousCar[0];
        double rawDy = currentCar[1] - previousCar[1];
        assertTrue("fixture must move down and right: dx=" + rawDx + ", dy=" + rawDy,
                rawDx > 0.5d && rawDy > 0.5d);
        double[] previousOrigin = viewportOrigin(before, world);
        double[] origin = viewportOrigin(after, world);
        double pan = Math.hypot(origin[0] - previousOrigin[0], origin[1] - previousOrigin[1]);
        double rawPan = Math.hypot(rawDx, rawDy);
        assertTrue("frame " + frame + ": measured viewport pan=" + pan + " px, raw car-target pan="
                        + rawPan + " px (expected a smaller, nonzero pan)",
                pan > PIXEL_EPS && pan < rawPan - PIXEL_EPS);
    }

    @Test
    public void calmerFollowLetsTheCarDriftOffTheLegacyAnchor() {
        RoutedJourney trip = diagonalTrip();
        FollowCamera.Plan result = plan(trip, FRAMES, CALMER);
        int frame = 6;
        float[] xy = projectSample(trip, frame, result.frameViewports[frame]);
        assertTrue("frame " + frame + ": projected car=" + Arrays.toString(xy)
                        + ", expected visible drift down/right from (" + ANCHOR_X + ", " + ANCHOR_Y + ")",
                xy[0] > ANCHOR_X + 1d && xy[1] > ANCHOR_Y + 1d
                        && xy[0] < SAFE_RIGHT && xy[1] < SAFE_BOTTOM);
    }

    @Test
    public void calmerFollowEasesAcrossASampledSixPointThreeEightKmTripGap() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        long lastTripSeconds = SYNTHETIC_ACTIVE_SECONDS / SYNTHETIC_TRIPS;
        for (int i = 0; i < SYNTHETIC_TRIPS; i++) {
            long tripSeconds = lastTripSeconds + (i < SYNTHETIC_ACTIVE_SECONDS % SYNTHETIC_TRIPS ? 1L : 0L);
            long start = (SEVEN_DAYS - lastTripSeconds) * i / (SYNTHETIC_TRIPS - 1);
            double longitude = i == 1 ? 0.05838d : (i % 2 == 0 ? 0d : 0.019d);
            double endLongitude = i < 2 ? longitude + 0.001d : longitude + 0.25d;
            addLegs(points, start, start + tripSeconds, longitude, endLongitude);
        }
        RoutedJourney trip = fromPoints(points);
        int secondTripStart = 1;
        while (secondTripStart < points.size() && trip.tripIndexAt(points.get(secondTripStart).ts) == 0) {
            secondTripStart++;
        }
        assertTrue("expected a second source trip", secondTripStart < points.size());
        JourneyTimeline.Point end = points.get(secondTripStart - 1);
        JourneyTimeline.Point start = points.get(secondTripStart);
        assertEquals("synthetic source gap in meters", 6380d,
                LocationMath.distanceMeters(end.lat, end.lng, start.lat, start.lng), 10d);
        assertEquals(SYNTHETIC_ACTIVE_SECONDS, trip.activeDurationSeconds());
        int boundary = firstTripBoundaryFrame(trip);
        double[] beforeCar = trip.positionAt(frameTimestamp(trip, boundary - 1));
        double[] afterCar = trip.positionAt(frameTimestamp(trip, boundary));
        assertEquals("frame " + boundary + ": sampled car step in meters", 6380d,
                LocationMath.distanceMeters(beforeCar[0], beforeCar[1], afterCar[0], afterCar[1]), 20d);

        double p90 = percentile(frameDistances(trip, FRAMES, true), 0.90d);
        double rawZoom = rawZoomScale(p90, 8d);
        double expectedZoom = expectedZoomScale(p90, 8d, speedRamp(trip.activeDurationSeconds(), FRAMES));
        assertTrue("uncapped sustained motion zoom must be between 1 and 8: " + rawZoom,
                rawZoom > 1d && rawZoom < 8d);

        FollowCamera.Plan result = planWithRetry(trip, FRAMES);
        assertEquals("synthetic 7-day/38-trip comfort scale", 8d, result.profile.comfortScale, EPS);
        assertEquals("synthetic 7-day/38-trip zoom scale", expectedZoom, result.profile.scale, 1e-4);
        double world = worldPixels(zoomFor(expectedZoom));
        assertSmoothGap(result, boundary, world);
    }

    @Test
    public void calmerFollowEasesDiagonalGapWithoutChangingTravelZoom() {
        RoutedJourney trip = fromPoints(Arrays.asList(
                new JourneyTimeline.Point(0L, 0d, 0d),
                new JourneyTimeline.Point(130L, 0d, 0.001d),
                new JourneyTimeline.Point(4000L, -0.036d, 0.037d),
                new JourneyTimeline.Point(4130L, -0.036d, 0.038d)));
        int frame = firstTripBoundaryFrame(trip);
        FollowCamera.Plan result = plan(trip, FRAMES, CALMER);
        double ramp = speedRamp(trip.activeDurationSeconds(), FRAMES);
        double expectedScale = cappedSpeedFloor(ramp);
        double expectedComfort = 1d + 7d * ramp;
        assertEquals("large inter-trip jump must not widen beyond the speed floor",
                expectedScale, result.profile.scale, EPS);
        assertEquals("large inter-trip jump must not raise comfort beyond the temporal scale", expectedComfort,
                result.profile.comfortScale, EPS);
        FollowCamera.Viewport before = result.frameViewports[frame - 1];
        FollowCamera.Viewport after = result.frameViewports[frame];
        assertTravelScale(before, expectedScale);
        assertTravelScale(after, expectedScale);
        double world = worldPixels(zoomFor(expectedScale));
        assertSmoothGap(result, frame, world);
        assertEquals("recorded trail must remain split", 2,
                trip.partialTrailLegsAt(trip.endTs()).size());
    }

    @Test
    public void gapPanFadesRealMarkerAndIgnoresSamePlaceStops() {
        RoutedJourney trip = fromPoints(Arrays.asList(
                new JourneyTimeline.Point(0L, 0d, 0d),
                new JourneyTimeline.Point(130L, 0d, .001d),
                new JourneyTimeline.Point(4000L, 0d, .051d),
                new JourneyTimeline.Point(4130L, 0d, .052d)));
        FollowCamera.GapPan mid = FollowCamera.gapPan(trip, .5d, 13d, 0d, .001d);
        assertNotNull(mid);
        assertEquals(.026d, mid.lng, EPS);
        assertEquals(0f, mid.opacity, EPS);
        assertEquals(0f, plan(trip, FRAMES, CALMER).frameViewports[195].markerOpacity, EPS);
        assertNull(FollowCamera.gapPan(trip, .4d, 13d, 0d, .001d));
        RoutedJourney parked = fromPoints(Arrays.asList(
                new JourneyTimeline.Point(0L, 0d, 0d),
                new JourneyTimeline.Point(130L, 0d, .001d),
                new JourneyTimeline.Point(4000L, 0d, .001d),
                new JourneyTimeline.Point(4130L, 0d, .002d)));
        assertNull(FollowCamera.gapPan(parked, .5d, 13d, 0d, .001d));
    }

    @Test
    public void previewAndExportUseTheGapCameraWithoutMovingTheRecordedTrail() throws Exception {
        String activity = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                "src/main/java/com/bydwatch/companion/ui/TimelapseActivity.java")), java.nio.charset.StandardCharsets.UTF_8);
        String exporter = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(
                "src/main/java/com/bydwatch/companion/ui/TimelapseExporter.java")), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue("preview must ease the camera and hide the tip at a cut",
                activity.contains("FollowCamera.gapPan(") && activity.contains("pan.opacity"));
        assertTrue("export must fade the real marker", exporter.contains("viewport.markerOpacity")
                && exporter.contains("journey.positionAt(momentSec)"));
    }

    private static void assertSmoothGap(FollowCamera.Plan plan, int frame, double world) {
        double[] start = viewportOrigin(plan.frameViewports[frame - 5], world);
        double[] finish = viewportOrigin(plan.frameViewports[frame + 5], world);
        double span = Math.hypot(finish[0] - start[0], finish[1] - start[1]);
        assertTrue("camera must move across the gap", span > 50d);
        for (int i = frame - 4; i <= frame + 5; i++) {
            double[] a = viewportOrigin(plan.frameViewports[i - 1], world);
            double[] b = viewportOrigin(plan.frameViewports[i], world);
            assertTrue("no single-frame snap at " + i,
                    Math.hypot(b[0] - a[0], b[1] - a[1]) < span * .35d);
        }
    }

    @Test
    public void withinTripP90WidensAndSmoothsWithoutFollowingRareSpikes() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        points.add(new JourneyTimeline.Point(0L, 0d, 0d));
        points.add(new JourneyTimeline.Point(96L, 0d, 0.001d));
        addAlternatingLegs(points, 120, 130, 0.030d, 0.080d);
        RoutedJourney trip = fromPoints(points);
        List<Double> distances = frameDistances(trip, FRAMES, true);
        assertEquals(TimelapseExporter.animationFrames(FRAMES, FPS) - 1, distances.size());
        assertTrue("most frames must move too slowly to widen the view", percentile(distances, 0.50d) < 20d);
        assertTrue("rare spikes must be large enough to hit the old cap", Collections.max(distances) > 64d * 20d);
        // The p90 lies on the sustained, constant-speed section from t=96s to t=120s.
        double frameSeconds = 130d / distances.size();
        double expectedComfort = LocationMath.distanceMeters(0d, 0.001d, 0d, 0.030d)
                * frameSeconds / 24d / 20d;
        assertEquals("fixture p90 must land on sustained fast motion", expectedComfort,
                percentile(distances, 0.90d) / 20d, 1e-4);
        assertTrue(expectedComfort > 1d && expectedComfort < 8d);

        FollowCamera.Plan result = plan(trip, FRAMES, CALMER);
        assertEquals("within-trip p90, not the maximum, must set the comfort scale",
                expectedComfort, result.profile.comfortScale, 1e-4);
        assertEquals("rare spikes must not widen zoom", 1d, result.profile.scale, EPS);
        assertProfile(result, 1d, result.profile.comfortScale);
        assertEquals(result.profile.zoom, result.frameViewports[0].zoom, EPS);

        List<JourneyTimeline.Point> fastPoints = new ArrayList<>();
        fastPoints.add(new JourneyTimeline.Point(0L, 0d, 0d));
        fastPoints.add(new JourneyTimeline.Point(96L, 0d, 0.001d));
        addPeriodicLegs(fastPoints, 100L, 120L, 4L, 0.201d, 0.001d);
        addAlternatingLegs(fastPoints, 121, 130, 0.251d, 0.001d);
        RoutedJourney fastTrip = fromPoints(fastPoints);
        List<Double> fastDistances = frameDistances(fastTrip, FRAMES, true);
        double fastP90 = percentile(fastDistances, 0.90d);
        double fastMax = Collections.max(fastDistances);
        assertTrue("rare extreme spikes must exceed the original 8x zoom cap",
                rawZoomScale(fastMax, 8d) >= 8d);
        assertEquals("rare extreme spikes must hit the 1.5x zoom cap", 1.5d,
                expectedZoomScale(fastMax, 8d, 0d), EPS);
        double rawFastZoom = rawZoomScale(fastP90, 8d);
        double expectedFastZoom = expectedZoomScale(fastP90, 8d, 0d);
        assertTrue("uncapped sustained fast p90 zoom must land between 1 and 8: " + rawFastZoom,
                rawFastZoom > 1d && rawFastZoom < 8d);

        FollowCamera.Plan fastResult = plan(fastTrip, FRAMES, CALMER);
        assertProfile(fastResult, expectedFastZoom, 8d);
        assertEquals(fastResult.profile.zoom, fastResult.frameViewports[0].zoom, EPS);

        // Preserve the distinction between p90 and maximum even when both hit the new cap above.
        List<JourneyTimeline.Point> scaledPoints = new ArrayList<>();
        for (JourneyTimeline.Point point : fastPoints) {
            scaledPoints.add(new JourneyTimeline.Point(point.ts, point.lat, point.lng * 0.6d));
        }
        RoutedJourney scaledTrip = fromPoints(scaledPoints);
        List<Double> scaledDistances = frameDistances(scaledTrip, FRAMES, true);
        double scaledP90 = rawZoomScale(percentile(scaledDistances, 0.90d), 8d);
        assertTrue("scaled p90 must exercise uncapped adaptive zoom", scaledP90 > 1d && scaledP90 < 1.5d);
        assertEquals("scaled rare spike must still reach the cap", 1.5d,
                expectedZoomScale(Collections.max(scaledDistances), 8d, 0d), EPS);
        FollowCamera.Plan scaledResult = plan(scaledTrip, FRAMES, CALMER);
        assertProfile(scaledResult, scaledP90, 8d);
        assertEquals(zoomFor(scaledP90), scaledResult.frameViewports[0].zoom, EPS);
    }

    @Test
    public void sustainedWithinTripMotionCapsScaleAtOnePointFive() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        addAlternatingLegs(points, 0, 130, 0d, 0.250d);
        RoutedJourney trip = fromPoints(points);
        List<Double> distances = frameDistances(trip, FRAMES, true);
        assertEquals(TimelapseExporter.animationFrames(FRAMES, FPS) - 1, distances.size());
        assertTrue("raw zoom scale must exceed 8",
                percentile(distances, 0.90d) * W * cameraAlpha(8d) / (6600d * 8d) > 8d);

        FollowCamera.Plan result = plan(trip, FRAMES, CALMER);
        assertProfile(result, 1.5d, 8d);
        assertEquals(4_950d, result.profile.spanMeters, EPS);
        assertEquals(zoomFor(1.5d), result.frameViewports[0].zoom, EPS);

        boolean reachedSafeEdge = false;
        for (int f = 0; f < TimelapseExporter.animationFrames(FRAMES, FPS); f++) {
            FollowCamera.Viewport viewport = result.frameViewports[f];
            assertTravelScale(viewport, 1.5d);
            float[] xy = projectSample(trip, f, viewport);
            assertTrue("frame " + f + ": projected car outside safe bounds: " + Arrays.toString(xy),
                    xy[0] >= SAFE_LEFT - PIXEL_EPS && xy[0] <= SAFE_RIGHT + PIXEL_EPS
                            && xy[1] >= SAFE_TOP - PIXEL_EPS && xy[1] <= SAFE_BOTTOM + PIXEL_EPS);
            reachedSafeEdge |= Math.abs(xy[0] - SAFE_LEFT) <= PIXEL_EPS
                    || Math.abs(xy[0] - SAFE_RIGHT) <= PIXEL_EPS
                    || Math.abs(xy[1] - SAFE_TOP) <= PIXEL_EPS
                    || Math.abs(xy[1] - SAFE_BOTTOM) <= PIXEL_EPS;
        }
        assertTrue("high-motion fixture must reach a safe edge", reachedSafeEdge);
    }

    @Test
    public void travelCaptureAndEndingUseExactAdaptiveZoomOnCompactRoute() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        addAlternatingLegs(points, 0, 130, 0d, 0.050d);
        RoutedJourney trip = fromPoints(points);
        double p90 = percentile(frameDistances(trip, FRAMES, true), 0.90d);
        double rawZoom = rawZoomScale(p90, 8d);
        double expectedZoom = expectedZoomScale(p90, 8d, speedRamp(trip.activeDurationSeconds(), FRAMES));
        assertTrue("uncapped compact route zoom must be between 1 and 8: " + rawZoom,
                rawZoom > 1d && rawZoom < 8d);

        FollowCamera.Plan result = plan(trip, FRAMES, CALMER.withoutSingleAtlas());
        assertProfile(result, expectedZoom, 8d);
        double zoom = zoomFor(expectedZoom);
        double world = FollowCamera.TILE_SIZE_PX * Math.pow(2d, zoom);
        int animated = TimelapseExporter.animationFrames(FRAMES, FPS);
        for (int f = 0; f < animated; f++) {
            assertEquals("travel frame " + f, zoom, result.frameViewports[f].zoom, 1e-6);
            assertCarInSafeRect(trip, f, result.frameViewports[f]);
        }
        for (FollowCamera.PatchSpec patch : result.patches) {
            assertEquals("driving capture scale", world, patch.worldSizePx, world * 1e-6);
        }
        double previousZoom = zoom;
        for (int f = animated; f < FRAMES; f++) {
            assertTrue(result.frameViewports[f].zoom <= previousZoom + EPS);
            previousZoom = result.frameViewports[f].zoom;
        }
        assertTrue("closer travel must pull back for this route", previousZoom < zoom);
        assertNotNull("separate ending atlas must be exercised", result.endingPatch);
        assertEquals("ending capture scale", worldPixels(previousZoom),
                result.endingPatch.worldSizePx, world * 1e-6);
    }

    @Test
    public void wideRouteEndingPullsBackToWholeRouteAfterAdaptiveDriving() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        addPeriodicLegs(points, 0L, 128L, 4L, 0d, 0.20d);
        RoutedJourney trip = fromPoints(points);
        double p90 = percentile(frameDistances(trip, FRAMES, true), 0.90d);
        double rawZoom = rawZoomScale(p90, 8d);
        double expectedZoom = expectedZoomScale(p90, 8d, speedRamp(trip.activeDurationSeconds(), FRAMES));
        assertTrue("uncapped wide route zoom must be between 1 and 8: " + rawZoom,
                rawZoom > 1d && rawZoom < 8d);

        FollowCamera.Plan result = plan(trip, FRAMES, CALMER);
        assertProfile(result, expectedZoom, 8d);
        int holdFrames = TimelapseExporter.holdFrames(FRAMES, FPS);
        int animated = TimelapseExporter.animationFrames(FRAMES, FPS);
        int zoomFrames = FollowCamera.endingZoomFrames(holdFrames);
        assertTrue("tail must contain zoom-out frames followed by a hold: hold=" + holdFrames
                + ", zoom=" + zoomFrames, holdFrames > zoomFrames && zoomFrames > 1);

        double zoom = zoomFor(expectedZoom);
        double world = FollowCamera.TILE_SIZE_PX * Math.pow(2d, zoom);
        RectF safe = FollowCamera.followEndingSafeRect(CHROME);
        assertTrue("fixture must need a wider whole-route fit", world * (0.20d / 360d) > safe.width());

        for (int f = 0; f < animated; f++) {
            assertEquals("driving frame " + f + " must keep exact adaptive zoom",
                    zoom, result.frameViewports[f].zoom, 1e-6);
            assertEquals("driving frame " + f + " must have no ending progress",
                    0d, result.frameEndingProgress[f], 0d);
            assertCarInSafeRect(trip, f, result.frameViewports[f]);
        }
        for (FollowCamera.PatchSpec patch : result.patches) {
            assertEquals("driving capture scale", world, patch.worldSizePx, world * 1e-6);
        }

        FollowCamera.Viewport arrival = result.frameViewports[animated - 1];
        double prevProgress = 0d;
        double prevZoom = arrival.zoom;
        double prevSpanLon = arrival.bounds[3] - arrival.bounds[1];
        for (int f = animated; f < animated + zoomFrames; f++) {
            double progress = result.frameEndingProgress[f];
            FollowCamera.Viewport vp = result.frameViewports[f];
            double spanLon = vp.bounds[3] - vp.bounds[1];
            assertTrue("tail progress must strictly increase at frame " + f
                    + ": progress=" + progress + ", prev=" + prevProgress,
                    progress > prevProgress);
            assertEquals("tail progress at frame " + f,
                    FollowCamera.endingRawProgress(f, FRAMES, FPS), progress, EPS);
            assertTrue("tail zoom must strictly widen at frame " + f
                    + ": zoom=" + vp.zoom + ", prev=" + prevZoom, vp.zoom < prevZoom);
            assertTrue("tail longitude span must strictly increase at frame " + f
                    + ": span=" + spanLon + ", prev=" + prevSpanLon, spanLon > prevSpanLon);
            prevProgress = progress;
            prevZoom = vp.zoom;
            prevSpanLon = spanLon;
        }

        int settledIndex = animated + zoomFrames - 1;
        assertEquals("ending progress must reach 1 after endingZoomFrames",
                1d, result.frameEndingProgress[settledIndex], 0d);
        FollowCamera.Viewport settled = result.frameViewports[settledIndex];
        assertTrue("settled ending zoom must be wider than arrival: settled=" + settled.zoom
                + ", arrival=" + arrival.zoom, settled.zoom < arrival.zoom);

        for (int f = animated + zoomFrames; f < FRAMES; f++) {
            FollowCamera.Viewport held = result.frameViewports[f];
            assertEquals("held ending progress at frame " + f,
                    1d, result.frameEndingProgress[f], 0d);
            assertEquals("held zoom at frame " + f, settled.zoom, held.zoom, EPS);
            assertArrayEquals("held bounds at frame " + f, settled.bounds, held.bounds, EPS);
            assertEquals("held carLat at frame " + f, settled.carLat, held.carLat, EPS);
            assertEquals("held carLng at frame " + f, settled.carLng, held.carLng, EPS);
            assertEquals("held targetLat at frame " + f, settled.targetLat, held.targetLat, EPS);
            assertEquals("held targetLng at frame " + f, settled.targetLng, held.targetLng, EPS);
        }

        assertNotNull("wide-route pullback must plan a dedicated ending atlas", result.endingPatch);
        assertNull("ending atlas capture geometry must be valid",
                FollowCamera.validateCaptureGeometry(result.endingPatch));
        assertEquals("ending atlas must be captured at settled ending scale",
                settled.worldSizePx, result.endingPatch.worldSizePx, settled.worldSizePx * 1e-6);
        assertEquals("all tail frames must be assigned to the ending atlas",
                holdFrames, result.viewportsForEnding().size());
        for (int f = animated; f < FRAMES; f++) {
            FollowCamera.Viewport ending = result.frameViewports[f];
            assertEquals("ending carLat at frame " + f, arrival.carLat, ending.carLat, EPS);
            assertEquals("ending carLng at frame " + f, arrival.carLng, ending.carLng, EPS);
            RectF crop = FollowCamera.cropRectForViewport(
                    result.endingPatch.bounds(),
                    result.endingPatch.pixelWidth,
                    result.endingPatch.pixelHeight,
                    ending.bounds);
            assertTrue("ending atlas crop left at frame " + f + ": " + crop.left,
                    crop.left >= 0f);
            assertTrue("ending atlas crop top at frame " + f + ": " + crop.top,
                    crop.top >= 0f);
            assertTrue("ending atlas crop right at frame " + f + ": " + crop.right,
                    crop.right <= result.endingPatch.pixelWidth);
            assertTrue("ending atlas crop bottom at frame " + f + ": " + crop.bottom,
                    crop.bottom <= result.endingPatch.pixelHeight);
        }
    }

    @Test
    public void followEncoderHeadingUsesBothAdaptiveAlphaAndTurnCap() {
        RoutedJourney turn = corner();
        FollowCamera.Plan adaptive = plan(turn, FRAMES, CALMER);
        double ramp = speedRamp(turn.activeDurationSeconds(), FRAMES);
        double comfort = 1d + 7d * ramp;
        double alpha = 0.25d / Math.sqrt(comfort);
        double cap = 5d / Math.sqrt(comfort);
        assertEquals(cappedSpeedFloor(ramp), adaptive.profile.scale, EPS);
        assertEquals(comfort, adaptive.profile.comfortScale, EPS);
        float[] actual = followEncoderHeadings(turn, adaptive);
        float[] expected = referenceHeadings(turn, alpha, cap);
        assertTrue("fixture must hit the turn cap", maxTurn(expected) > cap - 0.01d);
        assertTrue("fixture must distinguish alpha independently of the cap",
                !Arrays.equals(expected, referenceHeadings(turn, 0.25d, cap)));
        assertEquals("adaptive turn cap must reach the encoder", cap, maxTurn(actual), 0.01d);
        assertArrayEquals("encoder must also apply adaptive alpha below the cap", expected, actual, 0.001f);
    }

    @Test
    public void calmerOffAndOverviewKeepExistingZoomAndHeadingBehavior() {
        RoutedJourney turn = corner();
        FollowCamera.Plan off = plan(turn, FRAMES, FollowCamera.DEFAULT_CONFIG);
        assertFalse(off.config.calmerFollow);
        for (int f = 0; f < TimelapseExporter.animationFrames(FRAMES, FPS); f++) {
            assertEquals(FollowCamera.FOLLOW_ZOOM, off.frameViewports[f].zoom, EPS);
            float[] xy = projectSample(turn, f, off.frameViewports[f]);
            assertEquals("Calmer-off projected anchor X at frame " + f, ANCHOR_X, xy[0], PIXEL_EPS);
            assertEquals("Calmer-off projected anchor Y at frame " + f, ANCHOR_Y, xy[1], PIXEL_EPS);
        }
        float[] overview = TimelapseExporter.computeSmoothHeadings(turn, FRAMES, FPS);
        assertArrayEquals(referenceHeadings(turn, 0.25d, 10d), overview, 0.001f);
        assertArrayEquals(overview, followEncoderHeadings(turn, off), 0f);
    }

    @Test
    public void silentBudgetRetryPreservesAdaptiveProfile() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        addAlternatingLegs(points, 0, 130, 0d, 0.050d);
        RoutedJourney trip = fromPoints(points);
        double p90 = percentile(frameDistances(trip, FRAMES, true), 0.90d);
        double rawZoom = rawZoomScale(p90, 8d);
        double expectedZoom = expectedZoomScale(p90, 8d, speedRamp(trip.activeDurationSeconds(), FRAMES));
        assertTrue("uncapped retry fixture zoom must be between 1 and 8: " + rawZoom,
                rawZoom > 1d && rawZoom < 8d);

        FollowCamera.Plan normal = requirePlan(TimelapseActivity.planFollowAttempt(trip, FRAMES, FPS, CALMER, CHROME));
        // Force a budget failure independently of zoom or geography. Geometry remains valid.
        FollowCamera.PlannerConfig tinyBudget = new FollowCamera.PlannerConfig(
                CALMER.maxAtlasDimPx, CALMER.maxAtlasBytes, CALMER.maxPatchWidthPx,
                CALMER.maxPatchHeightPx, 0, CALMER.maxTotalBytes, CALMER.pixelRatio, false, true);
        FollowCamera.PlanResult failed = TimelapseActivity.planFollowAttempt(trip, FRAMES, FPS, tinyBudget, CHROME);
        assertFalse(failed.isSuccess());
        assertTrue(failed.budgetFailure);
        TimelapseActivity.FollowPlanResolution retry = TimelapseActivity.planFollowWithAutoOverride(
                trip, FRAMES, FPS, tinyBudget, false, CHROME);
        assertEquals(2, retry.attemptCount);
        assertTrue(retry.usedOverrideBudget);
        FollowCamera.Plan retried = requirePlan(retry.result);
        assertTrue(retried.config.calmerFollow);
        assertEquals("retry must remain adaptive", zoomFor(expectedZoom), retried.frameViewports[0].zoom, 1e-6);
        for (int f = 0; f < FRAMES; f++) {
            assertEquals(normal.frameViewports[f].zoom, retried.frameViewports[f].zoom, EPS);
        }
        assertProfile(normal, expectedZoom, 8d);
        assertProfile(retried, expectedZoom, 8d);
    }

    private static FollowCamera.Plan planWithRetry(RoutedJourney trip, int frames) {
        return requirePlan(TimelapseActivity.planFollowWithAutoOverride(
                trip, frames, FPS, CALMER, false, CHROME).result);
    }

    private static FollowCamera.Plan plan(RoutedJourney trip, int frames, FollowCamera.PlannerConfig config) {
        return requirePlan(FollowCamera.planExport(trip, frames, FPS, config, CHROME));
    }

    private static FollowCamera.Plan requirePlan(FollowCamera.PlanResult result) {
        assertTrue("expected plannable journey, got " + result.failureReason + ": " + result.detail, result.isSuccess());
        return result.plan;
    }

    private static List<JourneyTimeline.Point> syntheticSevenDayPoints(double secondTripLongitude) {
        long lastTripSeconds = SYNTHETIC_ACTIVE_SECONDS / SYNTHETIC_TRIPS;
        List<JourneyTimeline.Point> points = new ArrayList<>();
        for (int i = 0; i < SYNTHETIC_TRIPS; i++) {
            // Spread the extra seconds across trips while keeping the first-to-last span exact.
            long tripSeconds = lastTripSeconds + (i < SYNTHETIC_ACTIVE_SECONDS % SYNTHETIC_TRIPS ? 1L : 0L);
            long start = (SEVEN_DAYS - lastTripSeconds) * i / (SYNTHETIC_TRIPS - 1);
            double longitude = i == 1 ? secondTripLongitude : (i % 2 == 0 ? 0d : 0.019d);
            addLegs(points, start, start + tripSeconds, longitude, longitude + 0.001d);
        }
        return points;
    }

    private static RoutedJourney diagonalTrip() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        for (int i = 0; i <= 4; i++) {
            points.add(new JourneyTimeline.Point(i * 520L, -0.045d * i / 4d, 0.045d * i / 4d));
        }
        return fromPoints(points);
    }

    private static double frameTimestamp(RoutedJourney trip, int frame) {
        return trip.timestampAtPlaybackProgress(TimelapseExporter.travelProgress(frame, FRAMES, FPS));
    }

    private static int firstTripBoundaryFrame(RoutedJourney trip) {
        assertEquals(0, trip.tripIndexAt(frameTimestamp(trip, 0)));
        int animated = TimelapseExporter.animationFrames(FRAMES, FPS);
        for (int f = 1; f < animated; f++) {
            int index = trip.tripIndexAt(frameTimestamp(trip, f));
            if (index != 0) {
                assertEquals("first sampled trip transition at frame " + f, 1, index);
                return f;
            }
        }
        throw new AssertionError("no sampled trip boundary in " + animated + " travel frames");
    }

    private static double cameraAlpha(double scale) {
        return Math.max(0.08d, Math.min(0.22d, 0.22d / Math.sqrt(scale)));
    }

    private static double worldPixels(double zoom) {
        return FollowCamera.TILE_SIZE_PX * Math.pow(2d, zoom);
    }

    // Web-Mercator pixels relative to Greenwich/the equator; these fixtures never cross the date line.
    private static double[] carPixels(double[] latLng, double world) {
        double latitude = Math.toRadians(latLng[0]);
        return new double[]{latLng[1] / 360d * world,
                -Math.log(Math.tan(Math.PI / 4d + latitude / 2d)) / (2d * Math.PI) * world};
    }

    private static double[] viewportOrigin(FollowCamera.Viewport viewport, double world) {
        return carPixels(new double[]{viewport.bounds[2], viewport.bounds[1]}, world);
    }

    private static void assertTravelScale(FollowCamera.Viewport viewport, double scale) {
        double zoom = zoomFor(scale);
        assertEquals("travel zoom at scale " + scale, zoom, viewport.zoom, EPS);
        double world = worldPixels(zoom);
        double[] origin = viewportOrigin(viewport, world);
        double[] bottomRight = carPixels(new double[]{viewport.bounds[0], viewport.bounds[3]}, world);
        assertEquals("delivered bounds width at travel zoom (px)", W, bottomRight[0] - origin[0], PIXEL_EPS);
        assertEquals("delivered bounds height at travel zoom (px)", H, bottomRight[1] - origin[1], PIXEL_EPS);
    }

    private static float[] projectSample(RoutedJourney trip, int frame, FollowCamera.Viewport viewport) {
        double[] car = trip.positionAt(frameTimestamp(trip, frame));
        return FollowCamera.project(car[0], car[1], viewport.bounds, W, H);
    }

    private static RoutedJourney corner() {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        // Connected samples keep the 90-degree bend in one trip, even at this active duration.
        for (int i = 0; i <= 16; i++) {
            points.add(new JourneyTimeline.Point(i * 520L,
                    0.009d * Math.min(i, 8) / 8d, 0.009d * Math.max(i - 8, 0) / 8d));
        }
        return fromPoints(points);
    }

    private static RoutedJourney straight(double longitude, long activeSeconds) {
        List<JourneyTimeline.Point> points = new ArrayList<>();
        addLegs(points, 0L, activeSeconds, 0d, longitude);
        return fromPoints(points);
    }

    private static void addLegs(List<JourneyTimeline.Point> points, long start, long end,
                                double startLng, double endLng) {
        int legs = (int) Math.ceil((end - start) / 600d);
        for (int i = 0; i <= legs; i++) {
            double fraction = i / (double) legs;
            points.add(new JourneyTimeline.Point(start + Math.round((end - start) * fraction),
                    0d, startLng + (endLng - startLng) * fraction));
        }
    }

    private static RoutedJourney fromPoints(List<JourneyTimeline.Point> points) {
        return RoutedJourney.of(JourneyTimeline.of(points, JourneyTimeline.DEFAULT_GAP_SECONDS),
                Collections.nCopies(points.size() - 1, null));
    }

    private static double zoomFor(double scale) {
        return FollowCamera.CALMER_FOLLOW_ZOOM - Math.log(scale) / Math.log(2d);
    }

    private static double speedRamp(long activeSeconds, int frames) {
        double seconds = TimelapseExporter.animationFrames(frames, FPS) / (double) FPS;
        return Math.max(0d, Math.min(1d, Math.log10(activeSeconds / seconds / 10d) / 3d));
    }

    private static double cappedSpeedFloor(double ramp) {
        return Math.min(1.5d, 1d + 2d * ramp);
    }

    private static double rawZoomScale(double p90Meters, double comfortScale) {
        return p90Meters * W * cameraAlpha(comfortScale) / (6600d * 8d);
    }

    private static double expectedZoomScale(double p90Meters, double comfortScale, double ramp) {
        return Math.min(1.5d, Math.max(rawZoomScale(p90Meters, comfortScale), 1d + 2d * ramp));
    }

    private static void assertCarInSafeRect(RoutedJourney trip, int frame, FollowCamera.Viewport viewport) {
        float[] xy = projectSample(trip, frame, viewport);
        assertTrue("frame " + frame + ": projected car outside safe bounds: " + Arrays.toString(xy),
                xy[0] >= SAFE_LEFT - PIXEL_EPS && xy[0] <= SAFE_RIGHT + PIXEL_EPS
                        && xy[1] >= SAFE_TOP - PIXEL_EPS && xy[1] <= SAFE_BOTTOM + PIXEL_EPS);
    }

    private static void addPeriodicLegs(List<JourneyTimeline.Point> points, long start, long end,
                                        long legSeconds, double west, double east) {
        int step = 0;
        for (long second = start; second <= end; second += legSeconds) {
            points.add(new JourneyTimeline.Point(second, 0d, step % 2 == 0 ? west : east));
            step++;
        }
    }

    private static void addAlternatingLegs(List<JourneyTimeline.Point> points, int start, int end,
                                           double west, double east) {
        // Keep very large frame steps in a compact area so the fixture tests motion, not atlas extent.
        for (int second = start; second <= end; second++) {
            points.add(new JourneyTimeline.Point(second, 0d, (second - start) % 2 == 0 ? west : east));
        }
    }

    private static List<Double> frameDistances(RoutedJourney trip, int frames, boolean withinTripOnly) {
        List<Double> distances = new ArrayList<>();
        double[] previous = null;
        int previousTrip = -1;
        for (int f = 0; f < TimelapseExporter.animationFrames(frames, FPS); f++) {
            double timestamp = trip.timestampAtPlaybackProgress(TimelapseExporter.travelProgress(f, frames, FPS));
            double[] position = trip.positionAt(timestamp);
            int tripIndex = trip.tripIndexAt(timestamp);
            if (previous != null && (!withinTripOnly || tripIndex == previousTrip)) {
                distances.add(LocationMath.distanceMeters(previous[0], previous[1], position[0], position[1]));
            }
            previous = position;
            previousTrip = tripIndex;
        }
        return distances;
    }

    private static double percentile(List<Double> distances, double fraction) {
        List<Double> sorted = new ArrayList<>(distances);
        Collections.sort(sorted);
        return sorted.get((int) Math.ceil(fraction * sorted.size()) - 1);
    }

    private static void assertProfile(FollowCamera.Plan plan, double zoomScale, double comfortScale) {
        assertNotNull("Calmer Follow plan must retain its profile", plan.profile);
        assertEquals(zoomScale, plan.profile.scale, 1e-6);
        assertEquals(comfortScale, plan.profile.comfortScale, 1e-6);
        assertEquals(FollowCamera.CALMER_HORIZONTAL_SPAN_METERS * zoomScale,
                plan.profile.spanMeters, 1e-4);
        assertEquals(zoomFor(zoomScale), plan.profile.zoom, 1e-6);
        assertEquals(worldPixels(zoomFor(zoomScale)), plan.profile.worldSizePx,
                worldPixels(zoomFor(zoomScale)) * 1e-6);
        assertEquals(cameraAlpha(comfortScale), plan.profile.originAlpha, EPS);
        assertEquals(Math.max(0.04d, 0.25d / Math.sqrt(comfortScale)), plan.profile.headingAlpha, EPS);
        assertEquals(Math.max(1d, 5d / Math.sqrt(comfortScale)), plan.profile.headingMaxStepDeg, EPS);
    }

    private static float[] followEncoderHeadings(RoutedJourney journey, FollowCamera.Plan plan) {
        return TimelapseExporter.computeFollowHeadings(journey, plan, FRAMES, FPS);
    }

    private static float[] referenceHeadings(RoutedJourney trip, double alpha, double cap) {
        float[] result = new float[FRAMES];
        double heading = 0d;
        for (int f = 0; f < FRAMES; f++) {
            double ts = trip.timestampAtPlaybackProgress(TimelapseExporter.travelProgress(f, FRAMES, FPS));
            double target = trip.bearingAt(ts, heading);
            heading = f == 0 ? LocationMath.normalizeHeading(target)
                    : LocationMath.smoothHeading(heading, target, alpha, cap);
            result[f] = (float) heading;
        }
        return result;
    }

    private static double maxTurn(float[] headings) {
        double max = 0d;
        for (int f = 1; f < headings.length; f++) {
            max = Math.max(max, Math.abs(LocationMath.shortestAngleDelta(headings[f - 1], headings[f])));
        }
        return max;
    }
}
