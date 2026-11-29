package com.bydwatch.companion.data;

import android.app.Application;

import com.bydwatch.companion.model.VehicleStatus;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class LocationStoreTest {

    @Before
    public void setUp() {
        // Robolectric resets its SQLite shadows per test; a cached singleton would hold a dead handle.
        LocationStore.resetSingletonForTesting();
    }

    @After
    public void tearDown() {
        LocationStore.resetSingletonForTesting();
    }

    @Test
    public void headingIsNormalisedToDegreesClockwiseFromNorth() {
        assertEquals(195.9, LocationStore.normalizeHeading(195.89999389648438), 0.001);
        assertEquals(0.0, LocationStore.normalizeHeading(360), 0.001);
        assertEquals(350.0, LocationStore.normalizeHeading(-10), 0.001);
        assertEquals(90.0, LocationStore.normalizeHeading(450), 0.001);
        assertEquals(1.0, LocationStore.normalizeHeading(0.9999999), 0.001);
    }

    @Test
    public void repeatedFixAtTheSamePlaceIsOneRowAndKeepsTheLatestHeading() {
        Application app = RuntimeEnvironment.getApplication();
        LocationStore store = LocationStore.get(app);
        store.resetForTesting();

        store.recordNowForTesting(status(-5.420587, 105.269643, 1795782647L, 195.9), "test");
        store.recordNowForTesting(status(-5.420590, 105.269650, 1795782700L, 196.4), "test");

        assertEquals(1, store.rowCountForTesting());
        assertEquals(2, store.samplesForTesting());
        assertEquals(196.4, store.lastHeadingForTesting(), 0.001);
    }

    @Test
    public void parkedFixAfterTheMergeWindowOnlyMovesTheLastSeenTime() {
        Application app = RuntimeEnvironment.getApplication();
        LocationStore store = LocationStore.get(app);
        store.resetForTesting();

        store.recordNowForTesting(status(-5.420587, 105.269643, 1795700000L, 195.9), "test");
        // Same 40 m circle eleven hours later: still the same parking spot.
        store.recordNowForTesting(status(-5.420600, 105.269650, 1795740000L, null), "test");

        assertEquals(1, store.rowCountForTesting());
        assertEquals(2, store.samplesForTesting());
        assertEquals(1795740000L, store.lastTimestampForTesting());
    }

    @Test
    public void aRealMoveStartsANewRow() {
        Application app = RuntimeEnvironment.getApplication();
        LocationStore store = LocationStore.get(app);
        store.resetForTesting();

        store.recordNowForTesting(status(-5.420587, 105.269643, 1795782647L, 195.9), "test");
        store.recordNowForTesting(status(-5.430587, 105.269643, 1795782900L, 180.0), "test");

        assertEquals(2, store.rowCountForTesting());
    }

    @Test
    public void aFixWithoutVinOrCoordinatesIsSkipped() {
        Application app = RuntimeEnvironment.getApplication();
        LocationStore store = LocationStore.get(app);
        store.resetForTesting();

        VehicleStatus noVin = status(-5.42, 105.26, 1795782647L, null).toBuilder().vin("").build();
        store.recordNowForTesting(noVin, "test");
        store.recordNowForTesting(status(0.0, 0.0, 1795782647L, null), "test");

        assertEquals(0, store.rowCountForTesting());
    }

    @Test
    public void aDriveReportsDrivingEvenWithAThirtyMinuteSyncGap() {
        Application app = RuntimeEnvironment.getApplication();
        LocationStore store = LocationStore.get(app);
        store.resetForTesting();

        long now = System.currentTimeMillis() / 1000L;
        // ~7.8 km in 30 minutes ≈ 15 km/h, well above the idle cadence.
        store.recordNowForTesting(status(-5.420587, 105.269643, now - 1800L, 195.9), "test");
        store.recordNowForTesting(status(-5.490587, 105.339643, now - 60L, 200.0), "test");

        assertTrue(store.isDriving("VIN1234567890"));
    }

    @Test
    public void aParkedCarIsNotDriving() {
        Application app = RuntimeEnvironment.getApplication();
        LocationStore store = LocationStore.get(app);
        store.resetForTesting();

        long now = System.currentTimeMillis() / 1000L;
        store.recordNowForTesting(status(-5.420587, 105.269643, now - 3600L, 195.9), "test");
        store.recordNowForTesting(status(-5.420600, 105.269650, now - 60L, 196.0), "test");

        assertFalse(store.isDriving("VIN1234567890"));
    }

    @Test
    public void vinsWithPingsReturnsEachCarOnceInsideTheWindow() {
        Application app = RuntimeEnvironment.getApplication();
        LocationStore store = LocationStore.get(app);
        store.resetForTesting();

        long now = System.currentTimeMillis() / 1000L;
        store.recordNowForTesting(
                status(-5.420587, 105.269643, now - 600L, null).toBuilder().vin("VIN_A").build(), "test");
        store.recordNowForTesting(
                status(-5.430587, 105.279643, now - 300L, null).toBuilder().vin("VIN_A").build(), "test");
        store.recordNowForTesting(
                status(-5.440587, 105.289643, now - 200L, null).toBuilder().vin("VIN_B").build(), "test");

        List<String> vins = store.vinsWithPings(now - 900L, now);
        assertEquals(Arrays.asList("VIN_A", "VIN_B"), vins);
        assertTrue(store.vinsWithPings(now + 100L, now + 200L).isEmpty());
    }

    @Test
    public void cachedRoutesPersistAcrossReopenAndExpireAfterSevenDays() {
        Application app = RuntimeEnvironment.getApplication();
        LocationStore store = LocationStore.get(app);
        store.resetForTesting();

        long t = 1_700_000_000L;
        String key = "https://example.test/leg1";
        List<double[]> route = new ArrayList<>();
        route.add(new double[]{-5.420587, 105.269643});
        route.add(new double[]{-5.430587, 105.279643});
        route.add(new double[]{-5.440587, 105.289643});
        store.putCachedRoute(key, route, t);

        // A fresh singleton opens the same on-disk database again.
        LocationStore.resetSingletonForTesting();
        LocationStore reopened = LocationStore.get(app);

        List<double[]> cached = reopened.getCachedRoute(key, t + 6L * 24L * 3600L);
        assertNotNull(cached);
        assertEquals(3, cached.size());
        for (int i = 0; i < route.size(); i++) {
            assertEquals(route.get(i)[0], cached.get(i)[0], 1e-5);
            assertEquals(route.get(i)[1], cached.get(i)[1], 1e-5);
        }

        assertNull(reopened.getCachedRoute(key, t + LocationStore.ROUTE_CACHE_TTL_SECONDS + 1L));
    }

    private static VehicleStatus status(double lat, double lng, Long gpsTs, Double heading) {
        VehicleStatus.Builder builder = new VehicleStatus.Builder(
                46, 145, false, false, null, 17, 1795782647L)
                .vin("VIN1234567890")
                .location(lat, lng, gpsTs);
        if (heading != null) builder.gpsHeading(heading);
        return builder.build();
    }
}
