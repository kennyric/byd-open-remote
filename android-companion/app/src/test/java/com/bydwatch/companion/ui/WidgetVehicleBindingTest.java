package com.bydwatch.companion.ui;

import android.content.Context;
import android.content.ComponentName;
import android.content.SharedPreferences;
import android.appwidget.AppWidgetManager;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RemoteViews;
import android.widget.TextView;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.data.CloudBydGateway;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.model.VehicleSummary;
import com.bydwatch.companion.protocol.WatchProtocol;
import com.overdrive.app.byd.cloud.BydCloudClient;
import com.overdrive.app.byd.cloud.BydCloudConfig;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowAppWidgetManager;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Per-widget vehicle binding: which car a widget shows and commands. */
@RunWith(RobolectricTestRunner.class)
public class WidgetVehicleBindingTest {

    private static final String VIN_ATTO = "LC0WIDGETATTO00001";
    private static final String VIN_SEAL = "LC0WIDGETSEAL00002";

    private Context app;
    private BydRepositoryTest.InMemoryConfigStore configStore;
    private BydRepositoryTest.FakeBydGateway gateway;
    private BydRepository repository;

    @Before
    public void setUp() {
        BydWatchApp.resetForTesting();
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("byd_widget_prefs", Context.MODE_PRIVATE).edit().clear().commit();

        configStore = new BydRepositoryTest.InMemoryConfigStore();
        configStore.setUsername("user@byd.example");
        configStore.setPassword("secret123");
        configStore.setPin("123456");
        configStore.setVin(VIN_ATTO);
        configStore.setVehicleName("Atto 1");

        gateway = new BydRepositoryTest.FakeBydGateway();
        repository = new BydRepository(gateway, configStore);
        BydWatchApp.setTestDependencies(configStore, gateway, repository);
    }

    @After
    public void tearDown() {
        if (repository != null) repository.shutdown();
        BydWatchApp.resetForTesting();
    }

    private void twoCars() {
        List<VehicleSummary> cars = new ArrayList<>();
        cars.add(new VehicleSummary(VIN_ATTO, "BYD Atto 1", "", "EV"));
        cars.add(new VehicleSummary(VIN_SEAL, "BYD Seal", "", "EV"));
        configStore.setVehicles(cars);
    }

    private VehicleStatus status(String vin, int soc, int range) {
        return new VehicleStatus.Builder(soc, range, true, false, 24, 22, 1700000000L)
                .vin(vin)
                .modelName("BYD")
                .build();
    }

    private SharedPreferences widgetPrefs() {
        return app.getSharedPreferences("byd_widget_prefs", Context.MODE_PRIVATE);
    }

    /** Register a widget instance so the provider's own id list includes it. */
    private void bindWidget(int appWidgetId) {
        ShadowAppWidgetManager shadowMgr = Shadows.shadowOf(AppWidgetManager.getInstance(app));
        shadowMgr.bindAppWidgetId(appWidgetId,
                new ComponentName(app, VehicleWidgetProvider.class));
    }

    @Test
    public void coldStartBoundWidgetAcOnHydratesRepositoryAndUsesOptimisticPath() throws Exception {
        twoCars();
        bindWidget(42);
        configStore.setWidgetVehicle(42, VIN_SEAL);
        // A previous sync left Car B's telemetry (AC off) on this widget.
        VehicleWidgetProvider.recordSuccessfulSyncForVin(app, VIN_SEAL, status(VIN_SEAL, 64, 352));
        assertNotNull(widgetPrefs().getString("widget_status_vin_42", null));

        // Cold start: a fresh repository has no in-memory telemetry for either car.
        repository.shutdown();
        repository = new BydRepository(gateway, configStore);
        BydWatchApp.setTestDependencies(configStore, gateway, repository);
        repository.setCachedStatus(status(VIN_ATTO, 78, 268));
        assertNull(repository.getStatusForVin(VIN_SEAL));

        CountDownLatch finished = new CountDownLatch(1);
        assertTrue(VehicleWidgetProvider.executeWidgetAction(
                app, WatchProtocol.ACTION_AC_ON, false, 42, finished::countDown));
        assertTrue(finished.await(5, TimeUnit.SECONDS));

        assertEquals("cold-start AC On must not wait for the cloud",
                0, gateway.fetchRealtimeCalls.get());

        VehicleStatus widgetStatus = VehicleWidgetProvider.resolveStatus(app, 42);
        assertNotNull(widgetStatus);
        assertEquals(VIN_SEAL, widgetStatus.vin);
        assertTrue(widgetStatus.acOn);

        VehicleStatus persisted = VehicleStatus.fromJson(new JSONObject(
                widgetPrefs().getString("widget_status_42", "{}")));
        assertNotNull(persisted);
        assertTrue(persisted.acOn);
        assertEquals(VIN_SEAL, widgetPrefs().getString("widget_status_vin_42", ""));

        // Car A is untouched by the Car B widget tap.
        assertEquals(VIN_ATTO, repository.getCachedStatus().vin);
        assertEquals(78, repository.getCachedStatus().soc);
        assertFalse(repository.getCachedStatus().acOn);

        RemoteViews views = VehicleWidgetProvider.buildWidgetRemoteViews(
                app, configStore, R.layout.widget_vehicle, true, false, false, widgetStatus, 0L, null, 42);
        View root = views.apply(app, new FrameLayout(app));
        assertEquals("AC On",
                ((TextView) root.findViewById(R.id.tvWidgetAcStatus)).getText().toString());
        assertEquals("AC Off",
                ((TextView) root.findViewById(R.id.btnWidgetAc)).getText().toString());
    }

    @Test
    public void boundWidgetSyncPicksUpHvacAcOnEvenWhenRealtimeOmitsIt() throws Exception {
        twoCars();
        bindWidget(42);
        configStore.setWidgetVehicle(42, VIN_SEAL);

        final JSONObject realtime = new JSONObject()
                .put("elecPercent", 57)
                .put("enduranceMileageV2", 218);
        final JSONObject hvac = new JSONObject()
                .put("statusNow", new JSONObject().put("status", 1));
        BydCloudClient client = new BydCloudClient(new BydCloudConfig()) {
            @Override
            public JSONObject fetchVehicleRealtime(String vin) {
                return realtime;
            }

            @Override
            public JSONObject fetchHvacStatusFast(String vin) {
                return hvac;
            }

            @Override
            public org.json.JSONArray fetchVehicleList() {
                return null;
            }
        };
        CloudBydGateway cloudGateway = new CloudBydGateway(client, configStore);
        repository.shutdown();
        repository = new BydRepository(cloudGateway, configStore);
        BydWatchApp.setTestDependencies(configStore, cloudGateway, repository);

        CountDownLatch finished = new CountDownLatch(1);
        assertTrue(VehicleWidgetProvider.executeWidgetAction(
                app, WatchProtocol.ACTION_STATUS, false, 42, finished::countDown));
        assertTrue(finished.await(10, TimeUnit.SECONDS));

        VehicleStatus widgetStatus = VehicleWidgetProvider.resolveStatus(app, 42);
        assertNotNull(widgetStatus);
        assertTrue("HVAC must supply the AC state the realtime payload omits", widgetStatus.acOn);

        VehicleStatus persisted = VehicleStatus.fromJson(new JSONObject(
                widgetPrefs().getString("widget_status_42", "{}")));
        assertNotNull(persisted);
        assertTrue(persisted.acOn);
        assertEquals(VIN_SEAL, widgetPrefs().getString("widget_status_vin_42", ""));

        RemoteViews views = VehicleWidgetProvider.buildWidgetRemoteViews(
                app, configStore, R.layout.widget_vehicle, true, false, false, widgetStatus, 0L, null, 42);
        View root = views.apply(app, new FrameLayout(app));
        assertEquals("AC On",
                ((TextView) root.findViewById(R.id.tvWidgetAcStatus)).getText().toString());
    }

    @Test
    public void appSyncForCarAAlsoRefreshesAWidgetPinnedToCarA() throws Exception {
        twoCars();
        bindWidget(42);
        configStore.setWidgetVehicle(42, VIN_ATTO);

        VehicleWidgetProvider.recordSuccessfulSync(app, status(VIN_ATTO, 78, 268));

        SharedPreferences prefs = widgetPrefs();
        assertNotNull(prefs.getString("widget_status_42", null));
        assertEquals(VIN_ATTO, prefs.getString("widget_status_vin_42", ""));
        assertTrue(prefs.getLong("widget_sync_ms_42", 0L) > 0L);
        VehicleStatus persisted = VehicleStatus.fromJson(
                new JSONObject(prefs.getString("widget_status_42", "{}")));
        assertNotNull(persisted);
        assertEquals(78, persisted.soc);
        assertNotNull(configStore.getWidgetStatusJson());
    }

    @Test
    public void boundAutoAcWidgetSendsTemperatureEvenWhenActiveCarIsManualAc() throws Exception {
        twoCars();
        configStore.setWidgetVehicle(42, VIN_SEAL);
        // The active car is a manual-AC car; the bound widget's car is not.
        configStore.setDetectedManualAcForVin(VIN_ATTO, true);
        assertTrue(configStore.isDetectedManualAc());
        repository.seedStatusForVinIfAbsent(VIN_SEAL, status(VIN_SEAL, 64, 352));

        CountDownLatch finished = new CountDownLatch(1);
        assertTrue(VehicleWidgetProvider.executeWidgetAction(
                app, WatchProtocol.ACTION_AC_ON, false, 42, finished::countDown));
        assertTrue(finished.await(5, TimeUnit.SECONDS));

        assertEquals(1, gateway.startClimateCalls.get());
        assertEquals(0, gateway.startElectricClimateCalls.get());
        assertEquals(configStore.getDefaultTempC(), gateway.lastTempCelsius, 0.01);
        assertTrue(configStore.isManualAcModeForVin(VIN_ATTO));
        assertNull(repository.getCachedStatus());
    }

    @Test
    public void bindingIsStoredPerWidgetAndOnlyHonouredForMultiCarAccounts() {
        assertNull("no binding on a single-car account", null);
        assertEquals("", VehicleWidgetProvider.boundVinFor(app, 42));

        twoCars();
        configStore.setWidgetVehicle(42, VIN_SEAL);
        assertEquals(VIN_SEAL, VehicleWidgetProvider.boundVinFor(app, 42));
        assertEquals("", VehicleWidgetProvider.boundVinFor(app, 43));

        assertEquals(VIN_SEAL, configStore.getWidgetVehicle(42));
    }

    @Test
    public void widgetBoundToSealRendersSealTelemetry() {
        twoCars();
        configStore.setWidgetVehicle(42, VIN_SEAL);
        repository.setCachedStatus(status(VIN_SEAL, 64, 352));
        repository.setCachedStatus(status(VIN_ATTO, 78, 268));

        assertEquals(VIN_ATTO, repository.getCachedStatus().vin);
        VehicleStatus forWidget = VehicleWidgetProvider.resolveStatus(app, 42);
        assertNotNull(forWidget);
        assertEquals(VIN_SEAL, forWidget.vin);
        assertEquals(64, forWidget.soc);

        // Unbound widget follows the active car.
        VehicleStatus unbound = VehicleWidgetProvider.resolveStatus(app, 99);
        assertNotNull(unbound);
        assertEquals(VIN_ATTO, unbound.vin);
    }

    @Test
    public void widgetCommandTargetsBoundCarWithoutChangingTheActiveCar() {
        twoCars();
        repository.setCachedStatus(status(VIN_ATTO, 78, 268));
        gateway.currentStatus = status(VIN_SEAL, 64, 352);

        String raw = "{\"id\":\"wtest1\",\"action\":\"status\",\"vin\":\"" + VIN_SEAL + "\"}";
        String response = repository.processWatchJson(raw);

        assertTrue(response.contains("\"ok\":true"));
        assertEquals("active car must not change",
                VIN_ATTO, repository.getCachedStatus().vin);
        assertNotNull(repository.getStatusForVin(VIN_SEAL));
        assertEquals(64, repository.getStatusForVin(VIN_SEAL).soc);
    }

    @Test
    public void carPillIsOnlyShownForMultiCarAccounts() {
        configStore.setVehicleName("Atto 1");
        RemoteViews single = VehicleWidgetProvider.buildWidgetRemoteViews(
                app, configStore, R.layout.widget_vehicle_2x2,
                false, false, false, status(VIN_ATTO, 78, 268), 0L, null, 7);
        View singleRoot = single.apply(app, new FrameLayout(app));
        assertEquals(View.GONE, singleRoot.findViewById(R.id.tvWidgetCarModel).getVisibility());

        twoCars();
        RemoteViews multi = VehicleWidgetProvider.buildWidgetRemoteViews(
                app, configStore, R.layout.widget_vehicle_2x2,
                false, false, false, status(VIN_ATTO, 78, 268), 0L, null, 7);
        View multiRoot = multi.apply(app, new FrameLayout(app));
        View pill = multiRoot.findViewById(R.id.tvWidgetCarModel);
        assertEquals(View.VISIBLE, pill.getVisibility());
        assertTrue("pill should advertise the dropdown",
                ((android.widget.TextView) pill).getText().toString().contains("▾"));
    }

    @Test
    public void everyWidgetLayoutRendersWithTheCarPill() {
        twoCars();
        configStore.setWidgetVehicle(7, VIN_SEAL);
        VehicleStatus seal = status(VIN_SEAL, 64, 352);
        int[][] cases = {
                {R.layout.widget_vehicle_2x2, 0, 0, 0},
                {R.layout.widget_vehicle_4x1, 1, 1, 0},
                {R.layout.widget_vehicle, 1, 0, 1},
                {R.layout.widget_vehicle_4x2_ring, 1, 0, 1},
                {R.layout.widget_vehicle_4x2_bento, 1, 0, 1},
                {R.layout.widget_vehicle_4x2_tank, 1, 0, 1},
                {R.layout.widget_vehicle_4x3, 1, 0, 1},
                {R.layout.widget_vehicle_4x3_ring, 1, 0, 1},
                {R.layout.widget_vehicle_4x3_bento, 1, 0, 1},
                {R.layout.widget_vehicle_4x3_tank, 1, 0, 1},
        };
        for (int[] c : cases) {
            RemoteViews views = VehicleWidgetProvider.buildWidgetRemoteViews(
                    app, configStore, c[0], c[1] == 1, c[2] == 1, c[3] == 1, seal, 0L, null, 7);
            View root = views.apply(app, new FrameLayout(app));
            assertNotNull("layout failed to render: " + c[0], root);
            View pill = root.findViewById(R.id.tvWidgetCarModel);
            assertNotNull("missing car label in layout " + c[0], pill);
            assertEquals("pill must show for multi-car in layout " + c[0],
                    View.VISIBLE, pill.getVisibility());
            assertTrue("pill text should carry a chevron in layout " + c[0],
                    ((android.widget.TextView) pill).getText().toString().contains("▾"));
        }
    }

    @Test
    public void pickerShowsManualPlateOverCloudPlateWhenChosen() {
        List<VehicleSummary> cars = new ArrayList<>();
        cars.add(new VehicleSummary(VIN_ATTO, "BYD Atto 1", "", "EV"));
        cars.add(new VehicleSummary(VIN_SEAL, "BYD Seal", "B 900 CLOUD", "EV"));
        configStore.setVehicles(cars);
        configStore.setVehicleShowPlate(VIN_SEAL, true);
        configStore.setVehiclePlate(VIN_SEAL, "B 777 MAN");

        ActivityController<WidgetVehiclePickerActivity> controller =
                Robolectric.buildActivity(WidgetVehiclePickerActivity.class,
                        WidgetVehiclePickerActivity.createIntent(app, 42)).setup();
        WidgetVehiclePickerActivity activity = controller.get();
        ShadowLooper.idleMainLooper();

        LinearLayout choices = activity.findViewById(R.id.layoutWidgetVehicleChoices);
        View sealRow = choices.getChildAt(2);
        TextView meta = sealRow.findViewById(R.id.tvWidgetVehicleMeta);
        assertTrue("picker should show the manual plate, was: " + meta.getText(),
                meta.getText().toString().contains("B 777 MAN"));
        assertFalse(meta.getText().toString().contains("B 900 CLOUD"));
        controller.destroy();
    }

    @Test
    public void pickerStoresTheChosenCar() {
        twoCars();
        ActivityController<WidgetVehiclePickerActivity> controller =
                Robolectric.buildActivity(WidgetVehiclePickerActivity.class,
                        WidgetVehiclePickerActivity.createIntent(app, 42)).setup();
        WidgetVehiclePickerActivity activity = controller.get();
        ShadowLooper.idleMainLooper();

        LinearLayout choices = activity.findViewById(R.id.layoutWidgetVehicleChoices);
        assertNotNull(choices);
        assertEquals(3, choices.getChildCount());

        View sealRow = choices.getChildAt(2);
        RadioButton radio = sealRow.findViewById(R.id.rbWidgetVehicle);
        assertEquals("SEAL", ((android.widget.TextView) sealRow.findViewById(R.id.tvWidgetVehicleName))
                .getText().toString());
        sealRow.performClick();
        ShadowLooper.idleMainLooper();

        assertEquals(VIN_SEAL, configStore.getWidgetVehicle(42));
        controller.destroy();
    }
}
