package com.bydwatch.companion.ui;

import android.content.Context;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;

import androidx.annotation.Nullable;

import com.bydwatch.companion.R;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.VehicleStatus;

import java.util.Collections;
import java.util.List;

/**
 * Owns the small, non-interactive map preview on the Controls page.
 *
 * <p>The map view is created lazily, only when the preference is on, the Controls page is visible
 * and the status carries a real GPS fix. Creation failures are swallowed: the container stays
 * gone and the rest of the page is unaffected.
 */
final class LocationMiniMapController {

    /** The small subset of the map surface this preview needs. */
    interface MiniMap {
        void setNonInteractive(boolean nonInteractive);

        void init();

        void setCar(double lat, double lng, Double headingDeg);

        void fitFocus(List<MapSurface.Point> points, double zoom);

        void onCreate(Bundle savedInstanceState);

        void onStart();

        void onResume();

        void onPause();

        void onDestroy();
    }

    interface MapFactory {
        CreatedMap create(Context context, ViewGroup container) throws Exception;
    }

    static final class CreatedMap {
        final View view;
        final MiniMap map;

        CreatedMap(View view, MiniMap map) {
            this.view = view;
            this.map = map;
        }
    }

    private final View container;
    private final MapFactory factory;

    @Nullable
    private MiniMap map;
    @Nullable
    private View mapView;

    private boolean preferenceEnabled = true;
    private boolean createAttempted;
    private boolean destroyed;
    private boolean activityStarted;
    private boolean activityResumed;
    private boolean mapStarted;
    private boolean mapResumed;
    private boolean firstLocation = true;
    private double previewZoom = MapSurface.PREVIEW_ZOOM;
    @Nullable
    private Double lastLat;
    @Nullable
    private Double lastLng;

    LocationMiniMapController(View container, MapFactory factory) {
        this.container = container;
        this.factory = factory;
    }

    /**
     * Makes a preview view behave like a button for taps while leaving drags to the parent
     * scroll. The map's own touch handling never receives the UP that would swallow the tap;
     * both the click listener and the tap call the same handler.
     */
    static void forwardTapsTo(View view, Runnable handler) {
        if (view == null || handler == null) return;
        view.setClickable(true);
        view.setOnClickListener(v -> handler.run());

        final int slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        view.setOnTouchListener(new View.OnTouchListener() {
            private float downX;
            private float downY;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = event.getX();
                        downY = event.getY();
                        moved = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        if (!moved && (Math.abs(event.getX() - downX) > slop
                                || Math.abs(event.getY() - downY) > slop)) {
                            moved = true;
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            v.performClick();
                        }
                        // Consume the UP so the view's own click handling cannot fire a second
                        // time after a drag, and MapLibre cannot drop the tap.
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        moved = true;
                        return false;
                    default:
                        return false;
                }
            }
        });
    }

    /**
     * The one definition of when the preview belongs on screen: the preference is on, the
     * Controls page is the visible page, and the status has a real GPS fix, not just coordinates.
     */
    static boolean shouldShowMiniMap(boolean preferenceEnabled, boolean controlsVisible,
                                     @Nullable VehicleStatus status) {
        return preferenceEnabled && controlsVisible && status != null
                && status.hasLocation()
                && status.gpsTs != null && status.gpsTs > 0L;
    }

    /** Preference off hides and tears down the map, so the native view does not linger. */
    void setPreferenceEnabled(boolean enabled) {
        preferenceEnabled = enabled;
        if (!enabled) {
            tearDown();
        }
    }

    void update(boolean show, @Nullable Double lat, @Nullable Double lng,
                @Nullable Double heading) {
        if (destroyed || container == null || !preferenceEnabled || !show) {
            hide();
            return;
        }
        if (lat == null || lng == null || !VehicleStatus.isValidCoordinates(lat, lng)) {
            hide();
            return;
        }

        if (map == null) {
            if (createAttempted) {
                hide();
                return;
            }
            createAttempted = true;
            if (!(container instanceof ViewGroup) || factory == null) {
                hide();
                return;
            }
            try {
                CreatedMap created = factory.create(container.getContext(), (ViewGroup) container);
                if (created == null || created.view == null || created.map == null) {
                    hide();
                    return;
                }
                ((ViewGroup) container).addView(created.view, new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                mapView = created.view;
                map = created.map;
                map.setNonInteractive(true);
                map.onCreate(null);
                map.init();
                if (activityStarted) {
                    map.onStart();
                    mapStarted = true;
                }
                if (activityResumed) {
                    map.onResume();
                    mapResumed = true;
                }
            } catch (Throwable failure) {
                // Missing native libs, a bad style, anything: hide and carry on. Keep
                // createAttempted true so a broken map is not retried on every status.
                if (map != null) {
                    try {
                        map.onDestroy();
                    } catch (Throwable ignored) {
                        // Best-effort teardown of a half-created map.
                    }
                }
                map = null;
                mapView = null;
                mapStarted = false;
                mapResumed = false;
                firstLocation = true;
                if (container instanceof ViewGroup) {
                    ((ViewGroup) container).removeAllViews();
                }
                hide();
                return;
            }
        }

        setVisible(true);
        boolean shouldFit = firstLocation;
        if (!firstLocation && lastLat != null && lastLng != null) {
            shouldFit = LocationMath.distanceMeters(lastLat, lastLng, lat, lng) > 20.0d;
        }
        lastLat = lat;
        lastLng = lng;
        map.setCar(lat, lng, heading);
        if (shouldFit) {
            firstLocation = false;
            map.fitFocus(Collections.singletonList(new MapSurface.Point(lat, lng)),
                    previewZoom);
        }
    }

    void setPreviewZoom(double zoom) {
        previewZoom = zoom;
    }

    /** Re-applies the camera at a new zoom without creating a second map. */
    void applyPreviewZoom(double zoom) {
        previewZoom = zoom;
        if (map == null || lastLat == null || lastLng == null) return;
        map.fitFocus(Collections.singletonList(new MapSurface.Point(lastLat, lastLng)), zoom);
    }

    void hide() {
        setVisible(false);
    }

    private void setVisible(boolean visible) {
        if (container != null) {
            container.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        View credit = creditView();
        if (credit != null) {
            credit.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    @Nullable
    private View creditView() {
        if (container == null) return null;
        ViewParent parent = container.getParent();
        return parent instanceof View
                ? ((View) parent).findViewById(R.id.locationMiniMapCredit)
                : null;
    }

    void onStart() {
        activityStarted = true;
        if (map != null && !mapStarted) {
            map.onStart();
            mapStarted = true;
        }
    }

    void onResume() {
        activityResumed = true;
        if (map != null && !mapResumed) {
            map.onResume();
            mapResumed = true;
        }
    }

    void onPause() {
        activityResumed = false;
        if (map != null && mapResumed) {
            map.onPause();
            mapResumed = false;
        }
    }

    void onDestroy() {
        destroyed = true;
        activityStarted = false;
        activityResumed = false;
        tearDown();
    }

    /** Removes the map and resets the creation gate so turning the preference back on recreates. */
    private void tearDown() {
        if (map != null) {
            try {
                map.onDestroy();
            } catch (Throwable ignored) {
                // Best-effort; the view is being detached either way.
            }
            map = null;
        }
        if (mapView != null && mapView.getParent() instanceof ViewGroup) {
            ((ViewGroup) mapView.getParent()).removeView(mapView);
        }
        mapView = null;
        if (container instanceof ViewGroup) {
            ((ViewGroup) container).removeAllViews();
        }
        mapStarted = false;
        mapResumed = false;
        firstLocation = true;
        createAttempted = false;
        hide();
    }
}
