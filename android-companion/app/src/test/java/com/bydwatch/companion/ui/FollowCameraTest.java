package com.bydwatch.companion.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;

import com.bydwatch.companion.R;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.RoutedJourney;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.GraphicsMode;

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
public class FollowCameraTest {

    private static final int W = TimelapseExporter.WIDTH;
    private static final int H = TimelapseExporter.HEIGHT;
    private static final int FPS = TimelapseExporter.FPS;
    private static final int FRAMES_15S = 15 * FPS;

    @Test
    public void defaultCameraModeIsOverviewAndNormalizesInput() {
        assertEquals(ConfigStore.CAMERA_MODE_OVERVIEW, ConfigStore.DEFAULT_TIMELAPSE_CAMERA_MODE);
        assertEquals(FollowCamera.Mode.OVERVIEW, FollowCamera.normalizeMode(null));
        assertEquals(FollowCamera.Mode.OVERVIEW, FollowCamera.normalizeMode(""));
        assertEquals(FollowCamera.Mode.OVERVIEW, FollowCamera.normalizeMode("unknown"));
        assertEquals(FollowCamera.Mode.OVERVIEW, FollowCamera.normalizeMode("overview"));
        assertEquals(FollowCamera.Mode.FOLLOW, FollowCamera.normalizeMode("follow"));
        assertEquals(FollowCamera.Mode.FOLLOW, FollowCamera.normalizeMode(" FOLLOW "));

        assertEquals(ConfigStore.CAMERA_MODE_OVERVIEW,
                ConfigStore.normalizeTimelapseCameraMode("bogus"));
        assertEquals(ConfigStore.CAMERA_MODE_FOLLOW,
                ConfigStore.normalizeTimelapseCameraMode("follow"));
        try {
            assertTrue(ConfigStore.class.getMethod("getTimelapseCameraMode").isDefault());
            assertTrue(ConfigStore.class.getMethod("setTimelapseCameraMode", String.class).isDefault());
        } catch (NoSuchMethodException e) {
            throw new AssertionError("missing camera mode preference methods", e);
        }
    }

    @Test
    public void equatorViewportUsesApprovedThreePointThreeKmSpanAndStableZoom() {
        FollowCamera.Viewport eq = FollowCamera.resolveExportViewport(0d, 106.8d);
        double spanMeters = LocationMath.distanceMeters(
                eq.targetLat, eq.bounds[1], eq.targetLat, eq.bounds[3]);
        assertEquals(3300d, spanMeters, 5d);
        assertEquals(FollowCamera.FOLLOW_ZOOM, eq.zoom, 1e-9d);
        assertEquals(0.5d, eq.anchorX, 1e-9d);
        assertEquals(0.43d, eq.anchorY, 1e-9d);

        // Zoom remains fixed (not adaptive per frame) across latitudes.
        FollowCamera.Viewport jakarta = FollowCamera.resolveExportViewport(-6.2d, 106.8d);
        FollowCamera.Viewport london = FollowCamera.resolveExportViewport(51.5d, -0.1d);
        assertEquals(eq.zoom, jakarta.zoom, 1e-9d);
        assertEquals(eq.zoom, london.zoom, 1e-9d);
        assertEquals(eq.worldSizePx, jakarta.worldSizePx, 1e-6d);
        assertEquals(eq.worldSizePx, london.worldSizePx, 1e-6d);
    }

    @Test
    public void carProjectsWithinOnePixelOfApprovedAnchorAndRouteStaysAligned() {
        double[][] samples = {
                {0d, 0d},
                {-6.2088d, 106.8456d},
                {35.6762d, 139.6503d},
                {60.1699d, 24.9384d},
                {0.01d, 179.995d},
                {-0.01d, -179.995d}
        };
        for (double[] p : samples) {
            FollowCamera.Viewport vp = FollowCamera.resolveExportViewport(p[0], p[1]);
            float[] xy = FollowCamera.project(p[0], p[1], vp.bounds, W, H);
            assertEquals("anchor X at " + p[0] + "," + p[1], 360f, xy[0], 0.05f);
            assertEquals("anchor Y at " + p[0] + "," + p[1], 550.4f, xy[1], 0.05f);
        }

        // Verify a route vertex north-east of the car lands strictly right and up, and matches
        // Web Mercator pixel offsets.
        FollowCamera.Viewport vp = FollowCamera.resolveExportViewport(-6.20d, 106.80d);
        float[] carXY = FollowCamera.project(-6.20d, 106.80d, vp.bounds, W, H);
        float[] neXY = FollowCamera.project(-6.195d, 106.805d, vp.bounds, W, H);
        assertTrue(neXY[0] > carXY[0]);
        assertTrue(neXY[1] < carXY[1]);
        double expectedDx = (0.005d / 360d) * vp.worldSizePx;
        assertEquals(expectedDx, neXY[0] - carXY[0], 0.1d);
    }

    @Test
    public void dateLineUnwrapsToShortSpanInsteadOfWrappingTheWorld() {
        double unwrapped = FollowCamera.unwrapLng(-179.99d, 179.99d);
        assertEquals(180.01d, unwrapped, 1e-9d);
        assertEquals(0.02d, unwrapped - 179.99d, 1e-9d);

        FollowCamera.Viewport vp = FollowCamera.resolveExportViewport(0d, 179.995d);
        assertTrue("expected narrow span < 0.1 deg, was " + (vp.bounds[3] - vp.bounds[1]),
                (vp.bounds[3] - vp.bounds[1]) < 0.1d);
        float[] acrossLine = FollowCamera.project(0d, -179.995d, vp.bounds, W, H);
        assertTrue("point across date line should stay inside frame, was " + acrossLine[0],
                acrossLine[0] > 0f && acrossLine[0] < W);

        RoutedJourney dateLineJourney = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, 0d, 179.995d),
                        new JourneyTimeline.Point(300L, 0d, -179.995d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Collections.singletonList(null));
        FollowCamera.PlanResult result = FollowCamera.planExport(dateLineJourney, FRAMES_15S, FPS);
        assertTrue("date line math plan should succeed, got " + result.failureReason,
                result.isSuccess());
        assertTrue(result.plan.singleAtlas);
        assertTrue("patch width must stay narrow, was " + result.plan.patches.get(0).pixelWidth,
                result.plan.patches.get(0).pixelWidth < 1200);
        assertTrue(result.plan.patches.get(0).crossesAntimeridian());
        assertEquals(FollowCamera.FailureReason.UNSUPPORTED_ANTIMERIDIAN,
                FollowCamera.validateCaptureGeometry(result.plan.patches.get(0)));
    }

    @Test
    public void edgeLatitudesOutsideMercatorLimitAreRejectedExplicitly() {
        RoutedJourney arctic = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, 84.995d, 10d),
                        new JourneyTimeline.Point(300L, 85.0d, 10.01d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Collections.singletonList(null));
        FollowCamera.PlanResult northFail = FollowCamera.planExport(arctic, FRAMES_15S, FPS);
        assertFalse(northFail.isSuccess());
        assertEquals(FollowCamera.FailureReason.UNSUPPORTED_LATITUDE, northFail.failureReason);

        RoutedJourney antarctic = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, -84.995d, 10d),
                        new JourneyTimeline.Point(300L, -85.0d, 10.01d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Collections.singletonList(null));
        FollowCamera.PlanResult southFail = FollowCamera.planExport(antarctic, FRAMES_15S, FPS);
        assertFalse(southFail.isSuccess());
        assertEquals(FollowCamera.FailureReason.UNSUPPORTED_LATITUDE, southFail.failureReason);
    }

    @Test
    public void previewViewportMatchesExportSpanAndCompensatesVisibleStrip() {
        FollowCamera.Viewport exportVp = FollowCamera.resolveExportViewport(-6.20d, 106.80d);
        FollowCamera.Viewport previewVp = FollowCamera.resolvePreviewViewport(
                -6.20d, 106.80d, 1080, 2400, 55, 160, 55, 700, 2.75f);

        double exportLonSpan = exportVp.bounds[3] - exportVp.bounds[1];
        double previewLonSpan = previewVp.bounds[3] - previewVp.bounds[1];
        assertEquals(exportLonSpan, previewLonSpan, 1e-6d);
        // Car anchor sits above the center of the visible strip (southward camera target shift).
        assertTrue("camera target should sit south of car for 43% anchor",
                previewVp.targetLat < -6.20d);
        assertEquals(-6.20d, previewVp.carLat, 1e-9d);
        assertEquals(106.80d, previewVp.targetLng, 1e-9d);

        // Repeatability: calling again produces identical target and zoom.
        FollowCamera.Viewport previewAgain = FollowCamera.resolvePreviewViewport(
                -6.20d, 106.80d, 1080, 2400, 55, 160, 55, 700, 2.75f);
        assertEquals(previewVp.targetLat, previewAgain.targetLat, 0d);
        assertEquals(previewVp.targetLng, previewAgain.targetLng, 0d);
        assertEquals(previewVp.zoom, previewAgain.zoom, 0d);
    }

    @Test
    public void shortTripPlansOneBoundedAtlasCoveringAll450Frames() {
        RoutedJourney journey = singleTripJourney(-6.20d, 106.80d, -6.19d, 106.81d, 600L);

        FollowCamera.PlanResult result = FollowCamera.planExport(journey, FRAMES_15S, FPS);

        assertTrue(result.isSuccess());
        FollowCamera.Plan plan = result.plan;
        assertTrue(plan.singleAtlas);
        assertEquals(1, plan.patches.size());
        assertEquals(FRAMES_15S, plan.framePatchIndex.length);
        assertEquals(FRAMES_15S, plan.frameViewports.length);
        FollowCamera.PatchSpec atlas = plan.patches.get(0);
        assertTrue(atlas.pixelWidth <= FollowCamera.MAX_ATLAS_DIM_PX);
        assertTrue(atlas.pixelHeight <= FollowCamera.MAX_ATLAS_DIM_PX);
        assertTrue(plan.totalEstimatedBytes <= FollowCamera.MAX_ATLAS_BYTES);
        assertNull(FollowCamera.validateCaptureGeometry(atlas));

        // Verify every frame viewport fits strictly inside the atlas.
        for (int f = 0; f < FRAMES_15S; f++) {
            RectF crop = FollowCamera.cropRectForViewport(
                    atlas.bounds(), atlas.pixelWidth, atlas.pixelHeight,
                    plan.frameViewports[f].bounds);
            assertTrue("frame " + f + " left < 0: " + crop.left, crop.left >= 0f);
            assertTrue("frame " + f + " top < 0: " + crop.top, crop.top >= 0f);
            assertTrue("frame " + f + " right > width: " + crop.right,
                    crop.right <= atlas.pixelWidth);
            assertTrue("frame " + f + " bottom > height: " + crop.bottom,
                    crop.bottom <= atlas.pixelHeight);
        }
    }

    @Test
    public void splitRecordingAcrossTwoSpansUsesBoundedPatchesAndNeverBridgesGap() {
        RoutedJourney split = splitTwoTripJourney();

        FollowCamera.PlanResult result = FollowCamera.planExport(split, FRAMES_15S, FPS);

        assertTrue("expected bounded multi-patch plan, got " + result.failureReason,
                result.isSuccess());
        FollowCamera.Plan plan = result.plan;
        assertFalse(plan.singleAtlas);
        assertTrue("expected >= 2 patches for separated trips, was " + plan.patches.size(),
                plan.patches.size() >= 2);
        assertTrue("expected <= MAX_PATCH_COUNT, was " + plan.patches.size(),
                plan.patches.size() <= FollowCamera.MAX_PATCH_COUNT);
        assertTrue("total bytes exceed cap: " + plan.totalEstimatedBytes,
                plan.totalEstimatedBytes <= FollowCamera.MAX_TOTAL_BITMAP_BYTES);

        for (FollowCamera.PatchSpec spec : plan.patches) {
            assertTrue(spec.pixelWidth <= FollowCamera.MAX_PATCH_WIDTH_PX);
            assertTrue(spec.pixelHeight <= FollowCamera.MAX_PATCH_HEIGHT_PX);
            assertNull(FollowCamera.validateCaptureGeometry(spec));
        }

        // Verify every driving/arrival frame maps to a Follow patch that completely covers it,
        // and every tail frame maps to the ending atlas (which must cover the whole transition).
        int animationFrames = TimelapseExporter.animationFrames(FRAMES_15S, FPS);
        for (int f = 0; f < animationFrames; f++) {
            assertEquals(0d, plan.frameEndingProgress[f], 0d);
            FollowCamera.PatchSpec spec = plan.patches.get(plan.framePatchIndex[f]);
            RectF crop = FollowCamera.cropRectForViewport(
                    spec.bounds(), spec.pixelWidth, spec.pixelHeight,
                    plan.frameViewports[f].bounds);
            assertTrue("frame " + f + " uncovered left " + crop.left, crop.left >= 0f);
            assertTrue("frame " + f + " uncovered top " + crop.top, crop.top >= 0f);
            assertTrue("frame " + f + " uncovered right " + crop.right,
                    crop.right <= spec.pixelWidth);
            assertTrue("frame " + f + " uncovered bottom " + crop.bottom,
                    crop.bottom <= spec.pixelHeight);
        }
        assertNotNull("split journey must plan a dedicated ending atlas", plan.endingPatch);
        assertNull(FollowCamera.validateCaptureGeometry(plan.endingPatch));
        for (int f = animationFrames; f < FRAMES_15S; f++) {
            assertTrue("tail frame " + f + " must have ending progress > 0",
                    plan.frameEndingProgress[f] > 0d);
            RectF crop = FollowCamera.cropRectForViewport(
                    plan.endingPatch.bounds(),
                    plan.endingPatch.pixelWidth, plan.endingPatch.pixelHeight,
                    plan.frameViewports[f].bounds);
            assertTrue("tail frame " + f + " uncovered left " + crop.left, crop.left >= 0f);
            assertTrue("tail frame " + f + " uncovered top " + crop.top, crop.top >= 0f);
            assertTrue("tail frame " + f + " uncovered right " + crop.right,
                    crop.right <= plan.endingPatch.pixelWidth);
            assertTrue("tail frame " + f + " uncovered bottom " + crop.bottom,
                    crop.bottom <= plan.endingPatch.pixelHeight);
        }

        // Trail segments never bridge the parked recording break.
        List<MapSurface.TrailSegment> segments =
                TimelapseExporter.previewTrailSegments(split, 1f, split.endTs());
        for (MapSurface.TrailSegment seg : segments) {
            boolean inTrip1 = false;
            boolean inTrip2 = false;
            for (MapSurface.Point pt : seg.points) {
                if (pt.lng < 106.85d) inTrip1 = true;
                if (pt.lng > 106.95d) inTrip2 = true;
            }
            assertFalse("split recording break must never be bridged", inTrip1 && inTrip2);
        }
    }

    @Test
    public void overlyLongJourneyIsRejectedBeforeAnySnapshotRequest() {
        // ~60 km straight east within connected legs: cannot fit within bounded patches.
        RoutedJourney huge = singleTripJourney(-6.20d, 106.50d, -6.20d, 107.05d, 1200L);

        FollowCamera.PlanResult result = FollowCamera.planExport(huge, FRAMES_15S, FPS);

        assertFalse(result.isSuccess());
        assertTrue("expected EXTENT_TOO_LARGE or MEMORY_LIMIT, was " + result.failureReason,
                result.failureReason == FollowCamera.FailureReason.EXTENT_TOO_LARGE
                        || result.failureReason == FollowCamera.FailureReason.MEMORY_LIMIT);
    }

    @Test
    public void parkedHoldAndScrubbingAreDeterministic() {
        RoutedJourney parked = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, -6.20d, 106.80d),
                        new JourneyTimeline.Point(300L, -6.20d, 106.80d),
                        new JourneyTimeline.Point(600L, -6.19d, 106.80d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Arrays.asList(null, null));

        FollowCamera.PlanResult first = FollowCamera.planExport(parked, FRAMES_15S, FPS);
        FollowCamera.PlanResult second = FollowCamera.planExport(parked, FRAMES_15S, FPS);
        assertTrue(first.isSuccess());
        assertTrue(second.isSuccess());

        // While parked (first frames), viewport stays completely steady.
        FollowCamera.Viewport f0 = first.plan.frameViewports[0];
        FollowCamera.Viewport f10 = first.plan.frameViewports[10];
        assertEquals(f0.targetLat, f10.targetLat, 0d);
        assertEquals(f0.targetLng, f10.targetLng, 0d);

        // Seeking / replay gives identical viewports.
        for (int f = 0; f < FRAMES_15S; f += 30) {
            assertEquals(first.plan.frameViewports[f].targetLat,
                    second.plan.frameViewports[f].targetLat, 0d);
            assertEquals(first.plan.frameViewports[f].targetLng,
                    second.plan.frameViewports[f].targetLng, 0d);
            assertEquals(first.plan.framePatchIndex[f], second.plan.framePatchIndex[f]);
        }

        // Exact 15-second frame timing remains intact.
        assertEquals(450, FRAMES_15S);
        assertEquals(0L, TimelapseExporter.framePtsUs(0, FPS));
        assertEquals(14_966_666L, TimelapseExporter.framePtsUs(449, FPS));
        assertEquals(15_000_000L, TimelapseExporter.framePtsUs(450, FPS));
    }

    @Test
    public void snapshotValidatorRejectsInvalidScaleCoverageAndBitmaps() {
        RoutedJourney journey = singleTripJourney(-6.20d, 106.80d, -6.195d, 106.805d, 300L);
        FollowCamera.Plan plan = FollowCamera.planExport(journey, FRAMES_15S, FPS).plan;
        FollowCamera.PatchSpec spec = plan.patches.get(0);
        List<FollowCamera.Viewport> assigned = Arrays.asList(plan.frameViewports);
        Bitmap validBmp = Bitmap.createBitmap(spec.pixelWidth, spec.pixelHeight,
                Bitmap.Config.ARGB_8888);

        assertNull(FollowCamera.validateCapturedPatch(spec, validBmp, spec.bounds(), assigned));

        // Null bitmap
        assertEquals(FollowCamera.FailureReason.INVALID_SNAPSHOT,
                FollowCamera.validateCapturedPatch(spec, null, spec.bounds(), assigned));

        // Wrong scale (zoomed out 2x)
        double[] tooWide = {
                spec.south - (spec.north - spec.south) * 0.5d,
                spec.west - (spec.east - spec.west) * 0.5d,
                spec.north + (spec.north - spec.south) * 0.5d,
                spec.east + (spec.east - spec.west) * 0.5d
        };
        assertEquals(FollowCamera.FailureReason.COVERAGE_MISMATCH,
                FollowCamera.validateCapturedPatch(spec, validBmp, tooWide, assigned));

        // Inverted bounds
        assertEquals(FollowCamera.FailureReason.INVALID_SNAPSHOT,
                FollowCamera.validateCapturedPatch(spec, validBmp,
                        new double[]{spec.north, spec.west, spec.south, spec.east}, assigned));

        // Uncovered edge (shifted slightly east so westmost frame falls off left)
        double shift = (spec.east - spec.west) * 0.4d;
        double[] shifted = {spec.south, spec.west + shift, spec.north, spec.east + shift};
        assertEquals(FollowCamera.FailureReason.COVERAGE_MISMATCH,
                FollowCamera.validateCapturedPatch(spec, validBmp, shifted, assigned));

        // Recycled bitmap
        validBmp.recycle();
        assertEquals(FollowCamera.FailureReason.INVALID_SNAPSHOT,
                FollowCamera.validateCapturedPatch(spec, validBmp, spec.bounds(), assigned));
    }

    @Test
    public void patchSetRecyclesOwnedBitmapsIdempotently() {
        RoutedJourney journey = singleTripJourney(-6.20d, 106.80d, -6.195d, 106.805d, 300L);
        FollowCamera.Plan plan = FollowCamera.planExport(journey, FRAMES_15S, FPS).plan;
        FollowCamera.PatchSpec spec = plan.patches.get(0);
        Bitmap bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);

        FollowCamera.PatchSet set = new FollowCamera.PatchSet();
        set.add(new FollowCamera.CapturedPatch(spec, bmp, spec.bounds()));
        assertTrue(set.totalBytes() > 0L);
        assertFalse(bmp.isRecycled());

        set.recycleAll();
        assertTrue(bmp.isRecycled());
        assertEquals(0L, set.totalBytes());
        // Calling again is safe.
        set.close();
        assertTrue(bmp.isRecycled());

        // Late add after close recycles immediately rather than retaining or leaking.
        Bitmap lateBmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        set.add(new FollowCamera.CapturedPatch(spec, lateBmp, spec.bounds()));
        assertTrue(lateBmp.isRecycled());
        assertEquals(0L, set.totalBytes());
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void drawFollowFrameKeepsHudUnchangedAndPreservesAttribution() {
        RoutedJourney journey = singleTripJourney(-6.20d, 106.80d, -6.195d, 106.805d, 300L);
        FollowCamera.Plan plan = FollowCamera.planExport(journey, FRAMES_15S, FPS).plan;
        FollowCamera.PatchSpec spec = plan.patches.get(0);
        Bitmap patchBmp = Bitmap.createBitmap(spec.pixelWidth, spec.pixelHeight,
                Bitmap.Config.ARGB_8888);
        patchBmp.eraseColor(Color.WHITE);

        FollowCamera.CapturedPatch patch =
                new FollowCamera.CapturedPatch(spec, patchBmp, spec.bounds());
        TimelapseExporter.ChromeLayout chrome = TimelapseExporter.chromeLayout(W, H);
        Bitmap out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        String attribution = RuntimeEnvironment.getApplication()
                .getString(R.string.timelapse_map_attribution);

        TimelapseExporter.drawFollowFrame(new Canvas(out), new Paint(Paint.ANTI_ALIAS_FLAG),
                patch, plan.frameViewports[0], journey, 0f, H, 0f,
                "BYD", "Open Remote", "km", chrome, attribution);

        // Car anchor center (360, 550) should contain the emerald car core dot.
        int carPixel = out.getPixel(360, Math.round(550.4f));
        assertEquals("expected car marker green at anchor", TimelapseExporter.ACCENT, carPixel);

        // Attribution sits inside the frame strictly above the HUD card.
        RectF attrRect = TimelapseExporter.followAttributionRect(chrome);
        assertTrue("attribution inside left edge", attrRect.left >= 0f);
        assertTrue("attribution inside right edge", attrRect.right <= W);
        assertTrue("attribution strictly above HUD card", attrRect.bottom <= chrome.bottomCard.top);
        assertTrue("attribution strictly below car anchor", attrRect.top > 550.4f + 46f);

        // Overview ChromeLayout is untouched.
        assertEquals(new RectF(24f, 1009f, 696f, 1256f), chrome.bottomCard);

        patchBmp.recycle();
        out.recycle();
    }

    @Test
    public void compactRepeatedLoopCityRoutePlansAtFullResolution() {
        RoutedJourney city = syntheticRepeatedLoopCityJourney();

        // Confirm synthetic fixture dimensions match ~8.7 km E-W x ~7.7 km N-S at south lat ~5 deg.
        double minLat = Double.POSITIVE_INFINITY;
        double maxLat = Double.NEGATIVE_INFINITY;
        double minLng = Double.POSITIVE_INFINITY;
        double maxLng = Double.NEGATIVE_INFINITY;
        for (int f = 0; f < FRAMES_15S; f++) {
            float progress = TimelapseExporter.travelProgress(f, FRAMES_15S, FPS);
            double[] pos = city.positionAt(city.timestampAtPlaybackProgress(progress));
            minLat = Math.min(minLat, pos[0]);
            maxLat = Math.max(maxLat, pos[0]);
            minLng = Math.min(minLng, pos[1]);
            maxLng = Math.max(maxLng, pos[1]);
        }
        double ewMeters = LocationMath.distanceMeters(minLat, minLng, minLat, maxLng);
        double nsMeters = LocationMath.distanceMeters(minLat, minLng, maxLat, minLng);
        assertEquals(8700d, ewMeters, 250d);
        assertEquals(7700d, nsMeters, 250d);

        FollowCamera.PlanResult result = FollowCamera.planExport(city, FRAMES_15S, FPS);

        assertTrue("expected repeated-loop city route to plan, got "
                        + result.failureReason + " (" + result.detail + ")",
                result.isSuccess());
        FollowCamera.Plan plan = result.plan;
        assertEquals(FRAMES_15S, plan.framePatchIndex.length);
        assertEquals(FRAMES_15S, plan.frameViewports.length);
        assertTrue("expected <= 36 MiB single city atlas, was " + plan.patches.size()
                        + " patches / " + plan.totalEstimatedBytes + " bytes",
                plan.singleAtlas && plan.patches.size() == 1);
        assertTrue("total bytes exceed cap: " + plan.totalEstimatedBytes,
                plan.totalEstimatedBytes <= FollowCamera.MAX_TOTAL_BITMAP_BYTES);
        FollowCamera.PatchSpec atlas = plan.patches.get(0);
        assertTrue("atlas width " + atlas.pixelWidth + " exceeds cap",
                atlas.pixelWidth <= FollowCamera.MAX_ATLAS_DIM_PX);
        assertTrue("atlas height " + atlas.pixelHeight + " exceeds cap",
                atlas.pixelHeight <= FollowCamera.MAX_ATLAS_DIM_PX);
        assertTrue("atlas bytes " + atlas.estimatedBytes + " exceeds cap",
                atlas.estimatedBytes <= FollowCamera.MAX_ATLAS_BYTES);
        assertNull(FollowCamera.validateCaptureGeometry(atlas));

        int animationFrames = TimelapseExporter.animationFrames(FRAMES_15S, FPS);
        for (int f = 0; f < animationFrames; f++) {
            FollowCamera.Viewport vp = plan.frameViewports[f];
            assertEquals(FollowCamera.FOLLOW_ZOOM, vp.zoom, 1e-9d);
            assertEquals(0.5d, vp.anchorX, 1e-9d);
            assertEquals(0.43d, vp.anchorY, 1e-9d);
            FollowCamera.PatchSpec spec = plan.patches.get(plan.framePatchIndex[f]);
            RectF crop = FollowCamera.cropRectForViewport(
                    spec.bounds(), spec.pixelWidth, spec.pixelHeight, vp.bounds);
            assertTrue("frame " + f + " uncovered left " + crop.left, crop.left >= 0f);
            assertTrue("frame " + f + " uncovered top " + crop.top, crop.top >= 0f);
            assertTrue("frame " + f + " uncovered right " + crop.right,
                    crop.right <= spec.pixelWidth);
            assertTrue("frame " + f + " uncovered bottom " + crop.bottom,
                    crop.bottom <= spec.pixelHeight);
        }
        assertNotNull("city route must plan a bounded ending atlas", plan.endingPatch);
        assertNull(FollowCamera.validateCaptureGeometry(plan.endingPatch));
        assertTrue("ending atlas must count inside total budget",
                plan.totalEstimatedBytes == atlas.estimatedBytes + plan.endingEstimatedBytes);
        for (int f = animationFrames; f < FRAMES_15S; f++) {
            FollowCamera.Viewport vp = plan.frameViewports[f];
            assertTrue("tail frame " + f + " must zoom out below FOLLOW_ZOOM",
                    vp.zoom < FollowCamera.FOLLOW_ZOOM);
            RectF crop = FollowCamera.cropRectForViewport(
                    plan.endingPatch.bounds(),
                    plan.endingPatch.pixelWidth, plan.endingPatch.pixelHeight, vp.bounds);
            assertTrue("tail frame " + f + " uncovered left " + crop.left, crop.left >= 0f);
            assertTrue("tail frame " + f + " uncovered top " + crop.top, crop.top >= 0f);
            assertTrue("tail frame " + f + " uncovered right " + crop.right,
                    crop.right <= plan.endingPatch.pixelWidth);
            assertTrue("tail frame " + f + " uncovered bottom " + crop.bottom,
                    crop.bottom <= plan.endingPatch.pixelHeight);
        }
    }

    @Test
    public void spatialReuseReusesPatchesAcrossNonconsecutiveRepeatedClusters() {
        // Two compact clusters ~16 km apart with parked breaks (>30 min), revisited 6 times.
        // Too wide for the 3072 px single atlas; consecutive-only allocation would emit 6 patches,
        // while spatial nonconsecutive reuse must collapse them into 2 patches.
        double lat = -5.0d;
        double westClusterA = 110.000d;
        double eastClusterA = 110.012d;
        double westClusterB = 110.150d;
        double eastClusterB = 110.162d;

        List<JourneyTimeline.Point> pts = new ArrayList<>();
        List<List<double[]>> routes = new ArrayList<>();
        long t = 0L;
        for (int visit = 0; visit < 6; visit++) {
            boolean inB = (visit % 2 == 1);
            double w = inB ? westClusterB : westClusterA;
            double e = inB ? eastClusterB : eastClusterA;
            pts.add(new JourneyTimeline.Point(t, lat, w));
            if (pts.size() > 1) routes.add(null);
            t += 300L;
            pts.add(new JourneyTimeline.Point(t, lat, e));
            routes.add(null);
            t += 3600L; // parked break between visits
        }
        RoutedJourney revisited = RoutedJourney.of(
                JourneyTimeline.of(pts, JourneyTimeline.DEFAULT_GAP_SECONDS), routes);

        FollowCamera.PlanResult result = FollowCamera.planExport(revisited, FRAMES_15S, FPS);
        assertTrue("expected spatial reuse plan, got " + result.failureReason, result.isSuccess());
        FollowCamera.Plan plan = result.plan;
        assertFalse("expected multi-patch plan for ~18 km span", plan.singleAtlas);
        // The camera now shows the corridor between clusters. Reversing direction
        // must reuse the same coverage rather than recapturing each crossing.
        assertTrue("cover both clusters and the pan corridor", plan.patches.size() > 2);
        int framesPerVisit = TimelapseExporter.animationFrames(FRAMES_15S, FPS) / 6;
        java.util.Set<Integer> firstRoundTrip = new java.util.HashSet<>();
        for (int f = 0; f < 3 * framesPerVisit; f++) {
            firstRoundTrip.add(plan.framePatchIndex[f]);
        }
        assertEquals("later crossings must reuse the first round trip's patches",
                firstRoundTrip.size(), plan.patches.size());
        for (int visit = 2; visit < 6; visit++) {
            int middle = visit * framesPerVisit + framesPerVisit / 2;
            assertEquals("reuse each cluster at the middle of each visit",
                    plan.framePatchIndex[middle - 2 * framesPerVisit], plan.framePatchIndex[middle]);
        }
        assertTrue(plan.totalEstimatedBytes <= FollowCamera.MAX_TOTAL_BITMAP_BYTES);

        for (FollowCamera.PatchSpec spec : plan.patches) {
            assertTrue(spec.pixelWidth <= FollowCamera.MAX_PATCH_WIDTH_PX);
            assertTrue(spec.pixelHeight <= FollowCamera.MAX_PATCH_HEIGHT_PX);
            assertNull(FollowCamera.validateCaptureGeometry(spec));
        }

        // Verify patch 0 is reused nonconsecutively (appears -> leaves to patch 1 -> returns to 0)
        // across driving frames, and tail frames are fully covered by the ending atlas.
        int animationFrames = TimelapseExporter.animationFrames(FRAMES_15S, FPS);
        boolean seen0 = false;
        boolean left0 = false;
        boolean returned0 = false;
        for (int f = 0; f < animationFrames; f++) {
            int idx = plan.framePatchIndex[f];
            if (idx == 0) {
                if (!seen0) seen0 = true;
                else if (left0) returned0 = true;
            } else if (seen0) {
                left0 = true;
            }
            FollowCamera.Viewport vp = plan.frameViewports[f];
            assertEquals(FollowCamera.FOLLOW_ZOOM, vp.zoom, 1e-9d);
            FollowCamera.PatchSpec spec = plan.patches.get(idx);
            RectF crop = FollowCamera.cropRectForViewport(
                    spec.bounds(), spec.pixelWidth, spec.pixelHeight, vp.bounds);
            assertTrue("frame " + f + " uncovered left " + crop.left, crop.left >= 0f);
            assertTrue("frame " + f + " uncovered top " + crop.top, crop.top >= 0f);
            assertTrue("frame " + f + " uncovered right " + crop.right,
                    crop.right <= spec.pixelWidth);
            assertTrue("frame " + f + " uncovered bottom " + crop.bottom,
                    crop.bottom <= spec.pixelHeight);
        }
        assertNotNull("revisited wide route must include an ending atlas", plan.endingPatch);
        assertNull(FollowCamera.validateCaptureGeometry(plan.endingPatch));
        for (int f = animationFrames; f < FRAMES_15S; f++) {
            RectF crop = FollowCamera.cropRectForViewport(
                    plan.endingPatch.bounds(),
                    plan.endingPatch.pixelWidth, plan.endingPatch.pixelHeight,
                    plan.frameViewports[f].bounds);
            assertTrue("tail frame " + f + " uncovered left " + crop.left, crop.left >= 0f);
            assertTrue("tail frame " + f + " uncovered top " + crop.top, crop.top >= 0f);
            assertTrue("tail frame " + f + " uncovered right " + crop.right,
                    crop.right <= plan.endingPatch.pixelWidth);
            assertTrue("tail frame " + f + " uncovered bottom " + crop.bottom,
                    crop.bottom <= plan.endingPatch.pixelHeight);
        }
        assertTrue("expected patch 0 to be reused after visiting patch 1", returned0);
    }

    @Test
    public void pixelRatioIsAccountedInAtlasDimensionsAndByteBudget() {
        RoutedJourney city = syntheticRepeatedLoopCityJourney();
        FollowCamera.PlannerConfig twoX = new FollowCamera.PlannerConfig(
                FollowCamera.MAX_ATLAS_DIM_PX, FollowCamera.MAX_ATLAS_BYTES,
                FollowCamera.MAX_PATCH_WIDTH_PX, FollowCamera.MAX_PATCH_HEIGHT_PX,
                FollowCamera.MAX_PATCH_COUNT, FollowCamera.MAX_TOTAL_BITMAP_BYTES,
                2.0f, true);

        FollowCamera.PlanResult result = FollowCamera.planExport(city, FRAMES_15S, FPS, twoX);
        assertFalse("2x pixel ratio must not fit city atlas/patches within 3072px & 48MiB",
                result.isSuccess());
        assertTrue("expected EXTENT_TOO_LARGE or MEMORY_LIMIT, was " + result.failureReason,
                result.failureReason == FollowCamera.FailureReason.EXTENT_TOO_LARGE
                        || result.failureReason == FollowCamera.FailureReason.MEMORY_LIMIT);

        // Verify PatchSpec multiplies snapshot pixel dimensions and bytes by pixelRatio^2.
        FollowCamera.PatchSpec spec = new FollowCamera.PatchSpec(0, 0d, 0d, 100d, 200d, 2.0f);
        assertEquals(100, spec.pixelWidth);
        assertEquals(200, spec.pixelHeight);
        assertEquals(200, spec.snapshotWidthPx);
        assertEquals(400, spec.snapshotHeightPx);
        assertEquals(200L * 400L * FollowCamera.BYTES_PER_PIXEL, spec.estimatedBytes);
    }

    @Test
    public void snapshotValidatorRejectsOversizedBitmapExceedingCaps() {
        RoutedJourney journey = singleTripJourney(-6.20d, 106.80d, -6.195d, 106.805d, 300L);
        FollowCamera.Plan plan = FollowCamera.planExport(journey, FRAMES_15S, FPS).plan;
        FollowCamera.PatchSpec spec = plan.patches.get(0);
        List<FollowCamera.Viewport> assigned = Arrays.asList(plan.frameViewports);

        Bitmap tooWide = Bitmap.createBitmap(
                FollowCamera.MAX_SNAPSHOT_DIM_PX + 1, 10, Bitmap.Config.ARGB_8888);
        try {
            assertEquals(FollowCamera.FailureReason.EXTENT_TOO_LARGE,
                    FollowCamera.validateCapturedPatch(spec, tooWide, spec.bounds(), assigned));
        } finally {
            tooWide.recycle();
        }
    }

    @Test
    public void followEndingUsesExistingSixtyFrameTailWithMonotonicZoomThenHold() {
        RoutedJourney city = syntheticRepeatedLoopCityJourney();
        FollowCamera.PlanResult result = FollowCamera.planExport(city, FRAMES_15S, FPS);
        assertTrue(result.isSuccess());
        FollowCamera.Plan plan = result.plan;

        // Exact 15s / 450 frames / 15.000s timeline, zero extra frames.
        assertEquals(450, plan.frameViewports.length);
        assertEquals(450, plan.frameEndingProgress.length);
        assertEquals(15_000_000L, TimelapseExporter.framePtsUs(450, FPS));

        int holdFrames = TimelapseExporter.holdFrames(FRAMES_15S, FPS);
        int animationFrames = TimelapseExporter.animationFrames(FRAMES_15S, FPS);
        int zoomFrames = FollowCamera.endingZoomFrames(holdFrames);
        assertEquals(60, holdFrames);
        assertEquals(390, animationFrames);
        assertEquals(38, zoomFrames); // ~1.267s zoom + ~0.733s hold = 2.000s exact

        // Arrival frame (389) stays at Follow zoom; driving frames never zoom out.
        for (int f = 0; f < animationFrames; f++) {
            assertEquals(0d, plan.frameEndingProgress[f], 0d);
            assertEquals(FollowCamera.FOLLOW_ZOOM, plan.frameViewports[f].zoom, 1e-9d);
        }

        // First 38 tail frames (390..427) monotonically increase zoom span.
        double prevSpanLon = plan.frameViewports[animationFrames - 1].bounds[3]
                - plan.frameViewports[animationFrames - 1].bounds[1];
        double prevZoom = plan.frameViewports[animationFrames - 1].zoom;
        for (int f = animationFrames; f < animationFrames + zoomFrames; f++) {
            FollowCamera.Viewport vp = plan.frameViewports[f];
            double spanLon = vp.bounds[3] - vp.bounds[1];
            assertTrue("zoom span must strictly increase at frame " + f, spanLon > prevSpanLon);
            assertTrue("zoom level must strictly decrease at frame " + f, vp.zoom < prevZoom);
            prevSpanLon = spanLon;
            prevZoom = vp.zoom;
        }
        assertEquals(1d, plan.frameEndingProgress[animationFrames + zoomFrames - 1], 0d);

        // Remaining 22 tail frames (428..449) hold the exact settled full-route frame.
        FollowCamera.Viewport settled = plan.frameViewports[animationFrames + zoomFrames - 1];
        for (int f = animationFrames + zoomFrames; f < FRAMES_15S; f++) {
            FollowCamera.Viewport vp = plan.frameViewports[f];
            assertEquals(1d, plan.frameEndingProgress[f], 0d);
            assertEquals(settled.zoom, vp.zoom, 0d);
            assertEquals(settled.targetLat, vp.targetLat, 0d);
            assertEquals(settled.targetLng, vp.targetLng, 0d);
            assertEquals(settled.bounds[0], vp.bounds[0], 0d);
            assertEquals(settled.bounds[1], vp.bounds[1], 0d);
            assertEquals(settled.bounds[2], vp.bounds[2], 0d);
            assertEquals(settled.bounds[3], vp.bounds[3], 0d);
        }

        // True car arrival and trip data stay constant through all 60 tail frames.
        double[] expectedArrival = city.positionAt(city.endTs());
        String expectedClock = TimelapseExporter.hudClockText(city.endTs());
        String[] expectedStats = TimelapseExporter.summaryValues(city, city.endTs(), 1f, "km");
        for (int f = animationFrames - 1; f < FRAMES_15S; f++) {
            float progress = TimelapseExporter.travelProgress(f, FRAMES_15S, FPS);
            assertEquals(1f, progress, 0f);
            double momentSec = city.timestampAtPlaybackProgress(progress);
            assertEquals(city.endTs(), momentSec, 1e-9d);
            double[] pos = city.positionAt(momentSec);
            assertEquals(expectedArrival[0], pos[0], 1e-12d);
            assertEquals(expectedArrival[1], pos[1], 1e-12d);
            assertEquals(expectedClock, TimelapseExporter.hudClockText(momentSec));
            assertEquals(expectedStats[0],
                    TimelapseExporter.summaryValues(city, momentSec, progress, "km")[0]);
            assertEquals("0",
                    TimelapseExporter.summaryValues(city, momentSec, progress, "km")[1]);
            assertEquals(expectedStats[2],
                    TimelapseExporter.summaryValues(city, momentSec, progress, "km")[2]);
        }
    }

    @Test
    public void followEndingFramesAllLegsAndPinsInsideHudAndAttributionSafeStrip() {
        RoutedJourney split = splitTwoTripJourney();
        TimelapseExporter.ChromeLayout[] layouts = {
                TimelapseExporter.chromeLayout(W, H, 0, 0, 0),
                TimelapseExporter.chromeLayout(W, H, 0, TimelapseExporter.PRESET_REELS_BOTTOM, 0),
                TimelapseExporter.chromeLayout(W, H, 0, TimelapseExporter.PRESET_TIKTOK_BOTTOM, 0)
        };
        for (TimelapseExporter.ChromeLayout chrome : layouts) {
            FollowCamera.PlanResult result = FollowCamera.planExport(
                    split, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG, chrome);
            assertTrue("expected plan to succeed for chrome bottom=" + chrome.bottomCard.top,
                    result.isSuccess());
            FollowCamera.Viewport settled = result.plan.frameViewports[FRAMES_15S - 1];
            RectF safe = FollowCamera.followEndingSafeRect(chrome);
            RectF attr = TimelapseExporter.followAttributionRect(chrome);
            assertTrue("safe strip must clear attribution pill", safe.bottom < attr.top);
            assertTrue("safe strip must clear bottom HUD card", safe.bottom < chrome.bottomCard.top);

            for (List<RoutedJourney.Vertex> leg : split.partialLegsAt(split.endTs())) {
                for (RoutedJourney.Vertex v : leg) {
                    float[] xy = FollowCamera.project(v.lat, v.lng, settled.bounds, W, H);
                    assertTrue("vertex x=" + xy[0] + " outside safe left " + safe.left,
                            xy[0] >= safe.left - 0.5f);
                    assertTrue("vertex x=" + xy[0] + " outside safe right " + safe.right,
                            xy[0] <= safe.right + 0.5f);
                    assertTrue("vertex y=" + xy[1] + " outside safe top " + safe.top,
                            xy[1] >= safe.top - 0.5f);
                    assertTrue("vertex y=" + xy[1] + " outside safe bottom " + safe.bottom,
                            xy[1] <= safe.bottom + 0.5f);
                }
            }
            for (double[] pin : new double[][]{split.startPoint(), split.endPoint()}) {
                float[] xy = FollowCamera.project(pin[0], pin[1], settled.bounds, W, H);
                assertTrue(xy[0] >= safe.left - 0.5f && xy[0] <= safe.right + 0.5f);
                assertTrue(xy[1] >= safe.top - 0.5f && xy[1] <= safe.bottom + 0.5f);
                // Even full 46px halo remains above the attribution pill and HUD card.
                assertTrue(xy[1] + TimelapseExporter.MARKER_SAFE_RADIUS_PX <= attr.top + 0.5f);
            }
        }
    }

    @Test
    public void interpolateViewportIsConvexWithZeroEdgeOvershoot() {
        RoutedJourney city = syntheticRepeatedLoopCityJourney();
        FollowCamera.Plan plan = FollowCamera.planExport(city, FRAMES_15S, FPS).plan;
        int animationFrames = TimelapseExporter.animationFrames(FRAMES_15S, FPS);
        FollowCamera.Viewport start = plan.frameViewports[animationFrames - 1];
        FollowCamera.Viewport end = plan.frameViewports[FRAMES_15S - 1];

        double minWest = Math.min(start.bounds[1], end.bounds[1]) - 1e-9d;
        double maxEast = Math.max(start.bounds[3], end.bounds[3]) + 1e-9d;
        double minSouth = Math.min(start.bounds[0], end.bounds[0]) - 1e-9d;
        double maxNorth = Math.max(start.bounds[2], end.bounds[2]) + 1e-9d;

        for (int step = 0; step <= 20; step++) {
            double t = step / 20d;
            FollowCamera.Viewport mid = FollowCamera.interpolateViewport(start, end, t);
            assertTrue("west overshoot at t=" + t, mid.bounds[1] >= minWest);
            assertTrue("east overshoot at t=" + t, mid.bounds[3] <= maxEast);
            assertTrue("south overshoot at t=" + t, mid.bounds[0] >= minSouth);
            assertTrue("north overshoot at t=" + t, mid.bounds[2] <= maxNorth);
        }
    }

    @Test
    public void endingAtlasValidatesScaleAndCoverageAcrossAllTransitionFrames() {
        RoutedJourney city = syntheticRepeatedLoopCityJourney();
        FollowCamera.Plan plan = FollowCamera.planExport(city, FRAMES_15S, FPS).plan;
        assertNotNull(plan.endingPatch);
        FollowCamera.PatchSpec endingSpec = plan.endingPatch;
        List<FollowCamera.Viewport> tailVps = plan.viewportsForEnding();
        assertEquals(60, tailVps.size());

        Bitmap validEnding = Bitmap.createBitmap(
                endingSpec.pixelWidth, endingSpec.pixelHeight, Bitmap.Config.ARGB_8888);
        try {
            assertNull(FollowCamera.validateCapturedPatch(
                    endingSpec, validEnding, endingSpec.bounds(), tailVps));

            // Wrong scale (captured at FOLLOW_ZOOM instead of native ending scale) must be rejected.
            double shift = (endingSpec.east - endingSpec.west) * 0.25d;
            double[] wrongScale = {
                    endingSpec.south + (endingSpec.north - endingSpec.south) * 0.25d,
                    endingSpec.west + shift,
                    endingSpec.north - (endingSpec.north - endingSpec.south) * 0.25d,
                    endingSpec.east - shift
            };
            assertEquals(FollowCamera.FailureReason.COVERAGE_MISMATCH,
                    FollowCamera.validateCapturedPatch(
                            endingSpec, validEnding, wrongScale, tailVps));
        } finally {
            validEnding.recycle();
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void drawFollowFrameTransitionsCameraFromArrivalToSettledHold() {
        RoutedJourney city = syntheticRepeatedLoopCityJourney();
        FollowCamera.Plan plan = FollowCamera.planExport(city, FRAMES_15S, FPS).plan;
        assertNotNull(plan.endingPatch);

        FollowCamera.PatchSpec followSpec = plan.patches.get(0);
        FollowCamera.PatchSpec endingSpec = plan.endingPatch;
        Bitmap followBmp = Bitmap.createBitmap(
                followSpec.pixelWidth, followSpec.pixelHeight, Bitmap.Config.ARGB_8888);
        Bitmap endingBmp = Bitmap.createBitmap(
                endingSpec.pixelWidth, endingSpec.pixelHeight, Bitmap.Config.ARGB_8888);
        followBmp.eraseColor(Color.WHITE);
        endingBmp.eraseColor(Color.WHITE);

        // Paint a geographically anchored blue landmark near the route midpoint in both atlases.
        double[] start = city.startPoint();
        double[] end = city.endPoint();
        double midLat = (start[0] + end[0]) * 0.5d;
        double midLng = (start[1] + end[1]) * 0.5d;
        Paint mark = new Paint();
        mark.setColor(0xFF1A73E8);
        float[] fPos = FollowCamera.project(
                midLat, midLng, followSpec.bounds(), followSpec.pixelWidth, followSpec.pixelHeight);
        float[] ePos = FollowCamera.project(
                midLat, midLng, endingSpec.bounds(), endingSpec.pixelWidth, endingSpec.pixelHeight);
        new Canvas(followBmp).drawCircle(fPos[0], fPos[1], 14f, mark);
        new Canvas(endingBmp).drawCircle(ePos[0], ePos[1], 5f, mark);

        FollowCamera.CapturedPatch followPatch =
                new FollowCamera.CapturedPatch(followSpec, followBmp, followSpec.bounds());
        FollowCamera.CapturedPatch endingPatch =
                new FollowCamera.CapturedPatch(endingSpec, endingBmp, endingSpec.bounds());
        TimelapseExporter.ChromeLayout chrome = TimelapseExporter.chromeLayout(W, H);
        String attribution = RuntimeEnvironment.getApplication()
                .getString(R.string.timelapse_map_attribution);

        int animationFrames = TimelapseExporter.animationFrames(FRAMES_15S, FPS);
        int midTailFrame = animationFrames + 12;
        int firstHoldFrame = animationFrames + FollowCamera.endingZoomFrames(60);
        int lastHoldFrame = FRAMES_15S - 1;

        Bitmap arrFrame = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Bitmap midFrame = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Bitmap hold1Frame = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Bitmap hold2Frame = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        try {
            TimelapseExporter.drawFollowFrame(new Canvas(arrFrame), paint,
                    followPatch, endingPatch, plan.frameViewports[animationFrames - 1],
                    plan.frameEndingProgress[animationFrames - 1],
                    city, 1f, H, 0f, "BYD", "Open Remote", "km", chrome, attribution);
            TimelapseExporter.drawFollowFrame(new Canvas(midFrame), paint,
                    followPatch, endingPatch, plan.frameViewports[midTailFrame],
                    plan.frameEndingProgress[midTailFrame],
                    city, 1f, H, 0f, "BYD", "Open Remote", "km", chrome, attribution);
            TimelapseExporter.drawFollowFrame(new Canvas(hold1Frame), paint,
                    followPatch, endingPatch, plan.frameViewports[firstHoldFrame],
                    plan.frameEndingProgress[firstHoldFrame],
                    city, 1f, H, 0f, "BYD", "Open Remote", "km", chrome, attribution);
            TimelapseExporter.drawFollowFrame(new Canvas(hold2Frame), paint,
                    followPatch, endingPatch, plan.frameViewports[lastHoldFrame],
                    plan.frameEndingProgress[lastHoldFrame],
                    city, 1f, H, 0f, "BYD", "Open Remote", "km", chrome, attribution);

            // Real camera motion: arrival, mid-zoom, and settled hold must differ visually.
            assertFalse("mid-zoom frame must differ from arrival frame", arrFrame.sameAs(midFrame));
            assertFalse("settled hold must differ from mid-zoom frame", midFrame.sameAs(hold1Frame));
            // Settled hold frames must stay identical pixel-for-pixel.
            assertTrue("settled hold frames must be pixel-identical", hold1Frame.sameAs(hold2Frame));

            // Detail blend fades out completely before end of zoom (no late Follow-patch clip).
            assertEquals(0f, FollowCamera.endingDetailBlendAlpha(
                    followPatch, plan.frameViewports[lastHoldFrame].bounds, 1d), 0f);
            assertEquals(0f, FollowCamera.endingDetailBlendAlpha(
                    followPatch, plan.frameViewports[firstHoldFrame].bounds, 1d), 0f);

            // Attribution pill stays strictly visible above the unchanged HUD card in settled frame.
            RectF attrRect = TimelapseExporter.followAttributionRect(chrome);
            assertTrue(attrRect.bottom <= chrome.bottomCard.top);
            assertTrue(hold2Frame.getPixel(Math.round(attrRect.right - 20f),
                    Math.round(attrRect.centerY())) != Color.TRANSPARENT);
            // Car arrival pixel stays emerald at the projected arrival coordinate.
            float[] arrXY = FollowCamera.project(
                    end[0], end[1], plan.frameViewports[lastHoldFrame].bounds, W, H);
            assertEquals(TimelapseExporter.ACCENT,
                    hold2Frame.getPixel(Math.round(arrXY[0]), Math.round(arrXY[1])));
        } finally {
            followBmp.recycle();
            endingBmp.recycle();
            arrFrame.recycle();
            midFrame.recycle();
            hold1Frame.recycle();
            hold2Frame.recycle();
        }
    }

    @Test
    public void overviewRegionAndProjectionStayUnchanged() {
        List<MapSurface.Point> pts = Arrays.asList(
                new MapSurface.Point(-6.20d, 106.80d),
                new MapSurface.Point(-6.19d, 106.81d));
        double[] region = TimelapseExporter.exportRegionBounds(pts);
        float[] p0 = TimelapseExporter.project(-6.20d, 106.80d, region, W, H);
        float[] p1 = TimelapseExporter.project(-6.19d, 106.81d, region, W, H);
        assertTrue(p0[0] >= 0f && p0[0] <= W);
        assertTrue(p0[1] >= 0f && p0[1] <= 1009f);
        assertTrue(p1[0] >= 0f && p1[0] <= W);
        assertTrue(p1[1] >= 0f && p1[1] <= 1009f);
    }

    @Test
    public void overrideWidensPatchCapsToSnapshotLimitWhileDefaultPatchCapsFail() {
        // Purely synthetic 2-leg L-shaped journey: 0.60 deg E then 0.60 deg N.
        RoutedJourney lShaped = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, -6.20d, 106.00d),
                        new JourneyTimeline.Point(600L, -6.20d, 106.60d),
                        new JourneyTimeline.Point(1200L, -5.60d, 106.60d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Arrays.asList(null, null));

        FollowCamera.PlanResult defaultResult = FollowCamera.planExport(
                lShaped, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG);
        assertFalse(defaultResult.isSuccess());
        assertTrue(defaultResult.budgetFailure);

        // Even with override patch count/bytes (32 / 256 MiB), conservative 1536x1920 patch caps fail.
        FollowCamera.PlannerConfig softPatchCapsWithOverrideBudget =
                new FollowCamera.PlannerConfig(
                        FollowCamera.MAX_ATLAS_DIM_PX, FollowCamera.MAX_ATLAS_BYTES,
                        FollowCamera.MAX_PATCH_WIDTH_PX, FollowCamera.MAX_PATCH_HEIGHT_PX,
                        FollowCamera.OVERRIDE_MAX_PATCH_COUNT,
                        FollowCamera.OVERRIDE_MAX_TOTAL_BITMAP_BYTES,
                        FollowCamera.SNAPSHOT_PIXEL_RATIO, true);
        FollowCamera.PlanResult softCapResult = FollowCamera.planExport(
                lShaped, FRAMES_15S, FPS, softPatchCapsWithOverrideBudget);
        assertFalse("expected conservative 1536x1920 patch caps to reject L-shaped route",
                softCapResult.isSuccess());
        assertEquals(FollowCamera.FailureReason.EXTENT_TOO_LARGE, softCapResult.failureReason);

        FollowCamera.PlanResult overrideResult = FollowCamera.planExport(
                lShaped, FRAMES_15S, FPS, FollowCamera.OVERRIDE_CONFIG);
        assertTrue("expected override plan to succeed, got "
                        + overrideResult.failureReason + " (" + overrideResult.detail + ")",
                overrideResult.isSuccess());

        // Default config stays unchanged at 1536x1920 / 8 patches / 48 MiB.
        assertEquals(1536, FollowCamera.DEFAULT_CONFIG.maxPatchWidthPx);
        assertEquals(1920, FollowCamera.DEFAULT_CONFIG.maxPatchHeightPx);
        assertEquals(3072, FollowCamera.OVERRIDE_CONFIG.maxPatchWidthPx);
        assertEquals(3072, FollowCamera.OVERRIDE_CONFIG.maxPatchHeightPx);
        assertEquals(32, FollowCamera.OVERRIDE_CONFIG.maxPatchCount);
        assertEquals(256L * 1024L * 1024L, FollowCamera.OVERRIDE_CONFIG.maxTotalBytes);
        FollowCamera.Plan plan = overrideResult.plan;
        assertTrue("expected captureCount <= 32, was " + plan.captureCount(),
                plan.captureCount() <= FollowCamera.OVERRIDE_MAX_PATCH_COUNT);
        assertTrue("expected total bytes <= 256 MiB, was " + plan.totalEstimatedBytes,
                plan.totalEstimatedBytes <= FollowCamera.OVERRIDE_MAX_TOTAL_BITMAP_BYTES);

        boolean hasWidePatch = false;
        boolean hasTallPatch = false;
        for (FollowCamera.PatchSpec spec : plan.patches) {
            if (spec.pixelWidth > FollowCamera.MAX_PATCH_WIDTH_PX) hasWidePatch = true;
            if (spec.pixelHeight > FollowCamera.MAX_PATCH_HEIGHT_PX) hasTallPatch = true;
            assertTrue(spec.pixelWidth <= FollowCamera.MAX_SNAPSHOT_DIM_PX);
            assertTrue(spec.pixelHeight <= FollowCamera.MAX_SNAPSHOT_DIM_PX);
            assertTrue(spec.snapshotWidthPx <= FollowCamera.MAX_SNAPSHOT_DIM_PX);
            assertTrue(spec.snapshotHeightPx <= FollowCamera.MAX_SNAPSHOT_DIM_PX);
            assertTrue(spec.estimatedBytes <= FollowCamera.MAX_ATLAS_BYTES);
            assertNull(FollowCamera.validateCaptureGeometry(spec));
        }
        assertTrue("expected at least one override patch wider than 1536 px", hasWidePatch);
        assertTrue("expected at least one override patch taller than 1920 px", hasTallPatch);

        if (plan.endingPatch != null) {
            assertTrue(plan.endingPatch.snapshotWidthPx <= FollowCamera.MAX_SNAPSHOT_DIM_PX);
            assertTrue(plan.endingPatch.snapshotHeightPx <= FollowCamera.MAX_SNAPSHOT_DIM_PX);
            assertTrue(plan.endingPatch.estimatedBytes <= FollowCamera.MAX_ATLAS_BYTES);
            assertNull(FollowCamera.validateCaptureGeometry(plan.endingPatch));
        }

        int animationFrames = TimelapseExporter.animationFrames(FRAMES_15S, FPS);
        for (int f = 0; f < animationFrames; f++) {
            FollowCamera.PatchSpec spec = plan.patches.get(plan.framePatchIndex[f]);
            RectF crop = FollowCamera.cropRectForViewport(
                    spec.bounds(), spec.pixelWidth, spec.pixelHeight,
                    plan.frameViewports[f].bounds);
            assertTrue("frame " + f + " uncovered left " + crop.left, crop.left >= 0f);
            assertTrue("frame " + f + " uncovered top " + crop.top, crop.top >= 0f);
            assertTrue("frame " + f + " uncovered right " + crop.right,
                    crop.right <= spec.pixelWidth);
            assertTrue("frame " + f + " uncovered bottom " + crop.bottom,
                    crop.bottom <= spec.pixelHeight);
        }
        if (plan.endingPatch != null) {
            for (int f = animationFrames; f < FRAMES_15S; f++) {
                RectF crop = FollowCamera.cropRectForViewport(
                        plan.endingPatch.bounds(),
                        plan.endingPatch.pixelWidth, plan.endingPatch.pixelHeight,
                        plan.frameViewports[f].bounds);
                assertTrue("tail frame " + f + " uncovered left " + crop.left, crop.left >= 0f);
                assertTrue("tail frame " + f + " uncovered top " + crop.top, crop.top >= 0f);
                assertTrue("tail frame " + f + " uncovered right " + crop.right,
                        crop.right <= plan.endingPatch.pixelWidth);
                assertTrue("tail frame " + f + " uncovered bottom " + crop.bottom,
                        crop.bottom <= plan.endingPatch.pixelHeight);
            }
        }
    }

    @Test
    public void defaultBudgetRejectsLongRouteButOverrideAcceptsWithinMapLibreHardLimits() {
        RoutedJourney longRoute = singleTripJourney(-6.20d, 106.50d, -6.20d, 107.35d, 1200L);

        FollowCamera.PlanResult defaultResult = FollowCamera.planExport(
                longRoute, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG);
        assertFalse(defaultResult.isSuccess());
        assertTrue("expected EXTENT_TOO_LARGE or MEMORY_LIMIT, was " + defaultResult.failureReason,
                defaultResult.failureReason == FollowCamera.FailureReason.EXTENT_TOO_LARGE
                        || defaultResult.failureReason == FollowCamera.FailureReason.MEMORY_LIMIT);
        assertTrue(defaultResult.budgetFailure);
        assertTrue(FollowCamera.canOfferBudgetOverride(defaultResult.failureReason, false));

        FollowCamera.PlanResult overrideResult = FollowCamera.planExport(
                longRoute, FRAMES_15S, FPS, FollowCamera.OVERRIDE_CONFIG);
        assertTrue("expected override plan to succeed, got "
                        + overrideResult.failureReason + " (" + overrideResult.detail + ")",
                overrideResult.isSuccess());
        FollowCamera.Plan plan = overrideResult.plan;
        assertEquals(FollowCamera.OVERRIDE_CONFIG, plan.config);
        assertTrue("expected captureCount > default 8, was " + plan.captureCount(),
                plan.captureCount() > FollowCamera.MAX_PATCH_COUNT);
        assertTrue("expected captureCount <= override 32, was " + plan.captureCount(),
                plan.captureCount() <= FollowCamera.OVERRIDE_MAX_PATCH_COUNT);
        assertTrue("expected total bytes > default 48 MiB, was " + plan.totalEstimatedBytes,
                plan.totalEstimatedBytes > FollowCamera.MAX_TOTAL_BITMAP_BYTES);
        assertTrue("expected total bytes <= override 256 MiB, was " + plan.totalEstimatedBytes,
                plan.totalEstimatedBytes <= FollowCamera.OVERRIDE_MAX_TOTAL_BITMAP_BYTES);

        for (FollowCamera.PatchSpec spec : plan.patches) {
            assertTrue(spec.pixelWidth <= FollowCamera.OVERRIDE_CONFIG.maxPatchWidthPx);
            assertTrue(spec.pixelHeight <= FollowCamera.OVERRIDE_CONFIG.maxPatchHeightPx);
            assertTrue(spec.snapshotWidthPx <= FollowCamera.MAX_SNAPSHOT_DIM_PX);
            assertTrue(spec.snapshotHeightPx <= FollowCamera.MAX_SNAPSHOT_DIM_PX);
            assertTrue(spec.estimatedBytes <= FollowCamera.MAX_ATLAS_BYTES);
            assertNull(FollowCamera.validateCaptureGeometry(spec));
        }
        if (plan.endingPatch != null) {
            assertTrue(plan.endingPatch.snapshotWidthPx <= FollowCamera.MAX_SNAPSHOT_DIM_PX);
            assertTrue(plan.endingPatch.snapshotHeightPx <= FollowCamera.MAX_SNAPSHOT_DIM_PX);
            assertTrue(plan.endingPatch.estimatedBytes <= FollowCamera.MAX_ATLAS_BYTES);
            assertNull(FollowCamera.validateCaptureGeometry(plan.endingPatch));
        }

        int animationFrames = TimelapseExporter.animationFrames(FRAMES_15S, FPS);
        for (int f = 0; f < animationFrames; f++) {
            FollowCamera.PatchSpec spec = plan.patches.get(plan.framePatchIndex[f]);
            RectF crop = FollowCamera.cropRectForViewport(
                    spec.bounds(), spec.pixelWidth, spec.pixelHeight,
                    plan.frameViewports[f].bounds);
            assertTrue("frame " + f + " uncovered left " + crop.left, crop.left >= 0f);
            assertTrue("frame " + f + " uncovered top " + crop.top, crop.top >= 0f);
            assertTrue("frame " + f + " uncovered right " + crop.right,
                    crop.right <= spec.pixelWidth);
            assertTrue("frame " + f + " uncovered bottom " + crop.bottom,
                    crop.bottom <= spec.pixelHeight);
        }
        if (plan.endingPatch != null) {
            for (int f = animationFrames; f < FRAMES_15S; f++) {
                RectF crop = FollowCamera.cropRectForViewport(
                        plan.endingPatch.bounds(),
                        plan.endingPatch.pixelWidth, plan.endingPatch.pixelHeight,
                        plan.frameViewports[f].bounds);
                assertTrue("tail frame " + f + " uncovered left " + crop.left, crop.left >= 0f);
                assertTrue("tail frame " + f + " uncovered top " + crop.top, crop.top >= 0f);
                assertTrue("tail frame " + f + " uncovered right " + crop.right,
                        crop.right <= plan.endingPatch.pixelWidth);
                assertTrue("tail frame " + f + " uncovered bottom " + crop.bottom,
                        crop.bottom <= plan.endingPatch.pixelHeight);
            }
        }
    }

    @Test
    public void overrideBudgetRemainsFiniteAndRejectsExtremeRouteWithoutSecondRetry() {
        assertEquals(8, FollowCamera.DEFAULT_CONFIG.maxPatchCount);
        assertEquals(48L * 1024L * 1024L, FollowCamera.DEFAULT_CONFIG.maxTotalBytes);
        assertEquals(1536, FollowCamera.DEFAULT_CONFIG.maxPatchWidthPx);
        assertEquals(1920, FollowCamera.DEFAULT_CONFIG.maxPatchHeightPx);
        assertEquals(32, FollowCamera.OVERRIDE_CONFIG.maxPatchCount);
        assertEquals(256L * 1024L * 1024L, FollowCamera.OVERRIDE_CONFIG.maxTotalBytes);
        assertEquals(FollowCamera.MAX_SNAPSHOT_DIM_PX, FollowCamera.OVERRIDE_CONFIG.maxPatchWidthPx);
        assertEquals(FollowCamera.MAX_SNAPSHOT_DIM_PX, FollowCamera.OVERRIDE_CONFIG.maxPatchHeightPx);
        assertEquals(FollowCamera.MAX_SNAPSHOT_DIM_PX, FollowCamera.OVERRIDE_CONFIG.maxAtlasDimPx);
        assertEquals(FollowCamera.MAX_ATLAS_BYTES, FollowCamera.OVERRIDE_CONFIG.maxAtlasBytes);

        RoutedJourney extreme = longConnectedEastJourney(-6.20d, 106.00d, 107.80d, 12);
        FollowCamera.PlanResult overrideFail = FollowCamera.planExport(
                extreme, FRAMES_15S, FPS, FollowCamera.OVERRIDE_CONFIG);
        assertFalse(overrideFail.isSuccess());
        assertTrue("expected EXTENT_TOO_LARGE or MEMORY_LIMIT, was " + overrideFail.failureReason,
                overrideFail.failureReason == FollowCamera.FailureReason.EXTENT_TOO_LARGE
                        || overrideFail.failureReason == FollowCamera.FailureReason.MEMORY_LIMIT);
        assertFalse(FollowCamera.canOfferBudgetOverride(overrideFail.failureReason, true));
    }

    @Test
    public void overrideRejectsUnsupportedGeometryAndMarksItNonBudget() {
        RoutedJourney polar = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, 84.995d, 10d),
                        new JourneyTimeline.Point(300L, 85.0d, 10.01d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Collections.singletonList(null));
        FollowCamera.PlanResult polarFail = FollowCamera.planExport(
                polar, FRAMES_15S, FPS, FollowCamera.OVERRIDE_CONFIG);
        assertFalse(polarFail.isSuccess());
        assertEquals(FollowCamera.FailureReason.UNSUPPORTED_LATITUDE, polarFail.failureReason);
        assertFalse(polarFail.budgetFailure);
        assertFalse(FollowCamera.canOfferBudgetOverride(polarFail.failureReason, false));

        RoutedJourney dateLine = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, 0d, 179.995d),
                        new JourneyTimeline.Point(300L, 0d, -179.995d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Collections.singletonList(null));
        FollowCamera.PlanResult dateLinePlan = FollowCamera.planExport(
                dateLine, FRAMES_15S, FPS, FollowCamera.OVERRIDE_CONFIG);
        assertTrue(dateLinePlan.isSuccess());
        assertEquals(FollowCamera.FailureReason.UNSUPPORTED_ANTIMERIDIAN,
                FollowCamera.validateCaptureGeometry(dateLinePlan.plan.patches.get(0)));
        assertFalse(FollowCamera.canOfferBudgetOverride(
                FollowCamera.FailureReason.UNSUPPORTED_ANTIMERIDIAN, false));

        // Parked gap across 190 deg longitude span so driving legs are tiny, yet ending bounds >= 180 deg.
        RoutedJourney wideSpan = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(0L, -6.20d, -100.0d),
                        new JourneyTimeline.Point(300L, -6.20d, -99.99d),
                        new JourneyTimeline.Point(4000L, -6.20d, 90.0d),
                        new JourneyTimeline.Point(4300L, -6.20d, 90.01d)),
                        JourneyTimeline.DEFAULT_GAP_SECONDS),
                Arrays.asList(null, null, null));
        FollowCamera.PlanResult wideDefault = FollowCamera.planExport(
                wideSpan, FRAMES_15S, FPS, FollowCamera.DEFAULT_CONFIG);
        FollowCamera.PlanResult wideOverride = FollowCamera.planExport(
                wideSpan, FRAMES_15S, FPS, FollowCamera.OVERRIDE_CONFIG);
        assertFalse(wideDefault.isSuccess());
        assertEquals(FollowCamera.FailureReason.EXTENT_TOO_LARGE, wideDefault.failureReason);
        assertFalse(wideDefault.budgetFailure);
        assertFalse(wideOverride.isSuccess());
        assertEquals(FollowCamera.FailureReason.EXTENT_TOO_LARGE, wideOverride.failureReason);
        assertFalse(wideOverride.budgetFailure);

        // Even a config attempting to raise caps above hard 3072px / 36 MiB limits is rejected non-budget.
        RoutedJourney shortTrip = singleTripJourney(-6.20d, 106.80d, -6.195d, 106.805d, 300L);
        FollowCamera.PlannerConfig aboveHardLimits = new FollowCamera.PlannerConfig(
                4096, 64L * 1024L * 1024L,
                4096, 4096,
                FollowCamera.OVERRIDE_MAX_PATCH_COUNT,
                FollowCamera.OVERRIDE_MAX_TOTAL_BITMAP_BYTES,
                3.0f, false);
        FollowCamera.PlanResult hardCapFail = FollowCamera.planExport(
                shortTrip, FRAMES_15S, FPS, aboveHardLimits);
        assertFalse(hardCapFail.isSuccess());
        assertEquals(FollowCamera.FailureReason.EXTENT_TOO_LARGE, hardCapFail.failureReason);
        assertFalse(hardCapFail.budgetFailure);
        assertFalse(TimelapseActivity.shouldAutoRetryFollowOverride(
                hardCapFail.failureReason, hardCapFail.budgetFailure, false));
    }

    @Test
    public void captureTimeBudgetChecksPropagateSelectedBudgetAndKeepPerSnapshotHardLimits() {
        long mib = 1024L * 1024L;
        assertEquals(FollowCamera.FailureReason.EXTENT_TOO_LARGE,
                FollowCamera.validateCaptureBudget(8, 40L * mib, 4L * mib, FollowCamera.DEFAULT_CONFIG));
        assertEquals(FollowCamera.FailureReason.MEMORY_LIMIT,
                FollowCamera.validateCaptureBudget(4, 44L * mib, 8L * mib, FollowCamera.DEFAULT_CONFIG));

        assertNull(FollowCamera.validateCaptureBudget(8, 80L * mib, 8L * mib, FollowCamera.OVERRIDE_CONFIG));
        assertNull(FollowCamera.validateCaptureBudget(31, 248L * mib, 8L * mib, FollowCamera.OVERRIDE_CONFIG));
        assertEquals(FollowCamera.FailureReason.EXTENT_TOO_LARGE,
                FollowCamera.validateCaptureBudget(32, 100L * mib, 4L * mib, FollowCamera.OVERRIDE_CONFIG));
        assertEquals(FollowCamera.FailureReason.MEMORY_LIMIT,
                FollowCamera.validateCaptureBudget(10, 250L * mib, 8L * mib, FollowCamera.OVERRIDE_CONFIG));

        RoutedJourney journey = singleTripJourney(-6.20d, 106.80d, -6.195d, 106.805d, 300L);
        FollowCamera.Plan plan = FollowCamera.planExport(
                journey, FRAMES_15S, FPS, FollowCamera.OVERRIDE_CONFIG).plan;
        FollowCamera.PatchSpec spec = plan.patches.get(0);
        List<FollowCamera.Viewport> assigned = Arrays.asList(plan.frameViewports);
        Bitmap tooWide = Bitmap.createBitmap(
                FollowCamera.MAX_SNAPSHOT_DIM_PX + 1, 10, Bitmap.Config.ARGB_8888);
        try {
            assertEquals(FollowCamera.FailureReason.EXTENT_TOO_LARGE,
                    FollowCamera.validateCapturedPatch(
                            spec, tooWide, spec.bounds(), assigned, FollowCamera.OVERRIDE_CONFIG));
        } finally {
            tooWide.recycle();
        }

        FollowCamera.PlannerConfig multiOverride = FollowCamera.OVERRIDE_CONFIG.withoutSingleAtlas();
        assertEquals(32, multiOverride.maxPatchCount);
        assertEquals(256L * mib, multiOverride.maxTotalBytes);
        assertEquals(FollowCamera.MAX_SNAPSHOT_DIM_PX, multiOverride.maxPatchWidthPx);
        assertEquals(FollowCamera.MAX_SNAPSHOT_DIM_PX, multiOverride.maxPatchHeightPx);
        assertFalse(multiOverride.allowSingleAtlas);

        assertEquals(FollowCamera.MAX_CAPTURE_TIMEOUT_MS,
                FollowCamera.captureTimeoutMs(FollowCamera.DEFAULT_CONFIG));
        assertTrue(FollowCamera.captureTimeoutMs(FollowCamera.OVERRIDE_CONFIG)
                > FollowCamera.MAX_CAPTURE_TIMEOUT_MS);
    }

    @Test
    public void calmerFollowCurveMatchesLogarithmicRampAndSpeedFloorAtZeroP90() {
        long[] compressions = {1L, 10L, 100L, 1000L, 10000L};
        double[] expectedComfort = {1d, 1d, 3.333333d, 5.666667d, 8d};
        double[] expectedScale = {1d, 1d, 1.5d, 1.5d, 1.5d};
        double[] expectedSpan = {3300d, 3300d, 4950d, 4950d, 4950d};
        double[] expectedOrigin = {0.22d, 0.22d, 0.120499d, 0.092418d, 0.08d};
        double[] expectedHeading = {0.25d, 0.25d, 0.136931d, 0.105021d, 0.088388d};
        double[] expectedMaxStep = {5d, 5d, 2.738613d, 2.100420d, 1.767767d};

        for (int i = 0; i < compressions.length; i++) {
            long c = compressions[i];
            FollowCamera.MotionProfile profile =
                    FollowCamera.MotionProfile.calmer(c * 10L, 300, 30, 0d);
            assertEquals("comfort at c=" + c, expectedComfort[i], profile.comfortScale, 1e-6d);
            assertEquals("scale at c=" + c, expectedScale[i], profile.scale, 1e-6d);
            assertEquals("span at c=" + c, expectedSpan[i], profile.spanMeters, 1e-3d);
            assertEquals("origin at c=" + c, expectedOrigin[i], profile.originAlpha, 1e-6d);
            assertEquals("heading at c=" + c, expectedHeading[i], profile.headingAlpha, 1e-6d);
            assertEquals("maxStep at c=" + c, expectedMaxStep[i], profile.headingMaxStepDeg, 1e-6d);
        }
    }

    @Test
    public void calmerFollowSyntheticHighP90UsesExpectedSpanAndComfort() {
        FollowCamera.MotionProfile profile =
                FollowCamera.MotionProfile.calmer(26154L, 300, 30, 3000d);
        assertEquals(8d, profile.comfortScale, 1e-6d);
        assertEquals(1.5d, profile.scale, 1e-6d);
        assertEquals(4950d, profile.spanMeters, 1e-3d);
    }

    private static RoutedJourney singleTripJourney(double lat0, double lng0,
                                                   double lat1, double lng1, long durationSec) {
        List<JourneyTimeline.Point> pts = Arrays.asList(
                new JourneyTimeline.Point(0L, lat0, lng0),
                new JourneyTimeline.Point(durationSec, lat1, lng1));
        JourneyTimeline timeline = JourneyTimeline.of(pts, JourneyTimeline.DEFAULT_GAP_SECONDS);
        return RoutedJourney.of(timeline, Collections.singletonList(null));
    }

    private static RoutedJourney longConnectedEastJourney(double lat, double startLng,
                                                          double endLng, int segments) {
        List<JourneyTimeline.Point> pts = new ArrayList<>(segments + 1);
        List<List<double[]>> routes = new ArrayList<>(segments);
        for (int i = 0; i <= segments; i++) {
            double lng = startLng + (endLng - startLng) * (i / (double) segments);
            pts.add(new JourneyTimeline.Point(i * 600L, lat, lng));
            if (i > 0) routes.add(null);
        }
        JourneyTimeline timeline = JourneyTimeline.of(pts, JourneyTimeline.DEFAULT_GAP_SECONDS);
        return RoutedJourney.of(timeline, routes);
    }

    /** Two ~1.5 km drives separated by a ~16 km parked break (>30 min gap). */
    private static RoutedJourney splitTwoTripJourney() {
        List<JourneyTimeline.Point> pts = Arrays.asList(
                new JourneyTimeline.Point(0L, -6.20d, 106.80d),
                new JourneyTimeline.Point(300L, -6.20d, 106.815d),
                new JourneyTimeline.Point(4000L, -6.20d, 106.96d),
                new JourneyTimeline.Point(4300L, -6.20d, 106.975d));
        JourneyTimeline timeline = JourneyTimeline.of(pts, JourneyTimeline.DEFAULT_GAP_SECONDS);
        return RoutedJourney.of(timeline, Arrays.asList(null, null, null));
    }

    /**
     * Purely synthetic city route around south latitude -5° spanning ~8.7 km E-W x ~7.7 km N-S
     * with repeated backtracking across four clusters and no real coordinates.
     */
    private static RoutedJourney syntheticRepeatedLoopCityJourney() {
        double south = -5.0345d;
        double north = -4.9655d;
        double west = 109.9610d;
        double east = 110.0391d;
        double[][] clusters = {
                {south, west}, // SW
                {north, east}, // NE
                {north, west}, // NW
                {south, east}, // SE
                {south, west}, // SW
                {north, east}, // NE
                {south, east}, // SE
                {north, west}, // NW
                {south, west}, // SW
                {north, east}, // NE
                {south, west}, // SW
                {south, east}, // SE
                {north, west}, // NW
                {north, east}, // NE
                {south, west}  // SW
        };
        List<JourneyTimeline.Point> pts = new ArrayList<>(clusters.length);
        List<List<double[]>> routes = new ArrayList<>(clusters.length - 1);
        for (int i = 0; i < clusters.length; i++) {
            pts.add(new JourneyTimeline.Point(i * 300L, clusters[i][0], clusters[i][1]));
            if (i > 0) routes.add(null);
        }
        JourneyTimeline timeline = JourneyTimeline.of(pts, JourneyTimeline.DEFAULT_GAP_SECONDS);
        return RoutedJourney.of(timeline, routes);
    }
}
