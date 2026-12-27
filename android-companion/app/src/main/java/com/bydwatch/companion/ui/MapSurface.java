package com.bydwatch.companion.ui;

import android.graphics.Bitmap;
import android.os.Bundle;

import androidx.annotation.Nullable;

import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.data.ConfigStore;

import java.util.List;

/**
 * The only map-engine seam in the app.
 *
 * <p>Everything the journey feature knows about a map goes through this interface, so swapping
 * engines means writing one implementation and changing one line in {@link LocationMapActivity}.
 * Nothing else in the feature may import the engine.
 */
public interface MapSurface {

    /** Neighbourhood zoom for the Controls mini map: streets and labels visible at 160dp. */
    double PREVIEW_ZOOM = 15.0d;

    /** Area-identifying zoom for the full map when it opens on a single point. */
    double CONTEXT_ZOOM = 14.5d;

    /** Locate/refresh zoom ceiling: pan to the car without tightening closer than this. */
    double LOCATE_ZOOM = 15.0d;

    /** Debug zoom strip bounds and step. */
    float DEBUG_ZOOM_MIN = 10.0f;
    float DEBUG_ZOOM_MAX = 19.0f;
    float DEBUG_ZOOM_STEP = 0.5f;

    /** Debug strips exist only when the caller passes true (production passes BuildConfig.DEBUG). */
    static boolean debugZoomControlsEnabled(boolean debugEnabled) {
        return debugEnabled;
    }

    /** Snaps to the 0.5 step and clamps to the debug strip bounds. */
    static float clampDebugZoom(float zoom) {
        float snapped = Math.round(zoom * 2f) / 2f;
        return clampDebugZoomRange(snapped);
    }

    /** Bounds-only clamp, used when reading a possibly hand-edited debug preference. */
    static float clampDebugZoomRange(float zoom) {
        return Math.max(DEBUG_ZOOM_MIN, Math.min(DEBUG_ZOOM_MAX, zoom));
    }

    static float effectivePreviewZoom(@Nullable ConfigStore configStore) {
        return effectivePreviewZoom(configStore, BuildConfig.DEBUG);
    }

    static float effectivePreviewZoom(@Nullable ConfigStore configStore, boolean debugEnabled) {
        if (debugZoomControlsEnabled(debugEnabled) && configStore != null) {
            float value = configStore.getDebugPreviewZoom();
            if (value > 0f) return clampDebugZoomRange(value);
        }
        return (float) PREVIEW_ZOOM;
    }

    static float effectiveContextZoom(@Nullable ConfigStore configStore) {
        return effectiveContextZoom(configStore, BuildConfig.DEBUG);
    }

    static float effectiveContextZoom(@Nullable ConfigStore configStore, boolean debugEnabled) {
        if (debugZoomControlsEnabled(debugEnabled) && configStore != null) {
            float value = configStore.getDebugContextZoom();
            if (value > 0f) return clampDebugZoomRange(value);
        }
        return (float) CONTEXT_ZOOM;
    }

    /** Prepares the map. Called once, after the view is inflated and after {@link #onCreate}. */
    void init();

    /** Places the car pin. {@code headingDeg} is degrees clockwise from north, or null. */
    void setCar(double lat, double lng, Double headingDeg);

    default void setCar(double lat, double lng, Double headingDeg, float opacity) {
        setCar(lat, lng, headingDeg);
    }

    /** Places the phone's own position as a separate, quieter dot. */
    void setUserLocation(double lat, double lng);

    /**
     * Draws the driven trail. Points before {@code inferredFromIndex} are recorded (solid), the rest
     * are inferred from a route lookup (dashed). Pass a negative index for "all recorded".
     */
    void setRoute(List<Point> points, int inferredFromIndex);

    /**
     * Draws the fading comet trail exactly as the timelapse export draws it: already bucketed by
     * freshness, so ghost history recedes instead of drawing one flat line.
     */
    default void setFadingTrail(List<TrailSegment> segments, List<Point> stops) {
    }

    /** Frames the given points: a single point at {@link #CONTEXT_ZOOM}, or a bounds fit. */
    void fit(List<Point> points);

    /**
     * Frames a single point at an explicit zoom. Multi-point lists still use the route/bounds fit
     * (with its street-zoom cap); only the single-point branches use {@code zoom}.
     */
    void fitFocus(List<Point> points, double zoom);

    /** Glides the camera to a point, clamping zoom to at most {@link #LOCATE_ZOOM}. */
    void animateTo(double lat, double lng);

    /** Puts the point under the camera immediately, clamping zoom to at most {@link #LOCATE_ZOOM}. */
    void centerOn(double lat, double lng);

    /**
     * Places the camera immediately north-up with zero tilt at an exact target and zoom without
     * mutating viewport padding. Used by Follow car playback and scrubbing.
     */
    default void setFollowCamera(double targetLat, double targetLng, double zoom) {}

    /**
     * Insets the camera so points land in the part of the map the user can actually see, not under
     * the header or the bottom sheet. Applied by the next {@link #fit(List)}.
     */
    void setViewportPadding(int left, int top, int right, int bottom);

    /** Renders the current view for the timelapse exporter. */
    void snapshot(SnapshotCallback callback);

    /**
     * Renders an exact region at export resolution. The callback receives the bitmap and the
     * {@code {south, west, north, east}} it actually covers, which the exporter needs because a
     * snapshot may be padded beyond the requested region.
     */
    default void captureExportSnapshot(double south, double west, double north, double east,
                                       int logicalWidth, int logicalHeight, float pixelRatio,
                                       ExportSnapshotCallback callback) {
        snapshot(bitmap -> callback.onSnapshot(bitmap, visibleBounds()));
    }

    /**
     * Strict region capture that never falls back to the live map view. Rejects invalid regions,
     * missing style readiness, antimeridian crossings, or snapshot errors via {@code onError}.
     */
    default void captureStrictExportSnapshot(double south, double west, double north, double east,
                                             int logicalWidth, int logicalHeight, float pixelRatio,
                                             boolean showAttribution,
                                             StrictExportSnapshotCallback callback) {
        callback.onError("unsupported");
    }

    /** Cancels any in-flight export snapshotter safely. */
    default void cancelExportSnapshot() {}

    /** Shows or hides map markers and route polylines (used to capture a clean snapshot). */
    void setOverlaysVisible(boolean visible);

    /** Visible map rectangle as {@code {south, west, north, east}}; null before the map is ready. */
    double[] visibleBounds();

    /** Current zoom, so a gesture can apply a relative change without the engine leaking out. */
    double zoomLevel();

    void setZoom(double zoom);

    void onCreate(Bundle savedInstanceState);

    void onStart();

    void onResume();

    void onPause();

    void onDestroy();

    final class Point {
        public final double lat;
        public final double lng;

        public Point(double lat, double lng) {
            this.lat = lat;
            this.lng = lng;
        }
    }

    /** One contiguous run of the trail at a single freshness level. */
    final class TrailSegment {
        public final List<Point> points;
        public final float freshness;

        public TrailSegment(List<Point> points, float freshness) {
            this.points = points;
            this.freshness = freshness;
        }
    }

    interface SnapshotCallback {
        void onBitmap(Bitmap bitmap);
    }

    /** An export-resolution snapshot plus the bounds it really covers. */
    interface ExportSnapshotCallback {
        void onSnapshot(Bitmap bitmap, double[] bounds);
    }

    /** Strict export snapshot result without live-map fallback. */
    interface StrictExportSnapshotCallback {
        void onSnapshot(Bitmap bitmap, double[] bounds);

        void onError(String reason);
    }
}
