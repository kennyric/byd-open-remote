package com.bydwatch.companion.ui;

import android.os.Bundle;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Locks the three zoom levels numerically: the Controls preview, the full map's single-point
 * open, and the unchanged street-zoom cap for route/bounds fitting.
 */
@RunWith(RobolectricTestRunner.class)
public class MapZoomTest {

    @Test
    public void previewZoomIsNeighbourhoodLevel() {
        assertEquals(15.0d, MapSurface.PREVIEW_ZOOM, 1e-9);
    }

    @Test
    public void contextZoomIsAreaLevel() {
        assertEquals(14.5d, MapSurface.CONTEXT_ZOOM, 1e-9);
    }

    @Test
    public void fullMapSinglePointOpenUsesLocateZoom() {
        RecordingSurface surface = new RecordingSurface();
        LocationMapActivity.fitSinglePoint(surface, -6.2d, 106.8d);

        assertNotNull(surface.lastFitPoints);
        assertEquals(1, surface.lastFitPoints.size());
        assertEquals(MapSurface.LOCATE_ZOOM, surface.lastFitZoom, 1e-9);
        assertEquals(-6.2d, surface.lastFitPoints.get(0).lat, 1e-9);
        assertEquals(106.8d, surface.lastFitPoints.get(0).lng, 1e-9);
    }

    @Test
    public void locateZoomNeverTightensPastFifteenButKeepsZoomedOutViews() {
        assertEquals(15.0d, MapLibreMapSurface.locateZoom(17.0d), 1e-9);
        assertEquals(13.0d, MapLibreMapSurface.locateZoom(13.0d), 1e-9);
        assertEquals(15.0d, MapLibreMapSurface.locateZoom(15.0d), 1e-9);
        assertEquals(15.0d, MapLibreMapSurface.locateZoom(0.0d), 1e-9);
    }

    @Test
    public void routeFitIsStillCappedByStreetZoom() {
        assertEquals(16.5d, MapLibreMapSurface.streetZoom(1f), 1e-9);

        float density = 420f / 160f;
        double street = MapLibreMapSurface.streetZoom(density);
        assertTrue("420dpi street zoom should be above 17: " + street, street > 17.0d);
        assertEquals(street, MapLibreMapSurface.capRouteZoom(20.0d, density), 1e-9);
        assertEquals("a route already below the cap keeps its own zoom",
                12.0d, MapLibreMapSurface.capRouteZoom(12.0d, density), 1e-9);
    }

    private static final class RecordingSurface implements MapSurface {
        List<Point> lastFitPoints;
        double lastFitZoom = Double.NaN;

        @Override
        public void init() {
        }

        @Override
        public void setCar(double lat, double lng, Double headingDeg) {
        }

        @Override
        public void setUserLocation(double lat, double lng) {
        }

        @Override
        public void setRoute(List<Point> points, int inferredFromIndex) {
        }

        @Override
        public void fit(List<Point> points) {
            lastFitPoints = points;
            lastFitZoom = Double.NaN;
        }

        @Override
        public void fitFocus(List<Point> points, double zoom) {
            lastFitPoints = points;
            lastFitZoom = zoom;
        }

        @Override
        public void animateTo(double lat, double lng) {
        }

        @Override
        public void centerOn(double lat, double lng) {
        }

        @Override
        public void setViewportPadding(int left, int top, int right, int bottom) {
        }

        @Override
        public void snapshot(SnapshotCallback callback) {
        }

        @Override
        public void setOverlaysVisible(boolean visible) {
        }

        @Override
        public double[] visibleBounds() {
            return null;
        }

        @Override
        public double zoomLevel() {
            return 0d;
        }

        @Override
        public void setZoom(double zoom) {
        }

        @Override
        public void onCreate(Bundle savedInstanceState) {
        }

        @Override
        public void onStart() {
        }

        @Override
        public void onResume() {
        }

        @Override
        public void onPause() {
        }

        @Override
        public void onDestroy() {
        }
    }
}
