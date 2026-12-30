package com.bydwatch.companion.ui;

import android.app.Application;
import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.view.View;
import android.widget.TextView;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydGateway;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.SecureConfigStore;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.model.VehicleSummary;
import com.bydwatch.companion.protocol.WatchProtocol;
import com.overdrive.app.byd.cloud.BydCloudClient;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowAppWidgetManager;
import org.robolectric.shadows.ShadowLooper;
import org.xmlpull.v1.XmlPullParser;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class LocationFeatureTest {

    private Application app;
    private BydRepositoryTest.InMemoryConfigStore configStore;
    private BydRepositoryTest.FakeBydGateway fakeGateway;
    private BydRepository repository;
    private int locationWidgetId;

    private void awaitRepo() throws Exception {
        repository.getExecutor().submit(() -> {}).get(5, TimeUnit.SECONDS);
        ShadowLooper.idleMainLooper();
    }

    @Before
    public void setUp() {
        BydWatchApp.resetForTesting();
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("byd_widget_prefs", Context.MODE_PRIVATE).edit().clear().commit();

        configStore = new BydRepositoryTest.InMemoryConfigStore();
        configStore.setUsername("driver@byd.example");
        configStore.setPassword("secret123");
        configStore.setPin("123456");
        configStore.setVin("LGX_LOC_VIN");
        configStore.setVehicleName("Atto 1");

        fakeGateway = new BydRepositoryTest.FakeBydGateway();
        fakeGateway.currentStatus = new VehicleStatus.Builder(82, 330, true, false, 24, 18, 1700000000L)
                .vin("LGX_LOC_VIN")
                .modelName("Atto 1")
                .build();

        repository = new BydRepository(fakeGateway, configStore);
        BydWatchApp.setTestDependencies(configStore, fakeGateway, repository);

        AppWidgetManager mgr = AppWidgetManager.getInstance(app);
        ShadowAppWidgetManager shadowMgr = Shadows.shadowOf(mgr);
        locationWidgetId = shadowMgr.createWidget(LocationWidgetProvider.class, R.layout.widget_location);
    }

    @After
    public void tearDown() {
        WidgetSyncJobService.cancelPeriodicSync(app);
        BydWatchApp.resetForTesting();
    }

    @Test
    public void extractsGpsCoordinatesFromMultipleBydPayloadFormats() throws Exception {
        JSONObject nestedData = new JSONObject()
                .put("data", new JSONObject()
                        .put("latitude", -6.2088)
                        .put("longitude", 106.8456)
                        .put("gpsTimeStamp", 1700000000000L));
        double[] coords = BydCloudClient.extractGpsCoordinates(nestedData);
        assertNotNull(coords);
        assertEquals(-6.2088, coords[0], 1e-5);
        assertEquals(106.8456, coords[1], 1e-5);
        assertEquals(1700000000.0, coords[2], 1.0);

        JSONObject xyStrings = new JSONObject()
                .put("gpsInfo", new JSONObject()
                        .put("Y", "-6.17539")
                        .put("X", "106.82715"));
        double[] xy = BydCloudClient.extractGpsCoordinates(xyStrings);
        assertNotNull(xy);
        assertEquals(-6.17539, xy[0], 1e-5);
        assertEquals(106.82715, xy[1], 1e-5);

        JSONObject invalidZero = new JSONObject().put("latitude", 0.0).put("longitude", 0.0);
        assertNull(BydCloudClient.extractGpsCoordinates(invalidZero));
    }

    @Test
    public void vehicleStatusSerializesLocationAndRepositoryPreservesKnownLocationAcrossRefresh() throws Exception {
        VehicleStatus withLoc = fakeGateway.currentStatus.toBuilder()
                .location(-6.2088, 106.8456, 1700000200L)
                .build();
        VehicleStatus decoded = VehicleStatus.fromJson(withLoc.toJson());
        assertNotNull(decoded);
        assertTrue(decoded.hasLocation());
        assertEquals(-6.2088, decoded.latitude, 1e-5);
        assertEquals(106.8456, decoded.longitude, 1e-5);
        assertEquals(Long.valueOf(1700000200L), decoded.gpsTs);

        fakeGateway.currentLocation = new BydGateway.VehicleLocation(-6.2088, 106.8456, 1700000200L);
        String locResp = repository.processWatchJson("{\"id\":\"loc1\",\"action\":\"" + WatchProtocol.ACTION_LOCATION + "\"}");
        assertTrue(locResp.contains("\"ok\":true"));
        assertTrue(repository.getCachedStatus().hasLocation());

        // Subsequent status refresh without inline GPS still preserves last known vehicle coordinates
        String statusResp = repository.processWatchJson("{\"id\":\"st1\",\"action\":\"" + WatchProtocol.ACTION_STATUS + "\"}");
        assertTrue(statusResp.contains("\"ok\":true"));
        assertTrue(repository.getCachedStatus().hasLocation());
        assertEquals(-6.2088, repository.getCachedStatus().latitude, 1e-5);
    }

    @Test
    public void locationWidgetTapOpensInAppMapWithCachedCoordinates() throws Exception {
        AppWidgetManager mgr = AppWidgetManager.getInstance(app);
        ShadowAppWidgetManager shadowMgr = Shadows.shadowOf(mgr);
        LocationWidgetProvider provider = new LocationWidgetProvider();
        provider.onEnabled(app);
        provider.onUpdate(app, mgr, new int[]{locationWidgetId});

        View initialView = shadowMgr.getViewFor(locationWidgetId);
        assertEquals(app.getString(R.string.location_widget_empty),
                ((TextView) initialView.findViewById(R.id.tvLocationCoords)).getText().toString());

        WidgetActionReceiver actionReceiver = new WidgetActionReceiver();

        // Direct broadcast to exported LocationWidgetProvider must be ignored
        provider.onReceive(app, new Intent(app, LocationWidgetProvider.class)
                .setAction(LocationWidgetProvider.ACTION_LOCATION_REFRESH));
        awaitRepo();
        assertEquals(0, fakeGateway.fetchGpsCalls.get());

        fakeGateway.currentLocation = new BydGateway.VehicleLocation(-6.20880, 106.84560, 1700000300L);
        actionReceiver.onReceive(app, new Intent(app, WidgetActionReceiver.class)
                .setAction(LocationWidgetProvider.ACTION_LOCATION_REFRESH));
        awaitRepo();

        View updatedView = shadowMgr.getViewFor(locationWidgetId);
        assertEquals("-6.20880, 106.84560",
                ((TextView) updatedView.findViewById(R.id.tvLocationCoords)).getText().toString());
        String title = ((TextView) updatedView.findViewById(R.id.tvLocationTitle)).getText().toString();
        assertTrue(title.toUpperCase(Locale.US).contains("ATTO 1"));
        assertTrue(title.endsWith("Map"));

        // Tapping widget body opens the in-app map, the same way the main screen's location card does
        actionReceiver.onReceive(app, new Intent(app, WidgetActionReceiver.class)
                .setAction(LocationWidgetProvider.ACTION_LOCATION_NAVIGATE));
        ShadowLooper.idleMainLooper();

        Intent launchedMap = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(launchedMap);
        assertEquals(LocationMapActivity.class.getName(), launchedMap.getComponent().getClassName());
        assertEquals(-6.20880, launchedMap.getDoubleExtra(LocationMapActivity.EXTRA_LAT, 0), 1e-5);
        assertEquals(106.84560, launchedMap.getDoubleExtra(LocationMapActivity.EXTRA_LNG, 0), 1e-5);
        assertEquals("Atto 1", launchedMap.getStringExtra(LocationMapActivity.EXTRA_LABEL));
        assertTrue((launchedMap.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
    }

    @Test
    public void locationWidgetTapWithoutLocationOpensAppInsteadOfEmptyMap() {
        WidgetActionReceiver actionReceiver = new WidgetActionReceiver();
        actionReceiver.onReceive(app, new Intent(app, WidgetActionReceiver.class)
                .setAction(LocationWidgetProvider.ACTION_LOCATION_NAVIGATE));
        ShadowLooper.idleMainLooper();

        Intent launched = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(launched);
        assertEquals(MainActivity.class.getName(), launched.getComponent().getClassName());
        assertTrue((launched.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
    }

    @Test
    public void locationRefreshAdvancesSyncTimestampsEvenWhenGpsFixIsStale() throws Exception {
        AppWidgetManager mgr = AppWidgetManager.getInstance(app);
        ShadowAppWidgetManager shadowMgr = Shadows.shadowOf(mgr);
        LocationWidgetProvider provider = new LocationWidgetProvider();
        provider.onEnabled(app);
        provider.onUpdate(app, mgr, new int[]{locationWidgetId});

        // A stale 2023 GPS fix must not be what the user reads as "last synced".
        fakeGateway.currentLocation = new BydGateway.VehicleLocation(-6.2088, 106.8456, 1_700_000_000L);

        WidgetActionReceiver actionReceiver = new WidgetActionReceiver();
        actionReceiver.onReceive(app, new Intent(app, WidgetActionReceiver.class)
                .setAction(LocationWidgetProvider.ACTION_LOCATION_REFRESH));
        awaitRepo();

        VehicleStatus cached = repository.getCachedStatus();
        assertNotNull(cached);
        assertTrue(cached.hasLocation());
        assertEquals(Long.valueOf(1_700_000_000L), cached.gpsTs);
        assertTrue("status ts advances on a GPS refresh", cached.ts > 1_700_000_000L);

        long lastSyncMs = configStore.getWidgetLastSyncMs();
        assertTrue("widget last-sync advances on a GPS refresh", lastSyncMs > 1_700_000_000_000L);

        View view = shadowMgr.getViewFor(locationWidgetId);
        String title = ((TextView) view.findViewById(R.id.tvLocationTitle)).getText().toString();
        SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.US);
        String expected = clock.format(new Date(lastSyncMs));
        // Tolerate a minute rollover between the sync and this assertion.
        String expectedNext = clock.format(new Date(lastSyncMs + 60_000L));
        assertTrue("title shows the refresh clock: " + title,
                title.contains(expected) || title.contains(expectedNext));
        String staleClock = clock.format(new Date(1_700_000_000L * 1000L));
        if (!staleClock.equals(expected) && !staleClock.equals(expectedNext)) {
            assertFalse("title must not show the stale 2023 GPS clock: " + title,
                    title.contains(staleClock));
        }
    }

    @Test
    public void locationRefreshAdvancesSyncTimestampsEvenWhenGpsFixIsOlder() throws Exception {
        long gpsMs = 1700000000000L;
        long syncMs = 1700003600000L;
        configStore.setWidgetLastSyncMs(syncMs);

        VehicleStatus withLocation = new VehicleStatus.Builder(82, 330, true, false, 24, 18, 1700000000L)
                .vin("LGX_LOC_VIN")
                .modelName("Atto 1")
                .location(-6.2088, 106.8456, gpsMs / 1000L)
                .build();
        repository.setCachedStatus(withLocation);

        AppWidgetManager mgr = AppWidgetManager.getInstance(app);
        new LocationWidgetProvider().onUpdate(app, mgr, new int[]{locationWidgetId});
        ShadowLooper.idleMainLooper();

        View view = Shadows.shadowOf(mgr).getViewFor(locationWidgetId);
        String title = ((TextView) view.findViewById(R.id.tvLocationTitle)).getText().toString();
        SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.US);
        String expected = clock.format(new Date(syncMs));
        String stale = clock.format(new Date(gpsMs));
        assertTrue("title must show the newer sync clock: " + title, title.contains(expected));
        assertFalse("title must not show the older GPS clock: " + title, title.contains(stale));
    }

    @Test
    public void autoRefreshPreservesKnownLocationAndSecondaryWidgetPersistsSync() throws Exception {
        VehicleStatus known = new VehicleStatus.Builder(82, 330, true, false, 24, 18, 1700000000L)
                .vin("LGX_LOC_VIN")
                .modelName("Atto 1")
                .vehicleOn(true)
                .location(-6.2088, 106.8456, 1700000200L)
                .build();
        repository.setCachedStatus(known);
        fakeGateway.currentStatus = new VehicleStatus.Builder(82, 330, true, false, 24, 18, 1700000700L)
                .vin("LGX_LOC_VIN")
                .modelName("Atto 1")
                .vehicleOn(false)
                .build();

        String lockResponse = repository.processWatchJson(
                "{\"id\":\"lock1\",\"action\":\"" + WatchProtocol.ACTION_LOCK + "\"}");
        assertTrue(lockResponse.contains("\"ok\":true"));
        VehicleStatus afterLock = repository.getCachedStatus();
        assertNotNull(afterLock);
        assertTrue(afterLock.hasLocation());
        assertEquals(-6.2088, afterLock.latitude, 1e-5);
        assertEquals(106.8456, afterLock.longitude, 1e-5);

        List<VehicleSummary> cars = new ArrayList<>();
        cars.add(new VehicleSummary("LGX_LOC_VIN", "Atto 1", "", "EV"));
        cars.add(new VehicleSummary("LGX_SECOND_VIN", "Seal", "", "EV"));
        configStore.setVehicles(cars);

        AppWidgetManager mgr = AppWidgetManager.getInstance(app);
        int vehicleWidgetId = Shadows.shadowOf(mgr)
                .createWidget(VehicleWidgetProvider.class, R.layout.widget_vehicle_2x2);
        configStore.setWidgetVehicle(vehicleWidgetId, "LGX_SECOND_VIN");

        fakeGateway.currentStatus = new VehicleStatus.Builder(64, 352, true, false, 23, 21, 1700000800L)
                .vin("LGX_SECOND_VIN")
                .modelName("Seal")
                .build();

        VehicleWidgetProvider.refreshVehicleAsync(app, "LGX_SECOND_VIN");
        awaitRepo();

        android.content.SharedPreferences prefs = app.getSharedPreferences(
                "byd_widget_prefs", Context.MODE_PRIVATE);
        assertTrue("secondary widget sync timestamp must be recorded",
                prefs.getLong("widget_sync_ms_" + vehicleWidgetId, 0L) > 0L);
        String persisted = prefs.getString("widget_status_" + vehicleWidgetId, null);
        assertNotNull(persisted);
        assertTrue("secondary widget must persist its own car telemetry", persisted.contains("\"soc\":64"));
    }

    @Test
    public void streetFormattingExtractsThoroughfareSkipsPlusCodesAndParsesNominatim() throws Exception {
        android.location.Address addr = new android.location.Address(Locale.US);
        addr.setThoroughfare("Jl. Pangeran Antasari");
        addr.setSubLocality("Kedamaian");
        assertEquals("Jl. Pangeran Antasari, Kedamaian", VehicleLocationHelper.formatStreetAddress(addr));

        android.location.Address plusCodeOnly = new android.location.Address(Locale.US);
        plusCodeOnly.setFeatureName("JP74+8X");
        plusCodeOnly.setLocality("Bandar Lampung");
        assertEquals("Bandar Lampung", VehicleLocationHelper.formatStreetAddress(plusCodeOnly));

        JSONObject nominatim = new JSONObject()
                .put("address", new JSONObject()
                        .put("road", "Jl. Jenderal Sudirman")
                        .put("suburb", "Enggal")
                        .put("city", "Bandar Lampung"));
        assertEquals("Jl. Jenderal Sudirman, Enggal", VehicleLocationHelper.parseNominatimStreet(nominatim));
    }

    @Test
    public void explicitMapRefreshBypassesConsumerDebounceAndSurfacesErrors() throws Exception {
        // Establish a known location, then a status payload without GPS: enrichment must keep it.
        repository.setCachedStatus(fakeGateway.currentStatus.toBuilder()
                .location(-6.2088, 106.8456, 1_700_000_200L)
                .build());
        int before = fakeGateway.fetchRealtimeCalls.get();

        // A consumer refresh owns the 15s debounce window; the explicit UI path must still fetch.
        repository.refreshNow(0);
        awaitRepo();
        assertEquals(before + 1, fakeGateway.fetchRealtimeCalls.get());

        CompletableFuture<VehicleStatus> success = new CompletableFuture<>();
        repository.refreshFromUi(new BydRepository.RefreshCallback() {
            @Override
            public void onSuccess(VehicleStatus status) {
                success.complete(status);
            }

            @Override
            public void onError(String message) {
                success.completeExceptionally(new AssertionError(message));
            }
        });

        VehicleStatus refreshed = success.get(5, TimeUnit.SECONDS);
        assertEquals("explicit UI refresh must bypass the consumer debounce",
                before + 2, fakeGateway.fetchRealtimeCalls.get());
        assertNotNull(refreshed);
        assertTrue(refreshed.hasLocation());
        assertEquals(-6.2088, refreshed.latitude, 1e-5);
        assertEquals(106.8456, refreshed.longitude, 1e-5);
        assertTrue("manual sync must advance the widget sync clock",
                configStore.getWidgetLastSyncMs() > 0L);

        fakeGateway.transportError = new IOException("network down");
        CompletableFuture<String> failure = new CompletableFuture<>();
        repository.refreshFromUi(new BydRepository.RefreshCallback() {
            @Override
            public void onSuccess(VehicleStatus status) {
                failure.completeExceptionally(new AssertionError("expected an error"));
            }

            @Override
            public void onError(String message) {
                failure.complete(message);
            }
        });
        String error = failure.get(5, TimeUnit.SECONDS);
        assertNotNull(error);
        assertFalse(error.trim().isEmpty());
    }

    @Test
    public void effectiveSyncSecondsReflectsManualSyncEvenWhenGpsFixIsOlder() {
        // Manual sync (in millis) is newer than the stale 2023 GPS fix (in seconds).
        assertEquals(1_800_000_000L,
                LocationMapActivity.effectiveSyncSeconds(1_700_000_000L, 1_800_000_000_000L));
        // Millisecond GPS timestamps are normalized to seconds.
        assertEquals(1_800_000_000L,
                LocationMapActivity.effectiveSyncSeconds(1_800_000_000_000L, 0L));
        // Missing GPS falls back to the sync clock; both missing renders as unknown (0).
        assertEquals(1_800_000_000L,
                LocationMapActivity.effectiveSyncSeconds(null, 1_800_000_000_000L));
        assertEquals(0L, LocationMapActivity.effectiveSyncSeconds(null, 0L));
    }

    @Test
    public void statusTransitionToParkedCapturesParkedArrivalGps() throws Exception {
        // Last driving fix: the car is still on and far from where it eventually parks.
        repository.setCachedStatus(fakeGateway.currentStatus.toBuilder()
                .vehicleOn(true)
                .location(-6.2088, 106.8456, 1_700_000_200L)
                .build());

        // Realtime telemetry reports the car just switched off and carries no GPS.
        fakeGateway.currentStatus = new VehicleStatus.Builder(70, 260, true, false, 25, 20, 1_700_000_500L)
                .vin("LGX_LOC_VIN")
                .modelName("Atto 1")
                .vehicleOn(false)
                .build();
        fakeGateway.currentLocation = new BydGateway.VehicleLocation(
                -6.9175, 107.6191, 1_700_000_400L, 187.5);

        int gpsBefore = fakeGateway.fetchGpsCalls.get();
        String resp = repository.processWatchJson(
                "{\"id\":\"park1\",\"action\":\"" + WatchProtocol.ACTION_STATUS + "\"}");
        assertTrue(resp.contains("\"ok\":true"));
        assertEquals("parked arrival must query the GPS endpoint once",
                gpsBefore + 1, fakeGateway.fetchGpsCalls.get());

        VehicleStatus parked = repository.getCachedStatus();
        assertNotNull(parked);
        assertFalse(parked.vehicleOn);
        assertTrue("the parked destination replaces the last driving fix", parked.hasLocation());
        assertEquals(-6.9175, parked.latitude, 1e-5);
        assertEquals(107.6191, parked.longitude, 1e-5);
        assertEquals(Long.valueOf(1_700_000_400L), parked.gpsTs);
        assertEquals(Double.valueOf(187.5), parked.gpsHeading);
    }

    @Test
    public void autoRefreshPreservesKnownLocationAndRefreshVehiclePersistsSecondaryWidgetSync()
            throws Exception {
        // autoRefresh (through a mutating command) must not drop a known GPS fix.
        repository.setCachedStatus(fakeGateway.currentStatus.toBuilder()
                .location(-6.2088, 106.8456, 1_700_000_200L)
                .build());
        String lockResp = repository.processWatchJson(
                "{\"id\":\"lk1\",\"action\":\"" + WatchProtocol.ACTION_LOCK + "\"}");
        assertTrue(lockResp.contains("\"ok\":true"));
        assertTrue(repository.getCachedStatus().hasLocation());
        assertEquals(-6.2088, repository.getCachedStatus().latitude, 1e-5);

        // A widget bound to a secondary car must persist its own telemetry and sync timestamp.
        configStore.setVehicles(Arrays.asList(
                new VehicleSummary("LGX_LOC_VIN", "Atto 1", "", ""),
                new VehicleSummary("LGX_SECOND_VIN", "Seal", "", "")));
        AppWidgetManager mgr = AppWidgetManager.getInstance(app);
        ShadowAppWidgetManager shadowMgr = Shadows.shadowOf(mgr);
        int secondaryId = shadowMgr.createWidget(VehicleWidgetProvider.class, R.layout.widget_vehicle_4x1);
        configStore.setWidgetVehicle(secondaryId, "LGX_SECOND_VIN");

        fakeGateway.currentStatus = new VehicleStatus.Builder(66, 250, false, false, 25, 20, 1_700_000_300L)
                .vin("LGX_SECOND_VIN")
                .modelName("Seal")
                .build();
        VehicleWidgetProvider.refreshVehicleAsync(app, "LGX_SECOND_VIN");
        awaitRepo();

        android.content.SharedPreferences prefs =
                app.getSharedPreferences("byd_widget_prefs", Context.MODE_PRIVATE);
        assertEquals("LGX_SECOND_VIN",
                prefs.getString("widget_status_vin_" + secondaryId, null));
        assertTrue(prefs.getLong("widget_sync_ms_" + secondaryId, 0L) > 0L);
    }

    @Test
    public void journeyCarBadgeLabelResolvesModelNameAndVinSuffix() {
        List<VehicleSummary> vehicles = Arrays.asList(
                new VehicleSummary("LGX1234567890ABC", "Atto 3", "", ""),
                new VehicleSummary("LGX9999999999XYZ", "Seal", "", ""));

        assertEquals("Atto 3",
                JourneyListActivity.formatCarBadgeLabel("LGX1234567890ABC", vehicles, false));
        assertEquals("Atto 3 \u00B7 0ABC",
                JourneyListActivity.formatCarBadgeLabel("LGX1234567890ABC", vehicles, true));
        assertEquals("Seal",
                JourneyListActivity.formatCarBadgeLabel("LGX9999999999XYZ", vehicles, false));
        assertEquals("BYD",
                JourneyListActivity.formatCarBadgeLabel("UNKNOWN_VIN_1234", vehicles, false));
        assertEquals("BYD \u00B7 1234",
                JourneyListActivity.formatCarBadgeLabel("UNKNOWN_VIN_1234", vehicles, true));
        assertEquals("BYD", JourneyListActivity.formatCarBadgeLabel(null, vehicles, false));
    }

    @Test
    public void journeyTrackingPromptRespectsEnabledAndNeverShowAgain() {
        SharedPreferences prefs = app.getSharedPreferences(
                "test_journey_prompt_prefs", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        ConfigStore store = new SecureConfigStore(prefs);

        assertTrue("prompt shows when tracking is off and never dismissed",
                JourneyListActivity.shouldShowTrackingPrompt(store, false));
        assertFalse("null store must never show the prompt",
                JourneyListActivity.shouldShowTrackingPrompt(null, false));
        assertFalse("session dismissal hides the prompt",
                JourneyListActivity.shouldShowTrackingPrompt(store, true));

        store.setDriveTrackingEnabled(true);
        assertFalse("enabled tracking hides the prompt",
                JourneyListActivity.shouldShowTrackingPrompt(store, false));

        store.setDriveTrackingEnabled(false);
        store.setJourneyTrackingPromptDismissed(true);
        assertFalse("never show again hides the prompt",
                JourneyListActivity.shouldShowTrackingPrompt(store, false));
    }

    @Test
    public void hasCarCoordinatesRejectsInvalidCoordinatesAndAcceptsBandarLampung() throws Exception {
        final Method helper;
        try {
            helper = LocationMapActivity.class.getDeclaredMethod(
                    "hasCarCoordinates", double.class, double.class);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(
                    "Missing package-private static helper LocationMapActivity.hasCarCoordinates(double, double)",
                    e);
        }

        int modifiers = helper.getModifiers();
        assertTrue("hasCarCoordinates must be static", Modifier.isStatic(modifiers));
        assertFalse("hasCarCoordinates must be package-private",
                Modifier.isPublic(modifiers) || Modifier.isPrivate(modifiers) || Modifier.isProtected(modifiers));
        assertEquals("hasCarCoordinates must return boolean", boolean.class, helper.getReturnType());

        assertFalse("NaN coordinates must be invalid",
                (Boolean) helper.invoke(null, Double.NaN, Double.NaN));
        assertFalse("NaN latitude must be invalid",
                (Boolean) helper.invoke(null, Double.NaN, 105.26));
        assertFalse("NaN longitude must be invalid",
                (Boolean) helper.invoke(null, -5.41, Double.NaN));
        assertFalse("Origin (0, 0) must be invalid",
                (Boolean) helper.invoke(null, 0.0, 0.0));
        assertFalse("Out-of-range latitude (> 90) must be invalid",
                (Boolean) helper.invoke(null, 91.0, 105.26));
        assertFalse("Out-of-range latitude (< -90) must be invalid",
                (Boolean) helper.invoke(null, -91.0, 105.26));
        assertFalse("Out-of-range longitude (> 180) must be invalid",
                (Boolean) helper.invoke(null, -5.41, 181.0));
        assertFalse("Out-of-range longitude (< -180) must be invalid",
                (Boolean) helper.invoke(null, -5.41, -181.0));
        assertFalse("Infinite latitude must be invalid",
                (Boolean) helper.invoke(null, Double.POSITIVE_INFINITY, 105.26));
        assertFalse("Infinite longitude must be invalid",
                (Boolean) helper.invoke(null, -5.41, Double.NEGATIVE_INFINITY));

        assertTrue("Valid Bandar Lampung coordinate must be accepted",
                (Boolean) helper.invoke(null, -5.41, 105.26));
    }

    @Test
    public void locationMapLayoutExposesBtnMapRefresh() throws Exception {
        final String androidNs = "http://schemas.android.com/apk/res/android";
        int refreshId = app.getResources().getIdentifier("btnMapRefresh", "id", app.getPackageName());
        boolean foundInLayout = false;
        boolean hasRefreshIcon = false;
        boolean hasRefreshDesc = false;

        XmlResourceParser parser = app.getResources().getLayout(R.layout.activity_location_map);
        try {
            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    int attrResId = parser.getAttributeResourceValue(androidNs, "id", 0);
                    String rawId = parser.getAttributeValue(androidNs, "id");
                    boolean isRefreshButton = (refreshId != 0 && attrResId == refreshId)
                            || "@id/btnMapRefresh".equals(rawId)
                            || "@+id/btnMapRefresh".equals(rawId)
                            || (attrResId != 0 && "btnMapRefresh".equals(safeResourceEntryName(attrResId)));
                    if (isRefreshButton) {
                        foundInLayout = true;
                        int srcResId = parser.getAttributeResourceValue(androidNs, "src", 0);
                        String rawSrc = parser.getAttributeValue(androidNs, "src");
                        hasRefreshIcon = (srcResId != 0 && "ic_map_refresh".equals(safeResourceEntryName(srcResId)))
                                || "@drawable/ic_map_refresh".equals(rawSrc);
                        int descResId = parser.getAttributeResourceValue(androidNs, "contentDescription", 0);
                        String rawDesc = parser.getAttributeValue(androidNs, "contentDescription");
                        hasRefreshDesc = (descResId != 0 && "map_refresh".equals(safeResourceEntryName(descResId)))
                                || "@string/map_refresh".equals(rawDesc);
                        break;
                    }
                }
                event = parser.next();
            }
        } finally {
            parser.close();
        }

        assertTrue("LocationMapActivity layout must expose btnMapRefresh", foundInLayout);
        assertTrue("btnMapRefresh must use ic_map_refresh", hasRefreshIcon);
        assertTrue("btnMapRefresh must use map_refresh contentDescription", hasRefreshDesc);
    }

    private String safeResourceEntryName(int resId) {
        try {
            return app.getResources().getResourceEntryName(resId);
        } catch (Resources.NotFoundException ignored) {
            return null;
        }
    }
}
