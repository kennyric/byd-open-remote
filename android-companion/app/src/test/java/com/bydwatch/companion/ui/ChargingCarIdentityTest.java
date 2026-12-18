package com.bydwatch.companion.ui;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.model.VehicleSummary;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Charging page cards use the same identity choice as the garage and main carousel. */
@RunWith(RobolectricTestRunner.class)
public class ChargingCarIdentityTest {

    private static final String VIN_A = "LC0TESTVINA1234";
    private static final String VIN_B = "LC0TESTVINB5678";

    private BydRepositoryTest.InMemoryConfigStore store;
    private BydRepository repository;
    private ActivityController<ChargingActivity> controller;

    @Before
    public void setUp() {
        ChargingMotion.setEnabledForTesting(false);
        store = new BydRepositoryTest.InMemoryConfigStore();
        store.setVin(VIN_A);
        List<VehicleSummary> cars = new ArrayList<>();
        cars.add(new VehicleSummary(VIN_A, "BYD Atto 3", "B 100 CLOUD", "EV"));
        cars.add(new VehicleSummary(VIN_B, "BYD Seal", "", "EV"));
        store.setVehicles(cars);
        BydRepositoryTest.FakeBydGateway gateway = new BydRepositoryTest.FakeBydGateway() {
            @Override
            public JSONObject fetchSmartChargingStatus(String vin) {
                JSONObject dto = new JSONObject();
                JSONObject page = new JSONObject();
                try {
                    dto.put("startChargeTime", "22:00");
                    dto.put("endChargeTime", "full");
                    dto.put("status", "1");
                    dto.put("chargeWay", "e");
                    page.put("smartChargeDto", dto);
                } catch (Exception ignored) {
                }
                return page;
            }
        };
        repository = new BydRepository(gateway, store);
        BydWatchApp.setTestDependencies(store, gateway, repository);
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.destroy();
            controller = null;
        }
        repository.shutdown();
        BydWatchApp.resetForTesting();
        ChargingMotion.resetForTesting();
    }

    @Test
    public void chargingCardsShowManualPlateOrFallBackToMaskedVin() {
        store.setVehicleShowPlate(VIN_A, true);
        store.setVehiclePlate(VIN_A, "B 777 MAN");
        store.setVehicleShowPlate(VIN_B, true);

        controller = Robolectric.buildActivity(ChargingActivity.class).setup();
        ChargingActivity activity = controller.get();
        ShadowLooper.idleMainLooper();

        LinearLayout cards = activity.findViewById(R.id.layoutVehicleCards);
        assertNotNull(cards);
        assertTrue(cards.getChildCount() >= 2);
        TextView metaA = cards.getChildAt(0).findViewById(R.id.tvCarouselMeta);
        TextView metaB = cards.getChildAt(1).findViewById(R.id.tvCarouselMeta);
        assertTrue("manual plate must override the cloud plate, was: " + metaA.getText(),
                metaA.getText().toString().contains("Plate B 777 MAN"));
        assertFalse(metaA.getText().toString().contains("B 100 CLOUD"));
        assertTrue("missing plate must fall back to masked VIN, was: " + metaB.getText(),
                metaB.getText().toString().contains("5678"));
        assertFalse(metaB.getText().toString().contains("Plate"));
    }
}
