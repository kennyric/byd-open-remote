package com.bydwatch.companion.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.bydwatch.companion.model.RoutedJourney;

/**
 * Lightweight, allocation-free canvas overlay that draws only the incremental live head of the
 * Follow car trail between the latest throttled MapLibre base commit and the current vsync pose.
 *
 * <p>Sits strictly between {@code MapView} and the HUD pills/sheet so it never obscures controls.
 * Projection matches {@link FollowCamera#resolvePreviewViewport} exactly using the same clamped
 * viewport padding and bounds passed to {@link MapSurface#setFollowCamera}. Styling matches the
 * MapLibre active trail head ({@code 4.5dp} core, {@code 11.0dp} white casing, round caps/joins).
 */
public final class FollowTrailTipView extends View {

    /** Matches {@link MapLibreMapSurface} TRAIL_RECORDED constant. */
    static final int TRAIL_RECORDED = 0xFF1E8E63;
    /** Matches {@link MapLibreMapSurface} base line widths (in dp). */
    static final float BASE_CORE_WIDTH_DP = 4.5f;
    static final float BASE_CASING_WIDTH_DP = 8.5f;
    /** Head freshness matches the newest committed segment on the active leg. */
    static final float HEAD_FRESHNESS = 1.0f;
    /**
     * Clip radius around the car marker center (in dp). Matches the inside of the 13dp opaque
     * white car disc while leaving the 9dp emerald car dot untouched, avoiding a stripe across the
     * car icon and absorbing tiny inter-thread compositor delta inside the white ring.
     */
    static final float CAR_DISC_CLIP_RADIUS_DP = 11.5f;
    /** Hard cap on live tip vertices between two 50 ms base commits. */
    static final int MAX_TIP_POINTS = 64;

    enum UpdateStatus {
        UPDATED,
        EMPTY,
        OVERFLOW
    }

    /**
     * Pure-Java tip buffer and handoff state tracker so unit tests can exercise anchor ownership,
     * corners, gaps, missing coordinates, overflow, and resets without Android rendering.
     */
    static final class TipState {
        @Nullable
        private RoutedJourney baseJourney;
        private double baseMomentSec;
        private boolean hasBase;

        private final double[] latLng = new double[MAX_TIP_POINTS * 2];
        private int pointCount;
        private double liveMomentSec;
        private double carLat;
        private double carLng;
        private final double[] viewportBounds = new double[4];
        private int padLeft;
        private int padTop;
        private int visibleWidth;
        private int visibleHeight;
        private float density = 1f;
        private boolean hasViewport;
        private boolean drawnChanged;

        boolean hasBase() {
            return hasBase;
        }

        double baseMomentSec() {
            return baseMomentSec;
        }

        @Nullable
        RoutedJourney baseJourney() {
            return baseJourney;
        }

        int pointCount() {
            return pointCount;
        }

        double[] latLngBuffer() {
            return latLng;
        }

        double liveMomentSec() {
            return liveMomentSec;
        }

        double carLat() {
            return carLat;
        }

        double carLng() {
            return carLng;
        }

        double[] viewportBounds() {
            return viewportBounds;
        }

        int padLeft() {
            return padLeft;
        }

        int padTop() {
            return padTop;
        }

        int visibleWidth() {
            return visibleWidth;
        }

        int visibleHeight() {
            return visibleHeight;
        }

        float density() {
            return density;
        }

        boolean hasDrawableTip() {
            return hasViewport && pointCount >= 2 && visibleWidth > 0 && visibleHeight > 0;
        }

        /** Consumes and clears whether the rendered output changed since the previous call. */
        boolean consumeChanged() {
            boolean changed = drawnChanged;
            drawnChanged = false;
            return changed;
        }

        void onBaseTrailCommitted(@Nullable RoutedJourney journey, double committedMomentSec) {
            if (journey == null || !Double.isFinite(committedMomentSec)) {
                resetAll();
                return;
            }
            boolean sameJourney = baseJourney == journey;
            baseJourney = journey;
            baseMomentSec = committedMomentSec;
            hasBase = true;
            if (!sameJourney || liveMomentSec <= committedMomentSec) {
                clearTipOnly();
            }
        }

        UpdateStatus update(@Nullable RoutedJourney active,
                            double momentSec,
                            double liveCarLat,
                            double liveCarLng,
                            @Nullable FollowCamera.Viewport vp,
                            int padLeftPx,
                            int padTopPx,
                            float displayDensity) {
            if (!hasBase || active == null || active != baseJourney || vp == null
                    || !Double.isFinite(momentSec)
                    || !isValidCoord(liveCarLat, liveCarLng)
                    || vp.bounds == null || vp.bounds.length < 4
                    || vp.widthPx <= 0 || vp.heightPx <= 0
                    || !Double.isFinite(vp.bounds[0]) || !Double.isFinite(vp.bounds[1])
                    || !Double.isFinite(vp.bounds[2]) || !Double.isFinite(vp.bounds[3])) {
                clearTipOnly();
                return UpdateStatus.EMPTY;
            }

            int prevCount = pointCount;
            boolean prevHasViewport = hasViewport;
            double prevCarLat = carLat;
            double prevCarLng = carLng;
            double prevLiveMoment = liveMomentSec;
            int prevPadL = padLeft;
            int prevPadT = padTop;
            int prevW = visibleWidth;
            int prevH = visibleHeight;
            double b0 = viewportBounds[0], b1 = viewportBounds[1];
            double b2 = viewportBounds[2], b3 = viewportBounds[3];

            int written = active.copyLiveTipSubpath(baseMomentSec, momentSec, latLng, MAX_TIP_POINTS);
            if (written < 0) {
                clearTipOnly();
                return UpdateStatus.OVERFLOW;
            }
            if (written < 2) {
                clearTipOnly();
                return UpdateStatus.EMPTY;
            }

            // Lock the tip endpoint bit-for-bit to the exact car pose passed to renderPose.
            latLng[(written - 1) * 2] = liveCarLat;
            latLng[(written - 1) * 2 + 1] = liveCarLng;

            pointCount = written;
            liveMomentSec = momentSec;
            carLat = liveCarLat;
            carLng = liveCarLng;
            viewportBounds[0] = vp.bounds[0];
            viewportBounds[1] = vp.bounds[1];
            viewportBounds[2] = vp.bounds[2];
            viewportBounds[3] = vp.bounds[3];
            padLeft = padLeftPx;
            padTop = padTopPx;
            visibleWidth = vp.widthPx;
            visibleHeight = vp.heightPx;
            density = displayDensity > 0f ? displayDensity : 1f;
            hasViewport = true;

            if (!prevHasViewport || prevCount != written
                    || Double.compare(prevLiveMoment, momentSec) != 0
                    || Double.compare(prevCarLat, liveCarLat) != 0
                    || Double.compare(prevCarLng, liveCarLng) != 0
                    || prevPadL != padLeftPx || prevPadT != padTopPx
                    || prevW != vp.widthPx || prevH != vp.heightPx
                    || Double.compare(b0, vp.bounds[0]) != 0
                    || Double.compare(b1, vp.bounds[1]) != 0
                    || Double.compare(b2, vp.bounds[2]) != 0
                    || Double.compare(b3, vp.bounds[3]) != 0) {
                drawnChanged = true;
            }
            return UpdateStatus.UPDATED;
        }

        void clearTipOnly() {
            if (pointCount > 0 || hasViewport) {
                drawnChanged = true;
            }
            pointCount = 0;
            hasViewport = false;
            liveMomentSec = 0d;
        }

        void resetAll() {
            clearTipOnly();
            baseJourney = null;
            baseMomentSec = 0d;
            hasBase = false;
        }

        private static boolean isValidCoord(double lat, double lng) {
            return Double.isFinite(lat) && Double.isFinite(lng)
                    && lat >= -90d && lat <= 90d
                    && lng >= -180d && lng <= 180d;
        }
    }

    private final TipState state = new TipState();
    private final Paint casingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tipPath = new Path();
    private final Path carClipPath = new Path();

    public FollowTrailTipView(Context context) {
        this(context, null);
    }

    public FollowTrailTipView(Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public FollowTrailTipView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        initPaints();
    }

    private void initPaints() {
        casingPaint.setStyle(Paint.Style.STROKE);
        casingPaint.setStrokeCap(Paint.Cap.ROUND);
        casingPaint.setStrokeJoin(Paint.Join.ROUND);
        casingPaint.setColor(Color.WHITE);
        casingPaint.setAlpha(TimelapseExporter.trailCasingAlpha(HEAD_FRESHNESS));

        corePaint.setStyle(Paint.Style.STROKE);
        corePaint.setStrokeCap(Paint.Cap.ROUND);
        corePaint.setStrokeJoin(Paint.Join.ROUND);
        corePaint.setColor(TRAIL_RECORDED);
        corePaint.setAlpha(TimelapseExporter.trailCoreAlpha(HEAD_FRESHNESS));
    }

    TipState stateForTesting() {
        return state;
    }

    void onBaseTrailCommitted(@Nullable RoutedJourney journey, double committedMomentSec) {
        state.onBaseTrailCommitted(journey, committedMomentSec);
        syncVisibilityAndInvalidate();
    }

    /**
     * Updates the live tip from the current vsync pose.
     *
     * @return {@code true} normally, or {@code false} when the subpath overflowed
     *         {@link #MAX_TIP_POINTS} and the caller should immediately flush the base trail so
     *         every corner is preserved without unbounded allocation.
     */
    boolean updateTip(@Nullable RoutedJourney active,
                      double momentSec,
                      double carLat,
                      double carLng,
                      @Nullable FollowCamera.Viewport vp,
                      int padLeftPx,
                      int padTopPx,
                      float displayDensity) {
        UpdateStatus status = state.update(
                active, momentSec, carLat, carLng, vp, padLeftPx, padTopPx, displayDensity);
        syncVisibilityAndInvalidate();
        return status != UpdateStatus.OVERFLOW;
    }

    void clearTip() {
        state.clearTipOnly();
        syncVisibilityAndInvalidate();
    }

    void reset() {
        state.resetAll();
        syncVisibilityAndInvalidate();
    }

    private void syncVisibilityAndInvalidate() {
        boolean drawable = state.hasDrawableTip();
        boolean changed = state.consumeChanged();
        int desiredVisibility = drawable ? VISIBLE : GONE;
        if (getVisibility() != desiredVisibility) {
            setVisibility(desiredVisibility);
        }
        if (drawable && changed) {
            invalidate();
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (!state.hasDrawableTip()) return;

        int count = state.pointCount();
        double[] coords = state.latLngBuffer();
        double[] bounds = state.viewportBounds();
        int padL = state.padLeft();
        int padT = state.padTop();
        int visW = state.visibleWidth();
        int visH = state.visibleHeight();
        float d = state.density();

        double south = bounds[0];
        double west = bounds[1];
        double north = bounds[2];
        double east = bounds[3];
        double midLng = (west + east) * 0.5d;
        double mercNorth = FollowCamera.mercY(north);
        double mercSouth = FollowCamera.mercY(south);
        double lonSpan = Math.max(1e-12d, east - west);
        double mercSpan = Math.max(1e-12d, mercNorth - mercSouth);

        tipPath.rewind();
        for (int i = 0; i < count; i++) {
            double lat = coords[i * 2];
            double lng = coords[i * 2 + 1];
            double uLng = FollowCamera.unwrapLng(lng, midLng);
            float x = padL + (float) ((uLng - west) / lonSpan * visW);
            float y = padT + (float) ((mercNorth - FollowCamera.mercY(lat)) / mercSpan * visH);
            if (i == 0) {
                tipPath.moveTo(x, y);
            } else {
                tipPath.lineTo(x, y);
            }
        }

        double carLngUnwrapped = FollowCamera.unwrapLng(state.carLng(), midLng);
        float carX = padL + (float) ((carLngUnwrapped - west) / lonSpan * visW);
        float carY = padT + (float) ((mercNorth - FollowCamera.mercY(state.carLat())) / mercSpan * visH);

        carClipPath.rewind();
        carClipPath.addCircle(carX, carY, CAR_DISC_CLIP_RADIUS_DP * d, Path.Direction.CW);

        casingPaint.setStrokeWidth(
                TimelapseExporter.trailCasingWidth(BASE_CASING_WIDTH_DP, HEAD_FRESHNESS) * d);
        corePaint.setStrokeWidth(
                TimelapseExporter.trailCoreWidth(BASE_CORE_WIDTH_DP, HEAD_FRESHNESS) * d);

        int save = canvas.save();
        canvas.clipOutPath(carClipPath);
        canvas.drawPath(tipPath, casingPaint);
        canvas.drawPath(tipPath, corePaint);
        canvas.restoreToCount(save);
    }
}
