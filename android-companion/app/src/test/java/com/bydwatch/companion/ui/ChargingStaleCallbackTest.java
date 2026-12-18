package com.bydwatch.companion.ui;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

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
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** A background schedule or Charge Now result from the old car must not update the new car. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ChargingStaleCallbackTest {

    private static final String VIN_A = "VIN_A";
    private static final String VIN_B = "VIN_B";
    private static final String ACTIVITY_IO_THREAD = "byd-charging";
    private static final String REPO_THREAD = "repo-test";

    private BydRepositoryTest.InMemoryConfigStore store;
    private GatedChargingGateway gateway;
    private ExecutorService repoExecutor;
    private BydRepository repository;
    private ActivityController<ChargingActivity> controller;

    @Before
    public void setUp() {
        ChargingMotion.setEnabledForTesting(false);
        store = new BydRepositoryTest.InMemoryConfigStore();
        store.setVin(VIN_A);
        List<VehicleSummary> cars = new ArrayList<>();
        cars.add(new VehicleSummary(VIN_A, "Atto 3", "", ""));
        cars.add(new VehicleSummary(VIN_B, "Seal", "", ""));
        store.setVehicles(cars);
        gateway = new GatedChargingGateway();
        repoExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, REPO_THREAD);
            thread.setDaemon(true);
            return thread;
        });
        repository = new BydRepository(gateway, store, repoExecutor);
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
    public void staleLoadSuccessAfterSwitchingVinDoesNotUpdateNewCar() throws Exception {
        FetchGate gateA = gateway.gateFetch(VIN_A, null);
        FetchGate gateB = gateway.gateFetch(VIN_B, ACTIVITY_IO_THREAD);
        ChargingActivity activity = launch();
        assertTrue(gateA.entered.await(5, TimeUnit.SECONDS));

        selectCar(activity, 1);
        gateA.release.countDown();
        assertTrue("second car schedule load must start", gateB.entered.await(5, TimeUnit.SECONDS));
        idleUi();

        assertEquals("old load success must not clear the new car's loading state",
                View.VISIBLE, scheduleStatus(activity).getVisibility());
        assertEquals(activity.getString(R.string.charging_loading),
                scheduleStatus(activity).getText().toString());

        gateB.release.countDown();
        awaitText(activity, R.id.btnStartTime, "03:30");
        assertEquals(View.GONE, scheduleStatus(activity).getVisibility());
    }

    @Test
    public void staleLoadFailureAfterSwitchingVinDoesNotUpdateNewCar() throws Exception {
        FetchGate gateA = gateway.gateFetch(VIN_A, null);
        gateA.fail = true;
        FetchGate gateB = gateway.gateFetch(VIN_B, ACTIVITY_IO_THREAD);
        ChargingActivity activity = launch();
        assertTrue(gateA.entered.await(5, TimeUnit.SECONDS));

        selectCar(activity, 1);
        gateA.release.countDown();
        assertTrue("second car schedule load must start", gateB.entered.await(5, TimeUnit.SECONDS));
        idleUi();

        assertEquals("old load failure must not overwrite the new car's loading state",
                View.VISIBLE, scheduleStatus(activity).getVisibility());
        assertEquals(activity.getString(R.string.charging_loading),
                scheduleStatus(activity).getText().toString());

        gateB.release.countDown();
        awaitText(activity, R.id.btnStartTime, "03:30");
        assertEquals(View.GONE, scheduleStatus(activity).getVisibility());
    }

    @Test
    public void staleSaveSuccessAfterSwitchingVinDoesNotUpdateNewCar() throws Exception {
        ChargingActivity activity = launchLoaded("22:00");
        gateway.saveEntered = new CountDownLatch(1);
        gateway.saveRelease = new CountDownLatch(1);
        FetchGate gateB = gateway.gateFetch(VIN_B, ACTIVITY_IO_THREAD);

        activity.applyPickedTime(true, 23, 15);
        activity.findViewById(R.id.btnSave).performClick();
        assertTrue(gateway.saveEntered.await(5, TimeUnit.SECONDS));

        selectCarWithDiscard(activity, 1);
        gateway.saveRelease.countDown();
        assertTrue("second car schedule load must start", gateB.entered.await(5, TimeUnit.SECONDS));
        idleUi();

        assertEquals("old save success must not replace the new car's loading state",
                View.VISIBLE, scheduleStatus(activity).getVisibility());
        assertEquals(activity.getString(R.string.charging_loading),
                scheduleStatus(activity).getText().toString());
        assertEquals("switching cars must reset the old saving UI",
                activity.getString(R.string.charging_saved_state),
                ((MaterialButton) activity.findViewById(R.id.btnSave)).getText().toString());

        gateB.release.countDown();
        awaitText(activity, R.id.btnStartTime, "03:30");
        assertEquals(View.GONE, scheduleStatus(activity).getVisibility());
    }

    @Test
    public void staleSaveFailureAfterSwitchingVinDoesNotUpdateNewCar() throws Exception {
        ChargingActivity activity = launchLoaded("22:00");
        gateway.saveEntered = new CountDownLatch(1);
        gateway.saveRelease = new CountDownLatch(1);
        gateway.saveFailure = new IOException("save failed");
        FetchGate gateB = gateway.gateFetch(VIN_B, ACTIVITY_IO_THREAD);

        activity.applyPickedTime(true, 23, 15);
        activity.findViewById(R.id.btnSave).performClick();
        assertTrue(gateway.saveEntered.await(5, TimeUnit.SECONDS));

        selectCarWithDiscard(activity, 1);
        gateway.saveRelease.countDown();
        assertTrue("second car schedule load must start", gateB.entered.await(5, TimeUnit.SECONDS));
        idleUi();

        assertEquals("old save failure must not replace the new car's loading state",
                View.VISIBLE, scheduleStatus(activity).getVisibility());
        assertEquals(activity.getString(R.string.charging_loading),
                scheduleStatus(activity).getText().toString());
        assertEquals("switching cars must reset the old saving UI",
                activity.getString(R.string.charging_saved_state),
                ((MaterialButton) activity.findViewById(R.id.btnSave)).getText().toString());

        gateB.release.countDown();
        awaitText(activity, R.id.btnStartTime, "03:30");
        assertEquals(View.GONE, scheduleStatus(activity).getVisibility());
    }

    @Test
    public void pendingChargeNowStartAfterSwitchingVinIsIgnoredAndDoesNotBlockNewStatus()
            throws Exception {
        gateway.connectState.put(VIN_A, 1);
        gateway.connectState.put(VIN_B, 1);
        ChargingActivity activity = launchLoaded("22:00");
        awaitChargeNowVisible(activity);

        gateway.startEntered = new CountDownLatch(1);
        gateway.startRelease = new CountDownLatch(1);
        confirmChargeNow(activity);
        assertTrue(gateway.startEntered.await(5, TimeUnit.SECONDS));

        selectCar(activity, 1);
        awaitText(activity, R.id.btnStartTime, "03:30");

        MaterialButton button = chargeNowButton(activity);
        assertEquals("old Starting… state must be cleared on VIN change",
                activity.getString(R.string.battery_charge_now), button.getText().toString());
        assertTrue("old busy button must be re-enabled on VIN change", button.isEnabled());
        assertEquals("new car status is loading while old start is in flight",
                View.GONE, button.getVisibility());

        gateway.startRelease.countDown();
        settleRepository();
        awaitChargeNowVisible(activity);

        assertEquals("only the original car may receive the start command",
                java.util.Collections.singletonList(VIN_A), gateway.startedVins);
        assertEquals(activity.getString(R.string.battery_charge_now),
                chargeNowButton(activity).getText().toString());
        assertEquals(View.GONE, chargeNowStatus(activity).getVisibility());
    }

    @Test
    public void pendingChargeNowStatusAfterSwitchingVinIsIgnored() throws Exception {
        gateway.connectState.put(VIN_A, 1);
        gateway.connectState.put(VIN_B, 0);
        FetchGate gateA = gateway.gateFetch(VIN_A, REPO_THREAD);
        FetchGate gateB = gateway.gateFetch(VIN_B, REPO_THREAD);
        ChargingActivity activity = launch();
        awaitText(activity, R.id.btnStartTime, "22:00");
        assertTrue(gateA.entered.await(5, TimeUnit.SECONDS));

        selectCar(activity, 1);
        awaitText(activity, R.id.btnStartTime, "03:30");
        gateway.release(gateA);
        assertTrue("second car status fetch must start", gateB.entered.await(5, TimeUnit.SECONDS));
        idleUi();

        assertEquals("old car's charge-now status must not show for the new car",
                View.GONE, chargeNowButton(activity).getVisibility());

        gateway.release(gateB);
        settleRepository();
        assertEquals(View.GONE, chargeNowButton(activity).getVisibility());
    }

    private ChargingActivity launch() {
        controller = Robolectric.buildActivity(ChargingActivity.class).setup();
        return controller.get();
    }

    private ChargingActivity launchLoaded(String expectedStart) throws Exception {
        ChargingActivity activity = launch();
        awaitText(activity, R.id.btnStartTime, expectedStart);
        settleRepository();
        return activity;
    }

    private void selectCar(ChargingActivity activity, int index) {
        LinearLayout cards = activity.findViewById(R.id.layoutVehicleCards);
        assertNotNull(cards);
        cards.getChildAt(index).performClick();
        idleUi();
    }

    private void selectCarWithDiscard(ChargingActivity activity, int index) {
        LinearLayout cards = activity.findViewById(R.id.layoutVehicleCards);
        assertNotNull(cards);
        cards.getChildAt(index).performClick();
        idleUi();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("dirty draft must ask before switching cars", dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idleUi();
    }

    private void confirmChargeNow(ChargingActivity activity) {
        chargeNowButton(activity).performClick();
        idleUi();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("Charge now must open a confirmation dialog", dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idleUi();
    }

    private void awaitChargeNowVisible(ChargingActivity activity) throws Exception {
        awaitTrue("Charge now button must become visible", () -> {
            MaterialButton button = chargeNowButton(activity);
            return button.getVisibility() == View.VISIBLE
                    && activity.getString(R.string.battery_charge_now)
                    .contentEquals(button.getText());
        });
    }

    private void awaitText(ChargingActivity activity, int id, String text) throws Exception {
        awaitTrue("timed out waiting for " + text, () ->
                text.contentEquals(((TextView) activity.findViewById(id)).getText()));
    }

    private void awaitTrue(String message, Check check) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            idleUi();
            if (check.ok()) return;
            Thread.sleep(20L);
        }
        idleUi();
        assertTrue(message, check.ok());
    }

    private void settleRepository() throws Exception {
        repository.getExecutor().submit(() -> { }).get(5, TimeUnit.SECONDS);
        idleUi();
    }

    private static void idleUi() {
        ShadowLooper.idleMainLooper();
    }

    private static MaterialButton chargeNowButton(ChargingActivity activity) {
        return activity.findViewById(R.id.btnChargeNow);
    }

    private static TextView chargeNowStatus(ChargingActivity activity) {
        return activity.findViewById(R.id.tvChargeNowStatus);
    }

    private static TextView scheduleStatus(ChargingActivity activity) {
        return activity.findViewById(R.id.tvStatus);
    }

    private interface Check {
        boolean ok();
    }

    private static final class FetchGate {
        final String vin;
        final String threadName;
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        volatile boolean fail;

        FetchGate(String vin, String threadName) {
            this.vin = vin;
            this.threadName = threadName;
        }

        boolean matches(String candidateVin) {
            return vin.equals(candidateVin)
                    && (threadName == null
                    || threadName.equals(Thread.currentThread().getName()));
        }
    }

    private static final class GatedChargingGateway extends BydRepositoryTest.FakeBydGateway {
        final List<FetchGate> fetchGates = new CopyOnWriteArrayList<>();
        final List<String> startedVins = new CopyOnWriteArrayList<>();
        final java.util.Map<String, Integer> connectState = new java.util.concurrent.ConcurrentHashMap<>();
        volatile CountDownLatch saveEntered;
        volatile CountDownLatch saveRelease;
        volatile Exception saveFailure;
        volatile CountDownLatch startEntered;
        volatile CountDownLatch startRelease;
        volatile boolean startResult = true;

        FetchGate gateFetch(String vin, String threadName) {
            FetchGate gate = new FetchGate(vin, threadName);
            fetchGates.add(gate);
            return gate;
        }

        void release(FetchGate gate) {
            gate.release.countDown();
        }

        @Override
        public JSONObject fetchSmartChargingStatus(String vin) throws Exception {
            for (FetchGate gate : fetchGates) {
                if (!gate.matches(vin)) continue;
                gate.entered.countDown();
                if (!gate.release.await(5, TimeUnit.SECONDS)) {
                    throw new IOException("gate timed out");
                }
                if (gate.fail) throw new IOException("network down");
            }
            return page(VIN_B.equals(vin) ? "03:30" : "22:00",
                    connectState.getOrDefault(vin, 0));
        }

        @Override
        public boolean saveChargingSchedule(String vin, String startChargeTime,
                                            String endChargeTime, String chargeWay,
                                            boolean enabled) throws Exception {
            CountDownLatch entered = saveEntered;
            if (entered != null) entered.countDown();
            CountDownLatch release = saveRelease;
            if (release != null) release.await(5, TimeUnit.SECONDS);
            if (saveFailure != null) throw saveFailure;
            return true;
        }

        @Override
        public boolean startChargingNow(String vin) throws Exception {
            startedVins.add(vin);
            CountDownLatch entered = startEntered;
            if (entered != null) entered.countDown();
            CountDownLatch release = startRelease;
            if (release != null) release.await(5, TimeUnit.SECONDS);
            return startResult;
        }

        private static JSONObject page(String start, int connect) throws Exception {
            JSONObject dto = new JSONObject();
            dto.put("startChargeTime", start);
            dto.put("endChargeTime", "full");
            dto.put("status", "1");
            dto.put("chargeWay", "e");
            JSONObject page = new JSONObject();
            page.put("smartChargeDto", dto);
            page.put("connectState", connect);
            page.put("chargingState", 0);
            page.put("soc", 50);
            return page;
        }
    }
}
