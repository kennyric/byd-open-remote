package com.bydwatch.companion.ui;

import androidx.annotation.Nullable;

import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.RoutedJourney;

/**
 * Coordinates timelapse preview playback independently of Android UI widgets so Follow mode can
 * run at display vsync while Overview stays on the legacy 50 ms timer path.
 *
 * <p>Guarantees:
 * <ul>
 *   <li>At most one pending scheduler callback (vsync or timer) at any time.</li>
 *   <li>Monotonic elapsed-time progress clamped against backward clock jitter.</li>
 *   <li>Single {@code positionAt(momentSec)} sample per frame shared by marker and camera.</li>
 *   <li>Delta-time-equivalent heading smoothing matching the legacy 50 ms reference step, with
 *       immediate snaps on first render, scrub, pause, and trip-gap crossings.</li>
 *   <li>Lightweight pose/camera updates separated from heavier trail/stops/HUD work, which is
 *       capped at {@link #HEAVY_UPDATE_INTERVAL_NANOS} during Follow playback and forced
 *       immediately on scrub, mode swap, pause, end, and reset.</li>
 * </ul>
 */
final class TimelapsePreviewController {

    static final long OVERVIEW_TICK_MS = 50L;
    static final long HEAVY_UPDATE_INTERVAL_NANOS = 50_000_000L;
    static final long NANOS_PER_SECOND = 1_000_000_000L;

    /** Legacy 20 Hz reference parameters preserved via delta-time equivalence. */
    static final double HEADING_REF_DT_SECONDS = 0.050d;
    static final double HEADING_REF_ALPHA = 0.25d;
    static final double HEADING_REF_MAX_STEP_DEG = 14d;

    interface Scheduler {
        interface FrameCallback {
            void onFrame(long frameTimeNanos);
        }

        /** Monotonic clock in nanoseconds matching Choreographer's frameTimeNanos timebase. */
        long nowNanos();

        void scheduleVsync(FrameCallback callback);

        void cancelVsync();

        void scheduleTimer(long delayMs, Runnable callback);

        void cancelTimer();
    }

    interface Sink {
        /**
         * Reports synchronous controller and sink update work for one preview render. This does
         * not measure asynchronous MapLibre/GPU presentation.
         */
        default void onPreviewRender(long durationMs) {
        }

        /**
         * Receives the single sampled vehicle coordinate and heading for the current frame.
         * Implementations must apply the exact same {@code (lat, lng)} to both marker and camera.
         */
        void renderPose(double lat, double lng, @Nullable Double headingDeg,
                        boolean followMode, float progress);

        /**
         * Extended pose callback carrying the eased Follow ending zoom progress in {@code [0, 1]}
         * (always 0 in Overview and while driving in Follow).
         */
        default void renderPose(double lat, double lng, @Nullable Double headingDeg,
                                boolean followMode, float progress, double endingEased) {
            renderPose(lat, lng, headingDeg, followMode, progress);
        }

        /**
         * Extended pose callback carrying the eased Follow ending zoom progress in {@code [0, 1]}
         * (always 0 in Overview and while driving in Follow), the active playback timestamp in
         * seconds, and normalized travel progress so live overlays share the exact same sample.
         */
        default void renderPose(double lat, double lng, @Nullable Double headingDeg,
                                boolean followMode, float progress, double endingEased,
                                double momentSec, float travelProgress) {
            renderPose(lat, lng, headingDeg, followMode, progress, endingEased);
        }

        /** Called when the active sample has no usable coordinate so overlays can clear cleanly. */
        default void onMissingPose() {
        }
        /** Updates trail/stops geometry and HUD text/seek bar. */
        void renderHeavy(float progress, double momentSec, boolean playing, boolean forceHud);

        void onPlaybackStateChanged(boolean playing);
    }

    private enum PendingKind {
        NONE, VSYNC, TIMER
    }

    private final Scheduler scheduler;
    private final Sink sink;

    @Nullable
    private JourneyTimeline timeline;
    @Nullable
    private RoutedJourney activeJourney;

    private FollowCamera.Mode cameraMode = FollowCamera.Mode.OVERVIEW;
    private int previewDurationSeconds = TimelapseActivity.DEFAULT_PREVIEW_DURATION_SEC;

    private float progress;
    private boolean playing;
    private boolean visible;
    private boolean exporting;
    private boolean destroyed;

    private long lastFrameNanos;
    private long lastHeavyNanos;
    private boolean hasLastHeavyNanos;
    private boolean endingTailCommitted;

    private double liveBearing;
    private int liveBearingTrip = Integer.MIN_VALUE;
    private boolean hasLiveBearing;
    private boolean scrubPending;

    private PendingKind pendingKind = PendingKind.NONE;
    private int scheduleGeneration;

    TimelapsePreviewController(Scheduler scheduler, Sink sink) {
        this.scheduler = scheduler;
        this.sink = sink;
    }

    static double smoothHeadingForDelta(double currentDeg, double targetDeg, double dtSeconds) {
        if (!Double.isFinite(dtSeconds) || dtSeconds <= 0d) {
            return LocationMath.smoothHeading(currentDeg, targetDeg, 0d, 0d);
        }
        double ratio = dtSeconds / HEADING_REF_DT_SECONDS;
        double alpha = 1d - Math.pow(1d - HEADING_REF_ALPHA, ratio);
        double maxStepDeg = HEADING_REF_MAX_STEP_DEG * ratio;
        return LocationMath.smoothHeading(currentDeg, targetDeg, alpha, maxStepDeg);
    }

    float progress() {
        return progress;
    }

    boolean isPlaying() {
        return playing;
    }

    FollowCamera.Mode cameraMode() {
        return cameraMode;
    }

    void setVisible(boolean visible) {
        if (destroyed) {
            this.visible = false;
            return;
        }
        if (this.visible == visible) return;
        this.visible = visible;
        if (!visible) {
            stopInternal(true);
        }
    }

    void setExporting(boolean exporting) {
        if (this.exporting == exporting) return;
        this.exporting = exporting;
        if (exporting) {
            stopInternal(true);
        }
    }

    void destroy() {
        destroyed = true;
        visible = false;
        stopInternal(false);
    }

    void setPreviewDurationSeconds(int seconds) {
        previewDurationSeconds = Math.max(1, seconds);
    }

    void setTimeline(@Nullable JourneyTimeline built, @Nullable RoutedJourney active,
                     boolean renderNow) {
        timeline = built;
        activeJourney = active;
        if (built == null || built.size() < 2 || built.activeDurationSeconds() <= 0L) {
            stopInternal(true);
            return;
        }
        if (renderNow) {
            renderInternal(0d, true, true, scheduler.nowNanos());
        }
    }

    void updateJourney(@Nullable RoutedJourney active, boolean renderNow) {
        activeJourney = active;
        if (renderNow && timeline != null) {
            renderInternal(0d, true, true, scheduler.nowNanos());
        }
    }

    void resetForReload() {
        stopInternal(true);
        progress = 0f;
        timeline = null;
        activeJourney = null;
        hasLiveBearing = false;
        liveBearingTrip = Integer.MIN_VALUE;
        scrubPending = false;
        hasLastHeavyNanos = false;
        endingTailCommitted = false;
    }

    void resetForNewTimeline() {
        stopInternal(false);
        progress = 0f;
        hasLiveBearing = false;
        liveBearingTrip = Integer.MIN_VALUE;
        scrubPending = false;
        hasLastHeavyNanos = false;
        endingTailCommitted = false;
    }

    void setCameraMode(@Nullable FollowCamera.Mode mode, boolean renderNow) {
        FollowCamera.Mode chosen = mode != null ? mode : FollowCamera.Mode.OVERVIEW;
        if (chosen == cameraMode) return;
        cameraMode = chosen;
        endingTailCommitted = false;
        if (playing) {
            scheduleNext();
        }
        if (renderNow && timeline != null) {
            renderInternal(0d, true, true, scheduler.nowNanos());
        }
    }

    void togglePlay() {
        if (timeline == null || destroyed || !visible || exporting) return;
        if (playing) {
            pause();
            return;
        }
        if (progress >= 1f) {
            progress = 0f;
            scrubPending = true;
            endingTailCommitted = false;
        }
        playing = true;
        lastFrameNanos = scheduler.nowNanos();
        sink.onPlaybackStateChanged(true);
        renderInternal(0d, true, true, lastFrameNanos);
        if (playing) {
            scheduleNext();
        }
    }

    void pause() {
        if (!playing) return;
        playing = false;
        cancelPending();
        sink.onPlaybackStateChanged(false);
        if (timeline != null) {
            renderInternal(0d, true, true, scheduler.nowNanos());
        }
    }

    void scrubTo(float newProgress) {
        if (timeline == null) return;
        boolean wasPlaying = playing;
        playing = false;
        cancelPending();
        if (wasPlaying) {
            sink.onPlaybackStateChanged(false);
        }
        progress = Math.max(0f, Math.min(1f, newProgress));
        scrubPending = true;
        endingTailCommitted = false;
        renderInternal(0d, true, true, scheduler.nowNanos());
    }

    void renderNow(boolean forceHeavy, boolean forceHud) {
        if (timeline == null) return;
        renderInternal(0d, forceHeavy, forceHud, scheduler.nowNanos());
    }

    private void stopInternal(boolean notify) {
        boolean wasPlaying = playing;
        playing = false;
        cancelPending();
        if (notify && wasPlaying) {
            sink.onPlaybackStateChanged(false);
        }
    }

    private void cancelPending() {
        scheduleGeneration++;
        pendingKind = PendingKind.NONE;
        scheduler.cancelVsync();
        scheduler.cancelTimer();
    }

    private void scheduleNext() {
        cancelPending();
        if (!playing || !visible || exporting || destroyed || timeline == null) {
            return;
        }
        final int token = scheduleGeneration;
        final FollowCamera.Mode mode = cameraMode;
        if (mode == FollowCamera.Mode.FOLLOW) {
            pendingKind = PendingKind.VSYNC;
            scheduler.scheduleVsync(frameTimeNanos -> onScheduledFrame(token, mode, frameTimeNanos));
        } else {
            pendingKind = PendingKind.TIMER;
            scheduler.scheduleTimer(OVERVIEW_TICK_MS,
                    () -> onScheduledFrame(token, mode, scheduler.nowNanos()));
        }
    }

    private void onScheduledFrame(int token, FollowCamera.Mode scheduledMode, long frameTimeNanos) {
        if (token != scheduleGeneration || scheduledMode != cameraMode) {
            return;
        }
        pendingKind = PendingKind.NONE;
        if (!playing || !visible || exporting || destroyed || timeline == null) {
            cancelPending();
            return;
        }

        long safeFrameNanos = Math.max(lastFrameNanos, frameTimeNanos);
        long deltaNanos = safeFrameNanos - lastFrameNanos;
        lastFrameNanos = safeFrameNanos;
        double dtSeconds = deltaNanos / (double) NANOS_PER_SECOND;

        progress += (float) (dtSeconds / Math.max(1d, (double) previewDurationSeconds));
        boolean reachedEnd = false;
        if (progress >= 1f) {
            progress = 1f;
            playing = false;
            reachedEnd = true;
            sink.onPlaybackStateChanged(false);
        }

        boolean isOverview = cameraMode == FollowCamera.Mode.OVERVIEW;
        boolean enteringEndingTail = !isOverview && !endingTailCommitted
                && FollowCamera.previewTravelProgress(progress, previewDurationSeconds) >= 1f;
        boolean updateHeavy = reachedEnd
                || isOverview
                || enteringEndingTail
                || !hasLastHeavyNanos
                || (safeFrameNanos - lastHeavyNanos) >= HEAVY_UPDATE_INTERVAL_NANOS;

        renderInternal(dtSeconds, updateHeavy, reachedEnd, safeFrameNanos);
        if (playing) {
            scheduleNext();
        }
    }

    private void renderInternal(double dtSeconds, boolean updateHeavy, boolean forceHud,
                                long frameNanos) {
        if (timeline == null) return;
        long renderStartedNanos = BuildConfig.DEBUG ? System.nanoTime() : 0L;
        boolean followMode = cameraMode == FollowCamera.Mode.FOLLOW;
        float travelProgress = followMode
                ? FollowCamera.previewTravelProgress(progress, previewDurationSeconds)
                : progress;
        double endingEased = followMode
                ? FollowCamera.previewEndingEasedProgress(progress, previewDurationSeconds)
                : 0d;

        RoutedJourney active = activeJourney;
        double momentSec = active != null
                ? active.timestampAtPlaybackProgress(travelProgress)
                : timeline.timestampAtPlaybackProgress(travelProgress);

        double[] at = active != null
                ? active.positionAt(momentSec)
                : timeline.positionAt(momentSec);
        if (at != null) {
            Double heading = null;
            if (active != null) {
                double targetBearing = active.bearingAt(momentSec, liveBearing);
                int trip = active.tripIndexAt(momentSec);
                boolean snap = !hasLiveBearing || scrubPending || !playing
                        || trip != liveBearingTrip;
                if (snap) {
                    liveBearing = LocationMath.normalizeHeading(targetBearing);
                    liveBearingTrip = trip;
                    hasLiveBearing = true;
                    scrubPending = false;
                } else {
                    liveBearing = smoothHeadingForDelta(liveBearing, targetBearing, dtSeconds);
                }
                heading = liveBearing;
            }
            sink.renderPose(at[0], at[1], heading, followMode, progress, endingEased,
                    momentSec, travelProgress);
        } else {
            sink.onMissingPose();
        }

        if (updateHeavy) {
            lastHeavyNanos = frameNanos;
            hasLastHeavyNanos = true;
            if (followMode) {
                endingTailCommitted = travelProgress >= 1f;
            }
            sink.renderHeavy(progress, momentSec, playing, forceHud);
        }
        if (BuildConfig.DEBUG) {
            sink.onPreviewRender((System.nanoTime() - renderStartedNanos) / 1_000_000L);
        }
    }
}
