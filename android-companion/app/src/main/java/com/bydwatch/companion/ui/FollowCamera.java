package com.bydwatch.companion.ui;

import android.graphics.Bitmap;
import android.graphics.RectF;

import androidx.annotation.Nullable;

import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.RoutedJourney;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Deterministic north-up "Follow car" Web-Mercator viewport resolver, bounded atlas/patch planner,
 * snapshot validator, and bitmap ownership tracker shared by both live preview and MP4 export.
 */
public final class FollowCamera {

    public enum Mode {
        OVERVIEW(ConfigStore.CAMERA_MODE_OVERVIEW),
        FOLLOW(ConfigStore.CAMERA_MODE_FOLLOW);

        public final String key;

        Mode(String key) {
            this.key = key;
        }
    }

    public enum FailureReason {
        EMPTY_JOURNEY,
        UNSUPPORTED_LATITUDE,
        UNSUPPORTED_ANTIMERIDIAN,
        EXTENT_TOO_LARGE,
        MEMORY_LIMIT,
        INVALID_SNAPSHOT,
        COVERAGE_MISMATCH,
        SNAPSHOT_FAILED,
        TIMEOUT,
        CANCELLED
    }

    /** Approved horizontal framing at the equator for the 720px-wide export output. */
    static final double HORIZONTAL_SPAN_METERS = 3300d;
    static final double EARTH_CIRCUMFERENCE_M = 40_075_016.68557849d;
    /** MapLibre GL/Native Web-Mercator world tile size at zoom 0 (logical pixels). */
    static final double TILE_SIZE_PX = 512d;

    /** Approved car anchor inside the viewport: centered horizontally, 43% down output. */
    static final double ANCHOR_X_FRAC = 0.5d;
    static final double ANCHOR_Y_FRAC = 0.43d;

    private static final double CALMER_SAFE_LEFT_FRAC = 0.14d;
    private static final double CALMER_SAFE_RIGHT_FRAC = 0.86d;
    private static final double CALMER_SAFE_TOP_FRAC = 0.18d;
    private static final double CALMER_SAFE_BOTTOM_FRAC = 0.66d;

    static final double MIN_LATITUDE = -85.0d;
    static final double MAX_LATITUDE = 85.0d;

    /**
     * Fixed zoom matching a 3.3 km equatorial horizontal span across {@link TimelapseExporter#WIDTH}
     * (720 px) at zoom 14.06 in MapLibre's 512 px tile convention.
     */
    static final double FOLLOW_ZOOM = Math.log(
            EARTH_CIRCUMFERENCE_M * TimelapseExporter.WIDTH
                    / (TILE_SIZE_PX * HORIZONTAL_SPAN_METERS)) / Math.log(2d);
    static final double WORLD_SIZE_PX = TILE_SIZE_PX * Math.pow(2d, FOLLOW_ZOOM);

    // Keep motion sensitivity independent of the closer 3.3–4.95 km framing.
    private static final double MOTION_REFERENCE_METERS = HORIZONTAL_SPAN_METERS * 2d;
    static final double CALMER_HORIZONTAL_SPAN_METERS = HORIZONTAL_SPAN_METERS;
    static final double CALMER_FOLLOW_ZOOM = FOLLOW_ZOOM;
    static final double CALMER_WORLD_SIZE_PX = TILE_SIZE_PX * Math.pow(2d, CALMER_FOLLOW_ZOOM);

    static double followZoom(boolean calmerFollow) {
        return calmerFollow ? CALMER_FOLLOW_ZOOM : FOLLOW_ZOOM;
    }

    static double followWorldSizePx(boolean calmerFollow) {
        return calmerFollow ? CALMER_WORLD_SIZE_PX : WORLD_SIZE_PX;
    }

    /** Safety padding around each patch so tiny snapshot rounding never exposes an uncovered edge. */
    static final int PATCH_OVERSCAN_PX = 32;
    /** Default snapshot pixel ratio requested for Follow exports. */
    static final float SNAPSHOT_PIXEL_RATIO = 1.0f;
    /** Single-atlas cap: up to 3072x3072 ARGB_8888 (36 MiB) for compact repeated-loop city routes. */
    static final int MAX_ATLAS_DIM_PX = 3072;
    static final long MAX_ATLAS_BYTES = 36L * 1024L * 1024L;
    /** Conservative legacy GPU texture dimension threshold before preferring multi-patch fallback. */
    static final int SAFE_LEGACY_ATLAS_DIM_PX = 2048;
    /** Maximum physical snapshot dimension allowed by both planner and MapLibre snapshotter. */
    static final int MAX_SNAPSHOT_DIM_PX = MAX_ATLAS_DIM_PX;

    /** Multi-patch caps: bounded overlapping same-scale patches (each <= 2048 px per axis). */
    static final int MAX_PATCH_WIDTH_PX = 1536;
    static final int MAX_PATCH_HEIGHT_PX = 1920;
    static final int MAX_PATCH_COUNT = 8;
    static final long MAX_TOTAL_BITMAP_BYTES = 48L * 1024L * 1024L;
    static final long BYTES_PER_PIXEL = 4L;

    /** Elevated but finite override budget used for bounded automatic retry. */
    static final int OVERRIDE_MAX_PATCH_COUNT = 32;
    static final long OVERRIDE_MAX_TOTAL_BITMAP_BYTES = 256L * 1024L * 1024L;
    static final long OVERRIDE_MAX_CAPTURE_TIMEOUT_MS = 120_000L;

    /** Planner configuration capturing dimension, byte, patch-count, pixel-ratio, and pacing budgets. */
    static final class PlannerConfig {
        final int maxAtlasDimPx;
        final long maxAtlasBytes;
        final int maxPatchWidthPx;
        final int maxPatchHeightPx;
        final int maxPatchCount;
        final long maxTotalBytes;
        final float pixelRatio;
        final boolean allowSingleAtlas;
        final boolean calmerFollow;

        PlannerConfig(int maxAtlasDimPx, long maxAtlasBytes,
                      int maxPatchWidthPx, int maxPatchHeightPx,
                      int maxPatchCount, long maxTotalBytes,
                      float pixelRatio, boolean allowSingleAtlas) {
            this(maxAtlasDimPx, maxAtlasBytes,
                    maxPatchWidthPx, maxPatchHeightPx,
                    maxPatchCount, maxTotalBytes,
                    pixelRatio, allowSingleAtlas, false);
        }

        PlannerConfig(int maxAtlasDimPx, long maxAtlasBytes,
                      int maxPatchWidthPx, int maxPatchHeightPx,
                      int maxPatchCount, long maxTotalBytes,
                      float pixelRatio, boolean allowSingleAtlas,
                      boolean calmerFollow) {
            this.maxAtlasDimPx = maxAtlasDimPx;
            this.maxAtlasBytes = maxAtlasBytes;
            this.maxPatchWidthPx = maxPatchWidthPx;
            this.maxPatchHeightPx = maxPatchHeightPx;
            this.maxPatchCount = maxPatchCount;
            this.maxTotalBytes = maxTotalBytes;
            this.pixelRatio = pixelRatio > 0f && Float.isFinite(pixelRatio) ? pixelRatio : 1.0f;
            this.allowSingleAtlas = allowSingleAtlas;
            this.calmerFollow = calmerFollow;
        }

        PlannerConfig withoutSingleAtlas() {
            if (!allowSingleAtlas) return this;
            return new PlannerConfig(
                    maxAtlasDimPx, maxAtlasBytes,
                    maxPatchWidthPx, maxPatchHeightPx,
                    maxPatchCount, maxTotalBytes,
                    pixelRatio, false, calmerFollow);
        }

        PlannerConfig withCalmerFollow(boolean calmerFollow) {
            if (this.calmerFollow == calmerFollow) return this;
            return new PlannerConfig(
                    maxAtlasDimPx, maxAtlasBytes,
                    maxPatchWidthPx, maxPatchHeightPx,
                    maxPatchCount, maxTotalBytes,
                    pixelRatio, allowSingleAtlas, calmerFollow);
        }
    }

    static final PlannerConfig DEFAULT_CONFIG = new PlannerConfig(
            MAX_ATLAS_DIM_PX, MAX_ATLAS_BYTES,
            MAX_PATCH_WIDTH_PX, MAX_PATCH_HEIGHT_PX,
            MAX_PATCH_COUNT, MAX_TOTAL_BITMAP_BYTES,
            SNAPSHOT_PIXEL_RATIO, true);

    static final PlannerConfig MULTI_PATCH_FALLBACK_CONFIG = new PlannerConfig(
            MAX_ATLAS_DIM_PX, MAX_ATLAS_BYTES,
            MAX_PATCH_WIDTH_PX, MAX_PATCH_HEIGHT_PX,
            MAX_PATCH_COUNT, MAX_TOTAL_BITMAP_BYTES,
            SNAPSHOT_PIXEL_RATIO, false);

    static final PlannerConfig OVERRIDE_CONFIG = new PlannerConfig(
            MAX_ATLAS_DIM_PX, MAX_ATLAS_BYTES,
            MAX_SNAPSHOT_DIM_PX, MAX_SNAPSHOT_DIM_PX,
            OVERRIDE_MAX_PATCH_COUNT, OVERRIDE_MAX_TOTAL_BITMAP_BYTES,
            SNAPSHOT_PIXEL_RATIO, true);

    /** Acceptable measured scale ratio vs target native resolution (prevents zoomed-out fallbacks). */
    static final double MIN_SCALE_RATIO = 0.85d;
    static final double MAX_SCALE_RATIO = 1.18d;
    /** Maximum relative difference between horizontal and vertical pixel scale (prevents stretch). */
    static final double MAX_ASPECT_ERROR = 0.03d;

    /** Per-patch and overall network snapshot timeouts. */
    static final long PATCH_TIMEOUT_MS = 10_000L;
    static final long MAX_CAPTURE_TIMEOUT_MS = 35_000L;

    static long captureTimeoutMs(@Nullable PlannerConfig config) {
        if (config == null || config.maxPatchCount <= MAX_PATCH_COUNT) {
            return MAX_CAPTURE_TIMEOUT_MS;
        }
        return OVERRIDE_MAX_CAPTURE_TIMEOUT_MS;
    }

    static boolean isBudgetFailure(@Nullable FailureReason reason) {
        return reason == FailureReason.EXTENT_TOO_LARGE
                || reason == FailureReason.MEMORY_LIMIT;
    }

    static boolean canOfferBudgetOverride(@Nullable FailureReason reason,
                                          boolean alreadyUsingOverride) {
        return !alreadyUsingOverride && isBudgetFailure(reason);
    }

    /** Approved pullback timing inside the existing 2.0s hold tail (~1.25s zoom + ~0.75s hold). */
    static final float ENDING_ZOOM_SECONDS = 1.25f;
    static final float ENDING_HOLD_SECONDS = TimelapseExporter.HOLD_SECONDS - ENDING_ZOOM_SECONDS;
    /** Caps the preview ending tail fraction so short (5s) previews still spend >=60% driving. */
    static final float MAX_PREVIEW_TAIL_FRACTION = 0.40f;
    /** Ending raw progress at which the aligned near-destination Follow detail fade finishes. */
    static final double DETAIL_BLEND_END_RAW = 0.55d;
    /** Overscan fade band so the Follow detail patch fades to zero before leaving its bounds. */
    static final float DETAIL_BLEND_EDGE_MARGIN_PX = 32f;

    private FollowCamera() {
    }

    /** Smooth, strictly monotonic C1 ease-in-out curve on {@code [0, 1]}. */
    static double easeInOutCubic(double raw) {
        double t = Math.max(0d, Math.min(1d, raw));
        return t < 0.5d
                ? 4d * t * t * t
                : 1d - Math.pow(-2d * t + 2d, 3d) * 0.5d;
    }

    /** Deterministic zoom-out frame count inside the existing {@code holdFrames} tail. */
    static int endingZoomFrames(int holdFrames) {
        if (holdFrames <= 0) return 0;
        return Math.min(holdFrames, Math.max(1, Math.round(
                holdFrames * (ENDING_ZOOM_SECONDS / TimelapseExporter.HOLD_SECONDS))));
    }

    /**
     * Raw ending pullback progress in {@code [0, 1]} for export frame {@code frame}. Returns 0
     * through the final arrival frame, strictly increases over the zoom frames, and holds at 1
     * for the settled ending frames.
     */
    static double endingRawProgress(int frame, int totalFrames, int fps) {
        int holdFrames = TimelapseExporter.holdFrames(totalFrames, fps);
        int animationFrames = TimelapseExporter.animationFrames(totalFrames, fps);
        if (holdFrames <= 0 || frame < animationFrames) return 0d;
        int zoomFrames = endingZoomFrames(holdFrames);
        if (zoomFrames <= 0) return 1d;
        int tailIndex = frame - animationFrames;
        if (tailIndex >= zoomFrames - 1) return 1d;
        return Math.max(0d, Math.min(1d, (tailIndex + 1) / (double) zoomFrames));
    }

    static double endingEasedProgress(int frame, int totalFrames, int fps) {
        return easeInOutCubic(endingRawProgress(frame, totalFrames, fps));
    }

    /** Tail fraction reserved at the end of a Follow preview playback duration. */
    static float previewTailFraction(int durationSeconds) {
        if (durationSeconds <= 0) return 0f;
        return Math.min(MAX_PREVIEW_TAIL_FRACTION,
                TimelapseExporter.HOLD_SECONDS / (float) durationSeconds);
    }

    /** Maps Follow preview normalized playback progress {@code [0, 1]} to travel progress. */
    static float previewTravelProgress(float playbackProgress, int durationSeconds) {
        float p = Math.max(0f, Math.min(1f, playbackProgress));
        float tailFrac = previewTailFraction(durationSeconds);
        float travelEnd = 1f - tailFrac;
        if (travelEnd <= 0f || p >= travelEnd) return 1f;
        return Math.max(0f, Math.min(1f, p / travelEnd));
    }

    /** Maps Follow preview normalized playback progress {@code [0, 1]} to raw ending progress. */
    static double previewEndingRawProgress(float playbackProgress, int durationSeconds) {
        float p = Math.max(0f, Math.min(1f, playbackProgress));
        float tailFrac = previewTailFraction(durationSeconds);
        float travelEnd = 1f - tailFrac;
        if (tailFrac <= 0f || p <= travelEnd) return 0d;
        float zoomFrac = tailFrac * (ENDING_ZOOM_SECONDS / TimelapseExporter.HOLD_SECONDS);
        if (zoomFrac <= 0f) return 1d;
        return Math.max(0d, Math.min(1d, (p - travelEnd) / zoomFrac));
    }

    static double previewEndingEasedProgress(float playbackProgress, int durationSeconds) {
        return easeInOutCubic(previewEndingRawProgress(playbackProgress, durationSeconds));
    }

    public static Mode normalizeMode(@Nullable String raw) {
        String key = ConfigStore.normalizeTimelapseCameraMode(raw);
        return ConfigStore.CAMERA_MODE_FOLLOW.equals(key) ? Mode.FOLLOW : Mode.OVERVIEW;
    }

    static double mercY(double lat) {
        double clamped = Math.max(-85.05112878d, Math.min(85.05112878d, lat));
        return Math.log(Math.tan(Math.PI / 4d + Math.toRadians(clamped) / 2d));
    }

    static double invMercY(double merc) {
        return Math.toDegrees(2d * Math.atan(Math.exp(merc)) - Math.PI / 2d);
    }

    /** Returns {@code lng} shifted by multiples of 360° to sit nearest to {@code refLng}. */
    static double unwrapLng(double lng, double refLng) {
        double delta = lng - refLng;
        while (delta > 180d) delta -= 360d;
        while (delta < -180d) delta += 360d;
        return refLng + delta;
    }

    /** Wraps any longitude into {@code [-180, 180]}. */
    static double normalizeLng(double lng) {
        double out = lng;
        while (out > 180d) out -= 360d;
        while (out < -180d) out += 360d;
        return out;
    }

    static double worldX(double lng, double worldSizePx) {
        return (lng + 180d) / 360d * worldSizePx;
    }

    static double worldY(double lat, double worldSizePx) {
        return (1d - mercY(lat) / Math.PI) * 0.5d * worldSizePx;
    }

    static double lngFromWorldX(double wx, double worldSizePx) {
        return wx / worldSizePx * 360d - 180d;
    }

    static double latFromWorldY(double wy, double worldSizePx) {
        double merc = (1d - 2d * wy / worldSizePx) * Math.PI;
        return invMercY(merc);
    }

    /**
     * Unwrap-aware Web-Mercator projection into {@code width x height} pixels for a bitmap
     * covering {@code bounds = {south, west, north, east}} (which may cross ±180° unwrapped).
     */
    static float[] project(double lat, double lng, double[] bounds, int width, int height) {
        double south = bounds[0];
        double west = bounds[1];
        double north = bounds[2];
        double east = bounds[3];
        double midLng = (west + east) * 0.5d;
        double uLng = unwrapLng(lng, midLng);
        double mercNorth = mercY(north);
        double mercSouth = mercY(south);
        double x = (uLng - west) / Math.max(1e-12d, east - west) * width;
        double y = (mercNorth - mercY(lat)) / Math.max(1e-12d, mercNorth - mercSouth) * height;
        return new float[]{(float) x, (float) y};
    }

    /** Resolved camera viewport for either export (720x1280) or live preview. */
    static final class Viewport {
        final double carLat;
        final double carLng;
        float markerOpacity = 1f;
        final double targetLat;
        final double targetLng;
        final double zoom;
        final double anchorX;
        final double anchorY;
        final int widthPx;
        final int heightPx;
        final double worldSizePx;
        /** Unwrapped bounds {@code {south, west, north, east}}. */
        final double[] bounds;
        final double worldLeft;
        final double worldTop;
        final double worldRight;
        final double worldBottom;

        Viewport(double carLat, double carLng, double targetLat, double targetLng,
                 double zoom, double anchorX, double anchorY, int widthPx, int heightPx,
                 double worldSizePx, double worldLeft, double worldTop,
                 double worldRight, double worldBottom, double[] bounds) {
            this.carLat = carLat;
            this.carLng = carLng;
            this.targetLat = targetLat;
            this.targetLng = targetLng;
            this.zoom = zoom;
            this.anchorX = anchorX;
            this.anchorY = anchorY;
            this.widthPx = widthPx;
            this.heightPx = heightPx;
            this.worldSizePx = worldSizePx;
            this.worldLeft = worldLeft;
            this.worldTop = worldTop;
            this.worldRight = worldRight;
            this.worldBottom = worldBottom;
            this.bounds = bounds;
        }
    }

    // Ease only the missing displacement. Keep the real travel on either side and
    // never feed the interpolated camera target into the trail or distance counters.
    static final class GapPan {
        final double lat, lng;
        final float opacity;

        GapPan(double lat, double lng, float opacity) {
            this.lat = lat;
            this.lng = lng;
            this.opacity = opacity;
        }
    }

    @Nullable
    static GapPan gapPan(RoutedJourney journey, double progress, double travelSeconds,
                         double lat, double lng) {
        List<RoutedJourney.TripCut> cuts = journey.tripCuts();
        if (cuts.isEmpty() || travelSeconds <= 0d) return null;
        int lo = 0, hi = cuts.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (cuts.get(mid).progress < progress) lo = mid + 1;
            else hi = mid;
        }
        int index = lo;
        if (lo > 0 && (lo == cuts.size() || progress - cuts.get(lo - 1).progress
                < cuts.get(lo).progress - progress)) index--;
        RoutedJourney.TripCut cut = cuts.get(index);
        double delta = progress - cut.progress;
        if (Math.abs(delta) * travelSeconds >= .4d) return null;
        // Reserve at most half of either neighboring drive so adjacent pans cannot overlap.
        double start = index == 0 ? 0d : cuts.get(index - 1).progress;
        double end = index + 1 == cuts.size() ? 1d : cuts.get(index + 1).progress;
        double radius = Math.min(Math.min(cut.progress - start, end - cut.progress) * .5d,
                Math.min(.4d, .12d + cut.meters / 15000d) / travelSeconds);
        if (Math.abs(delta) >= radius) return null;
        double fraction = .5d + .5d * delta / radius;
        double eased = fraction * fraction * (3d - 2d * fraction);
        // timestampAtPlaybackProgress assigns the exact cut to the departing trip.
        double offset = delta > 0d ? eased - 1d : eased;
        double dy = mercY(cut.arrival.lat) - mercY(cut.departure.lat);
        double dx = unwrapLng(cut.arrival.lng, cut.departure.lng) - cut.departure.lng;
        float opacity = (float) Math.max(0d, 1d - 4d * Math.min(eased, 1d - eased));
        return new GapPan(invMercY(mercY(lat) + offset * dy), normalizeLng(lng + offset * dx), opacity);
    }

    static Viewport resolveExportViewport(double carLat, double carLng) {
        return resolveExportViewport(carLat, carLng, normalizeLng(carLng), false);
    }

    static Viewport resolveExportViewport(double carLat, double carLng, boolean calmerFollow) {
        return resolveExportViewport(carLat, carLng, normalizeLng(carLng), calmerFollow);
    }

    static Viewport resolveExportViewport(double carLat, double carLng, double refLng) {
        return resolveExportViewport(carLat, carLng, refLng, false);
    }

    static Viewport resolveExportViewport(double carLat, double carLng, double refLng,
                                          boolean calmerFollow) {
        return resolveExportViewport(carLat, carLng, refLng,
                followZoom(calmerFollow), followWorldSizePx(calmerFollow));
    }

    private static Viewport resolveExportViewport(double carLat, double carLng, double refLng,
                                                  double activeZoom, double activeWorldSize) {
        return resolveExportViewport(carLat, carLng, refLng, activeZoom, activeWorldSize, null, 0d);
    }

    private static Viewport resolveExportViewport(double carLat, double carLng, double refLng,
                                                  double activeZoom, double activeWorldSize,
                                                  @Nullable Viewport previous, double originAlpha) {
        double uLng = unwrapLng(carLng, refLng);
        double cWx = worldX(uLng, activeWorldSize);
        double cWy = worldY(carLat, activeWorldSize);

        int width = TimelapseExporter.WIDTH;
        int height = TimelapseExporter.HEIGHT;
        double left = cWx - ANCHOR_X_FRAC * width;
        double top = cWy - ANCHOR_Y_FRAC * height;
        if (previous != null) {
            left = previous.worldLeft + originAlpha * (left - previous.worldLeft);
            top = previous.worldTop + originAlpha * (top - previous.worldTop);
            // Clamp the origin only as far as needed to keep the car above the HUD and in frame.
            left = Math.max(cWx - CALMER_SAFE_RIGHT_FRAC * width,
                    Math.min(left, cWx - CALMER_SAFE_LEFT_FRAC * width));
            top = Math.max(cWy - CALMER_SAFE_BOTTOM_FRAC * height,
                    Math.min(top, cWy - CALMER_SAFE_TOP_FRAC * height));
        }
        double right = left + width;
        double bottom = top + height;

        double targetWx = (left + right) * 0.5d;
        double targetWy = (top + bottom) * 0.5d;
        double west = lngFromWorldX(left, activeWorldSize);
        double east = lngFromWorldX(right, activeWorldSize);
        double north = latFromWorldY(top, activeWorldSize);
        double south = latFromWorldY(bottom, activeWorldSize);

        return new Viewport(
                carLat, uLng,
                latFromWorldY(targetWy, activeWorldSize),
                normalizeLng(lngFromWorldX(targetWx, activeWorldSize)),
                activeZoom, ANCHOR_X_FRAC, ANCHOR_Y_FRAC, width, height,
                activeWorldSize, left, top, right, bottom,
                new double[]{south, west, north, east});
    }

    /**
     * Resolves the live preview camera so the visible padded strip above the controls/sheet shows
     * the exact same horizontal longitude span as the MP4 export, with the car positioned at
     * {@code (0.5, 0.43)} inside the visible strip without mutating map padding.
     */
    static Viewport resolvePreviewViewport(double carLat, double carLng,
                                           int viewWidthPx, int viewHeightPx,
                                           int padLeft, int padTop, int padRight, int padBottom,
                                           float density) {
        float safeDensity = density > 0f ? density : 1f;
        int visibleW = Math.max(1, viewWidthPx - Math.max(0, padLeft) - Math.max(0, padRight));
        int visibleH = Math.max(1, viewHeightPx - Math.max(0, padTop) - Math.max(0, padBottom));

        double exportLonSpanDeg = 360d * TimelapseExporter.WIDTH / WORLD_SIZE_PX;
        double visibleWDp = visibleW / (double) safeDensity;
        double visibleHDp = visibleH / (double) safeDensity;
        double worldDp = 360d * visibleWDp / exportLonSpanDeg;
        double previewZoom = Math.max(0d, Math.log(worldDp / TILE_SIZE_PX) / Math.log(2d));
        double actualWorldDp = TILE_SIZE_PX * Math.pow(2d, previewZoom);

        double uLng = normalizeLng(carLng);
        double cWx = worldX(uLng, actualWorldDp);
        double cWy = worldY(carLat, actualWorldDp);

        double left = cWx - ANCHOR_X_FRAC * visibleWDp;
        double right = left + visibleWDp;
        double top = cWy - ANCHOR_Y_FRAC * visibleHDp;
        double bottom = top + visibleHDp;

        double targetWx = (left + right) * 0.5d;
        double targetWy = (top + bottom) * 0.5d;
        double west = lngFromWorldX(left, actualWorldDp);
        double east = lngFromWorldX(right, actualWorldDp);
        double north = latFromWorldY(top, actualWorldDp);
        double south = latFromWorldY(bottom, actualWorldDp);
        double clampedTargetLat = Math.max(MIN_LATITUDE,
                Math.min(MAX_LATITUDE, latFromWorldY(targetWy, actualWorldDp)));

        return new Viewport(
                carLat, uLng,
                clampedTargetLat,
                normalizeLng(lngFromWorldX(targetWx, actualWorldDp)),
                previewZoom, ANCHOR_X_FRAC, ANCHOR_Y_FRAC,
                visibleW, visibleH,
                actualWorldDp, left, top, right, bottom,
                new double[]{south, west, north, east});
    }

    /** Sub-pixel source rectangle inside a captured patch covering {@code frameBounds}. */
    static RectF cropRectForViewport(double[] patchBounds, int patchWidth, int patchHeight,
                                     double[] frameBounds) {
        double pSouth = patchBounds[0];
        double pWest = patchBounds[1];
        double pNorth = patchBounds[2];
        double pEast = patchBounds[3];
        double pMid = (pWest + pEast) * 0.5d;

        double fSouth = frameBounds[0];
        double fWest = unwrapLng(frameBounds[1], pMid);
        double fNorth = frameBounds[2];
        double fEast = fWest + (frameBounds[3] - frameBounds[1]);

        double pMercN = mercY(pNorth);
        double pMercS = mercY(pSouth);
        double pMercSpan = Math.max(1e-12d, pMercN - pMercS);
        double pLonSpan = Math.max(1e-12d, pEast - pWest);

        float left = (float) ((fWest - pWest) / pLonSpan * patchWidth);
        float right = (float) ((fEast - pWest) / pLonSpan * patchWidth);
        float top = (float) ((pMercN - mercY(fNorth)) / pMercSpan * patchHeight);
        float bottom = (float) ((pMercN - mercY(fSouth)) / pMercSpan * patchHeight);
        return new RectF(left, top, right, bottom);
    }

    /**
     * Unwrapped Web-Mercator extent of a full journey (all routed legs/vertices plus start and end
     * pins) without bridging parked gaps between legs.
     */
    static final class RouteBounds {
        final double minLat;
        final double maxLat;
        final double minLng;
        final double maxLng;
        final double refLng;
        final double minNx;
        final double maxNx;
        final double minNy;
        final double maxNy;
        final int vertexCount;
        final int legCount;

        private RouteBounds(double minLat, double maxLat, double minLng, double maxLng,
                            double refLng, int vertexCount, int legCount) {
            this.minLat = minLat;
            this.maxLat = maxLat;
            this.minLng = minLng;
            this.maxLng = maxLng;
            this.refLng = refLng;
            this.minNx = worldX(minLng, 1d);
            this.maxNx = worldX(maxLng, 1d);
            this.minNy = worldY(maxLat, 1d);
            this.maxNy = worldY(minLat, 1d);
            this.vertexCount = vertexCount;
            this.legCount = legCount;
        }

        @Nullable
        static RouteBounds fromJourney(@Nullable RoutedJourney journey) {
            if (journey == null || journey.isEmpty()) return null;
            List<List<RoutedJourney.Vertex>> legs = journey.partialLegsAt(journey.endTs());
            double minLat = Double.POSITIVE_INFINITY;
            double maxLat = Double.NEGATIVE_INFINITY;
            double minLng = Double.POSITIVE_INFINITY;
            double maxLng = Double.NEGATIVE_INFINITY;
            double refLng = 0d;
            boolean hasRef = false;
            int count = 0;

            for (List<RoutedJourney.Vertex> leg : legs) {
                if (leg == null) continue;
                for (RoutedJourney.Vertex v : leg) {
                    if (v == null || !isFinite(v.lat) || !isFinite(v.lng)) {
                        return null;
                    }
                    if (!hasRef) {
                        refLng = normalizeLng(v.lng);
                        hasRef = true;
                    }
                    double uLng = unwrapLng(v.lng, refLng);
                    minLat = Math.min(minLat, v.lat);
                    maxLat = Math.max(maxLat, v.lat);
                    minLng = Math.min(minLng, uLng);
                    maxLng = Math.max(maxLng, uLng);
                    count++;
                }
            }

            double[][] endpoints = {journey.startPoint(), journey.endPoint()};
            for (double[] ep : endpoints) {
                if (ep == null) continue;
                if (!isFinite(ep[0]) || !isFinite(ep[1])) return null;
                if (!hasRef) {
                    refLng = normalizeLng(ep[1]);
                    hasRef = true;
                }
                double uLng = unwrapLng(ep[1], refLng);
                minLat = Math.min(minLat, ep[0]);
                maxLat = Math.max(maxLat, ep[0]);
                minLng = Math.min(minLng, uLng);
                maxLng = Math.max(maxLng, uLng);
                count++;
            }
            if (!hasRef || count == 0) return null;
            return new RouteBounds(minLat, maxLat, minLng, maxLng, refLng, count, legs.size());
        }
    }

    /**
     * Safe inner strip inside the Follow export frame where all route vertices and marker halos
     * remain clear of both the bottom HUD card and the Follow map attribution pill.
     */
    static RectF followEndingSafeRect(TimelapseExporter.ChromeLayout chrome) {
        float s = chrome.scale;
        float left = chrome.bottomCard.left
                + (TimelapseExporter.CARD_GAP_PX + TimelapseExporter.MARKER_SAFE_RADIUS_PX) * s;
        float right = chrome.bottomCard.right
                - (TimelapseExporter.CARD_GAP_PX + TimelapseExporter.MARKER_SAFE_RADIUS_PX) * s;
        float top = (20f + TimelapseExporter.MARKER_SAFE_RADIUS_PX) * s;
        RectF attr = TimelapseExporter.followAttributionRect(chrome);
        float hudTop = Math.min(chrome.bottomCard.top, attr.top);
        float bottom = hudTop
                - (TimelapseExporter.CARD_GAP_PX + TimelapseExporter.MARKER_SAFE_RADIUS_PX) * s;
        return new RectF(left, top, right, bottom);
    }

    @Nullable
    static FailureReason validateRouteBounds(@Nullable RouteBounds bounds) {
        if (bounds == null || bounds.vertexCount == 0) {
            return FailureReason.EMPTY_JOURNEY;
        }
        if (bounds.maxLat > MAX_LATITUDE || bounds.minLat < MIN_LATITUDE) {
            return FailureReason.UNSUPPORTED_LATITUDE;
        }
        if (bounds.maxLng - bounds.minLng >= 180d) {
            return FailureReason.EXTENT_TOO_LARGE;
        }
        return null;
    }

    /**
     * Resolves the settled north-up export ending viewport fitting the entire journey inside
     * {@link #followEndingSafeRect(TimelapseExporter.ChromeLayout)} without zooming in closer than
     * {@link #FOLLOW_ZOOM}.
     */
    @Nullable
    static Viewport resolveExportEndingViewport(@Nullable RouteBounds routeBounds,
                                                double carLat, double carLng,
                                                TimelapseExporter.ChromeLayout chrome) {
        return resolveExportEndingViewport(routeBounds, carLat, carLng, chrome, false);
    }

    @Nullable
    static Viewport resolveExportEndingViewport(@Nullable RouteBounds routeBounds,
                                                double carLat, double carLng,
                                                TimelapseExporter.ChromeLayout chrome,
                                                boolean calmerFollow) {
        return resolveExportEndingViewport(routeBounds, carLat, carLng, chrome,
                followZoom(calmerFollow), null);
    }

    @Nullable
    private static Viewport resolveExportEndingViewport(@Nullable RouteBounds routeBounds,
                                                         double carLat, double carLng,
                                                         TimelapseExporter.ChromeLayout chrome,
                                                         double maxZoom,
                                                          @Nullable Viewport tooWideFallback) {
        if (routeBounds == null || chrome == null) return null;
        if (validateRouteBounds(routeBounds) != null) return null;
        RectF safe = followEndingSafeRect(chrome);
        return resolveEndingViewportForRect(
                routeBounds, carLat, carLng,
                TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT,
                safe.left, safe.top, safe.right, safe.bottom, maxZoom, tooWideFallback);
    }

    /**
     * Resolves the settled north-up preview ending viewport inside the padded visible strip
     * above the controls/sheet, never zooming in closer than the Follow preview zoom.
     */
    @Nullable
    static Viewport resolvePreviewEndingViewport(@Nullable RouteBounds routeBounds,
                                                 double carLat, double carLng,
                                                 int viewWidthPx, int viewHeightPx,
                                                 int padLeft, int padTop,
                                                 int padRight, int padBottom,
                                                 float density) {
        if (routeBounds == null) return null;
        if (validateRouteBounds(routeBounds) != null) return null;
        float safeDensity = density > 0f ? density : 1f;
        int visibleW = Math.max(1, viewWidthPx - Math.max(0, padLeft) - Math.max(0, padRight));
        int visibleH = Math.max(1, viewHeightPx - Math.max(0, padTop) - Math.max(0, padBottom));

        double exportLonSpanDeg = 360d * TimelapseExporter.WIDTH / WORLD_SIZE_PX;
        double visibleWDp = visibleW / (double) safeDensity;
        double visibleHDp = visibleH / (double) safeDensity;
        double worldDp = 360d * visibleWDp / exportLonSpanDeg;
        double startPreviewZoom = Math.max(0d, Math.log(worldDp / TILE_SIZE_PX) / Math.log(2d));

        double insetX = Math.min(28d, visibleWDp * 0.14d);
        double insetY = Math.min(28d, visibleHDp * 0.14d);
        return resolveEndingViewportForRect(
                routeBounds, carLat, carLng,
                visibleWDp, visibleHDp,
                insetX, insetY, visibleWDp - insetX, visibleHDp - insetY,
                startPreviewZoom, null);
    }

    @Nullable
    private static Viewport resolveEndingViewportForRect(RouteBounds routeBounds,
                                                         double carLat, double carLng,
                                                         double viewW, double viewH,
                                                         double safeLeft, double safeTop,
                                                         double safeRight, double safeBottom,
                                                         double maxZoom,
                                                          @Nullable Viewport tooWideFallback) {
        double innerW = safeRight - safeLeft;
        double innerH = safeBottom - safeTop;
        if (!(innerW > 1d && innerH > 1d && viewW > 1d && viewH > 1d)) {
            return null;
        }
        double spanNx = Math.max(0d, routeBounds.maxNx - routeBounds.minNx);
        double spanNy = Math.max(0d, routeBounds.maxNy - routeBounds.minNy);

        double endZoom;
        if (spanNx <= 1e-12d && spanNy <= 1e-12d) {
            endZoom = maxZoom;
        } else {
            double reqWorldW = spanNx > 1e-12d ? innerW / spanNx : Double.POSITIVE_INFINITY;
            double reqWorldH = spanNy > 1e-12d ? innerH / spanNy : Double.POSITIVE_INFINITY;
            double reqWorld = Math.min(reqWorldW, reqWorldH);
            if (!isFinite(reqWorld) || reqWorld <= 0d) return null;
            double fittedZoom = Math.log(reqWorld / TILE_SIZE_PX) / Math.log(2d);
            if (tooWideFallback != null && fittedZoom < maxZoom) return tooWideFallback;
            endZoom = Math.max(0d, Math.min(maxZoom, fittedZoom));
        }

        double endWorldSize = TILE_SIZE_PX * Math.pow(2d, endZoom);
        double midNx = (routeBounds.minNx + routeBounds.maxNx) * 0.5d;
        double midNy = (routeBounds.minNy + routeBounds.maxNy) * 0.5d;
        double safeCenterX = (safeLeft + safeRight) * 0.5d;
        double safeCenterY = (safeTop + safeBottom) * 0.5d;

        double left = midNx * endWorldSize - safeCenterX;
        double right = left + viewW;
        double top = midNy * endWorldSize - safeCenterY;
        double bottom = top + viewH;

        double targetWx = (left + right) * 0.5d;
        double targetWy = (top + bottom) * 0.5d;
        double west = lngFromWorldX(left, endWorldSize);
        double east = lngFromWorldX(right, endWorldSize);
        double north = latFromWorldY(top, endWorldSize);
        double south = latFromWorldY(bottom, endWorldSize);
        double targetLat = latFromWorldY(targetWy, endWorldSize);
        if (north > MAX_LATITUDE || south < MIN_LATITUDE
                || !isFinite(north) || !isFinite(south)
                || !isFinite(west) || !isFinite(east)) {
            return null;
        }

        double routeMidLng = (routeBounds.minLng + routeBounds.maxLng) * 0.5d;
        double uCarLng = unwrapLng(carLng, routeMidLng);
        double[] bounds = new double[]{south, west, north, east};
        int widthPx = Math.max(1, (int) Math.round(viewW));
        int heightPx = Math.max(1, (int) Math.round(viewH));
        float[] arrivalXY = project(carLat, uCarLng, bounds, widthPx, heightPx);

        return new Viewport(
                carLat, uCarLng,
                Math.max(MIN_LATITUDE, Math.min(MAX_LATITUDE, targetLat)),
                normalizeLng(lngFromWorldX(targetWx, endWorldSize)),
                endZoom,
                arrivalXY[0] / (double) widthPx,
                arrivalXY[1] / (double) heightPx,
                widthPx, heightPx,
                endWorldSize, left, top, right, bottom,
                bounds);
    }

    /**
     * Convex log-zoom camera interpolation between {@code start} and {@code end}. Every viewport
     * edge stays strictly within the bounding box of start and end (zero overshoot), zoom changes
     * monotonically in log space, and longitude unwraps continuously.
     */
    static Viewport interpolateViewport(Viewport start, Viewport end, double easedT) {
        double t = Math.max(0d, Math.min(1d, easedT));
        if (t <= 0d) return start;
        if (t >= 1d) return end;

        double startMidLng = (start.bounds[1] + start.bounds[3]) * 0.5d;
        double endMidLng = unwrapLng((end.bounds[1] + end.bounds[3]) * 0.5d, startMidLng);
        double startSpanLon = start.bounds[3] - start.bounds[1];
        double endSpanLon = end.bounds[3] - end.bounds[1];
        double endWest = endMidLng - endSpanLon * 0.5d;
        double endEast = endMidLng + endSpanLon * 0.5d;

        double sLeft0 = worldX(start.bounds[1], 1d);
        double sRight0 = worldX(start.bounds[3], 1d);
        double sTop0 = worldY(start.bounds[2], 1d);
        double sBottom0 = worldY(start.bounds[0], 1d);

        double sLeft1 = worldX(endWest, 1d);
        double sRight1 = worldX(endEast, 1d);
        double sTop1 = worldY(end.bounds[2], 1d);
        double sBottom1 = worldY(end.bounds[0], 1d);

        double zoomT = start.zoom + (end.zoom - start.zoom) * t;
        double worldSizeT = TILE_SIZE_PX * Math.pow(2d, zoomT);

        double w;
        if (Math.abs(end.worldSizePx - start.worldSizePx) < 1e-6d) {
            w = t;
        } else {
            double span0 = 1d / start.worldSizePx;
            double span1 = 1d / end.worldSizePx;
            double spanT = 1d / worldSizeT;
            w = Math.max(0d, Math.min(1d, (spanT - span0) / (span1 - span0)));
        }

        double nLeft = sLeft0 + (sLeft1 - sLeft0) * w;
        double nRight = sRight0 + (sRight1 - sRight0) * w;
        double nTop = sTop0 + (sTop1 - sTop0) * w;
        double nBottom = sBottom0 + (sBottom1 - sBottom0) * w;

        double left = nLeft * worldSizeT;
        double right = nRight * worldSizeT;
        double top = nTop * worldSizeT;
        double bottom = nBottom * worldSizeT;

        double west = lngFromWorldX(left, worldSizeT);
        double east = lngFromWorldX(right, worldSizeT);
        double north = latFromWorldY(top, worldSizeT);
        double south = latFromWorldY(bottom, worldSizeT);
        double targetLat = Math.max(MIN_LATITUDE, Math.min(MAX_LATITUDE,
                latFromWorldY((top + bottom) * 0.5d, worldSizeT)));
        double targetLng = normalizeLng(lngFromWorldX((left + right) * 0.5d, worldSizeT));
        double midLng = (west + east) * 0.5d;
        double uCarLng = unwrapLng(start.carLng, midLng);
        double[] bounds = new double[]{south, west, north, east};
        int widthPx = end.widthPx;
        int heightPx = end.heightPx;
        float[] carXY = project(start.carLat, uCarLng, bounds, widthPx, heightPx);

        return new Viewport(
                start.carLat, uCarLng,
                targetLat, targetLng,
                zoomT,
                carXY[0] / (double) widthPx,
                carXY[1] / (double) heightPx,
                widthPx, heightPx,
                worldSizeT, left, top, right, bottom,
                bounds);
    }

    /**
     * Smooth alpha for blending the crisp near-destination Follow patch over the wide ending atlas
     * during the opening portion of the zoom-out. Returns 0 whenever the Follow patch would clip
     * inside {@code viewBounds}, guaranteeing zero blank edges and pixel-exact alignment.
     */
    static float endingDetailBlendAlpha(@Nullable CapturedPatch followPatch,
                                        double[] viewBounds, double endingRaw) {
        if (followPatch == null || followPatch.bitmap == null || followPatch.bitmap.isRecycled()) {
            return 0f;
        }
        if (endingRaw >= DETAIL_BLEND_END_RAW) return 0f;
        int bmpW = followPatch.bitmap.getWidth();
        int bmpH = followPatch.bitmap.getHeight();
        RectF src = cropRectForViewport(followPatch.measuredBounds, bmpW, bmpH, viewBounds);
        if (src.left < 0f || src.top < 0f || src.right > bmpW || src.bottom > bmpH) {
            return 0f;
        }
        double progressFade = Math.max(0d, Math.min(1d, 1d - endingRaw / DETAIL_BLEND_END_RAW));
        double minMargin = Math.min(
                Math.min(src.left, src.top),
                Math.min(bmpW - src.right, bmpH - src.bottom));
        double edgeFade = Math.max(0d, Math.min(1d, minMargin / DETAIL_BLEND_EDGE_MARGIN_PX));
        return (float) Math.min(progressFade, edgeFade);
    }

    static final class PatchSpec {
        final int index;
        final double south;
        final double west;
        final double north;
        final double east;
        final int pixelWidth;
        final int pixelHeight;
        final float pixelRatio;
        final int snapshotWidthPx;
        final int snapshotHeightPx;
        final long estimatedBytes;
        final double worldSizePx;
        final double worldLeft;
        final double worldTop;
        final double worldRight;
        final double worldBottom;

        PatchSpec(int index, double worldLeft, double worldTop,
                  double worldRight, double worldBottom) {
            this(index, worldLeft, worldTop, worldRight, worldBottom,
                    WORLD_SIZE_PX, SNAPSHOT_PIXEL_RATIO);
        }

        PatchSpec(int index, double worldLeft, double worldTop,
                  double worldRight, double worldBottom, float pixelRatio) {
            this(index, worldLeft, worldTop, worldRight, worldBottom,
                    WORLD_SIZE_PX, pixelRatio);
        }

        PatchSpec(int index, double worldLeft, double worldTop,
                  double worldRight, double worldBottom,
                  double worldSizePx, float pixelRatio) {
            this.index = index;
            this.worldSizePx = worldSizePx;
            this.worldLeft = worldLeft;
            this.worldTop = worldTop;
            this.worldRight = worldRight;
            this.worldBottom = worldBottom;
            this.pixelWidth = Math.max(1, (int) Math.round(worldRight - worldLeft));
            this.pixelHeight = Math.max(1, (int) Math.round(worldBottom - worldTop));
            float safeRatio = pixelRatio > 0f && Float.isFinite(pixelRatio) ? pixelRatio : 1.0f;
            this.pixelRatio = safeRatio;
            this.snapshotWidthPx = Math.max(1, (int) Math.ceil(this.pixelWidth * safeRatio));
            this.snapshotHeightPx = Math.max(1, (int) Math.ceil(this.pixelHeight * safeRatio));
            this.estimatedBytes = (long) this.snapshotWidthPx * (long) this.snapshotHeightPx
                    * BYTES_PER_PIXEL;
            this.west = lngFromWorldX(worldLeft, worldSizePx);
            this.east = lngFromWorldX(worldRight, worldSizePx);
            this.north = latFromWorldY(worldTop, worldSizePx);
            this.south = latFromWorldY(worldBottom, worldSizePx);
        }

        double[] bounds() {
            return new double[]{south, west, north, east};
        }

        boolean crossesAntimeridian() {
            return west < -180d || east > 180d;
        }

        boolean containsWorldRect(double left, double top, double right, double bottom) {
            return left >= worldLeft && top >= worldTop
                    && right <= worldRight && bottom <= worldBottom;
        }
    }

    /** Export-only motion settings; atlas budgets and retry policy do not affect them. */
    static final class MotionProfile {
        private static final MotionProfile STANDARD = new MotionProfile(false, 1d, 1d, 0d);

        final double scale;
        final double comfortScale;
        final double spanMeters;
        final double zoom;
        final double worldSizePx;
        final double originAlpha;
        final double headingAlpha;
        final double headingMaxStepDeg;

        private MotionProfile(boolean calmerFollow, double comfortScale,
                              double zoomScale, double originAlpha) {
            this.scale = zoomScale;
            this.comfortScale = comfortScale;
            double comfortRoot = Math.sqrt(comfortScale);
            spanMeters = calmerFollow ? CALMER_HORIZONTAL_SPAN_METERS * zoomScale
                    : HORIZONTAL_SPAN_METERS;
            zoom = calmerFollow ? CALMER_FOLLOW_ZOOM - Math.log(zoomScale) / Math.log(2d)
                    : FOLLOW_ZOOM;
            worldSizePx = TILE_SIZE_PX * Math.pow(2d, zoom);
            this.originAlpha = originAlpha;
            headingAlpha = calmerFollow
                    ? Math.max(0.04d, TimelapseExporter.HEADING_SMOOTH_ALPHA / comfortRoot)
                    : TimelapseExporter.HEADING_SMOOTH_ALPHA;
            headingMaxStepDeg = calmerFollow
                    ? Math.max(1d, TimelapseExporter.CALMER_FOLLOW_HEADING_MAX_STEP_DEG / comfortRoot)
                    : TimelapseExporter.HEADING_MAX_STEP_DEG;
        }

        static MotionProfile calmer(long activeSeconds, int animationFrames, int fps,
                                    double p90WithinTripMeters) {
            double compression = activeSeconds / (animationFrames / (double) fps);
            double speedRamp = compression <= 10d
                    ? 0d
                    : Math.max(0d, Math.min(1d, (Math.log10(compression) - 1d) / 3d));
            double speedComfort = 1d + 7d * speedRamp;
            double routeComfort = Math.max(1d, p90WithinTripMeters / 20d);
            double comfortScale = Math.min(8d, Math.max(speedComfort, routeComfort));
            double originAlpha = Math.max(0.08d, Math.min(0.22d, 0.22d / Math.sqrt(comfortScale)));
            double speedZoomFloor = 1d + 2d * speedRamp;
            double rawZoomScale = p90WithinTripMeters * TimelapseExporter.WIDTH * originAlpha
                    / (MOTION_REFERENCE_METERS * 8d);
            double zoomScale = Math.max(1d, Math.min(1.5d, Math.max(rawZoomScale, speedZoomFloor)));
            return new MotionProfile(true, comfortScale, zoomScale, originAlpha);
        }
    }

    static final class Plan {
        final List<PatchSpec> patches;
        @Nullable final PatchSpec endingPatch;
        final int[] framePatchIndex;
        final Viewport[] frameViewports;
        final double[] frameEndingProgress;
        final long endingEstimatedBytes;
        final long totalEstimatedBytes;
        final boolean singleAtlas;
        final PlannerConfig config;
        final MotionProfile profile;

        private Plan(List<PatchSpec> patches, @Nullable PatchSpec endingPatch,
                     int[] framePatchIndex, Viewport[] frameViewports, double[] frameEndingProgress,
                     long endingEstimatedBytes, long totalEstimatedBytes, boolean singleAtlas,
                     PlannerConfig config, MotionProfile profile) {
            this.patches = Collections.unmodifiableList(patches);
            this.endingPatch = endingPatch;
            this.framePatchIndex = framePatchIndex;
            this.frameViewports = frameViewports;
            this.frameEndingProgress = frameEndingProgress;
            this.endingEstimatedBytes = endingEstimatedBytes;
            this.totalEstimatedBytes = totalEstimatedBytes;
            this.singleAtlas = singleAtlas;
            this.config = config;
            this.profile = profile;
        }

        int captureCount() {
            return patches.size() + (endingPatch != null ? 1 : 0);
        }

        List<Viewport> viewportsForPatch(int patchIndex) {
            List<Viewport> out = new ArrayList<>();
            for (int f = 0; f < framePatchIndex.length; f++) {
                if (endingPatch != null && frameEndingProgress[f] > 0d) continue;
                if (framePatchIndex[f] == patchIndex) {
                    out.add(frameViewports[f]);
                }
            }
            return out;
        }

        List<Viewport> viewportsForEnding() {
            List<Viewport> out = new ArrayList<>();
            for (int f = 0; f < frameViewports.length; f++) {
                if (frameEndingProgress[f] > 0d) {
                    out.add(frameViewports[f]);
                }
            }
            return out;
        }
    }

    static final class PlanResult {
        @Nullable final Plan plan;
        @Nullable final FailureReason failureReason;
        @Nullable final String detail;
        final boolean budgetFailure;

        private PlanResult(@Nullable Plan plan, @Nullable FailureReason failureReason,
                           @Nullable String detail, boolean budgetFailure) {
            this.plan = plan;
            this.failureReason = failureReason;
            this.detail = detail;
            this.budgetFailure = budgetFailure;
        }

        boolean isSuccess() {
            return plan != null && failureReason == null;
        }

        static PlanResult ok(Plan plan) {
            return new PlanResult(plan, null, null, false);
        }

        static PlanResult fail(FailureReason reason, @Nullable String detail) {
            return new PlanResult(null, reason, detail, isBudgetFailure(reason));
        }

        static PlanResult failNonBudget(FailureReason reason, @Nullable String detail) {
            return new PlanResult(null, reason, detail, false);
        }
    }

    static final class CapturedPatch {
        final PatchSpec spec;
        final Bitmap bitmap;
        final double[] measuredBounds;
        final long byteCount;

        CapturedPatch(PatchSpec spec, Bitmap bitmap, double[] measuredBounds) {
            this.spec = spec;
            this.bitmap = bitmap;
            this.measuredBounds = measuredBounds;
            this.byteCount = (long) bitmap.getWidth() * (long) bitmap.getHeight() * BYTES_PER_PIXEL;
        }
    }

    /** Owns captured Follow bitmaps so cancel/error/finish paths recycle them deterministically. */
    static final class PatchSet implements AutoCloseable {
        private final List<CapturedPatch> patches = new ArrayList<>();
        private long totalBytes;
        private boolean closed;

        synchronized void add(CapturedPatch patch) {
            if (patch == null) return;
            if (closed) {
                if (patch.bitmap != null && !patch.bitmap.isRecycled()) {
                    patch.bitmap.recycle();
                }
                return;
            }
            patches.add(patch);
            totalBytes += patch.byteCount;
        }

        synchronized List<CapturedPatch> snapshotList() {
            return new ArrayList<>(patches);
        }

        synchronized int count() {
            return patches.size();
        }

        synchronized long totalBytes() {
            return totalBytes;
        }

        synchronized void recycleAll() {
            closed = true;
            for (CapturedPatch patch : patches) {
                if (patch != null && patch.bitmap != null && !patch.bitmap.isRecycled()) {
                    patch.bitmap.recycle();
                }
            }
            patches.clear();
            totalBytes = 0L;
        }

        @Override
        public void close() {
            recycleAll();
        }
    }

    /** Conservative check of Java heap headroom before attempting a >2048 single atlas. */
    static boolean hasRuntimeMemoryHeadroom(long requiredBytes) {
        if (requiredBytes <= 0L) return true;
        Runtime rt = Runtime.getRuntime();
        long used = Math.max(0L, rt.totalMemory() - rt.freeMemory());
        long available = Math.max(0L, rt.maxMemory() - used);
        return requiredBytes <= available / 2L;
    }

    /**
     * Checks whether a planned patch can be safely requested from MapLibre's {@code LatLngBounds}
     * snapshotter. Returns null when supported, or an explicit failure reason otherwise.
     */
    @Nullable
    static FailureReason validateCaptureGeometry(PatchSpec spec) {
        if (spec == null) return FailureReason.INVALID_SNAPSHOT;
        if (!isFinite(spec.south) || !isFinite(spec.west)
                || !isFinite(spec.north) || !isFinite(spec.east)) {
            return FailureReason.INVALID_SNAPSHOT;
        }
        if (spec.north > MAX_LATITUDE || spec.south < MIN_LATITUDE) {
            return FailureReason.UNSUPPORTED_LATITUDE;
        }
        if (spec.crossesAntimeridian()) {
            return FailureReason.UNSUPPORTED_ANTIMERIDIAN;
        }
        if (spec.east - spec.west >= 180d || !(spec.north > spec.south && spec.east > spec.west)) {
            return FailureReason.EXTENT_TOO_LARGE;
        }
        return null;
    }

    private static final class PatchBuilder {
        final int index;
        final double worldSizePx;
        double innerLeft;
        double innerTop;
        double innerRight;
        double innerBottom;
        PatchSpec spec;

        PatchBuilder(int index, Viewport initial, float pixelRatio) {
            this.index = index;
            this.worldSizePx = initial.worldSizePx;
            this.innerLeft = initial.worldLeft;
            this.innerTop = initial.worldTop;
            this.innerRight = initial.worldRight;
            this.innerBottom = initial.worldBottom;
            this.spec = materializeAtScale(index, innerLeft, innerTop, innerRight, innerBottom,
                    worldSizePx, pixelRatio);
        }

        boolean containsInner(Viewport vp) {
            return vp.worldLeft >= innerLeft && vp.worldTop >= innerTop
                    && vp.worldRight <= innerRight && vp.worldBottom <= innerBottom;
        }

        double minMarginPx(Viewport vp) {
            double leftMargin = vp.worldLeft - spec.worldLeft;
            double topMargin = vp.worldTop - spec.worldTop;
            double rightMargin = spec.worldRight - vp.worldRight;
            double bottomMargin = spec.worldBottom - vp.worldBottom;
            return Math.min(Math.min(leftMargin, rightMargin), Math.min(topMargin, bottomMargin));
        }

        static PatchSpec materialize(int index, double cLeft, double cTop,
                                     double cRight, double cBottom, float pixelRatio) {
            return materializeAtScale(index, cLeft, cTop, cRight, cBottom,
                    WORLD_SIZE_PX, pixelRatio);
        }

        static PatchSpec materializeAtScale(int index, double cLeft, double cTop,
                                            double cRight, double cBottom,
                                            double worldSizePx, float pixelRatio) {
            double pLeft = Math.floor(cLeft) - PATCH_OVERSCAN_PX;
            double pTop = Math.floor(cTop) - PATCH_OVERSCAN_PX;
            double pRight = Math.ceil(cRight) + PATCH_OVERSCAN_PX;
            double pBottom = Math.ceil(cBottom) + PATCH_OVERSCAN_PX;

            // Clamp overscan into Mercator latitude bounds without dropping required frame edges.
            double northLimitWy = worldY(MAX_LATITUDE, worldSizePx);
            double southLimitWy = worldY(MIN_LATITUDE, worldSizePx);
            if (pTop < northLimitWy) pTop = Math.min(Math.floor(cTop), northLimitWy);
            if (pBottom > southLimitWy) pBottom = Math.max(Math.ceil(cBottom), southLimitWy);

            return new PatchSpec(index, pLeft, pTop, pRight, pBottom, worldSizePx, pixelRatio);
        }

        @Nullable
        PatchSpec tryExpandSpec(Viewport vp, PlannerConfig config) {
            double nLeft = Math.min(innerLeft, vp.worldLeft);
            double nTop = Math.min(innerTop, vp.worldTop);
            double nRight = Math.max(innerRight, vp.worldRight);
            double nBottom = Math.max(innerBottom, vp.worldBottom);
            PatchSpec candidate = materializeAtScale(index, nLeft, nTop, nRight, nBottom,
                    worldSizePx, config.pixelRatio);
            if (!fitsPatchCaps(candidate, config)) {
                return null;
            }
            return candidate;
        }

        void applyExpansion(Viewport vp, PatchSpec expanded) {
            this.innerLeft = Math.min(innerLeft, vp.worldLeft);
            this.innerTop = Math.min(innerTop, vp.worldTop);
            this.innerRight = Math.max(innerRight, vp.worldRight);
            this.innerBottom = Math.max(innerBottom, vp.worldBottom);
            this.spec = expanded;
        }
    }

    private static boolean fitsPatchCaps(PatchSpec spec, PlannerConfig config) {
        return spec.pixelWidth <= config.maxPatchWidthPx
                && spec.pixelHeight <= config.maxPatchHeightPx
                && spec.snapshotWidthPx <= config.maxPatchWidthPx
                && spec.snapshotHeightPx <= config.maxPatchHeightPx
                && spec.snapshotWidthPx <= MAX_SNAPSHOT_DIM_PX
                && spec.snapshotHeightPx <= MAX_SNAPSHOT_DIM_PX
                && spec.estimatedBytes <= config.maxAtlasBytes
                && spec.estimatedBytes <= MAX_ATLAS_BYTES
                && spec.north <= MAX_LATITUDE
                && spec.south >= MIN_LATITUDE;
    }

    /**
     * Builds a deterministic Follow export plan for every frame of the video. Prefers one bounded
     * ~3k city atlas covering all frames; otherwise clusters frames using spatial nonconsecutive
     * patch reuse into a bounded set of overlapping, same-scale patches. Never allocates bitmaps or
     * issues network calls.
     */
    static PlanResult planExport(@Nullable RoutedJourney journey, int totalFrames, int fps) {
        return planExport(journey, totalFrames, fps, DEFAULT_CONFIG,
                TimelapseExporter.chromeLayout(TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT));
    }

    static PlanResult planExport(@Nullable RoutedJourney journey, int totalFrames, int fps,
                                 PlannerConfig config) {
        return planExport(journey, totalFrames, fps, config,
                TimelapseExporter.chromeLayout(TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT));
    }

    static PlanResult planExport(@Nullable RoutedJourney journey, int totalFrames, int fps,
                                 PlannerConfig config,
                                 @Nullable TimelapseExporter.ChromeLayout chrome) {
        if (journey == null || journey.isEmpty() || totalFrames <= 0 || fps <= 0) {
            return PlanResult.fail(FailureReason.EMPTY_JOURNEY, "empty journey");
        }
        PlannerConfig cfg = config != null ? config : DEFAULT_CONFIG;
        TimelapseExporter.ChromeLayout safeChrome = chrome != null
                ? chrome
                : TimelapseExporter.chromeLayout(TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT);

        int holdFrames = TimelapseExporter.holdFrames(totalFrames, fps);
        int animationFrames = TimelapseExporter.animationFrames(totalFrames, fps);

        // Use the same frame positions for motion and framing, but exclude trip jumps from motion.
        double[][] positions = new double[animationFrames][];
        double[] withinTripDistances = cfg.calmerFollow ? new double[animationFrames - 1] : null;
        int distanceCount = 0;
        int previousTripIndex = -1;
        for (int f = 0; f < animationFrames; f++) {
            float progress = TimelapseExporter.travelProgress(f, totalFrames, fps);
            double momentSec = journey.timestampAtPlaybackProgress(progress);
            double[] pos = journey.positionAt(momentSec);
            if (pos == null || !isFinite(pos[0]) || !isFinite(pos[1])) {
                return PlanResult.fail(FailureReason.EMPTY_JOURNEY, "missing position at frame " + f);
            }
            if (withinTripDistances != null) {
                int tripIndex = journey.tripIndexAt(momentSec);
                if (f > 0 && tripIndex == previousTripIndex) {
                    double[] previous = positions[f - 1];
                    withinTripDistances[distanceCount++] =
                            LocationMath.distanceMeters(previous[0], previous[1], pos[0], pos[1]);
                }
                previousTripIndex = tripIndex;
            }
            positions[f] = pos;
        }
        double p90WithinTripMeters = 0d;
        if (distanceCount > 0) {
            Arrays.sort(withinTripDistances, 0, distanceCount);
            p90WithinTripMeters = withinTripDistances[(int) Math.ceil(0.90d * distanceCount) - 1];
        }
        MotionProfile profile = cfg.calmerFollow
                ? MotionProfile.calmer(journey.activeDurationSeconds(), animationFrames, fps,
                        p90WithinTripMeters)
                : MotionProfile.STANDARD;
        double activeWorldSizePx = profile.worldSizePx;

        Viewport[] viewports = new Viewport[totalFrames];
        double[] endingProgress = new double[totalFrames];
        double refLng = 0d;
        boolean hasRef = false;

        double allLeft = Double.POSITIVE_INFINITY;
        double allTop = Double.POSITIVE_INFINITY;
        double allRight = Double.NEGATIVE_INFINITY;
        double allBottom = Double.NEGATIVE_INFINITY;

        for (int f = 0; f < animationFrames; f++) {
            double[] pos = positions[f];
            if (!hasRef) {
                refLng = normalizeLng(pos[1]);
                hasRef = true;
            }
            // Keep the actual previous origin across trip boundaries as well as within a trip.
            Viewport previous = cfg.calmerFollow && f > 0 ? viewports[f - 1] : null;
            GapPan pan = gapPan(journey, TimelapseExporter.travelProgress(f, totalFrames, fps),
                    (animationFrames - 1d) / fps, pos[0], pos[1]);
            Viewport vp = resolveExportViewport(pan == null ? pos[0] : pan.lat,
                    pan == null ? pos[1] : pan.lng, refLng,
                    profile.zoom, activeWorldSizePx, previous, profile.originAlpha);
            // Advance refLng smoothly so multi-segment trips unwrap continuously without jumping.
            if (pan != null) vp.markerOpacity = pan.opacity;
            refLng = vp.carLng;

            if (vp.bounds[2] > MAX_LATITUDE || vp.bounds[0] < MIN_LATITUDE) {
                return PlanResult.fail(FailureReason.UNSUPPORTED_LATITUDE,
                        "viewport exceeds Web Mercator latitude limit at frame " + f);
            }
            viewports[f] = vp;

            allLeft = Math.min(allLeft, vp.worldLeft);
            allTop = Math.min(allTop, vp.worldTop);
            allRight = Math.max(allRight, vp.worldRight);
            allBottom = Math.max(allBottom, vp.worldBottom);
        }

        Viewport arrivalVp = viewports[animationFrames - 1];
        PatchSpec separateEndingSpec = null;
        Viewport endVp = arrivalVp;
        if (holdFrames > 0) {
            RouteBounds routeBounds = RouteBounds.fromJourney(journey);
            FailureReason boundsError = validateRouteBounds(routeBounds);
            if (boundsError != null) {
                return PlanResult.failNonBudget(boundsError, "invalid whole-journey ending bounds");
            }
            // Both Standard and Calmer Follow pull back to fit the whole route without zooming
            // in closer than the active travel profile.
            endVp = resolveExportEndingViewport(routeBounds, arrivalVp.carLat, arrivalVp.carLng,
                    safeChrome, profile.zoom, null);
            if (endVp == null) {
                return PlanResult.failNonBudget(FailureReason.EXTENT_TOO_LARGE,
                        "cannot fit whole journey inside ending safe strip");
            }
        }
        if (endVp == arrivalVp) {
            // The checked arrival viewport and its driving patch also cover the stationary tail.
            for (int f = animationFrames; f < totalFrames; f++) {
                viewports[f] = arrivalVp;
            }
        } else {
            for (int f = animationFrames; f < totalFrames; f++) {
                double raw = endingRawProgress(f, totalFrames, fps);
                double eased = easeInOutCubic(raw);
                endingProgress[f] = raw;
                Viewport tailVp = interpolateViewport(arrivalVp, endVp, eased);
                if (tailVp.bounds[2] > MAX_LATITUDE || tailVp.bounds[0] < MIN_LATITUDE) {
                    return PlanResult.fail(FailureReason.UNSUPPORTED_LATITUDE,
                            "ending viewport exceeds Web Mercator latitude limit at frame " + f);
                }
                viewports[f] = tailVp;
            }

            // Build the candidate ending atlas covering union(arrival, settled ending) + overscan
            // at the native ending scale. Trips that fit at the travel zoom may reuse patch 0.
            double endWorldSize = endVp.worldSizePx;
            double endMidLng = (endVp.bounds[1] + endVp.bounds[3]) * 0.5d;
            double arrWestU = unwrapLng(arrivalVp.bounds[1], endMidLng);
            double arrEastU = arrWestU + (arrivalVp.bounds[3] - arrivalVp.bounds[1]);
            double arrLeft = worldX(arrWestU, endWorldSize);
            double arrRight = worldX(arrEastU, endWorldSize);
            double arrTop = worldY(arrivalVp.bounds[2], endWorldSize);
            double arrBottom = worldY(arrivalVp.bounds[0], endWorldSize);

            double unionLeft = Math.min(arrLeft, endVp.worldLeft);
            double unionTop = Math.min(arrTop, endVp.worldTop);
            double unionRight = Math.max(arrRight, endVp.worldRight);
            double unionBottom = Math.max(arrBottom, endVp.worldBottom);
            separateEndingSpec = PatchBuilder.materializeAtScale(
                    0, unionLeft, unionTop, unionRight, unionBottom,
                    endWorldSize, cfg.pixelRatio);

            // Check if a single Follow atlas can cover driving + ending frames without a second
            // snapshot (only possible when ending stayed at the active Follow zoom).
            boolean canReuseFollowAtlas = cfg.allowSingleAtlas
                    && Math.abs(endVp.zoom - profile.zoom) < 1e-6d;
            if (canReuseFollowAtlas) {
                double eWestU = unwrapLng(endVp.bounds[1], arrivalVp.carLng);
                double eEastU = eWestU + (endVp.bounds[3] - endVp.bounds[1]);
                double eLeft = worldX(eWestU, activeWorldSizePx);
                double eRight = worldX(eEastU, activeWorldSizePx);
                double eTop = worldY(endVp.bounds[2], activeWorldSizePx);
                double eBottom = worldY(endVp.bounds[0], activeWorldSizePx);
                PatchSpec combined = PatchBuilder.materializeAtScale(
                        0,
                        Math.min(allLeft, eLeft), Math.min(allTop, eTop),
                        Math.max(allRight, eRight), Math.max(allBottom, eBottom),
                        activeWorldSizePx, cfg.pixelRatio);
                if (combined.pixelWidth <= cfg.maxAtlasDimPx
                        && combined.pixelHeight <= cfg.maxAtlasDimPx
                        && combined.snapshotWidthPx <= cfg.maxAtlasDimPx
                        && combined.snapshotHeightPx <= cfg.maxAtlasDimPx
                        && combined.snapshotWidthPx <= MAX_SNAPSHOT_DIM_PX
                        && combined.snapshotHeightPx <= MAX_SNAPSHOT_DIM_PX
                        && combined.estimatedBytes <= cfg.maxAtlasBytes
                        && combined.estimatedBytes <= cfg.maxTotalBytes
                        && combined.north <= MAX_LATITUDE
                        && combined.south >= MIN_LATITUDE) {
                    int[] mapping = new int[totalFrames];
                    for (int f = 0; f < totalFrames; f++) {
                        RectF crop = cropRectForViewport(
                                combined.bounds(), combined.pixelWidth, combined.pixelHeight,
                                viewports[f].bounds);
                        if (crop.left < 0f || crop.top < 0f
                                || crop.right > combined.pixelWidth
                                || crop.bottom > combined.pixelHeight) {
                            return PlanResult.fail(FailureReason.COVERAGE_MISMATCH,
                                    "combined atlas does not cover frame " + f);
                        }
                    }
                    return PlanResult.ok(new Plan(
                            Collections.singletonList(combined), null, mapping,
                            viewports, endingProgress, 0L, combined.estimatedBytes, true, cfg, profile));
                }
            }

            if (separateEndingSpec.snapshotWidthPx > MAX_SNAPSHOT_DIM_PX
                    || separateEndingSpec.snapshotHeightPx > MAX_SNAPSHOT_DIM_PX) {
                return PlanResult.failNonBudget(FailureReason.EXTENT_TOO_LARGE,
                        "ending atlas exceeds hard snapshot dimension cap");
            }
            if (separateEndingSpec.pixelWidth > cfg.maxAtlasDimPx
                    || separateEndingSpec.pixelHeight > cfg.maxAtlasDimPx
                    || separateEndingSpec.snapshotWidthPx > cfg.maxAtlasDimPx
                    || separateEndingSpec.snapshotHeightPx > cfg.maxAtlasDimPx) {
                return PlanResult.fail(FailureReason.EXTENT_TOO_LARGE,
                        "ending atlas exceeds dimension cap");
            }
            if (separateEndingSpec.estimatedBytes > MAX_ATLAS_BYTES) {
                return PlanResult.failNonBudget(FailureReason.MEMORY_LIMIT,
                        "ending atlas exceeds hard single-snapshot memory cap");
            }
            if (separateEndingSpec.estimatedBytes > cfg.maxAtlasBytes
                    || separateEndingSpec.estimatedBytes > cfg.maxTotalBytes) {
                return PlanResult.fail(FailureReason.MEMORY_LIMIT,
                        "ending atlas exceeds memory budget");
            }
            if (separateEndingSpec.north > MAX_LATITUDE
                    || separateEndingSpec.south < MIN_LATITUDE) {
                return PlanResult.fail(FailureReason.UNSUPPORTED_LATITUDE,
                        "ending atlas exceeds Web Mercator latitude limit");
            }
            for (int f = animationFrames; f < totalFrames; f++) {
                RectF crop = cropRectForViewport(
                        separateEndingSpec.bounds(),
                        separateEndingSpec.pixelWidth,
                        separateEndingSpec.pixelHeight,
                        viewports[f].bounds);
                if (crop.left < 0f || crop.top < 0f
                        || crop.right > separateEndingSpec.pixelWidth
                        || crop.bottom > separateEndingSpec.pixelHeight) {
                    return PlanResult.fail(FailureReason.COVERAGE_MISMATCH,
                            "ending atlas does not cover tail frame " + f);
                }
            }
        }

        long endingBytes = separateEndingSpec != null ? separateEndingSpec.estimatedBytes : 0L;
        long drivingMaxTotalBytes = cfg.maxTotalBytes - endingBytes;
        int drivingMaxPatchCount = separateEndingSpec != null
                ? Math.max(0, cfg.maxPatchCount - 1)
                : cfg.maxPatchCount;

        // First try one bounded city atlas covering all driving/arrival frames.
        if (cfg.allowSingleAtlas) {
            PatchSpec atlas = PatchBuilder.materializeAtScale(
                    0, allLeft, allTop, allRight, allBottom,
                    activeWorldSizePx, cfg.pixelRatio);
            if (atlas.pixelWidth <= cfg.maxAtlasDimPx
                    && atlas.pixelHeight <= cfg.maxAtlasDimPx
                    && atlas.snapshotWidthPx <= cfg.maxAtlasDimPx
                    && atlas.snapshotHeightPx <= cfg.maxAtlasDimPx
                    && atlas.snapshotWidthPx <= MAX_SNAPSHOT_DIM_PX
                    && atlas.snapshotHeightPx <= MAX_SNAPSHOT_DIM_PX
                    && atlas.estimatedBytes <= cfg.maxAtlasBytes
                    && atlas.estimatedBytes <= drivingMaxTotalBytes
                    && atlas.north <= MAX_LATITUDE
                    && atlas.south >= MIN_LATITUDE) {
                PatchSpec endingWithIndex = separateEndingSpec != null
                        ? new PatchSpec(1, separateEndingSpec.worldLeft,
                        separateEndingSpec.worldTop, separateEndingSpec.worldRight,
                        separateEndingSpec.worldBottom, separateEndingSpec.worldSizePx,
                        separateEndingSpec.pixelRatio)
                        : null;
                int[] mapping = new int[totalFrames];
                return PlanResult.ok(new Plan(
                        Collections.singletonList(atlas), endingWithIndex, mapping, viewports,
                        endingProgress, endingBytes, atlas.estimatedBytes + endingBytes, true, cfg, profile));
            }
        }

        // Otherwise build overlapping, same-scale patches with spatial nonconsecutive reuse.
        List<PatchBuilder> builders = new ArrayList<>();
        int[] framePatch = new int[totalFrames];
        long totalBytes = 0L;

        int i = 0;
        while (i < animationFrames) {
            Viewport vp = viewports[i];

            // 1. Reuse any existing patch that already contains this frame (preserving overscan).
            PatchBuilder containing = findBestContaining(builders, vp);
            if (containing != null) {
                framePatch[i] = containing.index;
                i++;
                continue;
            }

            // 2. Otherwise expand the cheapest existing patch that stays inside dimension & byte caps.
            PatchBuilder expandTarget = null;
            PatchSpec expandedSpec = null;
            long bestDelta = Long.MAX_VALUE;
            for (PatchBuilder candidate : builders) {
                PatchSpec trial = candidate.tryExpandSpec(vp, cfg);
                if (trial == null) continue;
                long delta = trial.estimatedBytes - candidate.spec.estimatedBytes;
                if (totalBytes + delta > drivingMaxTotalBytes) continue;
                if (delta < bestDelta
                        || (delta == bestDelta && expandTarget != null
                        && trial.estimatedBytes < expandedSpec.estimatedBytes)) {
                    bestDelta = delta;
                    expandTarget = candidate;
                    expandedSpec = trial;
                }
            }
            if (expandTarget != null) {
                totalBytes += bestDelta;
                expandTarget.applyExpansion(vp, expandedSpec);
                framePatch[i] = expandTarget.index;
                i++;
                continue;
            }

            // 3. No existing patch can hold or expand to this frame: start a new bounded patch.
            if (builders.size() >= drivingMaxPatchCount) {
                return PlanResult.fail(FailureReason.EXTENT_TOO_LARGE,
                        "journey requires more than " + cfg.maxPatchCount + " patches");
            }
            PatchBuilder created = new PatchBuilder(builders.size(), vp, cfg.pixelRatio);
            if (!fitsPatchCaps(created.spec, cfg)) {
                if (created.spec.snapshotWidthPx > MAX_SNAPSHOT_DIM_PX
                        || created.spec.snapshotHeightPx > MAX_SNAPSHOT_DIM_PX
                        || created.spec.north > MAX_LATITUDE
                        || created.spec.south < MIN_LATITUDE) {
                    return PlanResult.failNonBudget(FailureReason.EXTENT_TOO_LARGE,
                            "patch exceeds hard dimension or latitude cap");
                }
                if (created.spec.estimatedBytes > MAX_ATLAS_BYTES) {
                    return PlanResult.failNonBudget(FailureReason.MEMORY_LIMIT,
                            "patch exceeds hard single-snapshot memory cap");
                }
                return PlanResult.fail(FailureReason.EXTENT_TOO_LARGE, "patch exceeds dimension cap");
            }
            if (totalBytes + created.spec.estimatedBytes > drivingMaxTotalBytes) {
                return PlanResult.fail(FailureReason.MEMORY_LIMIT,
                        "patch memory exceeds " + cfg.maxTotalBytes + " bytes");
            }
            totalBytes += created.spec.estimatedBytes;
            framePatch[i] = created.index;

            int j = i + 1;
            while (j < animationFrames) {
                Viewport next = viewports[j];
                // Stop before a frame already covered by an earlier patch so we do not bloat this one.
                if (findBestContaining(builders, next) != null) {
                    break;
                }
                if (created.containsInner(next)) {
                    framePatch[j] = created.index;
                    j++;
                    continue;
                }
                PatchSpec trial = created.tryExpandSpec(next, cfg);
                if (trial == null) break;
                long delta = trial.estimatedBytes - created.spec.estimatedBytes;
                if (totalBytes + delta > drivingMaxTotalBytes) break;
                totalBytes += delta;
                created.applyExpansion(next, trial);
                framePatch[j] = created.index;
                j++;
            }
            builders.add(created);
            i = j;
        }

        // Tail frames stay associated with the arrival Follow patch for optional aligned detail blending.
        int arrivalPatchIdx = framePatch[animationFrames - 1];
        for (int f = animationFrames; f < totalFrames; f++) {
            framePatch[f] = arrivalPatchIdx;
        }

        List<PatchSpec> patches = new ArrayList<>(builders.size());
        for (PatchBuilder builder : builders) {
            patches.add(builder.spec);
        }

        // Verify every assigned driving frame is strictly covered by its materialized patch.
        for (int f = 0; f < animationFrames; f++) {
            Viewport vp = viewports[f];
            PatchSpec assigned = patches.get(framePatch[f]);
            if (!assigned.containsWorldRect(vp.worldLeft, vp.worldTop, vp.worldRight, vp.worldBottom)) {
                return PlanResult.fail(FailureReason.COVERAGE_MISMATCH,
                        "planned patch does not cover frame " + f);
            }
        }

        PatchSpec endingWithIndex = separateEndingSpec != null
                ? new PatchSpec(patches.size(), separateEndingSpec.worldLeft,
                separateEndingSpec.worldTop, separateEndingSpec.worldRight,
                separateEndingSpec.worldBottom, separateEndingSpec.worldSizePx,
                separateEndingSpec.pixelRatio)
                : null;
        return PlanResult.ok(new Plan(patches, endingWithIndex, framePatch, viewports,
                endingProgress, endingBytes, totalBytes + endingBytes, false, cfg, profile));
    }

    @Nullable
    private static PatchBuilder findBestContaining(List<PatchBuilder> builders, Viewport vp) {
        PatchBuilder best = null;
        double bestMargin = Double.NEGATIVE_INFINITY;
        for (PatchBuilder builder : builders) {
            if (!builder.containsInner(vp)) continue;
            double margin = builder.minMarginPx(vp);
            if (margin > bestMargin) {
                bestMargin = margin;
                best = builder;
            }
        }
        return best;
    }

    /**
     * Checks capture-time patch-count and total-byte budgets against the selected plan config.
     * Returns null when adding {@code nextPatchBytes} fits inside the active budget.
     */
    @Nullable
    static FailureReason validateCaptureBudget(int capturedCount, long capturedBytes,
                                               long nextPatchBytes,
                                               @Nullable PlannerConfig config) {
        PlannerConfig cfg = config != null ? config : DEFAULT_CONFIG;
        if (capturedCount < 0 || capturedBytes < 0L || nextPatchBytes < 0L) {
            return FailureReason.INVALID_SNAPSHOT;
        }
        if (capturedCount + 1 > cfg.maxPatchCount) {
            return FailureReason.EXTENT_TOO_LARGE;
        }
        if (capturedBytes > cfg.maxTotalBytes - nextPatchBytes) {
            return FailureReason.MEMORY_LIMIT;
        }
        return null;
    }

    /**
     * Strictly validates a captured patch bitmap and its measured bounds against the planned
     * scale, aspect ratio, and every assigned frame viewport. Returns null when valid.
     */
    @Nullable
    static FailureReason validateCapturedPatch(PatchSpec spec, @Nullable Bitmap bitmap,
                                               @Nullable double[] measuredBounds,
                                               List<Viewport> assignedViewports) {
        return validateCapturedPatch(spec, bitmap, measuredBounds, assignedViewports,
                DEFAULT_CONFIG);
    }

    @Nullable
    static FailureReason validateCapturedPatch(PatchSpec spec, @Nullable Bitmap bitmap,
                                               @Nullable double[] measuredBounds,
                                               List<Viewport> assignedViewports,
                                               @Nullable PlannerConfig config) {
        PlannerConfig cfg = config != null ? config : DEFAULT_CONFIG;
        if (spec == null || bitmap == null || bitmap.isRecycled()) {
            return FailureReason.INVALID_SNAPSHOT;
        }
        int bmpW = bitmap.getWidth();
        int bmpH = bitmap.getHeight();
        if (bmpW <= 0 || bmpH <= 0) {
            return FailureReason.INVALID_SNAPSHOT;
        }
        int maxDim = Math.min(cfg.maxAtlasDimPx, MAX_SNAPSHOT_DIM_PX);
        if (bmpW > maxDim || bmpH > maxDim) {
            return FailureReason.EXTENT_TOO_LARGE;
        }
        long bmpBytes = (long) bmpW * (long) bmpH * BYTES_PER_PIXEL;
        long maxSingleBytes = Math.min(Math.min(cfg.maxAtlasBytes, MAX_ATLAS_BYTES),
                cfg.maxTotalBytes);
        if (bmpBytes > maxSingleBytes) {
            return FailureReason.MEMORY_LIMIT;
        }
        if (measuredBounds == null || measuredBounds.length < 4) {
            return FailureReason.INVALID_SNAPSHOT;
        }
        double south = measuredBounds[0];
        double west = measuredBounds[1];
        double north = measuredBounds[2];
        double east = measuredBounds[3];
        if (!isFinite(south) || !isFinite(west) || !isFinite(north) || !isFinite(east)) {
            return FailureReason.INVALID_SNAPSHOT;
        }
        if (!(north > south && east > west)) {
            return FailureReason.INVALID_SNAPSHOT;
        }
        if (north > 85.1d || south < -85.1d) {
            return FailureReason.UNSUPPORTED_LATITUDE;
        }
        if (east - west >= 180d) {
            return FailureReason.COVERAGE_MISMATCH;
        }

        // Verify scale matches target native scale on both axes (rejects zoomed fallbacks).
        double targetWorldPx = spec.worldSizePx * spec.pixelRatio;
        double measuredWorldW = (east - west) / 360d * targetWorldPx;
        double measuredWorldH = (mercY(north) - mercY(south)) / (2d * Math.PI) * targetWorldPx;
        if (measuredWorldW <= 0d || measuredWorldH <= 0d) {
            return FailureReason.INVALID_SNAPSHOT;
        }
        double scaleX = bmpW / measuredWorldW;
        double scaleY = bmpH / measuredWorldH;
        if (scaleX < MIN_SCALE_RATIO || scaleX > MAX_SCALE_RATIO
                || scaleY < MIN_SCALE_RATIO || scaleY > MAX_SCALE_RATIO) {
            return FailureReason.COVERAGE_MISMATCH;
        }
        double aspectError = Math.abs(scaleX - scaleY) / Math.max(scaleX, scaleY);
        if (aspectError > MAX_ASPECT_ERROR) {
            return FailureReason.COVERAGE_MISMATCH;
        }

        // Verify complete coverage of every frame assigned to this patch (no blank strips).
        if (assignedViewports != null) {
            for (Viewport vp : assignedViewports) {
                RectF crop = cropRectForViewport(measuredBounds, bmpW, bmpH, vp.bounds);
                if (crop.left < 0f || crop.top < 0f || crop.right > bmpW || crop.bottom > bmpH) {
                    return FailureReason.COVERAGE_MISMATCH;
                }
            }
        }
        return null;
    }

    private static boolean isFinite(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value);
    }
}
