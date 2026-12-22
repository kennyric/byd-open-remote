package com.bydwatch.companion.ui;

import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.model.VehicleSummary;
import com.google.android.material.button.MaterialButton;
import com.overdrive.app.byd.cloud.BydCloudClient;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ChargingChargeNowTest {

    private BydRepositoryTest.InMemoryConfigStore store;
    private ChargingGateway gateway;
    private BydRepository repository;
    private ActivityController<ChargingActivity> controller;

    @Before
    public void setUp() {
        ChargingMotion.setEnabledForTesting(false);
        store = new BydRepositoryTest.InMemoryConfigStore();
        store.setVin("VIN_A");
        store.setVehicles(Collections.singletonList(
                new VehicleSummary("VIN_A", "Atto 3", "", "")));
        gateway = new ChargingGateway();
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
        ChargingStartGuard.resetForTesting();
        BydWatchApp.resetForTesting();
        ChargingMotion.resetForTesting();
    }

    @Test
    public void chargeNowShownWhenPluggedInAndWaitingOnSchedule() throws Exception {
        gateway.page = page(1, 15, 50);

        ChargingActivity activity = launch();
        settle(activity);

        assertEquals(View.VISIBLE, button(activity).getVisibility());
        assertEquals("Charge now", button(activity).getText().toString());
        assertEquals(View.GONE, status(activity).getVisibility());
    }

    @Test
    public void chargeNowShownWhenWaitingForScheduledStartState() throws Exception {
        gateway.page = page(1, 9, 50);

        ChargingActivity activity = launch();
        settle(activity);

        assertEquals(View.VISIBLE, button(activity).getVisibility());
    }

    @Test
    public void chargeNowHiddenWhenPlugIsNotConnected() throws Exception {
        gateway.page = page(0, 15, 50);

        ChargingActivity activity = launch();
        settle(activity);

        assertEquals(View.GONE, button(activity).getVisibility());
    }

    @Test
    public void chargeNowHiddenWhenAlreadyCharging() throws Exception {
        gateway.page = page(1, 1, 50);

        ChargingActivity activity = launch();
        settle(activity);

        assertEquals(View.GONE, button(activity).getVisibility());
    }

    @Test
    public void chargeNowHiddenWhenPluggedInButFull() throws Exception {
        gateway.page = page(1, 15, 100);

        ChargingActivity activity = launch();
        settle(activity);

        assertEquals(View.GONE, button(activity).getVisibility());
    }

    @Test
    public void chargeNowHiddenWhenChargingStatusCannotBeFetched() throws Exception {
        gateway.fetchFailure = new java.io.IOException("network down");

        ChargingActivity activity = launch();
        settle(activity);

        assertEquals(View.GONE, button(activity).getVisibility());
        assertEquals(View.GONE, status(activity).getVisibility());
    }

    @Test
    public void chargeNowRefreshesOnResume() throws Exception {
        gateway.page = page(0, 15, 50);
        ChargingActivity activity = launch();
        settle(activity);
        assertEquals(View.GONE, button(activity).getVisibility());

        gateway.page = page(1, 15, 50);
        controller.pause().resume();
        settle(activity);

        assertEquals(View.VISIBLE, button(activity).getVisibility());
    }

    @Test
    public void tappingChargeNowOpensConfirmationAndCancelDoesNotStart() throws Exception {
        gateway.page = page(1, 15, 50);
        ChargingActivity activity = launch();
        settle(activity);

        button(activity).performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("Charge now must open a confirmation dialog", dialog);
        assertTrue(dialog.isShowing());
        assertEquals("Start",
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        assertEquals("Cancel",
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).getText().toString());
        assertTrue("Only Start may send the command", gateway.startedVins.isEmpty());

        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        settle(activity);

        assertTrue(gateway.startedVins.isEmpty());
        assertTrue(button(activity).isEnabled());
        assertEquals(View.VISIBLE, button(activity).getVisibility());
    }

    @Test
    public void confirmingChargeNowStartsChargingAndReplacesButtonWithResult() throws Exception {
        gateway.page = page(1, 15, 50);
        ChargingActivity activity = launch();
        settle(activity);

        button(activity).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertTrue("Only Start may send the command", gateway.startedVins.isEmpty());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        settle(activity);

        assertEquals(Collections.singletonList("VIN_A"), gateway.startedVins);
        assertEquals(View.GONE, button(activity).getVisibility());
        assertEquals(View.VISIBLE, status(activity).getVisibility());
        assertEquals("Charging started", status(activity).getText().toString());
    }

    @Test
    public void buttonShowsStartingWhileRequestIsInFlight() throws Exception {
        gateway.page = page(1, 15, 50);
        gateway.startEntered = new CountDownLatch(1);
        gateway.startRelease = new CountDownLatch(1);
        ChargingActivity activity = launch();
        settle(activity);

        button(activity).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue("start request must reach the gateway",
                gateway.startEntered.await(5, TimeUnit.SECONDS));
        ShadowLooper.idleMainLooper();

        assertFalse(button(activity).isEnabled());
        assertEquals("Starting…", button(activity).getText().toString());

        gateway.startRelease.countDown();
        settle(activity);

        assertEquals(View.GONE, button(activity).getVisibility());
        assertEquals("Charging started", status(activity).getText().toString());
    }

    @Test
    public void unreachableFailureShowsMessageAndKeepsButton() throws Exception {
        gateway.page = page(1, 15, 50);
        gateway.startFailure = new BydCloudClient.SmartChargeVehicleUnreachableException(
                "immediate charge start", "offline");
        ChargingActivity activity = launch();
        settle(activity);

        button(activity).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        settle(activity);

        MaterialButton button = button(activity);
        assertEquals(View.VISIBLE, button.getVisibility());
        assertTrue(button.isEnabled());
        assertEquals("Charge now", button.getText().toString());
        assertEquals(View.VISIBLE, status(activity).getVisibility());
        assertTrue(status(activity).getText().toString().contains("unreachable"));
    }

    @Test
    public void notConfirmedResultShowsRetryableMessage() throws Exception {
        gateway.page = page(1, 15, 50);
        gateway.startResult = false;
        ChargingActivity activity = launch();
        settle(activity);

        button(activity).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        settle(activity);

        assertTrue(button(activity).isEnabled());
        assertEquals(View.VISIBLE, status(activity).getVisibility());
        assertTrue(status(activity).getText().toString().contains("did not confirm"));
    }

    private ChargingActivity launch() {
        controller = Robolectric.buildActivity(ChargingActivity.class).setup();
        return controller.get();
    }

    private void settle(ChargingActivity activity) throws Exception {
        // Drain pending main-looper UI events (e.g. AlertDialog button callbacks) before the
        // executor barrier so work they enqueue is included in the wait, then drain the UI result.
        ShadowLooper.idleMainLooper();
        repository.getExecutor().submit(() -> { }).get(5, TimeUnit.SECONDS);
        ShadowLooper.idleMainLooper();
    }

    private static MaterialButton button(ChargingActivity activity) {
        return activity.findViewById(R.id.btnChargeNow);
    }

    private static TextView status(ChargingActivity activity) {
        return activity.findViewById(R.id.tvChargeNowStatus);
    }

    private static JSONObject page(int connectState, int chargingState, int soc) throws Exception {
        JSONObject dto = new JSONObject();
        dto.put("startChargeTime", "22:00");
        dto.put("endChargeTime", "full");
        dto.put("status", "1");
        dto.put("chargeWay", "e");
        JSONObject page = new JSONObject();
        page.put("smartChargeDto", dto);
        page.put("soc", soc);
        page.put("connectState", connectState);
        page.put("chargingState", chargingState);
        return page;
    }

    private static final class ChargingGateway extends BydRepositoryTest.FakeBydGateway {
        final List<String> startedVins = new ArrayList<>();
        final AtomicInteger fetchCount = new AtomicInteger();
        volatile JSONObject page;
        volatile Exception fetchFailure;
        volatile boolean startResult = true;
        volatile Exception startFailure;
        volatile CountDownLatch startEntered;
        volatile CountDownLatch startRelease;

        @Override
        public JSONObject fetchSmartChargingStatus(String vin) throws Exception {
            fetchCount.incrementAndGet();
            if (fetchFailure != null) throw fetchFailure;
            return page;
        }

        @Override
        public boolean startChargingNow(String vin) throws Exception {
            startedVins.add(vin);
            CountDownLatch entered = startEntered;
            if (entered != null) entered.countDown();
            CountDownLatch release = startRelease;
            if (release != null) release.await(5, TimeUnit.SECONDS);
            if (startFailure != null) throw startFailure;
            return startResult;
        }
    }
}
