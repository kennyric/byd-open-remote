package com.bydwatch.companion.ui;

import android.view.View;
import android.widget.TextView;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.model.VehicleSummary;
import com.google.android.material.button.MaterialButton;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class ChargingWeekdayChipsTest {

    private BydRepositoryTest.InMemoryConfigStore store;
    private BydRepository repository;
    private ActivityController<ChargingActivity> controller;
    private String fakeWay = "0,2,4";

    @Before
    public void setUp() {
        ChargingMotion.setEnabledForTesting(false);
        store = new BydRepositoryTest.InMemoryConfigStore();
        store.setVin("VIN_A");
        store.setVehicles(Collections.singletonList(
                new VehicleSummary("VIN_A", "Atto 3", "", "")));
        BydRepositoryTest.FakeBydGateway gateway = new BydRepositoryTest.FakeBydGateway() {
            @Override
            public JSONObject fetchSmartChargingStatus(String vin) {
                JSONObject dto = new JSONObject();
                JSONObject page = new JSONObject();
                try {
                    dto.put("startChargeTime", "22:00");
                    dto.put("endChargeTime", "full");
                    dto.put("status", "1");
                    dto.put("chargeWay", fakeWay);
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
    public void savedWeekdaysCheckTheMatchingChipsOnLoad() throws Exception {
        controller = Robolectric.buildActivity(ChargingActivity.class).setup();
        ChargingActivity activity = controller.get();

        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline
                && !chip(activity, R.id.chipDayMon).isChecked()) {
            ShadowLooper.idleMainLooper();
            Thread.sleep(20L);
        }

        assertTrue("Monday must be restored", chip(activity, R.id.chipDayMon).isChecked());
        assertFalse("Tuesday was not saved", chip(activity, R.id.chipDayTue).isChecked());
        assertTrue("Wednesday must be restored", chip(activity, R.id.chipDayWed).isChecked());
        assertFalse("Thursday was not saved", chip(activity, R.id.chipDayThu).isChecked());
        assertTrue("Friday must be restored", chip(activity, R.id.chipDayFri).isChecked());
        assertFalse("Saturday was not saved", chip(activity, R.id.chipDaySat).isChecked());
        assertFalse("Sunday was not saved", chip(activity, R.id.chipDaySun).isChecked());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.dayChips).getVisibility());
        assertTrue(((MaterialButton) activity.findViewById(R.id.btnRepeatCustom)).isChecked());
        assertTrue(((TextView) activity.findViewById(R.id.tvSubtitle)).getText().toString()
                .contains("Mon, Wed, Fri"));
    }

    @Test
    public void emptyCustomDaysBlocksSave() throws Exception {
        fakeWay = "s";
        controller = Robolectric.buildActivity(ChargingActivity.class).setup();
        ChargingActivity activity = controller.get();

        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline
                && !((MaterialButton) activity.findViewById(R.id.btnRepeatOnce)).isChecked()) {
            ShadowLooper.idleMainLooper();
            Thread.sleep(20L);
        }

        activity.findViewById(R.id.btnRepeatCustom).performClick();
        ShadowLooper.idleMainLooper();
        activity.findViewById(R.id.btnSave).performClick();
        ShadowLooper.idleMainLooper();

        TextView status = activity.findViewById(R.id.tvStatus);
        assertEquals(View.VISIBLE, status.getVisibility());
        assertTrue(status.getText().toString().contains("Pick at least one day"));
        assertFalse("an empty custom-days draft must not be sent", activity.isFinishing());
    }

    private static MaterialButton chip(ChargingActivity activity, int id) {
        return activity.findViewById(id);
    }
}
