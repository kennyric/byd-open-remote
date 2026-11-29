package com.bydwatch.companion.ui;

import android.graphics.Bitmap;
import android.os.Bundle;

import java.util.List;

/**
 * The only map-engine seam in the app.
 *
 * <p>Everything the journey feature knows about a map goes through this interface, so swapping
 * engines means writing one implementation and changing one line in {@link LocationMapActivity}.
 * Nothing else in the feature may import the engine.
 */
public interface MapSurface {

    /** Prepares the map. Called once, after the view is inflated and after {@link #onCreate}. */
    void init();

    /** Places the car pin. {@code headingDeg} is degrees clockwise from north, or null. */
    void setCar(double lat, double lng, Double headingDeg);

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

    /** Frames the given points, or the single point at street zoom. */
    void fit(List<Point> points);

    /** Glides the camera to a point at street zoom, however far the user has panned away. */
    void animateTo(double lat, double lng);

    /** Puts the point under the camera immediately, keeping the current zoom — the follow-cam. */
    void centerOn(double lat, double lng);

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
}
