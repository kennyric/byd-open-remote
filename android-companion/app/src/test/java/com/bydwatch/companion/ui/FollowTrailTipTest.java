package com.bydwatch.companion.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.Nullable;

import com.bydwatch.companion.R;
import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.RoutedJourney;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies the lightweight live Follow car trail tip: per-frame tracking (including corners),
 * bounded heavy base commits, seamless anchor handoff, zero bogus connectors across parked gaps,
 * clean resets/ending hold, overflow handling, Overview isolation, and HUD/View layering.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FollowTrailTipTest {

    private static final long FRAME_60HZ_NS = 16_666_667L;
    private static final long FRAME_120HZ_NS = 8_333_333L;

    private static final class FakeScheduler implements TimelapsePreviewController.Scheduler {
        long nowNanos;
        @Nullable
        FrameCallback pendingVsync;
        @Nullable
        Runnable pendingTimer;

        @Override public long nowNanos() { return nowNanos; }
        @Override public void scheduleVsync(FrameCallback cb) { pendingVsync = cb; }
        @Override public void cancelVsync() { pendingVsync = null; }
        @Override public void scheduleTimer(long delayMs, Runnable cb) { pendingTimer = cb; }
        @Override public void cancelTimer() { pendingTimer = null; }

        void fireVsyncAt(long frameTimeNanos) {
            FrameCallback cb = pendingVsync;
            pendingVsync = null;
            nowNanos = Math.max(nowNanos, frameTimeNanos);
            if (cb != null) cb.onFrame(frameTimeNanos);
        }

        void fireTimerAfter(long ms) {
            Runnable cb = pendingTimer;
            pendingTimer = null;
            nowNanos += ms * 1_000_000L;
            if (cb != null) cb.run();
        }
    }

    private static RoutedJourney straightJourney(long durationSec) {
        long t0 = 1_700_000_000L;
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(t0, -6.2000d, 106.8000d, 90d),
                new JourneyTimeline.Point(t0 + durationSec, -6.2000d, 106.8300d, 90d)
        ), JourneyTimeline.DEFAULT_GAP_SECONDS);
        return RoutedJourney.of(timeline, null);
    }

    private static RoutedJourney lShapedRoutedJourney() {
        long t0 = 1_700_000_000L;
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(t0, -6.2000d, 106.8000d, 90d),
                new JourneyTimeline.Point(t0 + 600L, -6.2100d, 106.8100d, 180d)
        ), JourneyTimeline.DEFAULT_GAP_SECONDS);
        List<double[]> cornerPoly = Arrays.asList(
                new double[]{-6.2000d, 106.8000d},
                new double[]{-6.2000d, 106.8050d},
                new double[]{-6.2000d, 106.8100d}, // sharp 90-degree corner
                new double[]{-6.2050d, 106.8100d},
                new double[]{-6.2100d, 106.8100d}
        );
        return RoutedJourney.of(timeline, Collections.singletonList(cornerPoly));
    }

    private static RoutedJourney twoTripGapJourney() {
        long t0 = 1_700_000_000L;
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(t0, -6.2000d, 106.8000d, 90d),
                new JourneyTimeline.Point(t0 + 600L, -6.2000d, 106.8100d, 90d),
                // 3600s parked gap (> 1800s default) across town
                new JourneyTimeline.Point(t0 + 4200L, -6.2500d, 106.8600d, 180d),
                new JourneyTimeline.Point(t0 + 4800L, -6.2600d, 106.8600d, 180d)
        ), JourneyTimeline.DEFAULT_GAP_SECONDS);
        return RoutedJourney.of(timeline, null);
    }

    private static RoutedJourney contiguousTwoLegJourney() {
        long t0 = 1_700_000_000L;
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(t0, -6.2000d, 106.8000d, 90d),
                new JourneyTimeline.Point(t0 + 300L, -6.2000d, 106.8100d, 90d),
                new JourneyTimeline.Point(t0 + 600L, -6.2100d, 106.8100d, 180d)
        ), JourneyTimeline.DEFAULT_GAP_SECONDS);
        return RoutedJourney.of(timeline, null);
    }

    private static FollowCamera.Viewport previewVp(double lat, double lng) {
        return FollowCamera.resolvePreviewViewport(
                lat, lng, 1080, 2400, 55, 160, 55, 700, 2.75f);
    }

    @Test
    public void tipFollowsEvery60HzAnd120HzSampleWhileHeavyRemainsBoundedAndHandoffIsSeamless() {
        for (long frameNs : new long[]{FRAME_60HZ_NS, FRAME_120HZ_NS}) {
            int framesPerSecond = frameNs == FRAME_60HZ_NS ? 60 : 120;
            long t0 = 1_700_000_000L;
            JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                    new JourneyTimeline.Point(t0, -6.2000d, 106.8000d, 90d),
                    new JourneyTimeline.Point(t0 + 600L, -6.2000d, 106.8300d, 90d)
            ), JourneyTimeline.DEFAULT_GAP_SECONDS);
            RoutedJourney journey = RoutedJourney.of(timeline, null);

            FakeScheduler scheduler = new FakeScheduler();
            FollowTrailTipView.TipState tip = new FollowTrailTipView.TipState();
            final int[] poseCount = {0};
            final int[] heavyCount = {0};
            final int[] tipActiveFrames = {0};
            final int[] handoffClearFrames = {0};
            final double[] maxPostFrameLagM = {0d};

            TimelapsePreviewController.Sink sink = new TimelapsePreviewController.Sink() {
                @Override
                public void renderPose(double lat, double lng, @Nullable Double headingDeg,
                                       boolean followMode, float progress) {
                    throw new AssertionError("Expected extended renderPose overload");
                }

                @Override
                public void renderPose(double lat, double lng, @Nullable Double headingDeg,
                                       boolean followMode, float progress, double endingEased,
                                       double momentSec, float travelProgress) {
                    poseCount[0]++;
                    if (followMode && endingEased <= 0d && travelProgress < 1f) {
                        FollowTrailTipView.UpdateStatus status = tip.update(
                                journey, momentSec, lat, lng, previewVp(lat, lng), 55, 160, 2.75f);
                        assertFalse("Unexpected overflow on straight trip",
                                status == FollowTrailTipView.UpdateStatus.OVERFLOW);
                        if (tip.hasDrawableTip()) {
                            tipActiveFrames[0]++;
                            // Tip endpoint must match exact car pose bit-for-bit.
                            int n = tip.pointCount();
                            double[] buf = tip.latLngBuffer();
                            assertEquals(lat, buf[(n - 1) * 2], 0d);
                            assertEquals(lng, buf[(n - 1) * 2 + 1], 0d);
                            // Tip start must match exact committed base anchor position.
                            double[] baseAnchor = journey.positionAt(tip.baseMomentSec());
                            assertEquals(baseAnchor[0], buf[0], 1e-9d);
                            assertEquals(baseAnchor[1], buf[1], 1e-9d);
                        }
                        double[] tipEnd = tip.hasDrawableTip()
                                ? new double[]{
                                        tip.latLngBuffer()[(tip.pointCount() - 1) * 2],
                                        tip.latLngBuffer()[(tip.pointCount() - 1) * 2 + 1]}
                                : journey.positionAt(tip.baseMomentSec());
                        double lagM = LocationMath.distanceMeters(tipEnd[0], tipEnd[1], lat, lng);
                        maxPostFrameLagM[0] = Math.max(maxPostFrameLagM[0], lagM);
                    } else {
                        tip.clearTipOnly();
                    }
                }

                @Override
                public void renderHeavy(float progress, double momentSec, boolean playing,
                                        boolean forceHud) {
                    heavyCount[0]++;
                    tip.onBaseTrailCommitted(journey, momentSec);
                    if (!tip.hasDrawableTip()) {
                        handoffClearFrames[0]++;
                    }
                }

                @Override
                public void onPlaybackStateChanged(boolean playing) {}
            };

            TimelapsePreviewController controller = new TimelapsePreviewController(scheduler, sink);
            controller.setVisible(true);
            controller.setCameraMode(FollowCamera.Mode.FOLLOW, false);
            controller.setPreviewDurationSeconds(10);
            controller.setTimeline(timeline, journey, false);
            controller.togglePlay();

            poseCount[0] = 0;
            heavyCount[0] = 0;
            tipActiveFrames[0] = 0;
            handoffClearFrames[0] = 0;
            maxPostFrameLagM[0] = 0d;

            long start = scheduler.nowNanos;
            for (int f = 1; f <= framesPerSecond; f++) {
                scheduler.fireVsyncAt(start + f * frameNs);
            }

            assertEquals("Pose must update every display frame at " + framesPerSecond + "Hz",
                    framesPerSecond, poseCount[0]);
            assertTrue("Heavy base commits must remain bounded <= 21 (was " + heavyCount[0] + ")",
                    heavyCount[0] <= 21);
            // At 120Hz (8_333_333ns/frame), 6 frames = 49_999_998ns < 50ms so commits occur
            // every 7th frame (17/sec); at 60Hz (16_666_667ns/frame), every 3rd frame (20/sec).
            int minExpectedHeavy = framesPerSecond == 120 ? 17 : 18;
            assertTrue("Heavy base commits must advance >= " + minExpectedHeavy
                    + " (was " + heavyCount[0] + ")",
                    heavyCount[0] >= minExpectedHeavy);
            assertTrue("Tip must fill frames between base commits at " + framesPerSecond + "Hz",
                    tipActiveFrames[0] >= framesPerSecond - 2);
            assertEquals("Every base commit must seamlessly clear tip (zero doubling)",
                    heavyCount[0], handoffClearFrames[0]);
            assertEquals("Combined base + live tip must have zero lag to car pose",
                    0d, maxPostFrameLagM[0], 1e-6d);
        }
    }

    @Test
    public void tipPreservesIntermediateCornerVertices() {
        RoutedJourney journey = lShapedRoutedJourney();
        double t0 = journey.startTs();
        // Corner sits halfway along the leg (at t0 + 300s, (-6.2000, 106.8100)).
        double beforeCorner = t0 + 250d;
        double afterCorner = t0 + 350d;
        double[] startPos = journey.positionAt(beforeCorner);
        double[] carPos = journey.positionAt(afterCorner);

        FollowTrailTipView.TipState tip = new FollowTrailTipView.TipState();
        tip.onBaseTrailCommitted(journey, beforeCorner);
        FollowTrailTipView.UpdateStatus status = tip.update(
                journey, afterCorner, carPos[0], carPos[1],
                previewVp(carPos[0], carPos[1]), 55, 160, 2.75f);

        assertEquals(FollowTrailTipView.UpdateStatus.UPDATED, status);
        assertEquals("Expected [anchor, corner, car]", 3, tip.pointCount());
        double[] buf = tip.latLngBuffer();
        assertEquals(startPos[0], buf[0], 1e-9d);
        assertEquals(startPos[1], buf[1], 1e-9d);
        // Exact 90-degree corner preserved!
        assertEquals(-6.2000d, buf[2], 1e-9d);
        assertEquals(106.8100d, buf[3], 1e-9d);
        assertEquals(carPos[0], buf[4], 0d);
        assertEquals(carPos[1], buf[5], 0d);
    }

    @Test
    public void tipNeverInventsConnectorAcrossParkedGap() {
        RoutedJourney journey = twoTripGapJourney();
        double t0 = journey.startTs();
        double beforeGap = t0 + 580d; // end of trip 0 near (-6.2000, 106.8100)
        double afterGap = t0 + 4220d; // start of trip 1 near (-6.2500, 106.8600)
        double[] carPos = journey.positionAt(afterGap);

        FollowTrailTipView.TipState tip = new FollowTrailTipView.TipState();
        tip.onBaseTrailCommitted(journey, beforeGap);
        FollowTrailTipView.UpdateStatus status = tip.update(
                journey, afterGap, carPos[0], carPos[1],
                previewVp(carPos[0], carPos[1]), 55, 160, 2.75f);

        assertEquals(FollowTrailTipView.UpdateStatus.UPDATED, status);
        assertEquals(2, tip.pointCount());
        double[] buf = tip.latLngBuffer();
        // Must start at trip 1's own start vertex, NEVER at trip 0's end across the gap.
        assertEquals(-6.2500d, buf[0], 1e-9d);
        assertEquals(106.8600d, buf[1], 1e-9d);
        assertEquals(carPos[0], buf[2], 0d);
        assertEquals(carPos[1], buf[3], 0d);
        double spanM = LocationMath.distanceMeters(buf[0], buf[1], buf[2], buf[3]);
        assertTrue("Tip across gap must only span the new leg prefix (< 100 m), was " + spanM,
                spanM < 100d);

        // Inside the gap itself (at leg 1 start with zero movement), nothing is drawn.
        assertEquals(FollowTrailTipView.UpdateStatus.EMPTY,
                tip.update(journey, t0 + 4200d, -6.2500d, 106.8600d,
                        previewVp(-6.2500d, 106.8600d), 55, 160, 2.75f));
        assertFalse(tip.hasDrawableTip());
    }

    @Test
    public void contiguousSameTripLegBoundaryBridgesCleanlyWithoutGap() {
        RoutedJourney journey = contiguousTwoLegJourney();
        double t0 = journey.startTs();
        double leg0Moment = t0 + 280d;
        double leg1Moment = t0 + 320d;
        double[] startPos = journey.positionAt(leg0Moment);
        double[] carPos = journey.positionAt(leg1Moment);

        FollowTrailTipView.TipState tip = new FollowTrailTipView.TipState();
        tip.onBaseTrailCommitted(journey, leg0Moment);
        FollowTrailTipView.UpdateStatus status = tip.update(
                journey, leg1Moment, carPos[0], carPos[1],
                previewVp(carPos[0], carPos[1]), 55, 160, 2.75f);

        assertEquals(FollowTrailTipView.UpdateStatus.UPDATED, status);
        assertEquals("Expected [leg0Anchor, sharedCorner, leg1Car]", 3, tip.pointCount());
        double[] buf = tip.latLngBuffer();
        assertEquals(startPos[0], buf[0], 1e-9d);
        assertEquals(startPos[1], buf[1], 1e-9d);
        assertEquals(-6.2000d, buf[2], 1e-9d);
        assertEquals(106.8100d, buf[3], 1e-9d);
        assertEquals(carPos[0], buf[4], 0d);
        assertEquals(carPos[1], buf[5], 0d);
    }

    @Test
    public void missingCoordsRewindJourneySwapAndNoOpRedrawHandledCleanly() {
        RoutedJourney journeyA = straightJourney(600L);
        RoutedJourney journeyB = lShapedRoutedJourney();
        double t0 = journeyA.startTs();
        double base = t0 + 100d;
        double live = t0 + 120d;
        double[] car = journeyA.positionAt(live);
        FollowCamera.Viewport vp = previewVp(car[0], car[1]);

        FollowTrailTipView.TipState tip = new FollowTrailTipView.TipState();
        tip.onBaseTrailCommitted(journeyA, base);

        // Normal update marks changed.
        assertEquals(FollowTrailTipView.UpdateStatus.UPDATED,
                tip.update(journeyA, live, car[0], car[1], vp, 55, 160, 2.75f));
        assertTrue(tip.consumeChanged());
        // Identical repeat does NOT request redundant redraw.
        assertEquals(FollowTrailTipView.UpdateStatus.UPDATED,
                tip.update(journeyA, live, car[0], car[1], vp, 55, 160, 2.75f));
        assertFalse("Identical tip update must not trigger unnecessary redraw",
                tip.consumeChanged());

        // Missing / non-finite coordinates clear tip safely.
        assertEquals(FollowTrailTipView.UpdateStatus.EMPTY,
                tip.update(journeyA, live, Double.NaN, car[1], vp, 55, 160, 2.75f));
        assertFalse(tip.hasDrawableTip());
        assertEquals(FollowTrailTipView.UpdateStatus.EMPTY,
                tip.update(journeyA, live, car[0], Double.POSITIVE_INFINITY, vp, 55, 160, 2.75f));
        assertFalse(tip.hasDrawableTip());
        assertEquals(FollowTrailTipView.UpdateStatus.EMPTY,
                tip.update(journeyA, Double.NaN, car[0], car[1], vp, 55, 160, 2.75f));
        assertFalse(tip.hasDrawableTip());

        // Rewind (live < base) draws nothing.
        assertEquals(FollowTrailTipView.UpdateStatus.EMPTY,
                tip.update(journeyA, t0 + 50d, car[0], car[1], vp, 55, 160, 2.75f));
        assertFalse(tip.hasDrawableTip());

        // Different journey instance (OSRM swap) clears cleanly without mixing anchors.
        assertEquals(FollowTrailTipView.UpdateStatus.EMPTY,
                tip.update(journeyB, live, car[0], car[1], vp, 55, 160, 2.75f));
        assertFalse(tip.hasDrawableTip());

        // Reset clears base anchor too.
        tip.resetAll();
        assertFalse(tip.hasBase());
        assertFalse(tip.hasDrawableTip());
    }

    @Test
    public void overflowSignalsBaseFlushInsteadOfDroppingCorners() {
        long t0 = 1_700_000_000L;
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(t0, -6.2000d, 106.8000d, 90d),
                new JourneyTimeline.Point(t0 + 600L, -6.2000d, 106.9000d, 90d)
        ), JourneyTimeline.DEFAULT_GAP_SECONDS);
        List<double[]> dense = new ArrayList<>();
        for (int i = 0; i <= 100; i++) {
            dense.add(new double[]{-6.2000d + (i % 2) * 0.0002d, 106.8000d + i * 0.001d});
        }
        RoutedJourney journey = RoutedJourney.of(timeline, Collections.singletonList(dense));

        FollowTrailTipView.TipState tip = new FollowTrailTipView.TipState();
        tip.onBaseTrailCommitted(journey, t0);
        double[] end = journey.positionAt(t0 + 600L);
        FollowTrailTipView.UpdateStatus status = tip.update(
                journey, t0 + 600L, end[0], end[1], previewVp(end[0], end[1]), 55, 160, 2.75f);

        assertEquals(FollowTrailTipView.UpdateStatus.OVERFLOW, status);
        assertFalse("Overflow must clear tip until base flush completes", tip.hasDrawableTip());
    }

    @Test
    public void enteringFollowEndingTailForcesBaseCommitSoHoldHasZeroTipDoubling() {
        RoutedJourney journey = straightJourney(600L);
        long t0 = journey.startTs();
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(t0, -6.2000d, 106.8000d, 90d),
                new JourneyTimeline.Point(t0 + 600L, -6.2000d, 106.8300d, 90d)
        ), JourneyTimeline.DEFAULT_GAP_SECONDS);

        FakeScheduler scheduler = new FakeScheduler();
        FollowTrailTipView.TipState tip = new FollowTrailTipView.TipState();
        final List<Double> endingHeavyMoments = new ArrayList<>();
        final int[] endingTipVisibleFrames = {0};

        TimelapsePreviewController.Sink sink = new TimelapsePreviewController.Sink() {
            @Override
            public void renderPose(double lat, double lng, @Nullable Double headingDeg,
                                   boolean followMode, float progress) {}

            @Override
            public void renderPose(double lat, double lng, @Nullable Double headingDeg,
                                   boolean followMode, float progress, double endingEased,
                                   double momentSec, float travelProgress) {
                if (travelProgress >= 1f || endingEased > 0d) {
                    tip.clearTipOnly();
                    if (tip.hasDrawableTip()) endingTipVisibleFrames[0]++;
                } else {
                    tip.update(journey, momentSec, lat, lng, previewVp(lat, lng), 55, 160, 2.75f);
                }
            }

            @Override
            public void renderHeavy(float progress, double momentSec, boolean playing,
                                    boolean forceHud) {
                tip.onBaseTrailCommitted(journey, momentSec);
                if (FollowCamera.previewTravelProgress(progress, 15) >= 1f) {
                    endingHeavyMoments.add(momentSec);
                }
            }

            @Override
            public void onPlaybackStateChanged(boolean playing) {}
        };

        TimelapsePreviewController controller = new TimelapsePreviewController(scheduler, sink);
        controller.setVisible(true);
        controller.setCameraMode(FollowCamera.Mode.FOLLOW, false);
        controller.setPreviewDurationSeconds(15);
        controller.setTimeline(timeline, journey, false);

        // Scrub just before the 13s/15s ending tail, then play across the boundary into hold.
        controller.scrubTo(12.98f / 15f);
        controller.togglePlay();
        long start = scheduler.nowNanos;
        // 1st frame: +16.67ms -> 12.9967s (still driving)
        scheduler.fireVsyncAt(start + FRAME_60HZ_NS);
        // 2nd frame: +33.33ms -> 13.0133s (JUST entered tail, < 50ms since togglePlay commit!)
        scheduler.fireVsyncAt(start + 2 * FRAME_60HZ_NS);

        assertFalse("Entering ending tail must force a base commit immediately",
                endingHeavyMoments.isEmpty());
        assertEquals(journey.endTs(), endingHeavyMoments.get(0), 1e-6d);
        assertEquals("Ending zoom/hold must never draw tip overlay over completed trail",
                0, endingTipVisibleFrames[0]);
        assertFalse(tip.hasDrawableTip());
    }

    @Test
    public void overviewModeRemainsUnchangedAndUsesTimerPath() {
        RoutedJourney journey = straightJourney(600L);
        long t0 = journey.startTs();
        JourneyTimeline timeline = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(t0, -6.2000d, 106.8000d, 90d),
                new JourneyTimeline.Point(t0 + 600L, -6.2000d, 106.8300d, 90d)
        ), JourneyTimeline.DEFAULT_GAP_SECONDS);

        FakeScheduler scheduler = new FakeScheduler();
        FollowTrailTipView.TipState tip = new FollowTrailTipView.TipState();
        final int[] heavyCount = {0};

        TimelapsePreviewController.Sink sink = new TimelapsePreviewController.Sink() {
            @Override
            public void renderPose(double lat, double lng, @Nullable Double headingDeg,
                                   boolean followMode, float progress) {}

            @Override
            public void renderPose(double lat, double lng, @Nullable Double headingDeg,
                                   boolean followMode, float progress, double endingEased,
                                   double momentSec, float travelProgress) {
                assertFalse(followMode);
                tip.clearTipOnly();
            }

            @Override
            public void renderHeavy(float progress, double momentSec, boolean playing,
                                    boolean forceHud) {
                heavyCount[0]++;
                tip.resetAll();
            }

            @Override
            public void onPlaybackStateChanged(boolean playing) {}
        };

        TimelapsePreviewController controller = new TimelapsePreviewController(scheduler, sink);
        controller.setVisible(true);
        controller.setCameraMode(FollowCamera.Mode.OVERVIEW, false);
        controller.setPreviewDurationSeconds(10);
        controller.setTimeline(timeline, journey, false);
        controller.togglePlay();

        heavyCount[0] = 0;
        for (int i = 0; i < 5; i++) {
            scheduler.fireTimerAfter(50L);
        }
        assertEquals(5, heavyCount[0]);
        assertFalse(tip.hasBase());
        assertFalse(tip.hasDrawableTip());
    }

    @Test
    public void followTrailTipViewIsNonInteractiveDrawsWithoutErrorAndSitsBelowHud()
            throws Exception {
        FollowTrailTipView view = new FollowTrailTipView(RuntimeEnvironment.getApplication());
        assertFalse(view.isClickable());
        assertFalse(view.isFocusable());
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, view.getImportantForAccessibility());

        RoutedJourney journey = lShapedRoutedJourney();
        double t0 = journey.startTs();
        double[] car = journey.positionAt(t0 + 350d);
        view.onBaseTrailCommitted(journey, t0 + 250d);
        assertTrue(view.updateTip(journey, t0 + 350d, car[0], car[1],
                previewVp(car[0], car[1]), 55, 160, 2.75f));
        assertEquals(View.VISIBLE, view.getVisibility());

        Bitmap bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        view.layout(0, 0, 1080, 2400);
        view.draw(canvas);
        bmp.recycle();

        view.clearTip();
        assertEquals(View.GONE, view.getVisibility());

        // Verify layout order in activity_timelapse.xml: MapView -> FollowTrailTipView -> HUD.
        File xml = new File("src/main/res/layout/activity_timelapse.xml");
        if (!xml.isFile()) xml = new File("app/src/main/res/layout/activity_timelapse.xml");
        assertTrue("missing activity_timelapse.xml", xml.isFile());
        String content = new String(Files.readAllBytes(xml.toPath()), StandardCharsets.UTF_8);
        int mapIdx = content.indexOf("android:id=\"@+id/mapView\"");
        int tipIdx = content.indexOf("android:id=\"@+id/followTrailTipView\"");
        int topBarIdx = content.indexOf("android:id=\"@+id/timelapseTopBar\"");
        int sheetIdx = content.indexOf("android:id=\"@+id/timelapseSheet\"");
        assertTrue(mapIdx >= 0 && tipIdx > mapIdx && topBarIdx > tipIdx && sheetIdx > tipIdx);
        assertTrue("FollowTrailTipView must not intercept clicks",
                content.contains("com.bydwatch.companion.ui.FollowTrailTipView"));
    }
}
