package com.bydwatch.companion.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.OsrmRouteResolver;
import com.bydwatch.companion.data.Ping;
import com.bydwatch.companion.data.RouteResolver;
import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.RoutedJourney;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class TimelapseExporterTest {

    /** {south, west, north, east} */
    private static final double[] BOUNDS = {0d, 0d, 1d, 1d};

    @Test
    public void theSouthWestCornerLandsOnTheBottomLeftPixel() {
        float[] xy = TimelapseExporter.project(0d, 0d, BOUNDS, 100, 200);

        assertEquals(0f, xy[0], 0.01f);
        assertEquals(200f, xy[1], 0.01f);
    }

    @Test
    public void theNorthEastCornerLandsOnTheTopRightPixel() {
        float[] xy = TimelapseExporter.project(1d, 1d, BOUNDS, 100, 200);

        assertEquals(100f, xy[0], 0.01f);
        assertEquals(0f, xy[1], 0.01f);
    }

    @Test
    public void theCentreOfTheBoundsIsTheCentreOfTheCanvas() {
        float[] xy = TimelapseExporter.project(0.5d, 0.5d, BOUNDS, 100, 200);

        assertEquals(50f, xy[0], 0.01f);
        assertEquals(100f, xy[1], 0.5f);
    }

    @Test
    public void theExportIsStrictPortraitNineBySixteenAndEncodable() {
        assertEquals(720, TimelapseExporter.WIDTH);
        assertEquals(1280, TimelapseExporter.HEIGHT);
        assertEquals(TimelapseExporter.WIDTH * 16, TimelapseExporter.HEIGHT * 9);
        assertEquals(0, TimelapseExporter.WIDTH % 16);
        assertEquals(0, TimelapseExporter.HEIGHT % 16);
    }

    @Test
    public void theFrameHeightIgnoresTheSnapshotAspect() {
        Bitmap tall = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888);
        Bitmap wide = Bitmap.createBitmap(2000, 1280, Bitmap.Config.ARGB_8888);

        assertEquals(1280, TimelapseExporter.heightFor(tall));
        assertEquals(1280, TimelapseExporter.heightFor(wide));
        assertEquals(1280, TimelapseExporter.heightFor(null));
    }

    @Test
    public void aTallSnapshotIsCentreCroppedToTheNineBySixteenFrame() {
        Rect rect = TimelapseExporter.cropSourceRect(1080, 2340, 720, 1280);

        assertEquals(new Rect(0, 210, 1080, 2130), rect);
    }

    @Test
    public void aWideSnapshotIsCentreCroppedHorizontally() {
        Rect rect = TimelapseExporter.cropSourceRect(2000, 1280, 720, 1280);

        assertEquals(new Rect(640, 0, 1360, 1280), rect);
    }

    @Test
    public void unusableDimensionsHaveNoCrop() {
        assertNull(TimelapseExporter.cropSourceRect(0, 2340, 720, 1280));
        assertNull(TimelapseExporter.cropSourceRect(1080, 0, 720, 1280));
        assertNull(TimelapseExporter.cropSourceRect(1080, 2340, 0, 1280));
        assertNull(TimelapseExporter.cropSourceRect(1080, 2340, 720, 0));
    }

    @Test
    public void croppedBoundsProjectToTheSameVisualSpotAsTheFullSnapshot() {
        // {south, west, north, east}
        double[] bounds = {1.0d, 100.0d, 2.0d, 102.0d};
        Rect rect = TimelapseExporter.cropSourceRect(1080, 2340, 720, 1280);
        double[] cropped = TimelapseExporter.cropBoundsForAspect(bounds, 1080, 2340, 720, 1280);
        assertNotNull(cropped);
        assertNotNull(rect);

        double lat = 1.5d;
        double lng = 100.5d;
        float[] full = TimelapseExporter.project(lat, lng, bounds, 1080, 2340);
        float[] actual = TimelapseExporter.project(lat, lng, cropped, 720, 1280);

        float expectedX = (full[0] - rect.left) * 720f / rect.width();
        float expectedY = (full[1] - rect.top) * 1280f / rect.height();
        assertEquals(expectedX, actual[0], 0.01f);
        assertEquals(expectedY, actual[1], 0.01f);
    }

    @Test
    public void croppedBoundsKeepBothEndpointsInsideTheFrame() {
        double[] bounds = {1.0d, 100.0d, 2.0d, 102.0d};
        double[] cropped = TimelapseExporter.cropBoundsForAspect(bounds, 1080, 2340, 720, 1280);

        // The exact centre of the crop lands on the exact centre of the frame.
        float[] centre = TimelapseExporter.project(1.5d, 101.0d, cropped, 720, 1280);
        assertEquals(360f, centre[0], 0.5f);
        assertEquals(640f, centre[1], 0.5f);
    }

    @Test
    public void theTallScreenPaddingMatchesThePortraitExportFrame() {
        int[] padding = TimelapseActivity.exportViewportPadding(1080, 2400, 24);

        assertEquals(24, padding[0]);
        assertEquals(264, padding[1]);
        assertEquals(24, padding[2]);
        assertEquals(264, padding[3]);
    }

    @Test
    public void theDefaultExportDurationIsFifteenSeconds() {
        assertEquals(15, TimelapseActivity.resolveExportDurationSeconds(
                TimelapseActivity.DEFAULT_EXPORT_DURATION_INDEX));
    }

    @Test
    public void exportDurationIndicesMapToTheOfferedLengths() {
        assertEquals(10, TimelapseActivity.resolveExportDurationSeconds(0));
        assertEquals(15, TimelapseActivity.resolveExportDurationSeconds(1));
        assertEquals(30, TimelapseActivity.resolveExportDurationSeconds(2));
        assertEquals(60, TimelapseActivity.resolveExportDurationSeconds(3));
    }

    @Test
    public void outOfRangeExportDurationIndicesFallBackToFifteenSeconds() {
        assertEquals(15, TimelapseActivity.resolveExportDurationSeconds(-1));
        assertEquals(15, TimelapseActivity.resolveExportDurationSeconds(99));
    }

    @Test
    public void missingBoundsKeepFullTrailAndMarkerScale() {
        assertEquals(1f, TimelapseExporter.zoomScaleForBounds(null), 0f);
    }

    @Test
    public void aNeighbourhoodRouteKeepsFullScale() {
        double[] bounds = {0d, 0d, 0.005d, 0.01d};

        assertEquals(1f, TimelapseExporter.zoomScaleForBounds(bounds), 0f);
    }

    @Test
    public void aCityWideRouteScalesTheTrailDown() {
        double[] bounds = {0d, 0d, 0.1d, 0.13d};

        float scale = TimelapseExporter.zoomScaleForBounds(bounds);

        assertTrue("expected a shrunken but not minimum scale, was " + scale,
                scale >= 0.48f && scale < 0.75f);
    }

    @Test
    public void aWideRouteHitsTheMinimumScale() {
        double[] bounds = {0d, 0d, 8d, 10d};

        assertEquals(0.48f, TimelapseExporter.zoomScaleForBounds(bounds), 1e-6f);
    }

    @Test
    public void endpointRadiusStaysReadableAtTheMinimumZoom() {
        assertTrue("expected a readable minimum radius, was "
                        + TimelapseExporter.endpointRadius(0.48f),
                TimelapseExporter.endpointRadius(0.48f) >= 14f);
        assertEquals(24f, TimelapseExporter.endpointRadius(1f), 1e-6f);
    }

    @Test
    public void travelStartsAtZero() {
        assertEquals(0f, TimelapseExporter.travelProgress(0, 30 * TimelapseExporter.FPS,
                TimelapseExporter.FPS), 0f);
    }

    @Test
    public void theFinalFramesHoldOnArrival() {
        int totalFrames = 30 * TimelapseExporter.FPS;

        assertEquals(1f, TimelapseExporter.travelProgress(totalFrames - 1, totalFrames,
                TimelapseExporter.FPS), 0f);
        assertEquals(1f, TimelapseExporter.travelProgress(totalFrames - 10, totalFrames,
                TimelapseExporter.FPS), 0f);
    }

    @Test
    public void progressRisesMonotonicallyThroughTheTravelPortion() {
        int totalFrames = 30 * TimelapseExporter.FPS;
        float previous = -1f;

        for (int frame = 0; frame < totalFrames - 60; frame++) {
            float progress = TimelapseExporter.travelProgress(frame, totalFrames,
                    TimelapseExporter.FPS);
            assertTrue("progress fell at frame " + frame, progress > previous);
            previous = progress;
        }
    }

    @Test
    public void trailFreshnessDecaysSmoothlyIntoTheCometWindow() {
        assertEquals(1f, TimelapseExporter.trailFreshness(0f, true), 1e-6f);
        assertEquals(1f, TimelapseExporter.trailFreshness(-1f, true), 1e-6f);

        float early = TimelapseExporter.trailFreshness(0.05f, true);
        float late = TimelapseExporter.trailFreshness(0.20f, true);
        assertTrue("freshness should strictly decay, was " + early + " then " + late,
                early > late && late > 0f);

        assertEquals(0f, TimelapseExporter.trailFreshness(TimelapseExporter.COMET_WINDOW, true),
                1e-6f);
        assertEquals(0f, TimelapseExporter.trailFreshness(2f, true), 1e-6f);
    }

    @Test
    public void priorTripsAreDimmedBelowTheActiveTrip() {
        float active = TimelapseExporter.trailFreshness(0.08f, true);
        float prior = TimelapseExporter.trailFreshness(0.08f, false);

        assertTrue("prior trips should recede, was " + prior + " vs " + active, prior < active);
        assertEquals(0.28f, TimelapseExporter.trailFreshness(0f, false), 1e-6f);
    }

    @Test
    public void ghostTrailKeepsAFaintAlphaFloor() {
        assertEquals(116, TimelapseExporter.trailCoreAlpha(0f));
        assertEquals(255, TimelapseExporter.trailCoreAlpha(1f));

        int mid = TimelapseExporter.trailCoreAlpha(0.5f);
        assertTrue("mid freshness should sit between the floor and full, was " + mid,
                mid > 116 && mid < 255);
    }

    @Test
    public void arrivalHoldShowsZeroSpeedInHud() {
        RoutedJourney journey = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(1000L, 0d, 0d),
                        new JourneyTimeline.Point(1060L, 0d, 0.01d)), 1800L),
                Collections.singletonList(null));
        double midMoment = journey.timestampAtPlaybackProgress(0.5d);

        assertEquals(0L, TimelapseExporter.hudSpeedKmh(journey, journey.endTs(), 1f));
        assertTrue("mid-drive speed should still be reported, was "
                        + TimelapseExporter.hudSpeedKmh(journey, midMoment, 0.5f),
                TimelapseExporter.hudSpeedKmh(journey, midMoment, 0.5f) > 0L);
    }

    @Test
    public void socInterpolationClampsLikePosition() {
        assertEquals(Integer.valueOf(71), RoutedJourney.interpolateSoc(71, 65, 0d));
        assertEquals(Integer.valueOf(68), RoutedJourney.interpolateSoc(71, 65, 0.5d));
        assertEquals(Integer.valueOf(65), RoutedJourney.interpolateSoc(71, 65, 1d));
        assertEquals(Integer.valueOf(71), RoutedJourney.interpolateSoc(71, 65, -0.5d));
        assertEquals(Integer.valueOf(65), RoutedJourney.interpolateSoc(71, 65, 1.5d));
        assertNull(RoutedJourney.interpolateSoc(null, null, 0.5d));
        assertEquals(Integer.valueOf(71), RoutedJourney.interpolateSoc(71, null, 0.5d));
        assertEquals(Integer.valueOf(65), RoutedJourney.interpolateSoc(null, 65, 0.5d));
    }

    @Test
    public void journeyBuiltFromPingsCarriesSocAtTheRequestedMoment() {
        List<Ping> pings = Arrays.asList(
                new Ping(1000L, 1000L, -6.20d, 106.80d, null, 1, 71),
                new Ping(2000L, 2000L, -6.19d, 106.80d, null, 1, 65));
        JourneyTimeline built = JourneyTimeline.fromPings(
                pings, 0L, Long.MAX_VALUE, JourneyTimeline.DEFAULT_GAP_SECONDS);
        RoutedJourney journey = RoutedJourney.of(built, null);

        assertEquals(Integer.valueOf(71), journey.socAt(1000L));
        assertEquals(Integer.valueOf(68), journey.socAt(1500L));
        assertEquals(Integer.valueOf(65), journey.socAt(2000L));
        assertEquals(Integer.valueOf(71), journey.socAt(500L));
        assertEquals(Integer.valueOf(65), journey.socAt(2500L));
    }

    @Test
    public void journeyWithoutSocRendersAnEmDash() {
        List<Ping> pings = Arrays.asList(
                new Ping(1000L, 1000L, -6.20d, 106.80d, null, 1),
                new Ping(2000L, 2000L, -6.19d, 106.80d, null, 1));
        JourneyTimeline built = JourneyTimeline.fromPings(
                pings, 0L, Long.MAX_VALUE, JourneyTimeline.DEFAULT_GAP_SECONDS);
        RoutedJourney journey = RoutedJourney.of(built, null);

        assertNull(journey.socAt(1500L));
        assertEquals("—", TimelapseExporter.hudSocText(journey.socAt(1500L)));
        assertEquals("—", TimelapseExporter.hudSocValue(null));
        assertEquals("71%", TimelapseExporter.hudSocText(71));
    }

    @Test
    public void casingDropsCompletelyOnGhostHistory() {
        assertEquals(0, TimelapseExporter.trailCasingAlpha(0f));
        assertEquals(0, TimelapseExporter.trailCasingAlpha(0.20f));
        assertTrue("past the ghost threshold the casing should appear",
                TimelapseExporter.trailCasingAlpha(0.30f) > 0);
        assertEquals(255, TimelapseExporter.trailCasingAlpha(1f));
    }

    @Test
    public void aParkedBreakKeepsEachTripAsItsOwnTrailSegment() {
        RoutedJourney journey = twoTripJourney();

        List<MapSurface.TrailSegment> segments =
                TimelapseExporter.previewTrailSegments(journey, 1f, journey.endTs());

        assertFalse(segments.isEmpty());
        for (MapSurface.TrailSegment segment : segments) {
            assertTrue("each segment needs a drawable polyline, was " + segment.points.size(),
                    segment.points.size() >= 2);
            boolean firstTrip = false;
            boolean secondTrip = false;
            for (MapSurface.Point point : segment.points) {
                if (Math.abs(point.lng - 0.01d) < 1e-9) firstTrip = true;
                if (Math.abs(point.lng - 0.03d) < 1e-9) secondTrip = true;
            }
            assertFalse("the parked break must not be bridged into one polyline",
                    firstTrip && secondTrip);
        }
    }

    @Test
    public void theActiveHeadIsFresherThanThePriorTrip() {
        RoutedJourney journey = twoTripJourney();

        List<MapSurface.TrailSegment> segments =
                TimelapseExporter.previewTrailSegments(journey, 1f, journey.endTs());

        float priorFreshness = -1f;
        float activeFreshness = -1f;
        for (MapSurface.TrailSegment segment : segments) {
            boolean prior = true;
            for (MapSurface.Point point : segment.points) {
                if (point.lng >= 0.019d) prior = false;
            }
            if (prior) {
                priorFreshness = Math.max(priorFreshness, segment.freshness);
            } else {
                activeFreshness = Math.max(activeFreshness, segment.freshness);
            }
        }

        assertTrue("expected both a prior and an active segment",
                priorFreshness >= 0f && activeFreshness >= 0f);
        assertTrue("the active head should be fresher, was " + activeFreshness
                        + " vs " + priorFreshness,
                activeFreshness > priorFreshness);
    }

    @Test
    public void parkedStopAppearsOncePlaybackReachesTheBreak() {
        RoutedJourney journey = twoTripJourney();

        assertTrue(TimelapseExporter.previewStopPoints(journey, 300d).isEmpty());

        List<MapSurface.Point> stops = TimelapseExporter.previewStopPoints(journey, journey.endTs());

        assertEquals(1, stops.size());
        assertEquals(0d, stops.get(0).lat, 1e-9);
        assertEquals(0.01d, stops.get(0).lng, 1e-9);
    }

    @Test
    public void exportRegionKeepsTheNineBySixteenExportAspect() {
        List<MapSurface.Point> points = new ArrayList<>();
        points.add(new MapSurface.Point(1.30d, 103.80d));
        points.add(new MapSurface.Point(1.32d, 103.82d));

        double[] region = TimelapseExporter.exportRegionBounds(points);
        double middleLat = (region[0] + region[2]) / 2d;
        double physicalWidth = (region[3] - region[1])
                * Math.cos(Math.toRadians(middleLat));
        double physicalHeight = region[2] - region[0];
        assertEquals(9d / 16d, physicalWidth / physicalHeight, 0.01d);
    }

    @Test
    public void aTinyOrEmptyRouteStillYieldsTheMinimumSpan() {
        double[] empty = TimelapseExporter.exportRegionBounds(new ArrayList<>());
        assertNotNull(empty);
        assertTrue(empty[2] - empty[0] >= 0.008d);
        assertTrue(empty[3] - empty[1] >= 0.008d);

        List<MapSurface.Point> tiny = new ArrayList<>();
        tiny.add(new MapSurface.Point(1d, 1d));
        tiny.add(new MapSurface.Point(1.000001d, 1.000001d));
        double[] region = TimelapseExporter.exportRegionBounds(tiny);

        assertTrue(region[2] - region[0] >= 0.008d);
        assertTrue(region[3] - region[1] >= 0.008d);
    }

    @Test
    public void smoothedHeadingsStayWrappedAndSettleOnTheDirectionOfTravel() {
        RoutedJourney journey = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(1000L, 0d, 0d),
                        new JourneyTimeline.Point(1060L, 0d, 0.01d)), 1800L),
                Collections.singletonList(null));

        float[] headings = TimelapseExporter.computeSmoothHeadings(journey,
                15 * TimelapseExporter.FPS, TimelapseExporter.FPS);

        assertEquals(15 * TimelapseExporter.FPS, headings.length);
        for (float heading : headings) {
            assertTrue("heading must stay wrapped, was " + heading,
                    heading >= 0f && heading < 360f);
        }
        assertEquals(90f, headings[headings.length - 1], 2f);
    }

    @Test
    public void smoothedHeadingsAreSafeWithoutAUsableJourney() {
        assertEquals(0, TimelapseExporter.computeSmoothHeadings(null, 0,
                TimelapseExporter.FPS).length);

        // No journey: every frame gets a usable, wrapped heading (north) instead of a crash.
        float[] headings = TimelapseExporter.computeSmoothHeadings(null, 30,
                TimelapseExporter.FPS);
        assertEquals(30, headings.length);
        for (float heading : headings) {
            assertEquals(0f, heading, 0f);
        }
    }

    @Test
    public void snapshotBoundsSelectsWhicheverPixelSpaceCentersOnTheRegion() {
        double centerLat = -5.41d;
        double centerLng = 105.26d;

        assertTrue("the logical midpoint lands on the requested centre, so logical pixels win",
                MapLibreMapSurface.useLogicalSnapshotPixels(centerLat, centerLng,
                        -5.41d, 105.26d,
                        -5.46d, 105.31d));

        assertFalse("the bitmap midpoint lands on the requested centre, so bitmap pixels win",
                MapLibreMapSurface.useLogicalSnapshotPixels(centerLat, centerLng,
                        -5.385d, 105.235d,
                        -5.41d, 105.26d));
    }

    @Test
    public void optionAHudRendersCleanlyWithAndWithoutBrandingAndFormatsDuration() {
        assertEquals("0 min", TimelapseExporter.formatHudDuration(0L));
        assertEquals("22 min", TimelapseExporter.formatHudDuration(1320L));
        assertEquals("1h 05m", TimelapseExporter.formatHudDuration(3900L));

        Bitmap frame = Bitmap.createBitmap(TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT,
                Bitmap.Config.ARGB_8888);
        RoutedJourney journey = twoTripJourney();

        TimelapseExporter.drawHud(new Canvas(frame), new Paint(Paint.ANTI_ALIAS_FLAG), journey,
                journey.endTs(), 1f, null, "BYD Open Remote");

        assertEquals(720, frame.getWidth());
        assertEquals(1280, frame.getHeight());

        // Branding off: the banner must render just as cleanly without the brand pill.
        TimelapseExporter.drawHud(new Canvas(frame), new Paint(Paint.ANTI_ALIAS_FLAG), journey,
                journey.endTs(), 1f, null, null);

        assertEquals(720, frame.getWidth());
        assertEquals(1280, frame.getHeight());
    }

    @Test
    public void exportRegionKeepsRouteInsideSafeZone() {
        List<MapSurface.Point> tall = new ArrayList<>();
        tall.add(new MapSurface.Point(1.00d, 103.80d));
        tall.add(new MapSurface.Point(1.20d, 103.81d));

        List<MapSurface.Point> wide = new ArrayList<>();
        wide.add(new MapSurface.Point(1.00d, 103.80d));
        wide.add(new MapSurface.Point(1.01d, 104.00d));

        for (List<MapSurface.Point> points : Arrays.asList(tall, wide)) {
            double minLat = Double.MAX_VALUE;
            double maxLat = -Double.MAX_VALUE;
            double minLng = Double.MAX_VALUE;
            double maxLng = -Double.MAX_VALUE;
            for (MapSurface.Point point : points) {
                minLat = Math.min(minLat, point.lat);
                maxLat = Math.max(maxLat, point.lat);
                minLng = Math.min(minLng, point.lng);
                maxLng = Math.max(maxLng, point.lng);
            }

            double[] bounds = TimelapseExporter.exportRegionBounds(points);
            float[] southWest = TimelapseExporter.project(minLat, minLng, bounds,
                    TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT);
            float[] northEast = TimelapseExporter.project(maxLat, maxLng, bounds,
                    TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT);

            float leftX = southWest[0];
            float bottomY = southWest[1];
            float rightX = northEast[0];
            float topY = northEast[1];

            assertTrue("route breached the HUD, top was " + topY,
                    topY >= TimelapseExporter.HUD_TOP_SAFE_PX - 1f);
            assertTrue("route breached the progress bar, bottom was " + bottomY,
                    bottomY <= TimelapseExporter.HEIGHT - TimelapseExporter.HUD_BOTTOM_SAFE_PX + 1f);
            assertTrue("route breached the left edge, left was " + leftX,
                    leftX >= TimelapseExporter.SIDE_SAFE_PX - 1f);
            assertTrue("route breached the right edge, right was " + rightX,
                    rightX <= TimelapseExporter.WIDTH - TimelapseExporter.SIDE_SAFE_PX + 1f);
        }
    }

    @Test
    public void customExportSecondsAreValidatedInsideTheSupportedRange() {
        assertEquals(Integer.valueOf(5), TimelapseActivity.parseCustomExportSeconds("5"));
        assertEquals(Integer.valueOf(45), TimelapseActivity.parseCustomExportSeconds(" 45 "));
        assertEquals(Integer.valueOf(120), TimelapseActivity.parseCustomExportSeconds("120"));

        assertNull(TimelapseActivity.parseCustomExportSeconds("4"));
        assertNull(TimelapseActivity.parseCustomExportSeconds("0"));
        assertNull(TimelapseActivity.parseCustomExportSeconds("121"));
        assertNull(TimelapseActivity.parseCustomExportSeconds("999"));
        assertNull(TimelapseActivity.parseCustomExportSeconds(""));
        assertNull(TimelapseActivity.parseCustomExportSeconds("   "));
        assertNull(TimelapseActivity.parseCustomExportSeconds("abc"));
        assertNull(TimelapseActivity.parseCustomExportSeconds(null));
    }

    @Test
    public void exportSecondsNormalizeIntoTheSupportedRange() {
        assertEquals(5, ConfigStore.normalizeTimelapseExportSeconds(0));
        assertEquals(5, ConfigStore.normalizeTimelapseExportSeconds(5));
        assertEquals(15, ConfigStore.normalizeTimelapseExportSeconds(15));
        assertEquals(120, ConfigStore.normalizeTimelapseExportSeconds(120));
        assertEquals(120, ConfigStore.normalizeTimelapseExportSeconds(999));
    }

    @Test
    public void resolveRouteLegsRoutesAllLegsAcrossMultipleTripsWithoutFortyLegCap() {
        JourneyTimeline built = seventyFiveLegJourney();
        RecordingRouteResolver resolver = new RecordingRouteResolver();

        List<List<double[]>> routes =
                TimelapseActivity.resolveRouteLegs(built, resolver, null, null);

        assertEquals(built.size() - 1, routes.size());

        int joinable = 0;
        for (int i = 1; i < built.size(); i++) {
            boolean expected = built.connected(i)
                    && LocationMath.distanceMeters(built.get(i - 1).lat, built.get(i - 1).lng,
                    built.get(i).lat, built.get(i).lng) >= 5d;
            if (expected) {
                joinable++;
                assertNotNull("joinable leg " + i + " stopped before its road was resolved",
                        routes.get(i - 1));
            } else {
                assertNull("leg " + i + " is a break or a parked stop, not a drive",
                        routes.get(i - 1));
            }
        }
        assertEquals("fixture must exceed the old 40-leg cutoff", 75, joinable);

        for (List<RouteResolver.Waypoint> chunk : resolver.chunks) {
            assertTrue("a chunk carried " + chunk.size() + " waypoints",
                    chunk.size() <= OsrmRouteResolver.MAX_BATCH_WAYPOINTS);
        }
        assertTrue("batching must use fewer calls than legs, was " + resolver.chunks.size(),
                resolver.chunks.size() < 75);

        int nullHeadings = 0;
        for (List<RouteResolver.Waypoint> chunk : resolver.chunks) {
            for (RouteResolver.Waypoint waypoint : chunk) {
                if (waypoint.heading == null) {
                    nullHeadings++;
                    assertTrue("only a trip boundary may drop its heading",
                            matchesBoundaryPoint(built, waypoint.lat, waypoint.lng));
                } else {
                    int idx = (int) Math.round(waypoint.heading) - 100;
                    assertTrue("heading must survive as its point's index, was "
                            + waypoint.heading, idx >= 0 && idx < built.size());
                    JourneyTimeline.Point point = built.get(idx);
                    assertEquals(point.lat, waypoint.lat, 1e-9d);
                    assertEquals(point.lng, waypoint.lng, 1e-9d);
                    assertFalse("interior waypoint " + idx + " must keep its heading",
                            isTripBoundary(built, idx));
                }
            }
        }
        assertEquals("one dropped heading per trip start and end", 6, nullHeadings);
        assertEquals("batched answers must not need a per-leg fallback", 0, resolver.routeCalls);
    }

    @Test
    public void resolveRouteLegsStopsWhenCancelled() {
        JourneyTimeline built = seventyFiveLegJourney();
        RecordingRouteResolver resolver = new RecordingRouteResolver();

        List<List<double[]>> routes = TimelapseActivity.resolveRouteLegs(
                built, resolver, () -> !resolver.chunks.isEmpty(), null);

        assertEquals("cancellation must stop before the second chunk", 1, resolver.chunks.size());

        int resolved = 0;
        for (List<double[]> route : routes) {
            if (route != null) resolved++;
        }
        assertEquals("only the first chunk's legs are resolved", 24, resolved);
    }

    /**
     * Three drives separated by parking breaks, 75 joinable legs in total, plus one stationary
     * ping pair that must never be sent to the router. Every point's heading encodes its index so
     * the recorded waypoints can be matched back.
     */
    private static JourneyTimeline seventyFiveLegJourney() {
        List<Ping> pings = new ArrayList<>();
        long ts = 0L;

        double lat = -6.20d;
        for (int i = 0; i < 26; i++) {
            pings.add(ping(ts, lat, 106.80d, pings.size()));
            ts += 100L;
            lat += 0.002d;
        }

        ts += 3600L;
        lat = -6.10d;
        for (int i = 0; i < 26; i++) {
            pings.add(ping(ts, lat, 106.80d, pings.size()));
            ts += 100L;
            lat += 0.002d;
        }

        ts += 3600L;
        lat = -6.00d;
        for (int i = 0; i < 26; i++) {
            if (i == 4) {
                // Same place as the previous fix, 100 s later: a parked stop, not a drive.
                pings.add(ping(ts, lat - 0.002d, 106.80d, pings.size()));
                ts += 100L;
            }
            pings.add(ping(ts, lat, 106.80d, pings.size()));
            ts += 100L;
            lat += 0.002d;
        }

        return JourneyTimeline.fromPings(
                pings, 0L, Long.MAX_VALUE, JourneyTimeline.DEFAULT_GAP_SECONDS);
    }

    private static Ping ping(long ts, double lat, double lng, int index) {
        return new Ping(ts, ts, lat, lng, 100d + index, 1);
    }

    private static boolean isTripBoundary(JourneyTimeline built, int index) {
        return index == 0
                || index == built.size() - 1
                || !built.connected(index)
                || !built.connected(index + 1);
    }

    private static boolean matchesBoundaryPoint(JourneyTimeline built, double lat, double lng) {
        for (int i = 0; i < built.size(); i++) {
            if (!isTripBoundary(built, i)) continue;
            if (Math.abs(built.get(i).lat - lat) < 1e-9d
                    && Math.abs(built.get(i).lng - lng) < 1e-9d) {
                return true;
            }
        }
        return false;
    }

    /** Records the waypoint chunks and answers every leg with a two-vertex straight line. */
    private static final class RecordingRouteResolver implements RouteResolver {
        final List<List<RouteResolver.Waypoint>> chunks = new ArrayList<>();
        int routeCalls;

        @Override
        public List<double[]> route(double latA, double lngA, Double headingA,
                                    double latB, double lngB, Double headingB) {
            routeCalls++;
            return Arrays.asList(new double[]{latA, lngA}, new double[]{latB, lngB});
        }

        @Override
        public List<List<double[]>> routeChain(List<RouteResolver.Waypoint> waypoints) {
            chunks.add(new ArrayList<>(waypoints));
            List<List<double[]>> out = new ArrayList<>(waypoints.size() - 1);
            for (int i = 1; i < waypoints.size(); i++) {
                RouteResolver.Waypoint a = waypoints.get(i - 1);
                RouteResolver.Waypoint b = waypoints.get(i);
                out.add(Arrays.asList(
                        new double[]{a.lat, a.lng}, new double[]{b.lat, b.lng}));
            }
            return out;
        }
    }

    /** Two drives separated by a break longer than the timeline's gap threshold. */
    private static RoutedJourney twoTripJourney() {
        List<JourneyTimeline.Point> pings = new ArrayList<>();
        pings.add(new JourneyTimeline.Point(0L, 0d, 0d));
        pings.add(new JourneyTimeline.Point(600L, 0d, 0.01d));
        pings.add(new JourneyTimeline.Point(4000L, 0.02d, 0.02d));
        pings.add(new JourneyTimeline.Point(4600L, 0.02d, 0.03d));
        JourneyTimeline timeline = JourneyTimeline.of(pings, JourneyTimeline.DEFAULT_GAP_SECONDS);

        List<List<double[]>> routes = new ArrayList<>();
        routes.add(straightRoute(0d, 0d, 0d, 0.01d, 5));
        routes.add(null);
        routes.add(straightRoute(0.02d, 0.02d, 0.02d, 0.03d, 5));
        return RoutedJourney.of(timeline, routes);
    }

    private static List<double[]> straightRoute(double lat0, double lng0, double lat1, double lng1,
                                                int count) {
        List<double[]> points = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            double f = i / (double) (count - 1);
            points.add(new double[]{lat0 + (lat1 - lat0) * f, lng0 + (lng1 - lng0) * f});
        }
        return points;
    }
}
