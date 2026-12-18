package com.bydwatch.companion.ui;

import android.content.Context;
import android.os.Bundle;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;

import com.bydwatch.companion.R;
import com.bydwatch.companion.model.VehicleStatus;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Proves the mini-map is preference-driven and lazy: created on the Controls page at phone width,
 * never created when the preference is off or the status lacks a real GPS fix, and never
 * duplicated or double-started.
 */
@RunWith(RobolectricTestRunner.class)
public class LocationMiniMapControllerTest {

    private View container;
    private View credit;

    @Before
    public void setUp() {
        Context context = new ContextThemeWrapper(
                RuntimeEnvironment.getApplication(), R.style.Theme_BydWatch);
        View root = LayoutInflater.from(context).inflate(R.layout.activity_main, null);
        container = root.findViewById(R.id.locationMiniMap);
        credit = root.findViewById(R.id.locationMiniMapCredit);
        assertNotNull(container);
        assertNotNull(credit);
    }

    @Test
    public void layoutShipsThePreviewHidden() {
        assertEquals(View.GONE, container.getVisibility());
        assertEquals(View.GONE, credit.getVisibility());
    }

    @Test
    public void preferenceOnAtPhoneWidthCreatesThePreview() {
        assertFalse("this is the candybar/phone width path",
                AdaptiveControlsLayout.shouldUseTwoPane(400));
        VehicleStatus status = status(-6.2, 106.8, 1_795_782_647L);
        AtomicInteger creations = new AtomicInteger();
        FakeMiniMap fake = new FakeMiniMap();
        LocationMiniMapController controller = controller(creations, fake);
        controller.setPreferenceEnabled(true);
        controller.onStart();
        controller.onResume();

        boolean show = LocationMiniMapController.shouldShowMiniMap(true, true, status);
        controller.update(show, status.latitude, status.longitude, status.gpsHeading);

        assertTrue(show);
        assertEquals(View.VISIBLE, container.getVisibility());
        assertEquals(View.VISIBLE, credit.getVisibility());
        assertEquals(1, creations.get());
        assertEquals(1, ((ViewGroup) container).getChildCount());
        assertEquals(1, fake.created);
        assertEquals(1, fake.inits);
        assertEquals(1, fake.starts);
        assertEquals(1, fake.resumes);
        assertEquals(1, fake.fits);
        assertEquals(MapSurface.PREVIEW_ZOOM, fake.fitZoom, 0.0001);
        assertEquals(1, fake.carUpdates);
        assertEquals(-6.2, fake.lat, 0.0001);
        assertEquals(106.8, fake.lng, 0.0001);
    }

    @Test
    public void preferenceOffNeverCreatesThePreview() {
        VehicleStatus status = status(-6.2, 106.8, 1_795_782_647L);
        AtomicInteger creations = new AtomicInteger();
        FakeMiniMap fake = new FakeMiniMap();
        LocationMiniMapController controller = controller(creations, fake);
        controller.setPreferenceEnabled(false);
        controller.onStart();
        controller.onResume();

        boolean show = LocationMiniMapController.shouldShowMiniMap(false, true, status);
        controller.update(show, status.latitude, status.longitude, status.gpsHeading);

        assertFalse(show);
        assertEquals(View.GONE, container.getVisibility());
        assertEquals(View.GONE, credit.getVisibility());
        assertEquals(0, creations.get());
        assertEquals(0, fake.created);
        assertEquals(0, fake.inits);
    }

    @Test
    public void noGpsFixNeverCreatesThePreview() {
        VehicleStatus zeroFix = status(-6.2, 106.8, 0L);
        VehicleStatus nullFix = status(-6.2, 106.8, null);
        VehicleStatus withFix = status(-6.2, 106.8, 1_795_782_647L);

        assertFalse("coordinates without a GPS timestamp are not a fix",
                LocationMiniMapController.shouldShowMiniMap(true, true, zeroFix));
        assertFalse("null GPS timestamp is not a fix",
                LocationMiniMapController.shouldShowMiniMap(true, true, nullFix));
        assertTrue(LocationMiniMapController.shouldShowMiniMap(true, true, withFix));

        AtomicInteger creations = new AtomicInteger();
        FakeMiniMap fake = new FakeMiniMap();
        LocationMiniMapController controller = controller(creations, fake);
        controller.setPreferenceEnabled(true);
        controller.onStart();
        controller.onResume();

        controller.update(LocationMiniMapController.shouldShowMiniMap(true, true, zeroFix),
                zeroFix.latitude, zeroFix.longitude, zeroFix.gpsHeading);
        assertEquals(View.GONE, container.getVisibility());
        assertEquals(View.GONE, credit.getVisibility());
        assertEquals(0, creations.get());

        controller.update(LocationMiniMapController.shouldShowMiniMap(true, true, withFix),
                withFix.latitude, withFix.longitude, withFix.gpsHeading);
        assertEquals(View.VISIBLE, container.getVisibility());
        assertEquals(View.VISIBLE, credit.getVisibility());
        assertEquals(1, creations.get());
    }

    @Test
    public void controlsVisibleWithLocationShowsThePreviewAndForwardsLifecycleOnce() {
        VehicleStatus status = status(-6.2, 106.8, 1_795_782_647L);
        AtomicInteger creations = new AtomicInteger();
        FakeMiniMap fake = new FakeMiniMap();
        LocationMiniMapController controller = controller(creations, fake);
        controller.setPreferenceEnabled(true);
        controller.onStart();
        controller.onResume();

        controller.update(LocationMiniMapController.shouldShowMiniMap(true, true, status),
                status.latitude, status.longitude, status.gpsHeading);

        assertEquals(View.VISIBLE, container.getVisibility());
        assertEquals(View.VISIBLE, credit.getVisibility());
        assertEquals(1, creations.get());
        assertEquals(1, ((ViewGroup) container).getChildCount());
        assertEquals(1, fake.created);
        assertEquals(1, fake.inits);
        assertEquals(1, fake.starts);
        assertEquals(1, fake.resumes);
        assertEquals(1, fake.fits);
        assertEquals(MapSurface.PREVIEW_ZOOM, fake.fitZoom, 0.0001);
        assertEquals(1, fake.carUpdates);
    }

    @Test
    public void enabledWithoutLocationStaysGone() {
        AtomicInteger creations = new AtomicInteger();
        FakeMiniMap fake = new FakeMiniMap();
        LocationMiniMapController controller = controller(creations, fake);
        controller.setPreferenceEnabled(true);
        controller.onStart();
        controller.onResume();

        assertFalse(LocationMiniMapController.shouldShowMiniMap(true, true, null));
        controller.update(false, null, null, null);
        assertEquals(View.GONE, container.getVisibility());
        assertEquals(View.GONE, credit.getVisibility());
        assertEquals(0, creations.get());
        assertEquals(0, fake.created);
    }

    @Test
    public void repeatedUpdatesAndLifecycleCallsNeverDuplicateTheMap() {
        VehicleStatus status = status(-6.2, 106.8, 1_795_782_647L);
        AtomicInteger creations = new AtomicInteger();
        FakeMiniMap fake = new FakeMiniMap();
        LocationMiniMapController controller = controller(creations, fake);
        controller.setPreferenceEnabled(true);
        controller.onStart();
        controller.onResume();

        boolean show = LocationMiniMapController.shouldShowMiniMap(true, true, status);
        controller.update(show, status.latitude, status.longitude, status.gpsHeading);
        controller.update(show, status.latitude, status.longitude, status.gpsHeading);
        controller.onStart();
        controller.onResume();

        assertEquals(1, creations.get());
        assertEquals(1, ((ViewGroup) container).getChildCount());
        assertEquals(1, fake.created);
        assertEquals(1, fake.inits);
        assertEquals(1, fake.starts);
        assertEquals(1, fake.resumes);
        assertEquals(2, fake.carUpdates);
        assertEquals(View.VISIBLE, credit.getVisibility());

        controller.onPause();
        controller.onPause();
        assertEquals(1, fake.pauses);

        controller.onDestroy();
        assertEquals(1, fake.destroys);
        assertEquals(View.GONE, credit.getVisibility());

        controller.update(show, status.latitude, status.longitude, status.gpsHeading);
        assertEquals(1, creations.get());
        assertEquals(View.GONE, container.getVisibility());
    }

    @Test
    public void preferenceOffTearsDownAndOnCreatesOneFreshMap() {
        VehicleStatus status = status(-6.2, 106.8, 1_795_782_647L);
        AtomicInteger creations = new AtomicInteger();
        FakeMiniMap fake = new FakeMiniMap();
        LocationMiniMapController controller = controller(creations, fake);
        controller.setPreferenceEnabled(true);
        controller.onStart();
        controller.onResume();

        boolean show = LocationMiniMapController.shouldShowMiniMap(true, true, status);
        controller.update(show, status.latitude, status.longitude, status.gpsHeading);
        assertEquals(1, creations.get());
        assertEquals(1, ((ViewGroup) container).getChildCount());

        controller.setPreferenceEnabled(false);
        assertEquals(View.GONE, container.getVisibility());
        assertEquals(View.GONE, credit.getVisibility());
        assertEquals(0, ((ViewGroup) container).getChildCount());
        assertEquals(1, fake.destroys);

        controller.update(show, status.latitude, status.longitude, status.gpsHeading);
        assertEquals("off preference must not recreate", 1, creations.get());
        assertEquals(View.GONE, container.getVisibility());

        controller.setPreferenceEnabled(true);
        controller.update(show, status.latitude, status.longitude, status.gpsHeading);
        assertEquals(2, creations.get());
        assertEquals(1, ((ViewGroup) container).getChildCount());
        assertEquals(View.VISIBLE, credit.getVisibility());
        assertEquals(2, fake.created);
        assertEquals(2, fake.inits);
        assertEquals(2, fake.starts);
        assertEquals(2, fake.resumes);
    }

    @Test
    public void changingPreviewZoomReappliesWithoutANewMap() {
        VehicleStatus status = status(-6.2, 106.8, 1_795_782_647L);
        AtomicInteger creations = new AtomicInteger();
        FakeMiniMap fake = new FakeMiniMap();
        LocationMiniMapController controller = controller(creations, fake);
        controller.setPreferenceEnabled(true);
        controller.onStart();
        controller.onResume();

        boolean show = LocationMiniMapController.shouldShowMiniMap(true, true, status);
        controller.update(show, status.latitude, status.longitude, status.gpsHeading);
        assertEquals(1, creations.get());
        assertEquals(1, fake.fits);
        assertEquals(MapSurface.PREVIEW_ZOOM, fake.fitZoom, 0.0001);

        controller.applyPreviewZoom(17.0d);
        assertEquals("the existing map should be reused", 1, creations.get());
        assertEquals(1, ((ViewGroup) container).getChildCount());
        assertEquals(2, fake.fits);
        assertEquals(17.0d, fake.fitZoom, 0.0001);
    }

    @Test
    public void laterUpdateFarFromPreviousLocationRefitsCameraOnTheNewPoint() {
        VehicleStatus status = status(-6.2, 106.8, 1_795_782_647L);
        AtomicInteger creations = new AtomicInteger();
        FakeMiniMap fake = new FakeMiniMap();
        LocationMiniMapController controller = controller(creations, fake);
        controller.setPreferenceEnabled(true);
        controller.onStart();
        controller.onResume();

        boolean show = LocationMiniMapController.shouldShowMiniMap(true, true, status);
        controller.update(show, -6.2, 106.8, 0.0);
        assertEquals(1, fake.fits);
        assertEquals(-6.2, fake.fitLat, 0.0001);
        assertEquals(106.8, fake.fitLng, 0.0001);

        // Roughly 700 m north of the first location.
        double movedLat = -6.2063;
        double movedLng = 106.8;
        controller.update(show, movedLat, movedLng, 0.0);

        assertEquals(2, fake.fits);
        assertEquals(MapSurface.PREVIEW_ZOOM, fake.fitZoom, 0.0001);
        assertEquals(movedLat, fake.fitLat, 0.0001);
        assertEquals(movedLng, fake.fitLng, 0.0001);
        assertEquals(2, fake.carUpdates);
    }

    @Test
    public void repeatedSameLocationKeepsTheCameraStill() {
        AtomicInteger creations = new AtomicInteger();
        FakeMiniMap fake = new FakeMiniMap();
        LocationMiniMapController controller = controller(creations, fake);
        controller.setPreferenceEnabled(true);
        controller.onStart();
        controller.onResume();

        controller.update(true, -6.2, 106.8, 0.0);
        controller.update(true, -6.2, 106.8, 0.0);
        controller.update(true, -6.2, 106.8, 0.0);

        assertEquals(1, fake.fits);
        assertEquals(3, fake.carUpdates);
    }

    @Test
    public void smallGpsJitterDoesNotRefitTheCamera() {
        AtomicInteger creations = new AtomicInteger();
        FakeMiniMap fake = new FakeMiniMap();
        LocationMiniMapController controller = controller(creations, fake);
        controller.setPreferenceEnabled(true);
        controller.onStart();
        controller.onResume();

        controller.update(true, -6.2, 106.8, 0.0);
        // ~11 m north: below the 20 m follow threshold.
        controller.update(true, -6.2001, 106.8, 0.0);

        assertEquals(1, fake.fits);
        assertEquals(2, fake.carUpdates);
    }

    @Test
    public void previewTapInvokesTheSameHandler() {
        View view = new View(RuntimeEnvironment.getApplication());
        AtomicInteger taps = new AtomicInteger();
        LocationMiniMapController.forwardTapsTo(view, taps::incrementAndGet);
        assertTrue(view.hasOnClickListeners());

        dispatch(view, MotionEvent.ACTION_DOWN, 10f, 10f);
        dispatch(view, MotionEvent.ACTION_UP, 10f, 10f);
        assertEquals(1, taps.get());

        taps.set(0);
        dispatch(view, MotionEvent.ACTION_DOWN, 10f, 10f);
        dispatch(view, MotionEvent.ACTION_MOVE, 10f, 240f);
        dispatch(view, MotionEvent.ACTION_UP, 10f, 240f);
        assertEquals("a drag must scroll, not navigate", 0, taps.get());
    }

    // ---------------------------------------------------------------- helpers

    private static void dispatch(View view, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(1L, 2L, action, x, y, 0);
        view.dispatchTouchEvent(event);
        event.recycle();
    }

    private LocationMiniMapController controller(AtomicInteger creations, FakeMiniMap fake) {
        return new LocationMiniMapController(container, (context, parent) -> {
            creations.incrementAndGet();
            return new LocationMiniMapController.CreatedMap(new View(context), fake);
        });
    }

    private static VehicleStatus status(double lat, double lng, Long gpsTs) {
        return new VehicleStatus.Builder(46, 145, false, false, null, 17, 1_795_782_647L)
                .vin("TESTVIN")
                .location(lat, lng, gpsTs)
                .build();
    }

    private static final class FakeMiniMap implements LocationMiniMapController.MiniMap {
        int created;
        int inits;
        int starts;
        int resumes;
        int pauses;
        int destroys;
        int carUpdates;
        int fits;
        double fitZoom;
        double fitLat;
        double fitLng;
        double lat;
        double lng;

        @Override
        public void setNonInteractive(boolean nonInteractive) {
        }

        @Override
        public void init() {
            inits++;
        }

        @Override
        public void setCar(double lat, double lng, Double headingDeg) {
            carUpdates++;
            this.lat = lat;
            this.lng = lng;
        }

        @Override
        public void fitFocus(List<MapSurface.Point> points, double zoom) {
            fits++;
            fitZoom = zoom;
            if (points != null && !points.isEmpty()) {
                fitLat = points.get(0).lat;
                fitLng = points.get(0).lng;
            }
        }

        @Override
        public void onCreate(Bundle savedInstanceState) {
            created++;
        }

        @Override
        public void onStart() {
            starts++;
        }

        @Override
        public void onResume() {
            resumes++;
        }

        @Override
        public void onPause() {
            pauses++;
        }

        @Override
        public void onDestroy() {
            destroys++;
        }
    }
}
