package com.bydwatch.companion.ui;

import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

/**
 * Double tap, then drag up/down to zoom.
 *
 * <p>Engine-agnostic: it only talks to {@link MapSurface}, so it behaves the same on osmdroid or
 * MapLibre. The second touch-down is swallowed so the engine's own double-tap zoom cannot fire
 * underneath; a double tap that never moves is replayed as a plain zoom-in on release.
 */
final class MapGestures implements View.OnTouchListener {

    private static final float DP_PER_ZOOM_LEVEL = 140f;

    private final MapSurface surface;
    private final GestureDetector detector;
    private final float touchSlop;
    private final float density;

    private boolean doubleTapDown;
    private boolean dragging;
    private float startY;
    private double startZoom;

    MapGestures(View view, MapSurface surface) {
        this.surface = surface;
        this.density = view.getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
        this.detector = new GestureDetector(view.getContext(), new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                doubleTapDown = true;
                dragging = false;
                startY = e.getY();
                return true;
            }

            @Override
            public boolean onDoubleTapEvent(MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_MOVE: {
                        float dy = startY - e.getY();
                        if (!dragging && Math.abs(dy) > touchSlop) {
                            dragging = true;
                            startZoom = surface.zoomLevel();
                        }
                        if (dragging) {
                            surface.setZoom(startZoom + zoomDeltaForDrag(dy, density));
                        }
                        return dragging;
                    }
                    case MotionEvent.ACTION_UP:
                        if (doubleTapDown && !dragging) {
                            surface.setZoom(surface.zoomLevel() + 1d);
                        }
                        doubleTapDown = false;
                        dragging = false;
                        return false;
                    case MotionEvent.ACTION_CANCEL:
                        doubleTapDown = false;
                        dragging = false;
                        return false;
                    default:
                        return dragging;
                }
            }
        });
    }

    @Override
    public boolean onTouch(View v, MotionEvent event) {
        detector.onTouchEvent(event);
        return doubleTapDown || dragging;
    }

    /**
     * Zoom change for a vertical double-tap drag: one level per 140 dp, so a short flick is a nudge
     * and a long pull is a leap. Pure so the mapping can be tested without a map.
     */
    static double zoomDeltaForDrag(float dyPixels, float density) {
        if (density <= 0f) return 0d;
        double delta = dyPixels / (DP_PER_ZOOM_LEVEL * density);
        return Math.max(-2.5d, Math.min(2.5d, delta));
    }
}
