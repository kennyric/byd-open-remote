package com.bydwatch.companion.ui;

import androidx.annotation.Nullable;

import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.RoutedJourney;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Verifies display-vsync Follow playback scheduling, monotonic elapsed-time progress,
 * pose/heavy work separation, delta-time heading smoothing, and clean lifecycle/mode transitions.
 */
public class TimelapsePreviewControllerTest {

    private static final long NS_PER_MS = 1_000_000L;
    private static final long FRAME_60HZ_NS = 16_666_667L;
    private static final long FRAME_120HZ_NS = 8_333_333L;

    private static final class FakeScheduler implements TimelapsePreviewController.Scheduler {
        long nowNanos;
        @Nullable
        FrameCallback pendingVsync;
        @Nullable
        Runnable pendingTimer;
        long pendingTimerDelayMs = -1L;
        int vsyncScheduledCount;
        int vsyncCancelledCount;
        int timerScheduledCount;
        int timerCancelledCount;
        final List<FrameCallback> allVsyncCallbacks = new ArrayList<>();
        final List<Runnable> allTimerCallbacks = new ArrayList<>();

        @Override
        public long nowNanos() {
            return nowNanos;
        }

        @Override
        public void scheduleVsync(FrameCallback callback) {
            pendingVsync = callback;
            allVsyncCallbacks.add(callback);
            vsyncScheduledCount++;
        }

        @Override
        public void cancelVsync() {
            if (pendingVsync != null) {
                vsyncCancelledCount++;
            }
            pendingVsync = null;
        }

        @Override
        public void scheduleTimer(long delayMs, Runnable callback) {
            pendingTimer = callback;
            pendingTimerDelayMs = delayMs;
            allTimerCallbacks.add(callback);
            timerScheduledCount++;
        }

        @Override
        public void cancelTimer() {
            if (pendingTimer != null) {
                timerCancelledCount++;
            }
            pendingTimer = null;
            pendingTimerDelayMs = -1L;
        }

        int pendingCount() {
            return (pendingVsync != null ? 1 : 0) + (pendingTimer != null ? 1 : 0);
        }

        void fireVsyncAt(long frameTimeNanos) {
            FrameCallback cb = pendingVsync;
            pendingVsync = null;
            nowNanos = Math.max(nowNanos, frameTimeNanos);
            if (cb != null) {
                cb.onFrame(frameTimeNanos);
            }
        }

        void fireTimerAfter(long elapsedMs) {
            Runnable cb = pendingTimer;
            pendingTimer = null;
            pendingTimerDelayMs = -1L;
            nowNanos += elapsedMs * NS_PER_MS;
            if (cb != null) {
                cb.run();
            }
        }
    }

    private static final class PoseCall {
        final double lat;
        final double lng;
        @Nullable
        final Double headingDeg;
        final boolean followMode;
        final float progress;
        final double endingEased;

        PoseCall(double lat, double lng, @Nullable Double headingDeg,
                 boolean followMode, float progress, double endingEased) {
            this.lat = lat;
            this.lng = lng;
            this.headingDeg = headingDeg;
            this.followMode = followMode;
            this.progress = progress;
            this.endingEased = endingEased;
        }
    }

    private static final class HeavyCall {
        final float progress;
        final double momentSec;
        final boolean playing;
        final boolean forceHud;

        HeavyCall(float progress, double momentSec, boolean playing, boolean forceHud) {
            this.progress = progress;
            this.momentSec = momentSec;
            this.playing = playing;
            this.forceHud = forceHud;
        }
    }

    private static final class RecordingSink implements TimelapsePreviewController.Sink {
        final List<PoseCall> poses = new ArrayList<>();
        final List<HeavyCall> heavies = new ArrayList<>();
        final List<Long> previewRenderDurations = new ArrayList<>();
        final List<double[]> carPoints = new ArrayList<>();
        final List<double[]> cameraPoints = new ArrayList<>();
        int playbackStoppedCount;
        boolean lastStoppedAtEnd;

        public void onPreviewRender(long durationMs) {
            previewRenderDurations.add(durationMs);
        }

        @Override
        public void renderPose(double lat, double lng, @Nullable Double headingDeg,
                               boolean followMode, float progress) {
            renderPose(lat, lng, headingDeg, followMode, progress, 0d);
        }

        @Override
        public void renderPose(double lat, double lng, @Nullable Double headingDeg,
                               boolean followMode, float progress, double endingEased) {
            poses.add(new PoseCall(lat, lng, headingDeg, followMode, progress, endingEased));
            // Simulate Activity forwarding the single sampled coordinate to both car & camera.
            carPoints.add(new double[]{lat, lng});
            if (followMode) {
                cameraPoints.add(new double[]{lat, lng});
            }
        }

        @Override
        public void renderHeavy(float progress, double momentSec, boolean playing,
                                boolean forceHud) {
            heavies.add(new HeavyCall(progress, momentSec, playing, forceHud));
        }

        @Override
        public void onPlaybackStateChanged(boolean playing) {
            if (!playing) {
                playbackStoppedCount++;
                lastStoppedAtEnd = true;
            }
        }
    }

    /** Straight eastbound trip so every frame moves monotonically. */
    private static JourneyTimeline straightTripTimeline(long startTs, long durationSec) {
        return JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(startTs, -6.2000d, 106.8000d, 90d),
                new JourneyTimeline.Point(startTs + durationSec, -6.2000d, 106.8300d, 90d)
        ), JourneyTimeline.DEFAULT_GAP_SECONDS);
    }

    /** Two trips separated by a 1-hour gap: Trip 0 goes east (90 deg), Trip 1 goes south (180 deg). */
    private static JourneyTimeline twoTripGapTimeline() {
        long t0 = 1_700_000_000L;
        return JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(t0, -6.2000d, 106.8000d, 90d),
                new JourneyTimeline.Point(t0 + 600L, -6.2000d, 106.8100d, 90d),
                // 3600s gap (> 1800s DEFAULT_GAP_SECONDS)
                new JourneyTimeline.Point(t0 + 4200L, -6.2000d, 106.8200d, 180d),
                new JourneyTimeline.Point(t0 + 4800L, -6.2100d, 106.8200d, 180d)
        ), JourneyTimeline.DEFAULT_GAP_SECONDS);
    }

    /** L-shaped route: east then sharp south turn to exercise heading smoothing. */
    private static JourneyTimeline turnTimeline() {
        long t0 = 1_700_000_000L;
        return JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(t0, -6.2000d, 106.8000d, 90d),
                new JourneyTimeline.Point(t0 + 300L, -6.2000d, 106.8100d, 90d),
                new JourneyTimeline.Point(t0 + 600L, -6.2100d, 106.8100d, 180d)
        ), JourneyTimeline.DEFAULT_GAP_SECONDS);
    }

    private static TimelapsePreviewController newController(
            FakeScheduler scheduler, RecordingSink sink, JourneyTimeline timeline,
            FollowCamera.Mode mode) {
        RoutedJourney journey = RoutedJourney.of(timeline, null);
        TimelapsePreviewController controller = new TimelapsePreviewController(scheduler, sink);
        controller.setVisible(true);
        controller.setCameraMode(mode, false);
        controller.setPreviewDurationSeconds(10);
        controller.setTimeline(timeline, journey, false);
        return controller;
    }

    @Test
    public void renderNowReportsOneNonnegativePreviewRenderDuration() {
        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = straightTripTimeline(1_700_000_000L, 600L);
        TimelapsePreviewController controller = newController(
                scheduler, sink, timeline, FollowCamera.Mode.FOLLOW);

        controller.renderNow(false, false);

        assertEquals("renderNow must report exactly one preview render",
                1, sink.previewRenderDurations.size());
        assertTrue("preview render duration must be nonnegative",
                sink.previewRenderDurations.get(0) >= 0L);
    }

    /**
     * Proof against the shipped 50ms timer model: simulating 1 second of 60Hz display frames
     * with a 50ms delay yields only 20 camera updates/sec (stuttery), whereas display-vsync
     * Follow mode updates the camera on every frame (60/sec) while keeping heavy trail/HUD
     * updates capped at ~50ms cadence.
     */
    @Test
    public void legacyFiftyMsCadenceFailsSmoothFollowWhileVsyncMeetsDisplayRate() {
        // Legacy 50ms model over 1 second (1000ms / 50ms = 20 timer ticks).
        int legacyCameraUpdates = 0;
        for (long tMs = 50L; tMs <= 1000L; tMs += 50L) {
            legacyCameraUpdates++;
        }
        assertTrue("Legacy 50ms cadence must fail 50+ Hz smoothness expectation (was "
                + legacyCameraUpdates + ")", legacyCameraUpdates < 50);

        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = straightTripTimeline(1_700_000_000L, 600L);
        TimelapsePreviewController controller = newController(
                scheduler, sink, timeline, FollowCamera.Mode.FOLLOW);

        controller.togglePlay();
        sink.poses.clear();
        sink.heavies.clear();
        sink.carPoints.clear();
        sink.cameraPoints.clear();

        long start = scheduler.nowNanos;
        for (int frame = 1; frame <= 60; frame++) {
            scheduler.fireVsyncAt(start + frame * FRAME_60HZ_NS);
        }

        assertEquals("Follow mode must update camera pose on every 60Hz display frame",
                60, sink.poses.size());
        assertEquals("Follow mode must emit one camera point per pose update",
                60, sink.cameraPoints.size());
        assertTrue("Heavy trail/HUD updates must stay capped near 20Hz (was "
                + sink.heavies.size() + ")", sink.heavies.size() <= 21);
        assertTrue("Heavy trail/HUD updates must still advance regularly (was "
                + sink.heavies.size() + ")", sink.heavies.size() >= 18);
    }

    @Test
    public void monotonicElapsedProgressMatchesAcross60Hz120HzAndSlowCallback() {
        JourneyTimeline timeline = straightTripTimeline(1_700_000_000L, 600L);

        // 60Hz for 1 second (10s preview duration -> ~0.10 progress)
        FakeScheduler sched60 = new FakeScheduler();
        RecordingSink sink60 = new RecordingSink();
        TimelapsePreviewController ctrl60 = newController(
                sched60, sink60, timeline, FollowCamera.Mode.FOLLOW);
        ctrl60.togglePlay();
        long t0 = sched60.nowNanos;
        for (int i = 1; i <= 60; i++) {
            sched60.fireVsyncAt(t0 + i * FRAME_60HZ_NS);
        }
        assertEquals(0.10f, ctrl60.progress(), 0.002f);

        // 120Hz for 1 second (10s preview duration -> ~0.10 progress)
        FakeScheduler sched120 = new FakeScheduler();
        RecordingSink sink120 = new RecordingSink();
        TimelapsePreviewController ctrl120 = newController(
                sched120, sink120, timeline, FollowCamera.Mode.FOLLOW);
        ctrl120.togglePlay();
        long t120 = sched120.nowNanos;
        for (int i = 1; i <= 120; i++) {
            sched120.fireVsyncAt(t120 + i * FRAME_120HZ_NS);
        }
        assertEquals(0.10f, ctrl120.progress(), 0.002f);
        assertEquals(ctrl60.progress(), ctrl120.progress(), 0.002f);

        // Slow callback (350ms stall) + backward timestamp regression clamp
        FakeScheduler schedSlow = new FakeScheduler();
        RecordingSink sinkSlow = new RecordingSink();
        TimelapsePreviewController ctrlSlow = newController(
                schedSlow, sinkSlow, timeline, FollowCamera.Mode.FOLLOW);
        ctrlSlow.togglePlay();
        long ts = schedSlow.nowNanos;
        schedSlow.fireVsyncAt(ts + 350L * NS_PER_MS);
        float afterStall = ctrlSlow.progress();
        assertEquals(0.035f, afterStall, 0.001f);

        // Deliver a frame time older than the last accepted timestamp: progress must not regress.
        TimelapsePreviewController.Scheduler.FrameCallback cb = schedSlow.pendingVsync;
        assertNotNull(cb);
        schedSlow.pendingVsync = null;
        cb.onFrame(ts + 200L * NS_PER_MS);
        assertEquals("Progress must never move backward on clock jitter",
                afterStall, ctrlSlow.progress(), 0f);

        // Next frame forward advances from the monotonic watermark (ts + 350ms).
        schedSlow.fireVsyncAt(ts + 400L * NS_PER_MS);
        assertEquals(0.040f, ctrlSlow.progress(), 0.001f);
    }

    @Test
    public void singleOutstandingCallbackAndCleanModeAndLifecycleTransitions() {
        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = straightTripTimeline(1_700_000_000L, 600L);
        TimelapsePreviewController controller = newController(
                scheduler, sink, timeline, FollowCamera.Mode.FOLLOW);

        // Idle: nothing scheduled.
        assertEquals(0, scheduler.pendingCount());

        // Playing Follow: exactly one vsync pending, zero timers.
        controller.togglePlay();
        assertEquals(1, scheduler.pendingCount());
        assertNotNull(scheduler.pendingVsync);
        assertEquals(null, scheduler.pendingTimer);

        TimelapsePreviewController.Scheduler.FrameCallback staleVsync = scheduler.pendingVsync;
        scheduler.fireVsyncAt(FRAME_60HZ_NS);
        assertEquals(1, scheduler.pendingCount());
        assertNotNull(scheduler.pendingVsync);
        float progressAfterVsync = controller.progress();

        // Switch to Overview while playing: cancels vsync, schedules exactly one 50ms timer.
        controller.setCameraMode(FollowCamera.Mode.OVERVIEW, true);
        assertEquals(1, scheduler.pendingCount());
        assertEquals(null, scheduler.pendingVsync);
        assertNotNull(scheduler.pendingTimer);
        assertEquals(50L, scheduler.pendingTimerDelayMs);
        assertEquals(progressAfterVsync, controller.progress(), 0f);

        // Stale vsync callback arriving late must be completely ignored.
        int poseCountBeforeStale = sink.poses.size();
        staleVsync.onFrame(999L * NS_PER_MS);
        assertEquals(poseCountBeforeStale, sink.poses.size());
        assertEquals(progressAfterVsync, controller.progress(), 0f);

        // Switch back to Follow while playing: cancels timer, schedules vsync.
        Runnable staleTimer = scheduler.pendingTimer;
        controller.setCameraMode(FollowCamera.Mode.FOLLOW, true);
        assertEquals(1, scheduler.pendingCount());
        assertNotNull(scheduler.pendingVsync);
        assertEquals(null, scheduler.pendingTimer);

        // Stale timer callback arriving late must be completely ignored.
        poseCountBeforeStale = sink.poses.size();
        staleTimer.run();
        assertEquals(poseCountBeforeStale, sink.poses.size());

        // Pause clears callbacks immediately.
        controller.togglePlay();
        assertFalse(controller.isPlaying());
        assertEquals(0, scheduler.pendingCount());

        // Hidden / paused lifecycle stops playback and refuses to schedule new callbacks.
        controller.togglePlay();
        assertTrue(controller.isPlaying());
        assertEquals(1, scheduler.pendingCount());
        controller.setVisible(false);
        assertFalse(controller.isPlaying());
        assertEquals(0, scheduler.pendingCount());
        controller.togglePlay();
        assertFalse("Must not start playback while hidden", controller.isPlaying());
        assertEquals(0, scheduler.pendingCount());

        // Visible again + exporting: cancels and refuses to schedule.
        controller.setVisible(true);
        controller.togglePlay();
        assertTrue(controller.isPlaying());
        controller.setExporting(true);
        assertFalse(controller.isPlaying());
        assertEquals(0, scheduler.pendingCount());
        controller.togglePlay();
        assertFalse("Must not start playback while exporting", controller.isPlaying());
        assertEquals(0, scheduler.pendingCount());

        // Destroy cancels permanently.
        controller.setExporting(false);
        controller.togglePlay();
        assertTrue(controller.isPlaying());
        controller.destroy();
        assertFalse(controller.isPlaying());
        assertEquals(0, scheduler.pendingCount());
        controller.togglePlay();
        assertFalse("Must not start playback after destroy", controller.isPlaying());
        assertEquals(0, scheduler.pendingCount());
    }

    @Test
    public void scrubModeSwapPauseAndEndForceImmediateHeavyAndHudUpdates() {
        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = straightTripTimeline(1_700_000_000L, 600L);
        TimelapsePreviewController controller = newController(
                scheduler, sink, timeline, FollowCamera.Mode.FOLLOW);

        controller.togglePlay();
        sink.heavies.clear();
        sink.poses.clear();

        // Advance only 16.7ms (< 50ms heavy cap): pose updates, heavy does not.
        scheduler.fireVsyncAt(FRAME_60HZ_NS);
        assertEquals(1, sink.poses.size());
        assertEquals(0, sink.heavies.size());

        // Scrub forces immediate heavy + HUD update and pauses playback.
        controller.scrubTo(0.5f);
        assertFalse(controller.isPlaying());
        assertEquals(0, scheduler.pendingCount());
        assertEquals(0.5f, controller.progress(), 0f);
        assertEquals(1, sink.heavies.size());
        assertTrue(sink.heavies.get(0).forceHud);

        // Resume, step 16.7ms (no heavy), then pause -> forced heavy + HUD update.
        controller.togglePlay();
        sink.heavies.clear();
        scheduler.fireVsyncAt(scheduler.nowNanos + FRAME_60HZ_NS);
        assertEquals(0, sink.heavies.size());
        controller.pause();
        assertEquals(1, sink.heavies.size());
        assertTrue(sink.heavies.get(0).forceHud);

        // Resume, step 16.7ms (no heavy), then mode swap -> forced heavy + HUD update.
        controller.togglePlay();
        sink.heavies.clear();
        scheduler.fireVsyncAt(scheduler.nowNanos + FRAME_60HZ_NS);
        assertEquals(0, sink.heavies.size());
        controller.setCameraMode(FollowCamera.Mode.OVERVIEW, true);
        assertEquals(1, sink.heavies.size());
        assertTrue(sink.heavies.get(0).forceHud);

        // Advance past the end -> stops playback, cancels callbacks, forces heavy + HUD update.
        controller.setCameraMode(FollowCamera.Mode.FOLLOW, true);
        sink.heavies.clear();
        scheduler.fireVsyncAt(scheduler.nowNanos + 10_000L * NS_PER_MS);
        assertFalse(controller.isPlaying());
        assertEquals(1f, controller.progress(), 0f);
        assertEquals(0, scheduler.pendingCount());
        assertEquals(1, sink.heavies.size());
        assertTrue(sink.heavies.get(0).forceHud);
    }

    @Test
    public void headingSmoothingIsDeltaTimeEquivalentAcross20Hz60HzAnd120Hz() {
        // Uncapped turn (delta = 20 deg)
        double one50ms = TimelapsePreviewController.smoothHeadingForDelta(90d, 110d, 0.050d);
        double three60Hz = 90d;
        for (int i = 0; i < 3; i++) {
            three60Hz = TimelapsePreviewController.smoothHeadingForDelta(three60Hz, 110d, 0.050d / 3d);
        }
        double six120Hz = 90d;
        for (int i = 0; i < 6; i++) {
            six120Hz = TimelapsePreviewController.smoothHeadingForDelta(six120Hz, 110d, 0.050d / 6d);
        }
        assertEquals(95.0d, one50ms, 1e-9d);
        assertEquals(one50ms, three60Hz, 1e-6d);
        assertEquals(one50ms, six120Hz, 1e-6d);

        // Capped turn (delta = 120 deg -> capped at 14 deg per 50ms)
        double capped50 = TimelapsePreviewController.smoothHeadingForDelta(0d, 120d, 0.050d);
        double capped60 = 0d;
        for (int i = 0; i < 3; i++) {
            capped60 = TimelapsePreviewController.smoothHeadingForDelta(capped60, 120d, 0.050d / 3d);
        }
        double capped120 = 0d;
        for (int i = 0; i < 6; i++) {
            capped120 = TimelapsePreviewController.smoothHeadingForDelta(capped120, 120d, 0.050d / 6d);
        }
        assertEquals(14.0d, capped50, 1e-9d);
        assertEquals(capped50, capped60, 1e-6d);
        assertEquals(capped50, capped120, 1e-6d);

        // Wrap-around across north
        double wrapped = TimelapsePreviewController.smoothHeadingForDelta(359d, 1d, 0.050d);
        assertEquals(359.5d, wrapped, 1e-9d);

        // Zero / negative dt leaves heading unchanged
        assertEquals(123.45d,
                TimelapsePreviewController.smoothHeadingForDelta(123.45d, 200d, 0d), 1e-9d);
        assertEquals(123.45d,
                TimelapsePreviewController.smoothHeadingForDelta(123.45d, 200d, -0.1d), 1e-9d);

        // Long stall converges cleanly to target heading
        assertEquals(180d,
                TimelapsePreviewController.smoothHeadingForDelta(0d, 180d, 2.0d), 0.1d);
    }

    @Test
    public void cameraAndCarStayAlignedToSingleSampledPositionPerFrame() {
        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = turnTimeline();
        RoutedJourney journey = RoutedJourney.of(timeline, null);
        TimelapsePreviewController controller = new TimelapsePreviewController(scheduler, sink);
        controller.setVisible(true);
        controller.setCameraMode(FollowCamera.Mode.FOLLOW, false);
        controller.setPreviewDurationSeconds(10);
        controller.setTimeline(timeline, journey, false);

        controller.togglePlay();
        sink.poses.clear();
        sink.carPoints.clear();
        sink.cameraPoints.clear();

        long t0 = scheduler.nowNanos;
        for (int i = 1; i <= 30; i++) {
            scheduler.fireVsyncAt(t0 + i * FRAME_60HZ_NS);
        }

        assertEquals(30, sink.poses.size());
        assertEquals(sink.carPoints.size(), sink.cameraPoints.size());
        for (int i = 0; i < sink.poses.size(); i++) {
            PoseCall pose = sink.poses.get(i);
            float travel = FollowCamera.previewTravelProgress(pose.progress, 10);
            double[] expected = journey.positionAt(journey.timestampAtPlaybackProgress(travel));
            assertNotNull(expected);
            assertEquals(expected[0], sink.carPoints.get(i)[0], 1e-12d);
            assertEquals(expected[1], sink.carPoints.get(i)[1], 1e-12d);
            assertEquals(sink.carPoints.get(i)[0], sink.cameraPoints.get(i)[0], 0d);
            assertEquals(sink.carPoints.get(i)[1], sink.cameraPoints.get(i)[1], 0d);
            assertEquals(0d, pose.endingEased, 0d);

            // Verify FollowCamera viewport keeps car anchored at exact approved fractions.
            FollowCamera.Viewport vp = FollowCamera.resolvePreviewViewport(
                    sink.cameraPoints.get(i)[0], sink.cameraPoints.get(i)[1],
                    1080, 2400, 60, 200, 60, 700, 3.0f);
            float[] xy = FollowCamera.project(
                    sink.carPoints.get(i)[0], sink.carPoints.get(i)[1],
                    vp.bounds, 1080 - 120, 2400 - 900);
            assertEquals((1080 - 120) * FollowCamera.ANCHOR_X_FRAC, xy[0], 0.1d);
            assertEquals((2400 - 900) * FollowCamera.ANCHOR_Y_FRAC, xy[1], 0.1d);
        }
    }

    @Test
    public void crossingKnownGapSnapsHeadingImmediatelyWithoutSmoothingAcrossTrips() {
        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = twoTripGapTimeline();
        TimelapsePreviewController controller = newController(
                scheduler, sink, timeline, FollowCamera.Mode.FOLLOW);

        // Start in trip 0 (heading ~90 deg east).
        controller.scrubTo(0.25f);
        PoseCall trip0Pose = sink.poses.get(sink.poses.size() - 1);
        assertNotNull(trip0Pose.headingDeg);
        assertEquals(90d, trip0Pose.headingDeg, 1d);

        // Play and advance across the 1-hour gap into trip 1 (heading ~180 deg south).
        controller.togglePlay();
        scheduler.fireVsyncAt(scheduler.nowNanos + 5000L * NS_PER_MS); // +0.5 -> 0.75 (inside trip 1)
        PoseCall trip1Pose = sink.poses.get(sink.poses.size() - 1);
        assertNotNull(trip1Pose.headingDeg);
        assertTrue("Expected heading snap to trip 1 south (180 deg), got " + trip1Pose.headingDeg,
                Math.abs(LocationMath.shortestAngleDelta(trip1Pose.headingDeg, 180d)) < 1d);
    }

    @Test
    public void crossingKnownGapAtShortFrameDeltaStillSnapsHeading() {
        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = twoTripGapTimeline();
        TimelapsePreviewController controller = newController(
                scheduler, sink, timeline, FollowCamera.Mode.FOLLOW);

        // Just before gap boundary in the 10s Follow travel phase (travelEnd = 0.8f -> 0.499 * 0.8).
        float travelEnd = 1f - FollowCamera.previewTailFraction(10);
        controller.scrubTo(0.499f * travelEnd);
        PoseCall beforeGap = sink.poses.get(sink.poses.size() - 1);
        assertEquals(90d, beforeGap.headingDeg, 1d);

        // Play a single 16.7ms frame (duration 10s -> +0.00167 -> travel > 0.5, inside trip 1).
        controller.togglePlay();
        scheduler.fireVsyncAt(scheduler.nowNanos + FRAME_60HZ_NS);
        PoseCall afterGap = sink.poses.get(sink.poses.size() - 1);
        assertEquals("Short 16.7ms frame crossing a trip gap must snap heading, not smooth",
                180d, afterGap.headingDeg, 1d);
    }

    @Test
    public void scrubSnapsHeadingEvenWithinSameTrip() {
        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = turnTimeline();
        TimelapsePreviewController controller = newController(
                scheduler, sink, timeline, FollowCamera.Mode.FOLLOW);

        // At start (eastbound, ~90 deg).
        controller.scrubTo(0.1f);
        assertEquals(90d, sink.poses.get(sink.poses.size() - 1).headingDeg, 1d);

        // Scrub into second leg (southbound, ~180 deg) -> must snap immediately, not smooth by 25%.
        controller.scrubTo(0.8f);
        assertEquals(180d, sink.poses.get(sink.poses.size() - 1).headingDeg, 1d);
    }

    @Test
    public void overviewModeUsesTimerPathAndUpdatesHeavyEveryTick() {
        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = straightTripTimeline(1_700_000_000L, 600L);
        TimelapsePreviewController controller = newController(
                scheduler, sink, timeline, FollowCamera.Mode.OVERVIEW);

        controller.togglePlay();
        sink.poses.clear();
        sink.heavies.clear();
        sink.carPoints.clear();
        sink.cameraPoints.clear();
        assertEquals(0, scheduler.vsyncScheduledCount);
        assertEquals(1, scheduler.timerScheduledCount);

        for (int i = 0; i < 10; i++) {
            scheduler.fireTimerAfter(50L);
        }

        assertEquals(0, scheduler.vsyncScheduledCount);
        assertEquals(10, sink.poses.size());
        assertEquals(10, sink.heavies.size());
        for (PoseCall pose : sink.poses) {
            assertFalse(pose.followMode);
        }
    }

    @Test
    public void speedChangeAndReplayPreserveStateAndSingleCallback() {
        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = straightTripTimeline(1_700_000_000L, 600L);
        TimelapsePreviewController controller = newController(
                scheduler, sink, timeline, FollowCamera.Mode.FOLLOW);

        controller.setPreviewDurationSeconds(15);
        controller.togglePlay();
        scheduler.fireVsyncAt(scheduler.nowNanos + 1500L * NS_PER_MS); // 1.5 / 15 = 0.1
        assertEquals(0.1f, controller.progress(), 0.001f);

        // Change speed to 5s mid-playback without duplicating callbacks.
        controller.setPreviewDurationSeconds(5);
        assertEquals(1, scheduler.pendingCount());
        scheduler.fireVsyncAt(scheduler.nowNanos + 500L * NS_PER_MS); // +0.5 / 5 = +0.1 -> 0.2
        assertEquals(0.2f, controller.progress(), 0.001f);

        // Jump to end and replay via togglePlay.
        scheduler.fireVsyncAt(scheduler.nowNanos + 5000L * NS_PER_MS);
        assertFalse(controller.isPlaying());
        assertEquals(1f, controller.progress(), 0f);
        assertEquals(0, scheduler.pendingCount());

        sink.heavies.clear();
        controller.togglePlay();
        assertTrue(controller.isPlaying());
        assertEquals(0f, controller.progress(), 0f);
        assertEquals(1, scheduler.pendingCount());
        assertEquals(1, sink.heavies.size());
        assertTrue(sink.heavies.get(0).forceHud);
    }

    @Test
    public void followPreviewEndingTailHoldsArrivalAndCancelsCleanly() {
        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = straightTripTimeline(1_700_000_000L, 600L);
        RoutedJourney journey = RoutedJourney.of(timeline, null);
        TimelapsePreviewController controller = new TimelapsePreviewController(scheduler, sink);
        controller.setVisible(true);
        controller.setCameraMode(FollowCamera.Mode.FOLLOW, false);
        controller.setPreviewDurationSeconds(15);
        controller.setTimeline(timeline, journey, false);

        // Exact 15s preview matches export proportions: 13s drive + 1.25s zoom + 0.75s hold.
        assertEquals(0f, FollowCamera.previewTravelProgress(0f, 15), 1e-6f);
        assertEquals(1f, FollowCamera.previewTravelProgress(13f / 15f, 15), 1e-5f);
        assertEquals(0d, FollowCamera.previewEndingEasedProgress(13f / 15f, 15), 1e-6d);
        assertTrue(FollowCamera.previewEndingEasedProgress(13.6f / 15f, 15) > 0d);
        assertTrue(FollowCamera.previewEndingEasedProgress(13.6f / 15f, 15) < 1d);
        assertEquals(1d, FollowCamera.previewEndingEasedProgress(14.25f / 15f, 15), 1e-6d);
        assertEquals(1d, FollowCamera.previewEndingEasedProgress(1f, 15), 1e-6d);

        // Scrub into ending zoom phase: car and moment stay pinned at true arrival, ending zooms smoothly.
        double[] arrival = journey.positionAt(journey.endTs());
        controller.scrubTo(13.5f / 15f);
        PoseCall midZoom = sink.poses.get(sink.poses.size() - 1);
        assertEquals(arrival[0], midZoom.lat, 1e-12d);
        assertEquals(arrival[1], midZoom.lng, 1e-12d);
        assertTrue(midZoom.endingEased > 0d && midZoom.endingEased < 1d);

        // Play through zoom into hold, verifying monotonic endingEased.
        controller.togglePlay();
        double prevEnding = midZoom.endingEased;
        for (int i = 1; i <= 30; i++) {
            scheduler.fireVsyncAt(scheduler.nowNanos + FRAME_60HZ_NS);
            PoseCall pose = sink.poses.get(sink.poses.size() - 1);
            assertEquals(arrival[0], pose.lat, 1e-12d);
            assertEquals(arrival[1], pose.lng, 1e-12d);
            assertTrue("endingEased must never decrease", pose.endingEased >= prevEnding);
            prevEnding = pose.endingEased;
        }
        assertTrue("expected playback to have paused or reached hold", prevEnding > 0.5d);

        // Lifecycle hide during ending tail immediately stops playback and cancels callbacks.
        controller.setVisible(false);
        assertFalse(controller.isPlaying());
        assertEquals(0, scheduler.pendingCount());

        // Restore visible, scrub to 1.0 (settled), and replay resets endingEased back to 0.
        controller.setVisible(true);
        controller.scrubTo(1f);
        assertEquals(1d, sink.poses.get(sink.poses.size() - 1).endingEased, 0d);
        controller.togglePlay();
        assertTrue(controller.isPlaying());
        assertEquals(0f, controller.progress(), 0f);
        assertEquals(0d, sink.poses.get(sink.poses.size() - 1).endingEased, 0d);
    }

    @Test
    public void overviewPreviewNeverAppliesFollowEndingZoom() {
        FakeScheduler scheduler = new FakeScheduler();
        RecordingSink sink = new RecordingSink();
        JourneyTimeline timeline = straightTripTimeline(1_700_000_000L, 600L);
        TimelapsePreviewController controller = newController(
                scheduler, sink, timeline, FollowCamera.Mode.OVERVIEW);

        controller.scrubTo(0.95f);
        PoseCall nearEnd = sink.poses.get(sink.poses.size() - 1);
        assertFalse(nearEnd.followMode);
        assertEquals(0d, nearEnd.endingEased, 0d);

        controller.scrubTo(1f);
        PoseCall atEnd = sink.poses.get(sink.poses.size() - 1);
        assertFalse(atEnd.followMode);
        assertEquals(0d, atEnd.endingEased, 0d);
    }

    @Test
    public void previewEndingViewportFitsRouteAndNeverZoomsIn() {
        JourneyTimeline timeline = twoTripGapTimeline();
        RoutedJourney journey = RoutedJourney.of(timeline, null);
        FollowCamera.RouteBounds bounds = FollowCamera.RouteBounds.fromJourney(journey);
        assertNotNull(bounds);

        double[] arrival = journey.positionAt(journey.endTs());
        FollowCamera.Viewport startVp = FollowCamera.resolvePreviewViewport(
                arrival[0], arrival[1], 1080, 2400, 55, 160, 55, 700, 2.75f);
        FollowCamera.Viewport endVp = FollowCamera.resolvePreviewEndingViewport(
                bounds, arrival[0], arrival[1], 1080, 2400, 55, 160, 55, 700, 2.75f);
        assertNotNull(endVp);
        assertTrue("preview ending must not zoom in closer than Follow preview",
                endVp.zoom <= startVp.zoom + 1e-9d);

        // Short route stays at start preview zoom (never zooms in).
        JourneyTimeline tiny = JourneyTimeline.of(Arrays.asList(
                new JourneyTimeline.Point(1000L, -6.2000d, 106.8000d),
                new JourneyTimeline.Point(1100L, -6.2005d, 106.8005d)),
                JourneyTimeline.DEFAULT_GAP_SECONDS);
        FollowCamera.RouteBounds tinyBounds = FollowCamera.RouteBounds.fromJourney(
                RoutedJourney.of(tiny, null));
        FollowCamera.Viewport tinyEnd = FollowCamera.resolvePreviewEndingViewport(
                tinyBounds, -6.2005d, 106.8005d, 1080, 2400, 55, 160, 55, 700, 2.75f);
        assertNotNull(tinyEnd);
        assertEquals(startVp.zoom, tinyEnd.zoom, 1e-9d);
    }

    @Test
    public void trailAndStopEqualityHelpersDetectUnchangedContent() {
        MapSurface.Point p1 = new MapSurface.Point(-6.2, 106.8);
        MapSurface.Point p2 = new MapSurface.Point(-6.21, 106.81);
        MapSurface.Point p1Copy = new MapSurface.Point(-6.2, 106.8);
        MapSurface.Point p3 = new MapSurface.Point(-6.22, 106.82);

        assertTrue(MapLibreMapSurface.samePoints(
                Collections.singletonList(p1), Collections.singletonList(p1Copy)));
        assertFalse(MapLibreMapSurface.samePoints(
                Collections.singletonList(p1), Collections.singletonList(p3)));
        assertFalse(MapLibreMapSurface.samePoints(null, Collections.emptyList()));

        List<MapSurface.TrailSegment> a = Collections.singletonList(
                new MapSurface.TrailSegment(Arrays.asList(p1, p2), 0.75f));
        List<MapSurface.TrailSegment> b = Collections.singletonList(
                new MapSurface.TrailSegment(Arrays.asList(p1Copy, new MapSurface.Point(-6.21, 106.81)), 0.75f));
        List<MapSurface.TrailSegment> c = Collections.singletonList(
                new MapSurface.TrailSegment(Arrays.asList(p1, p2), 0.50f));

        assertTrue(MapLibreMapSurface.sameTrailSegments(a, b));
        assertFalse(MapLibreMapSurface.sameTrailSegments(a, c));
        assertFalse(MapLibreMapSurface.sameTrailSegments(null, a));
        assertTrue(MapLibreMapSurface.sameTrailSegments(
                Collections.emptyList(), Collections.emptyList()));
    }
}
