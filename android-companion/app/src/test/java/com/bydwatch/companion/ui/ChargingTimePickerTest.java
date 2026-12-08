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
import com.google.android.material.chip.Chip;
import com.google.android.material.timepicker.MaterialTimePicker;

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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ChargingTimePickerTest {

    private BydRepositoryTest.InMemoryConfigStore store;
    private BydRepository repository;
    private ActivityController<ChargingActivity> controller;
    private String fakeWay = "e";
    private String fakeEnd = "full";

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
                    dto.put("endChargeTime", fakeEnd);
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
    public void tappingStartOpensTheKeyboardPickerAndLandsInTheDraft() throws Exception {
        controller = Robolectric.buildActivity(ChargingActivity.class).setup();
        ChargingActivity activity = controller.get();
        awaitText(activity, R.id.btnStartTime, "22:00");

        activity.findViewById(R.id.btnStartTime).performClick();
        ShadowLooper.idleMainLooper();

        MaterialTimePicker startPicker = (MaterialTimePicker) activity
                .getSupportFragmentManager().findFragmentByTag(ChargingActivity.TIME_PICKER_START);
        assertNotNull("start must open MaterialTimePicker", startPicker);
        assertEquals(MaterialTimePicker.INPUT_MODE_KEYBOARD, startPicker.getInputMode());
        assertEquals(22, startPicker.getHour());
        assertEquals(0, startPicker.getMinute());

        activity.applyPickedTime(true, 23, 15);
        ShadowLooper.idleMainLooper();

        assertEquals("23:15",
                ((MaterialButton) activity.findViewById(R.id.btnStartTime))
                        .getText().toString());
        assertTrue(((TextView) activity.findViewById(R.id.tvSubtitle)).getText().toString()
                .contains("23:15"));
    }

    @Test
    public void tappingEndAppliesThePickedTimeAndShowsTheNextDayChip() throws Exception {
        controller = Robolectric.buildActivity(ChargingActivity.class).setup();
        ChargingActivity activity = controller.get();
        awaitText(activity, R.id.btnStartTime, "22:00");

        activity.findViewById(R.id.btnEndTime).performClick();
        ShadowLooper.idleMainLooper();

        MaterialTimePicker endPicker = (MaterialTimePicker) activity
                .getSupportFragmentManager().findFragmentByTag(ChargingActivity.TIME_PICKER_END);
        assertNotNull("end must open MaterialTimePicker", endPicker);
        assertEquals(MaterialTimePicker.INPUT_MODE_KEYBOARD, endPicker.getInputMode());

        activity.applyPickedTime(false, 17, 0);
        ShadowLooper.idleMainLooper();

        assertEquals("17:00",
                ((MaterialButton) activity.findViewById(R.id.btnEndTime))
                        .getText().toString());
        assertEquals(View.VISIBLE,
                ((Chip) activity.findViewById(R.id.chipNextDay)).getVisibility());
        assertTrue(((TextView) activity.findViewById(R.id.tvSubtitle)).getText().toString()
                .contains("→ 17:00"));
    }

    @Test
    public void dayPillsAreMultiSelectOnlyInCustomMode() throws Exception {
        controller = Robolectric.buildActivity(ChargingActivity.class).setup();
        ChargingActivity activity = controller.get();
        awaitText(activity, R.id.btnStartTime, "22:00");

        LinearLayout days = activity.findViewById(R.id.dayChips);
        assertEquals(View.GONE, days.getVisibility());

        activity.findViewById(R.id.btnRepeatCustom).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(View.VISIBLE, days.getVisibility());

        activity.findViewById(R.id.chipDayMon).performClick();
        activity.findViewById(R.id.chipDayWed).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue(((MaterialButton) activity.findViewById(R.id.chipDayMon)).isChecked());
        assertTrue(((MaterialButton) activity.findViewById(R.id.chipDayWed)).isChecked());
        assertFalse(((MaterialButton) activity.findViewById(R.id.chipDayTue)).isChecked());
        MaterialButton monday = activity.findViewById(R.id.chipDayMon);
        assertTrue("selected day pill must draw its XML selector",
                monday.getBackground() instanceof android.graphics.drawable.StateListDrawable);
        assertEquals(com.google.android.material.color.MaterialColors.getColor(
                        monday, com.google.android.material.R.attr.colorOnPrimary),
                monday.getCurrentTextColor());

        activity.findViewById(R.id.btnRepeatDaily).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(View.GONE, days.getVisibility());
    }

    @Test
    public void selectedSegmentUsesTheIndicatorAndOnPrimaryText() throws Exception {
        controller = Robolectric.buildActivity(ChargingActivity.class).setup();
        ChargingActivity activity = controller.get();
        awaitText(activity, R.id.btnStartTime, "22:00");

        MaterialButton daily = activity.findViewById(R.id.btnRepeatDaily);
        assertTrue(daily.isChecked());
        assertTrue("the indicator must draw the primary pill",
                activity.findViewById(R.id.segmentIndicator).getBackground()
                        instanceof android.graphics.drawable.GradientDrawable);
        assertEquals(com.google.android.material.color.MaterialColors.getColor(
                        daily, com.google.android.material.R.attr.colorOnPrimary),
                daily.getCurrentTextColor());

        MaterialButton once = activity.findViewById(R.id.btnRepeatOnce);
        assertFalse(once.isChecked());
        assertEquals(com.google.android.material.color.MaterialColors.getColor(
                        once, com.google.android.material.R.attr.colorOnSurfaceVariant),
                once.getCurrentTextColor());
    }

    @Test
    public void barIsAReadOnlyWindowDescription() throws Exception {
        controller = Robolectric.buildActivity(ChargingActivity.class).setup();
        ChargingActivity activity = controller.get();
        awaitText(activity, R.id.btnStartTime, "22:00");

        View bar = activity.findViewById(R.id.windowBar);
        assertFalse(bar.isClickable());
        assertTrue(bar.getContentDescription().toString().contains("22:00"));
        assertTrue(bar.getContentDescription().toString().contains("Full"));
    }

    private static void awaitText(ChargingActivity activity, int id, String text)
            throws Exception {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper();
            CharSequence current = ((TextView) activity.findViewById(id)).getText();
            if (text.contentEquals(current)) return;
            Thread.sleep(20L);
        }
        throw new AssertionError("timed out waiting for " + text);
    }
}
