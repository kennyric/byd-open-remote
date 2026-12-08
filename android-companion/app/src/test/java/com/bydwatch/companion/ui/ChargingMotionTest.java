package com.bydwatch.companion.ui;

import android.view.View;
import android.widget.LinearLayout;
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
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.Collections;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ChargingMotionTest {

    private BydRepositoryTest.InMemoryConfigStore store;
    private BydRepository repository;
    private ActivityController<ChargingActivity> controller;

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
    public void indicatorSitsOnTheSelectedSegmentAndMovesWithTheMode() throws Exception {
        ChargingActivity activity = launch();
        View indicator = activity.findViewById(R.id.segmentIndicator);
        MaterialButton daily = activity.findViewById(R.id.btnRepeatDaily);
        MaterialButton custom = activity.findViewById(R.id.btnRepeatCustom);

        assertEquals(daily.getLeft(), indicator.getTranslationX(), 1f);
        assertEquals(daily.getWidth(), indicator.getLayoutParams().width);

        custom.performClick();
        ShadowLooper.idleMainLooper();

        assertEquals(custom.getLeft(), indicator.getTranslationX(), 1f);
        assertEquals(custom.getWidth(), indicator.getLayoutParams().width);
    }

    @Test
    public void indicatorEndsOnTheSelectedSegmentWhenMotionIsEnabled() throws Exception {
        ChargingMotion.setEnabledForTesting(true);
        ChargingActivity activity = launch();
        View indicator = activity.findViewById(R.id.segmentIndicator);
        MaterialButton custom = activity.findViewById(R.id.btnRepeatCustom);

        custom.performClick();
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);

        assertEquals("animation ends on the new segment",
                custom.getLeft(), indicator.getTranslationX(), 1f);
        assertEquals(custom.getWidth(), indicator.getLayoutParams().width);
    }

    @Test
    public void animatorScaleZeroReachesTheEndStateImmediately() throws Exception {
        ChargingActivity activity = launch();
        View indicator = activity.findViewById(R.id.segmentIndicator);
        MaterialButton custom = activity.findViewById(R.id.btnRepeatCustom);
        LinearLayout days = activity.findViewById(R.id.dayChips);

        custom.performClick();

        assertEquals(custom.getLeft(), indicator.getTranslationX(), 1f);
        assertEquals(custom.getWidth(), indicator.getLayoutParams().width);
        assertEquals(View.VISIBLE, days.getVisibility());
        assertEquals("Custom days",
                ((TextView) activity.findViewById(R.id.tvHeadline)).getText().toString());
    }

    @Test
    public void dayRowVisibilityAndClickabilityFollowTheMode() throws Exception {
        ChargingActivity activity = launch();
        LinearLayout days = activity.findViewById(R.id.dayChips);
        MaterialButton monday = activity.findViewById(R.id.chipDayMon);

        assertEquals(View.GONE, days.getVisibility());
        assertFalse(monday.isEnabled());
        assertFalse(monday.isClickable());

        activity.findViewById(R.id.btnRepeatCustom).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(View.VISIBLE, days.getVisibility());
        assertTrue(monday.isEnabled());
        assertTrue(monday.isClickable());

        activity.findViewById(R.id.btnRepeatDaily).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(View.GONE, days.getVisibility());
        assertFalse(monday.isEnabled());
        assertFalse(monday.isClickable());
    }

    @Test
    public void heroTextEndsWithTheCorrectString() throws Exception {
        ChargingActivity activity = launch();
        TextView headline = activity.findViewById(R.id.tvHeadline);

        activity.findViewById(R.id.btnRepeatCustom).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("Custom days", headline.getText().toString());

        activity.findViewById(R.id.btnRepeatDaily).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals("Nightly", headline.getText().toString());

        activity.findViewById(R.id.btnRepeatOnce).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue(headline.getText().toString().startsWith("Once on "));
    }

    private ChargingActivity launch() throws Exception {
        controller = Robolectric.buildActivity(ChargingActivity.class).setup();
        ChargingActivity activity = controller.get();
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper();
            CharSequence start = ((TextView) activity.findViewById(R.id.btnStartTime)).getText();
            boolean positioned = activity.findViewById(R.id.segmentIndicator)
                    .getLayoutParams().width > 0;
            if (positioned && "22:00".contentEquals(start)) return activity;
            Thread.sleep(20L);
        }
        throw new AssertionError("charged screen did not finish laying out");
    }
}
