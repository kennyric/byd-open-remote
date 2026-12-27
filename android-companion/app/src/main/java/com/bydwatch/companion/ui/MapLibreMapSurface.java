package com.bydwatch.companion.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Bundle;

import androidx.annotation.Nullable;

import com.bydwatch.companion.data.LocationStore;
import com.bydwatch.companion.model.LocationMath;

import org.maplibre.android.MapLibre;
import org.maplibre.android.annotations.IconFactory;
import org.maplibre.android.annotations.Marker;
import org.maplibre.android.annotations.MarkerOptions;
import org.maplibre.android.annotations.Polyline;
import org.maplibre.android.annotations.PolylineOptions;
import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdate;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.geometry.LatLngBounds;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;
import org.maplibre.android.snapshotter.MapSnapshot;
import org.maplibre.android.snapshotter.MapSnapshotter;
import org.maplibre.android.style.expressions.Expression;
import org.maplibre.android.style.layers.CircleLayer;
import org.maplibre.android.style.layers.LineLayer;
import org.maplibre.android.style.layers.Property;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.geojson.Feature;
import org.maplibre.geojson.FeatureCollection;
import org.maplibre.geojson.LineString;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * MapLibre implementation of {@link MapSurface}: vector tiles from OpenFreeMap, so labels stay crisp
 * at any screen density and at any zoom instead of being upscaled rasters.
 *
 * <p>No API key: the style is a public JSON document, and attribution stays on as the licence asks.
 */
public final class MapLibreMapSurface implements MapSurface, LocationMiniMapController.MiniMap {

    private static final String STYLE_URL = "https://tiles.openfreemap.org/styles/bright";
    private static final int TRAIL_RECORDED = 0xFF1E8E63;
    private static final int TRAIL_INFERRED = 0xFFC98F2E;

    private static final String GHOST_TRAIL_SOURCE = "byd-trail-ghost-source";
    private static final String ACTIVE_TRAIL_SOURCE = "byd-trail-active-source";
    private static final String TRAIL_STOPS_SOURCE = "byd-trail-stops-source";

    private static final String GHOST_TRAIL_LAYER = "byd-trail-ghost-layer";
    private static final String ACTIVE_CASING_LAYER = "byd-trail-active-casing-layer";
    private static final String ACTIVE_CORE_LAYER = "byd-trail-active-core-layer";
    private static final String TRAIL_STOPS_LAYER = "byd-trail-stops-layer";

    private final MapView view;
    private final Context context;

    @Nullable
    private MapLibreMap map;
    private boolean styleLoaded;

    @Nullable
    private Marker carMarker;
    private int carAlpha = 255;
    @Nullable
    private Marker userMarker;
    @Nullable
    private Polyline recordedLine;
    @Nullable
    private Polyline inferredLine;

    @Nullable
    private GeoJsonSource ghostTrailSource;
    @Nullable
    private GeoJsonSource activeTrailSource;
    @Nullable
    private GeoJsonSource stopsSource;
    @Nullable
    private LineLayer ghostLayer;
    @Nullable
    private LineLayer activeCasingLayer;
    @Nullable
    private LineLayer activeCoreLayer;
    @Nullable
    private CircleLayer stopsLayer;

    private List<TrailSegment> fadingTrail = Collections.emptyList();
    private List<Point> fadingStops = Collections.emptyList();
    @Nullable
    private List<TrailSegment> lastUploadedTrail;
    @Nullable
    private List<Point> lastUploadedStops;
    private boolean ghostLayerPopulated;

    private boolean overlaysVisible = true;
    private boolean nonInteractive;

    private boolean hasCar;
    private double carLat;
    private double carLng;
    @Nullable
    private Double carHeading;

    private boolean hasUser;
    private double userLat;
    private double userLng;

    private final List<Point> route = new ArrayList<>();
    private int routeSplit = -1;

    @Nullable
    private List<Point> pendingFit;
    private double pendingFitZoom = CONTEXT_ZOOM;
    @Nullable
    private double[] pendingFollowCamera;

    @Nullable
    private MapSnapshotter activeSnapshotter;

    private int padLeft;
    private int padTop;
    private int padRight;
    private int padBottom;
    private int appliedPadLeft = -1;
    private int appliedPadTop = -1;
    private int appliedPadRight = -1;
    private int appliedPadBottom = -1;
    private boolean paddingReady;
    private boolean hasCompletedFirstFit;

    public MapLibreMapSurface(MapView view) {
        this.view = view;
        this.context = view.getContext().getApplicationContext();
    }

    /**
     * Must run before the layout is inflated: MapLibre's MapView constructor expects the SDK to be
     * initialised, so doing it after {@code setContentView} crashes on the first frame.
     */
    public static void initialize(Context context) {
        MapLibre.getInstance(context.getApplicationContext());
    }

    /**
     * Preview mode: all gestures off and no logo/compass chrome, while keeping the same
     * attribution the full map screen uses. Safe to call before the style is ready.
     */
    public void setNonInteractive(boolean nonInteractive) {
        this.nonInteractive = nonInteractive;
        applyNonInteractiveUi();
    }

    private void applyNonInteractiveUi() {
        if (map == null || !nonInteractive) return;
        map.getUiSettings().setAllGesturesEnabled(false);
        map.getUiSettings().setLogoEnabled(false);
        map.getUiSettings().setCompassEnabled(false);
        // The preview supplies its own credit line inside the card; the full map keeps the
        // standard attribution badge set in onMapReady().
        map.getUiSettings().setAttributionEnabled(false);
    }

    @Override
    public void init() {
        view.addOnLayoutChangeListener((v, left, top, right, bottom,
                                        oldLeft, oldTop, oldRight, oldBottom) -> {
            applyPadding();
            retryPendingFit();
        });
        view.addOnDidFinishRenderingFrameListener((fully, frameTime, frameRate) -> {
            applyPadding();
            retryPendingFit();
        });
        view.getMapAsync(this::onMapReady);
    }

    private void onMapReady(MapLibreMap ready) {
        map = ready;
        ready.getUiSettings().setCompassEnabled(false);
        ready.getUiSettings().setLogoEnabled(false);
        ready.getUiSettings().setAttributionEnabled(true);
        // The app supplies its own double-tap-drag gesture (MapGestures); the built-in one would fight it.
        ready.getUiSettings().setDoubleTapGesturesEnabled(false);
        applyNonInteractiveUi();
        applyPadding();
        ready.setStyle(new Style.Builder().fromUri(STYLE_URL), style -> {
            initTrailLayers(style);
            styleLoaded = true;
            applyPadding();
            redraw();
            retryPendingFit();
        });
    }

    @Override
    public void setUserLocation(double lat, double lng) {
        hasUser = true;
        userLat = lat;
        userLng = lng;
        redraw();
    }

    @Override
    public void setRoute(List<Point> points, int inferredFromIndex) {
        route.clear();
        if (points != null) route.addAll(points);
        routeSplit = inferredFromIndex;
        fadingTrail = Collections.emptyList();
        fadingStops = Collections.emptyList();
        redraw();
    }

    private void redraw() {
        if (map == null || !styleLoaded) return;
        if (!overlaysVisible) {
            clearOverlays();
            return;
        }
        redrawCar();
        redrawUser();
        redrawRoute();
        redrawFadingTrail();
    }

    /** Drops every annotation so a snapshot of the map has no frozen car pin or trail in it. */
    private void clearOverlays() {
        if (carMarker != null) {
            carMarker.remove();
            carMarker = null;
        }
        if (userMarker != null) {
            userMarker.remove();
            userMarker = null;
        }
        if (recordedLine != null) {
            recordedLine.remove();
            recordedLine = null;
        }
        if (inferredLine != null) {
            inferredLine.remove();
            inferredLine = null;
        }
        setTrailLayersVisible(false);
    }

    @Override
    public void setOverlaysVisible(boolean visible) {
        overlaysVisible = visible;
        setTrailLayersVisible(visible);
        if (!visible) {
            clearOverlays();
        } else {
            redraw();
        }
    }

    private void redrawCar() {
        if (!hasCar || map == null) return;
        LatLng position = new LatLng(carLat, carLng);
        if (carMarker == null) {
            carMarker = map.addMarker(new MarkerOptions()
                    .position(position)
                    .icon(IconFactory.getInstance(context).fromBitmap(carBitmap(carHeading))));
            return;
        }
        // Playback moves the pin ~20 times a second: move the marker, do not rebuild it.
        carMarker.setPosition(position);
    }

    /** Re-creates the pin only when the heading actually changed (a fresh probe, not a dribble). */
    @Override
    public void setCar(double lat, double lng, @Nullable Double headingDeg) {
        setCar(lat, lng, headingDeg, 1f);
    }

    @Override
    public void setCar(double lat, double lng, @Nullable Double headingDeg, float opacity) {
        int alpha = Math.round(255f * opacity);
        boolean headingChanged = !equalHeadings(carHeading, headingDeg) || alpha != carAlpha;
        carAlpha = alpha;
        hasCar = true;
        carLat = lat;
        carLng = lng;
        carHeading = headingDeg;
        if (!styleLoaded || map == null || !overlaysVisible) return;
        try {
            redrawCar();
            if (headingChanged && carMarker != null) {
                carMarker.setIcon(IconFactory.getInstance(context).fromBitmap(carBitmap(headingDeg)));
            }
        } catch (RuntimeException mapHiccup) {
            // A refresh landing during a style reload must not take the whole screen down.
            LocationStore.diag("[map] setCar failed: " + mapHiccup);
        }
    }

    private static boolean equalHeadings(@Nullable Double a, @Nullable Double b) {
        if (a == null || b == null) return a == b;
        // Angles wrap: 359° and 1° are two degrees apart, not 358.
        return Math.abs(LocationMath.shortestAngleDelta(a, b)) < 2.0d;
    }

    private void redrawUser() {
        if (userMarker != null) {
            userMarker.remove();
            userMarker = null;
        }
        if (!hasUser || map == null) return;
        userMarker = map.addMarker(new MarkerOptions()
                .position(new LatLng(userLat, userLng))
                .icon(IconFactory.getInstance(context).fromBitmap(userBitmap())));
    }

    private void redrawRoute() {
        if (recordedLine != null) {
            recordedLine.remove();
            recordedLine = null;
        }
        if (inferredLine != null) {
            inferredLine.remove();
            inferredLine = null;
        }
        if (map == null || route.size() < 2) return;
        int split = routeSplit < 0 ? route.size() : Math.min(routeSplit, route.size());
        recordedLine = map.addPolyline(new PolylineOptions()
                .addAll(toLatLng(route.subList(0, Math.max(2, split))))
                .color(TRAIL_RECORDED)
                .width(dp(4f)));
        if (split < route.size()) {
            // The annotations API has no dash support, so the inferred leg is drawn in amber; the
            // legend on the playback screen carries the "inferred" meaning.
            inferredLine = map.addPolyline(new PolylineOptions()
                    .addAll(toLatLng(route.subList(Math.max(0, split - 1), route.size())))
                    .color(TRAIL_INFERRED)
                    .width(dp(4f)));
        }
    }

    private void initTrailLayers(Style style) {
        try {
            if (style.getSource(GHOST_TRAIL_SOURCE) == null) {
                ghostTrailSource = new GeoJsonSource(GHOST_TRAIL_SOURCE,
                        FeatureCollection.fromFeatures(Collections.<Feature>emptyList()));
                style.addSource(ghostTrailSource);
            } else {
                ghostTrailSource = style.getSourceAs(GHOST_TRAIL_SOURCE);
            }
            if (style.getSource(ACTIVE_TRAIL_SOURCE) == null) {
                activeTrailSource = new GeoJsonSource(ACTIVE_TRAIL_SOURCE,
                        FeatureCollection.fromFeatures(Collections.<Feature>emptyList()));
                style.addSource(activeTrailSource);
            } else {
                activeTrailSource = style.getSourceAs(ACTIVE_TRAIL_SOURCE);
            }
            if (style.getSource(TRAIL_STOPS_SOURCE) == null) {
                stopsSource = new GeoJsonSource(TRAIL_STOPS_SOURCE,
                        FeatureCollection.fromFeatures(Collections.<Feature>emptyList()));
                style.addSource(stopsSource);
            } else {
                stopsSource = style.getSourceAs(TRAIL_STOPS_SOURCE);
            }

            if (style.getLayer(GHOST_TRAIL_LAYER) == null) {
                ghostLayer = new LineLayer(GHOST_TRAIL_LAYER, GHOST_TRAIL_SOURCE)
                        .withProperties(
                                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                                PropertyFactory.lineColor(TRAIL_RECORDED),
                                PropertyFactory.lineOpacity(Expression.get("coreOpacity")),
                                PropertyFactory.lineWidth(Expression.get("coreWidth")));
                style.addLayer(ghostLayer);
            } else {
                ghostLayer = style.getLayerAs(GHOST_TRAIL_LAYER);
            }
            if (style.getLayer(ACTIVE_CASING_LAYER) == null) {
                activeCasingLayer = new LineLayer(ACTIVE_CASING_LAYER, ACTIVE_TRAIL_SOURCE)
                        .withProperties(
                                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                                PropertyFactory.lineColor(Color.WHITE),
                                PropertyFactory.lineOpacity(Expression.get("casingOpacity")),
                                PropertyFactory.lineWidth(Expression.get("casingWidth")));
                style.addLayer(activeCasingLayer);
            } else {
                activeCasingLayer = style.getLayerAs(ACTIVE_CASING_LAYER);
            }
            if (style.getLayer(ACTIVE_CORE_LAYER) == null) {
                activeCoreLayer = new LineLayer(ACTIVE_CORE_LAYER, ACTIVE_TRAIL_SOURCE)
                        .withProperties(
                                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                                PropertyFactory.lineColor(TRAIL_RECORDED),
                                PropertyFactory.lineOpacity(Expression.get("coreOpacity")),
                                PropertyFactory.lineWidth(Expression.get("coreWidth")));
                style.addLayer(activeCoreLayer);
            } else {
                activeCoreLayer = style.getLayerAs(ACTIVE_CORE_LAYER);
            }
            if (style.getLayer(TRAIL_STOPS_LAYER) == null) {
                stopsLayer = new CircleLayer(TRAIL_STOPS_LAYER, TRAIL_STOPS_SOURCE)
                        .withProperties(
                                PropertyFactory.circleRadius(5.5f),
                                PropertyFactory.circleColor(0xFF2E3D37),
                                PropertyFactory.circleOpacity(0.8f),
                                PropertyFactory.circleStrokeWidth(2.2f),
                                PropertyFactory.circleStrokeColor(Color.WHITE));
                style.addLayer(stopsLayer);
            } else {
                stopsLayer = style.getLayerAs(TRAIL_STOPS_LAYER);
            }

            setTrailLayersVisible(overlaysVisible);
            lastUploadedTrail = null;
            lastUploadedStops = null;
            ghostLayerPopulated = false;
        } catch (RuntimeException alreadyThere) {
            LocationStore.diag("[map] initTrailLayers failed: " + alreadyThere);
        }
    }

    @Override
    public void setFadingTrail(List<TrailSegment> segments, List<Point> stops) {
        List<TrailSegment> nextTrail = segments != null
                ? new ArrayList<>(segments) : Collections.emptyList();
        List<Point> nextStops = stops != null
                ? new ArrayList<>(stops) : Collections.emptyList();
        boolean clearedRoute = false;
        if (!nextTrail.isEmpty() && (!route.isEmpty() || routeSplit != -1)) {
            route.clear();
            routeSplit = -1;
            clearedRoute = true;
        }
        fadingTrail = nextTrail;
        fadingStops = nextStops;
        if (map != null && styleLoaded && overlaysVisible) {
            if (clearedRoute || recordedLine != null || inferredLine != null || !route.isEmpty()) {
                redrawRoute();
            }
            redrawFadingTrail();
        }
    }

    static boolean samePoints(@Nullable List<Point> a, @Nullable List<Point> b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Point pa = a.get(i);
            Point pb = b.get(i);
            if (pa == pb) continue;
            if (pa == null || pb == null) return false;
            if (Double.compare(pa.lat, pb.lat) != 0 || Double.compare(pa.lng, pb.lng) != 0) {
                return false;
            }
        }
        return true;
    }

    static boolean sameTrailSegments(@Nullable List<TrailSegment> a,
                                     @Nullable List<TrailSegment> b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            TrailSegment sa = a.get(i);
            TrailSegment sb = b.get(i);
            if (sa == sb) continue;
            if (sa == null || sb == null) return false;
            if (Float.compare(sa.freshness, sb.freshness) != 0
                    || !samePoints(sa.points, sb.points)) {
                return false;
            }
        }
        return true;
    }

    private void redrawFadingTrail() {
        if (ghostTrailSource == null || activeTrailSource == null || stopsSource == null) return;

        if (!sameTrailSegments(lastUploadedTrail, fadingTrail)) {
            List<Feature> ghostFeatures = new ArrayList<>();
            List<Feature> activeFeatures = new ArrayList<>();
            for (TrailSegment segment : fadingTrail) {
                if (segment == null || segment.points == null || segment.points.size() < 2) continue;
                List<org.maplibre.geojson.Point> coords = new ArrayList<>(segment.points.size());
                for (Point point : segment.points) {
                    coords.add(org.maplibre.geojson.Point.fromLngLat(point.lng, point.lat));
                }
                int casingAlpha = TimelapseExporter.trailCasingAlpha(segment.freshness);
                float coreOpacity = TimelapseExporter.trailCoreAlpha(segment.freshness) / 255f;
                float coreWidth = TimelapseExporter.trailCoreWidth(4.5f, segment.freshness);
                Feature feature = Feature.fromGeometry(LineString.fromLngLats(coords));
                feature.addNumberProperty("coreOpacity", coreOpacity);
                feature.addNumberProperty("coreWidth", coreWidth);
                if (casingAlpha <= 0) {
                    ghostFeatures.add(feature);
                } else {
                    feature.addNumberProperty("casingOpacity", casingAlpha / 255f);
                    feature.addNumberProperty("casingWidth",
                            TimelapseExporter.trailCasingWidth(8.5f, segment.freshness));
                    activeFeatures.add(feature);
                }
            }

            if (!ghostFeatures.isEmpty() || ghostLayerPopulated) {
                ghostTrailSource.setGeoJson(FeatureCollection.fromFeatures(ghostFeatures));
                ghostLayerPopulated = !ghostFeatures.isEmpty();
            }
            activeTrailSource.setGeoJson(FeatureCollection.fromFeatures(activeFeatures));
            lastUploadedTrail = fadingTrail.isEmpty()
                    ? Collections.emptyList() : new ArrayList<>(fadingTrail);
        }

        if (!samePoints(lastUploadedStops, fadingStops)) {
            List<Feature> stopFeatures = new ArrayList<>(fadingStops.size());
            for (Point stop : fadingStops) {
                stopFeatures.add(Feature.fromGeometry(
                        org.maplibre.geojson.Point.fromLngLat(stop.lng, stop.lat)));
            }
            stopsSource.setGeoJson(FeatureCollection.fromFeatures(stopFeatures));
            lastUploadedStops = fadingStops.isEmpty()
                    ? Collections.emptyList() : new ArrayList<>(fadingStops);
        }
    }

    /** Hides the fading trail too, so an exported snapshot keeps an overlay-free base map. */
    private void setTrailLayersVisible(boolean visible) {
        String visibility = visible ? Property.VISIBLE : Property.NONE;
        if (ghostLayer != null) {
            ghostLayer.setProperties(PropertyFactory.visibility(visibility));
        }
        if (activeCasingLayer != null) {
            activeCasingLayer.setProperties(PropertyFactory.visibility(visibility));
        }
        if (activeCoreLayer != null) {
            activeCoreLayer.setProperties(PropertyFactory.visibility(visibility));
        }
        if (stopsLayer != null) {
            stopsLayer.setProperties(PropertyFactory.visibility(visibility));
        }
    }

    @Override
    public void fit(List<Point> points) {
        fitInternal(points, CONTEXT_ZOOM);
    }

    @Override
    public void fitFocus(List<Point> points, double zoom) {
        fitInternal(points, zoom);
    }

    private void fitInternal(List<Point> points, double singlePointZoom) {
        if (points == null || points.isEmpty()) return;
        pendingFollowCamera = null;
        if (!fitReady()) {
            pendingFit = new ArrayList<>(points);
            pendingFitZoom = singlePointZoom;
            return;
        }
        pendingFit = null;

        if (points.size() == 1) {
            Point only = points.get(0);
            applyCamera(CameraUpdateFactory.newLatLngZoom(
                    new LatLng(only.lat, only.lng), Math.max(0d, singlePointZoom)));
            return;
        }
        LatLngBounds.Builder bounds = new LatLngBounds.Builder();
        for (Point point : points) {
            bounds.include(new LatLng(point.lat, point.lng));
        }
        LatLngBounds built = bounds.build();
        int[] safePad = clampPadding(padLeft, padTop, padRight, padBottom,
                effectiveWidthPx(), effectiveHeightPx(), Math.round(dp(64f)));
        CameraPosition fitted = map.getCameraForLatLngBounds(built, safePad);
        if (fitted != null) {
            double targetZoom = capRouteZoom(fitted.zoom,
                    view.getResources().getDisplayMetrics().density);
            applyCamera(CameraUpdateFactory.newCameraPosition(
                    new CameraPosition.Builder(fitted)
                            .zoom(targetZoom)
                            .bearing(0d)
                            .tilt(0d)
                            .build()));
            return;
        }
        applyCamera(CameraUpdateFactory.newLatLngBounds(built,
                safePad[0], safePad[1], safePad[2], safePad[3]));
    }

    private void applyCamera(CameraUpdate update) {
        if (!hasCompletedFirstFit) {
            map.moveCamera(update);
            hasCompletedFirstFit = true;
        } else {
            map.animateCamera(update);
        }
    }

    private boolean fitReady() {
        return fitReady(map != null, styleLoaded, paddingReady,
                effectiveWidthPx(), effectiveHeightPx());
    }

    static boolean fitReady(boolean hasMap, boolean styleLoaded, boolean paddingReady,
                            int effectiveWidthPx, int effectiveHeightPx) {
        return hasMap && styleLoaded && paddingReady
                && effectiveWidthPx > 0 && effectiveHeightPx > 0;
    }

    private int effectiveWidthPx() {
        int viewWidth = view.getWidth();
        float mapWidth = map != null ? map.getWidth() : viewWidth;
        return Math.min(viewWidth, Math.round(mapWidth));
    }

    private int effectiveHeightPx() {
        int viewHeight = view.getHeight();
        float mapHeight = map != null ? map.getHeight() : viewHeight;
        return Math.min(viewHeight, Math.round(mapHeight));
    }

    private void retryPendingFit() {
        if (pendingFollowCamera != null && map != null && styleLoaded) {
            double[] pending = pendingFollowCamera;
            pendingFollowCamera = null;
            applyFollowCamera(pending[0], pending[1], pending[2]);
            return;
        }
        if (pendingFit == null || !fitReady()) return;
        List<Point> points = pendingFit;
        double zoom = pendingFitZoom;
        pendingFit = null;
        fitInternal(points, zoom);
    }

    /**
     * Keeps viewport padding inside the view so MapLibre always has at least {@code minInnerPx} of
     * usable span on each axis, even on short landscape or split-screen windows.
     */
    static int[] clampPadding(int left, int top, int right, int bottom,
                              int viewWidth, int viewHeight, int minInnerPx) {
        int l = Math.max(0, left);
        int t = Math.max(0, top);
        int r = Math.max(0, right);
        int b = Math.max(0, bottom);
        if (viewWidth > 0) {
            int maxHorizontal = Math.max(0, viewWidth - Math.max(0, minInnerPx));
            int hSum = l + r;
            if (hSum > maxHorizontal && hSum > 0) {
                double scale = maxHorizontal / (double) hSum;
                l = (int) Math.floor(l * scale);
                r = (int) Math.floor(r * scale);
            }
        }
        if (viewHeight > 0) {
            int maxVertical = Math.max(0, viewHeight - Math.max(0, minInnerPx));
            int vSum = t + b;
            if (vSum > maxVertical && vSum > 0) {
                double scale = maxVertical / (double) vSum;
                t = (int) Math.floor(t * scale);
                b = (int) Math.floor(b * scale);
            }
        }
        return new int[]{l, t, r, b};
    }

    @Override
    public void centerOn(double lat, double lng) {
        if (map == null || !styleLoaded) return;
        try {
            CameraPosition current = map.getCameraPosition();
            map.setCameraPosition(new CameraPosition.Builder(current)
                    .target(new LatLng(lat, lng))
                    .zoom(locateZoom(current.zoom))
                    .build());
        } catch (RuntimeException notReady) {
            LocationStore.diag("[map] centerOn failed: " + notReady);
        }
    }

    @Override
    public void setFollowCamera(double targetLat, double targetLng, double zoom) {
        pendingFit = null;
        if (map == null || !styleLoaded) {
            pendingFollowCamera = new double[]{targetLat, targetLng, zoom};
            return;
        }
        pendingFollowCamera = null;
        applyFollowCamera(targetLat, targetLng, zoom);
    }

    private void applyFollowCamera(double targetLat, double targetLng, double zoom) {
        try {
            map.moveCamera(CameraUpdateFactory.newCameraPosition(
                    new CameraPosition.Builder()
                            .target(new LatLng(targetLat, targetLng))
                            .zoom(Math.max(0d, zoom))
                            .bearing(0d)
                            .tilt(0d)
                            .build()));
            hasCompletedFirstFit = true;
        } catch (RuntimeException notReady) {
            LocationStore.diag("[map] setFollowCamera failed: " + notReady);
        }
    }

    @Override
    public void setViewportPadding(int left, int top, int right, int bottom) {
        int l = Math.max(0, left);
        int t = Math.max(0, top);
        int r = Math.max(0, right);
        int b = Math.max(0, bottom);
        if (paddingReady && l == padLeft && t == padTop && r == padRight && b == padBottom) {
            return;
        }
        padLeft = l;
        padTop = t;
        padRight = r;
        padBottom = b;
        applyPadding();
    }

    /** Applies the stored padding to the map so every later camera move keeps the strip. */
    private void applyPadding() {
        if (map == null) return;
        int width = effectiveWidthPx();
        int height = effectiveHeightPx();
        if (width <= 0 || height <= 0) return;
        if (paddingReady
                && padLeft == appliedPadLeft && padTop == appliedPadTop
                && padRight == appliedPadRight && padBottom == appliedPadBottom) {
            return;
        }
        try {
            map.setPadding(padLeft, padTop, padRight, padBottom);
        } catch (RuntimeException notReady) {
            LocationStore.diag("[map] setPadding failed: " + notReady);
            return;
        }
        appliedPadLeft = padLeft;
        appliedPadTop = padTop;
        appliedPadRight = padRight;
        appliedPadBottom = padBottom;
        paddingReady = true;
        retryPendingFit();
    }

    @Override
    public void animateTo(double lat, double lng) {
        if (map == null || !styleLoaded) return;
        try {
            // Locate is a pan: keep a zoomed-out view, but never tighten closer than 15.
            double target = locateZoom(map.getCameraPosition().zoom);
            map.animateCamera(CameraUpdateFactory.newLatLngZoom(new LatLng(lat, lng), target), 900);
        } catch (RuntimeException notReady) {
            LocationStore.diag("[map] animateTo failed: " + notReady);
        }
    }

    static double locateZoom(double currentZoom) {
        if (currentZoom <= 0d) return MapSurface.LOCATE_ZOOM;
        return Math.min(currentZoom, MapSurface.LOCATE_ZOOM);
    }

    /**
     * MAX zoom cap when fitting a route or multi-point bounds, so journey framing is unchanged.
     * Single-point "where am I" views pass {@link MapSurface#PREVIEW_ZOOM} or
     * {@link MapSurface#CONTEXT_ZOOM} through {@link #fitFocus(List, double)} instead.
     */
    private double streetZoom() {
        return streetZoom(view.getResources().getDisplayMetrics().density);
    }

    static double streetZoom(float density) {
        double offset = density > 1f ? Math.log(density) / Math.log(2d) : 0d;
        return 16.5d + offset;
    }

    /** Route/bounds zoom after applying the density-aware street-zoom cap. */
    static double capRouteZoom(double fittedZoom, float density) {
        return Math.min(fittedZoom, streetZoom(density));
    }

    @Override
    public void snapshot(SnapshotCallback callback) {
        if (map == null) return;
        map.snapshot(bitmap -> {
            if (bitmap != null) callback.onBitmap(bitmap);
        });
    }

    @Override
    public void captureExportSnapshot(double south, double west, double north, double east,
                                      int logicalWidth, int logicalHeight, float pixelRatio,
                                      ExportSnapshotCallback callback) {
        if (map == null || !styleLoaded || logicalWidth <= 0 || logicalHeight <= 0) {
            snapshot(bitmap -> callback.onSnapshot(bitmap, visibleBounds()));
            return;
        }
        try {
            MapSnapshotter.Options options = new MapSnapshotter.Options(logicalWidth, logicalHeight)
                    .withStyle(STYLE_URL)
                    .withPixelRatio(pixelRatio)
                    .withRegion(new LatLngBounds.Builder()
                            .include(new LatLng(south, west))
                            .include(new LatLng(north, east))
                            .build())
                    .withLogo(false)
                    .withAttribution(true);
            MapSnapshotter snapshotter = new MapSnapshotter(context, options);
            activeSnapshotter = snapshotter;
            snapshotter.start(snap -> {
                if (activeSnapshotter == snapshotter) {
                    activeSnapshotter = null;
                }
                Bitmap bitmap = snap != null ? snap.getBitmap() : null;
                if (bitmap == null) {
                    snapshot(fallback -> callback.onSnapshot(fallback, visibleBounds()));
                    return;
                }
                callback.onSnapshot(bitmap,
                        snapshotBounds(snap, bitmap, logicalWidth, logicalHeight,
                                south, west, north, east));
            }, error -> {
                if (activeSnapshotter == snapshotter) {
                    activeSnapshotter = null;
                }
                LocationStore.diag("[map] export snapshot failed: " + error);
                snapshot(fallback -> callback.onSnapshot(fallback, visibleBounds()));
            });
        } catch (RuntimeException notReady) {
            activeSnapshotter = null;
            LocationStore.diag("[map] captureExportSnapshot failed: " + notReady);
            snapshot(bitmap -> callback.onSnapshot(bitmap, visibleBounds()));
        }
    }

    @Override
    public void captureStrictExportSnapshot(double south, double west, double north, double east,
                                            int logicalWidth, int logicalHeight, float pixelRatio,
                                            boolean showAttribution,
                                            StrictExportSnapshotCallback callback) {
        if (map == null || !styleLoaded) {
            callback.onError("map_not_ready");
            return;
        }
        if (logicalWidth <= 0 || logicalHeight <= 0 || pixelRatio <= 0f || !Float.isFinite(pixelRatio)) {
            callback.onError("invalid_dimensions");
            return;
        }
        int physicalWidth = Math.max(1, (int) Math.ceil(logicalWidth * pixelRatio));
        int physicalHeight = Math.max(1, (int) Math.ceil(logicalHeight * pixelRatio));
        if (physicalWidth > FollowCamera.MAX_SNAPSHOT_DIM_PX
                || physicalHeight > FollowCamera.MAX_SNAPSHOT_DIM_PX) {
            callback.onError("snapshot_too_large");
            return;
        }
        long estimatedBytes = (long) physicalWidth * (long) physicalHeight
                * FollowCamera.BYTES_PER_PIXEL;
        if (estimatedBytes > FollowCamera.MAX_ATLAS_BYTES) {
            callback.onError("memory_limit");
            return;
        }
        if (Double.isNaN(south) || Double.isNaN(west) || Double.isNaN(north) || Double.isNaN(east)
                || Double.isInfinite(south) || Double.isInfinite(west)
                || Double.isInfinite(north) || Double.isInfinite(east)) {
            callback.onError("invalid_bounds");
            return;
        }
        if (north > FollowCamera.MAX_LATITUDE || south < FollowCamera.MIN_LATITUDE) {
            callback.onError("unsupported_latitude");
            return;
        }
        if (west < -180d || east > 180d) {
            callback.onError("antimeridian");
            return;
        }
        if (!(north > south && east > west) || east - west >= 180d) {
            callback.onError("invalid_bounds");
            return;
        }

        cancelExportSnapshot();
        try {
            MapSnapshotter.Options options = new MapSnapshotter.Options(logicalWidth, logicalHeight)
                    .withStyle(STYLE_URL)
                    .withPixelRatio(pixelRatio)
                    .withRegion(new LatLngBounds.Builder()
                            .include(new LatLng(south, west))
                            .include(new LatLng(north, east))
                            .build())
                    .withLogo(false)
                    .withAttribution(showAttribution);
            MapSnapshotter snapshotter = new MapSnapshotter(context, options);
            activeSnapshotter = snapshotter;
            snapshotter.start(snap -> {
                boolean current = activeSnapshotter == snapshotter;
                if (current) {
                    activeSnapshotter = null;
                }
                Bitmap bitmap = snap != null ? snap.getBitmap() : null;
                if (!current) {
                    if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
                    return;
                }
                if (bitmap == null || bitmap.isRecycled()) {
                    callback.onError("empty_snapshot");
                    return;
                }
                double[] measured = strictSnapshotBounds(snap, bitmap, logicalWidth, logicalHeight,
                        south, west, north, east);
                if (measured == null) {
                    bitmap.recycle();
                    callback.onError("unmeasurable_bounds");
                    return;
                }
                callback.onSnapshot(bitmap, measured);
            }, error -> {
                boolean current = activeSnapshotter == snapshotter;
                if (current) {
                    activeSnapshotter = null;
                } else {
                    return;
                }
                LocationStore.diag("[map] strict export snapshot failed: " + error);
                callback.onError(error != null ? error : "snapshot_error");
            });
        } catch (OutOfMemoryError oom) {
            activeSnapshotter = null;
            LocationStore.diag("[map] captureStrictExportSnapshot OOM: " + oom);
            callback.onError("memory_limit");
        } catch (RuntimeException notReady) {
            activeSnapshotter = null;
            LocationStore.diag("[map] captureStrictExportSnapshot failed: " + notReady);
            callback.onError("snapshot_exception");
        }
    }

    @Override
    public void cancelExportSnapshot() {
        MapSnapshotter current = activeSnapshotter;
        activeSnapshotter = null;
        if (current != null) {
            try {
                current.cancel();
            } catch (RuntimeException ignored) {
                // Already finished: cancelling is best-effort teardown.
            }
        }
    }

    @Nullable
    private static double[] strictSnapshotBounds(MapSnapshot snap, Bitmap bitmap, int logicalWidth,
                                                 int logicalHeight, double south, double west,
                                                 double north, double east) {
        try {
            double centerLat = (south + north) / 2d;
            double centerLng = (west + east) / 2d;
            boolean logical = true;
            if (bitmap.getWidth() != logicalWidth || bitmap.getHeight() != logicalHeight) {
                LatLng logicalMid = snap.latLngForPixel(
                        new android.graphics.PointF(logicalWidth * 0.5f, logicalHeight * 0.5f));
                LatLng bitmapMid = snap.latLngForPixel(
                        new android.graphics.PointF(bitmap.getWidth() * 0.5f, bitmap.getHeight() * 0.5f));
                if (logicalMid == null || bitmapMid == null) {
                    return null;
                }
                logical = useLogicalSnapshotPixels(centerLat, centerLng,
                        logicalMid.getLatitude(), logicalMid.getLongitude(),
                        bitmapMid.getLatitude(), bitmapMid.getLongitude());
            }
            float width = logical ? logicalWidth : bitmap.getWidth();
            float height = logical ? logicalHeight : bitmap.getHeight();
            LatLng topLeft = snap.latLngForPixel(new android.graphics.PointF(0f, 0f));
            LatLng bottomRight = snap.latLngForPixel(new android.graphics.PointF(width, height));
            if (topLeft == null || bottomRight == null) return null;
            double snapSouth = bottomRight.getLatitude();
            double snapWest = topLeft.getLongitude();
            double snapNorth = topLeft.getLatitude();
            double snapEast = bottomRight.getLongitude();
            if (!(snapNorth > snapSouth && snapEast > snapWest)) {
                return null;
            }
            return new double[]{snapSouth, snapWest, snapNorth, snapEast};
        } catch (RuntimeException unusable) {
            return null;
        }
    }

    /**
     * The region a snapshot bitmap really covers. MapLibre reports pixels either in the requested
     * logical units or in bitmap pixels depending on the pixel ratio, so we probe
     * {@code latLngForPixel} directly: the logical midpoint ({@code logicalWidth/2},
     * {@code logicalHeight/2}) and the bitmap midpoint are each compared against the requested
     * region centre, and whichever lands closer is the pixel space MapLibre is actually using.
     * This keeps {@code pixelRatio != 1} from stretching or shrinking projected overlays.
     */
    private static double[] snapshotBounds(MapSnapshot snap, Bitmap bitmap, int logicalWidth,
                                           int logicalHeight, double south, double west,
                                           double north, double east) {
        double[] requested = {south, west, north, east};
        try {
            double centerLat = (south + north) / 2d;
            double centerLng = (west + east) / 2d;
            boolean logical = true;
            if (bitmap.getWidth() != logicalWidth || bitmap.getHeight() != logicalHeight) {
                LatLng logicalMid = snap.latLngForPixel(
                        new android.graphics.PointF(logicalWidth * 0.5f, logicalHeight * 0.5f));
                LatLng bitmapMid = snap.latLngForPixel(
                        new android.graphics.PointF(bitmap.getWidth() * 0.5f, bitmap.getHeight() * 0.5f));
                if (logicalMid == null || bitmapMid == null) {
                    return requested;
                }
                logical = useLogicalSnapshotPixels(centerLat, centerLng,
                        logicalMid.getLatitude(), logicalMid.getLongitude(),
                        bitmapMid.getLatitude(), bitmapMid.getLongitude());
            }
            float width = logical ? logicalWidth : bitmap.getWidth();
            float height = logical ? logicalHeight : bitmap.getHeight();
            LatLng topLeft = snap.latLngForPixel(new android.graphics.PointF(0f, 0f));
            LatLng bottomRight = snap.latLngForPixel(new android.graphics.PointF(width, height));
            if (topLeft == null || bottomRight == null) return requested;
            double snapSouth = bottomRight.getLatitude();
            double snapWest = topLeft.getLongitude();
            double snapNorth = topLeft.getLatitude();
            double snapEast = bottomRight.getLongitude();
            if (!(snapNorth > snapSouth && snapEast > snapWest)) {
                return requested;
            }
            return new double[]{snapSouth, snapWest, snapNorth, snapEast};
        } catch (RuntimeException unusable) {
            return requested;
        }
    }

    /**
     * Picks the pixel space whose midpoint sits closest to the requested region centre. MapLibre
     * reads {@code latLngForPixel} either in logical request units or in physical bitmap pixels,
     * so the midpoint that lands on the requested centre identifies the space to use.
     */
    static boolean useLogicalSnapshotPixels(double centerLat, double centerLng,
                                            double logicalMidLat, double logicalMidLng,
                                            double bitmapMidLat, double bitmapMidLng) {
        double cos = Math.max(0.05d, Math.cos(Math.toRadians(centerLat)));
        double logicalDist = Math.hypot(logicalMidLat - centerLat,
                (logicalMidLng - centerLng) * cos);
        double bitmapDist = Math.hypot(bitmapMidLat - centerLat,
                (bitmapMidLng - centerLng) * cos);
        return logicalDist <= bitmapDist;
    }

    @Override
    public double[] visibleBounds() {
        if (map == null) return null;
        try {
            LatLngBounds bounds = map.getProjection().getVisibleRegion().latLngBounds;
            return new double[]{
                    bounds.getLatSouth(), bounds.getLonWest(),
                    bounds.getLatNorth(), bounds.getLonEast()};
        } catch (RuntimeException notReady) {
            return null;
        }
    }

    @Override
    public double zoomLevel() {
        return map != null ? map.getCameraPosition().zoom : streetZoom();
    }

    @Override
    public void setZoom(double zoom) {
        if (map == null) return;
        map.setCameraPosition(new CameraPosition.Builder(map.getCameraPosition())
                .zoom(Math.max(0d, zoom))
                .build());
    }

    private List<LatLng> toLatLng(List<Point> points) {
        List<LatLng> result = new ArrayList<>(points.size());
        for (Point point : points) {
            result.add(new LatLng(point.lat, point.lng));
        }
        return result;
    }

    /** White disc + emerald core, with a translucent cone pointing where the car faces. */
    private Bitmap carBitmap(@Nullable Double heading) {
        float d = view.getResources().getDisplayMetrics().density;
        int size = (int) (72f * d);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        float c = size / 2f;

        if (carAlpha < 255) canvas.saveLayerAlpha(0, 0, size, size, carAlpha);
        Paint halo = fill(0x291E8E63);
        canvas.drawCircle(c, c, 26f * d, halo);

        if (heading != null) {
            Paint cone = fill(0x661E8E63);
            canvas.save();
            canvas.rotate((float) (heading % 360d), c, c);
            Path path = new Path();
            path.moveTo(c, c - 34f * d);
            path.lineTo(c + 11f * d, c - 12f * d);
            path.lineTo(c - 11f * d, c - 12f * d);
            path.close();
            canvas.drawPath(path, cone);
            canvas.restore();
        }

        canvas.drawCircle(c, c, 13f * d, fill(Color.WHITE));
        canvas.drawCircle(c, c, 9f * d, fill(0xFF1E8E63));
        if (carAlpha < 255) canvas.restore();
        return bitmap;
    }

    private Bitmap userBitmap() {
        float d = view.getResources().getDisplayMetrics().density;
        int size = (int) (48f * d);
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        float c = size / 2f;
        canvas.drawCircle(c, c, 18f * d, fill(0x332F7DF6));
        canvas.drawCircle(c, c, 9f * d, fill(Color.WHITE));
        canvas.drawCircle(c, c, 6f * d, fill(0xFF2F7DF6));
        return bitmap;
    }

    private static Paint fill(int color) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        return paint;
    }

    private float dp(float value) {
        return value * view.getResources().getDisplayMetrics().density;
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        view.onCreate(savedInstanceState);
    }

    @Override
    public void onStart() {
        view.onStart();
    }

    @Override
    public void onResume() {
        view.onResume();
    }

    @Override
    public void onPause() {
        view.onPause();
    }

    @Override
    public void onDestroy() {
        cancelExportSnapshot();
        view.onDestroy();
    }
}
