package com.bydwatch.companion.ui;

import android.content.Context;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.lab.OverdriveClient;
import com.bydwatch.companion.lab.OverdriveSession;
import com.bydwatch.companion.lab.OverdriveWork;
import com.bydwatch.companion.model.ChargingSchedule;
import com.bydwatch.companion.model.VehicleSummary;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ChargingOverdriveUnifiedTest {

    private static final String VIN_A = "TESTVIN000000000A";
    private static final String VIN_B = "TESTVIN000000000B";
    private static final String ORIGIN_A = "http://10.0.0.10:8080/";
    private static final String ORIGIN_B = "http://10.0.0.20:8080/";

    private Context context;
    private BydRepositoryTest.InMemoryConfigStore store;
    private FakeGateway gateway;
    private BydRepository repository;
    private FakeOverdriveTransport transport;
    private ActivityController<ChargingActivity> controller;

    @Before
    public void setUp() {
        ChargingMotion.setEnabledForTesting(false);
        ChargingStartGuard.resetForTesting();
        OverdriveSession.resetRevisionsForTesting();
        ChargingActivity.setNowMsForTesting(1_700_000_000_000L);
        context = RuntimeEnvironment.getApplication();
        store = new BydRepositoryTest.InMemoryConfigStore();
        store.setUsername("owner@example.com");
        store.setVin(VIN_A);
        store.setVehicles(Arrays.asList(
                new VehicleSummary(VIN_A, "Car Alpha", "", ""),
                new VehicleSummary(VIN_B, "Car Bravo", "", "")));
        gateway = new FakeGateway();
        repository = new BydRepository(gateway, store);
        BydWatchApp.setTestDependencies(store, gateway, repository);

        transport = new FakeOverdriveTransport();
        OverdriveClient.setTransportForTesting(transport);
        OverdriveWork.setExecutorForTesting(Runnable::run);

        OverdriveSession.saveEndpoint(context, VIN_A, ORIGIN_A, "/");
        OverdriveSession.saveCredentials(context, VIN_A, "dev-alpha", "code-alpha-1",
                "jwt-a", 3600L, 1_700_000_000_000L);
    }

    @After
    public void tearDown() {
        if (controller != null) {
            controller.destroy();
            controller = null;
        }
        repository.shutdown();
        OverdriveClient.setTransportForTesting(null);
        OverdriveWork.setExecutorForTesting(null);
        ChargingStartGuard.resetForTesting();
        ChargingActivity.setNowMsForTesting(-1L);
        BydWatchApp.resetForTesting();
        ChargingMotion.resetForTesting();
    }

    private ChargingActivity launchExpanded(String vin) {
        controller = Robolectric.buildActivity(
                ChargingActivity.class,
                ChargingActivity.intentForOverdrive(context, vin)).setup();
        ChargingActivity activity = controller.get();
        settle();
        return activity;
    }

    private void settle() {
        try {
            repository.getExecutor().submit(() -> { }).get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
        ShadowLooper.idleMainLooper();
        ShadowLooper.idleMainLooper();
    }

    private void settleChargingActivityIo(ChargingActivity activity) {
        try {
            java.lang.reflect.Field ioField = ChargingActivity.class.getDeclaredField("io");
            ioField.setAccessible(true);
            java.util.concurrent.ExecutorService io =
                    (java.util.concurrent.ExecutorService) ioField.get(activity);
            io.submit(() -> { }).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("Failed to drain ChargingActivity IO executor", e);
        }
        ShadowLooper.idleMainLooper();
    }

    @Test
    public void startViaOverdriveHiddenWithoutFreshNativeAuth() {
        transport.currentCode = 500;
        transport.scheduleCode = 500;
        gateway.page = page(1, 15, 50);

        ChargingActivity activity = launchExpanded(VIN_A);

        assertEquals(View.GONE, activity.findViewById(R.id.btnStartOverdrive).getVisibility());
    }

    @Test
    public void startViaOverdriveHiddenForKnownIncompatibleCloudState() {
        gateway.page = page(0, 15, 50); // unplugged
        ChargingActivity activity = launchExpanded(VIN_A);
        assertEquals(View.GONE, activity.findViewById(R.id.btnStartOverdrive).getVisibility());
    }

    @Test
    public void startViaOverdriveAvailableWhenCloudOffline() {
        gateway.fetchFailure = new IOException("cloud offline");
        ChargingActivity activity = launchExpanded(VIN_A);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btnStartOverdrive).getVisibility());
    }

    @Test
    public void startViaOverdriveConfirmsVehicleAndTransportAndDispatchesOnce() {
        gateway.page = page(1, 15, 50);
        ChargingActivity activity = launchExpanded(VIN_A);

        MaterialButton btn = activity.findViewById(R.id.btnStartOverdrive);
        assertEquals(View.VISIBLE, btn.getVisibility());
        btn.performClick();
        ShadowLooper.idleMainLooper();

        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        String message = ((TextView) dialog.findViewById(android.R.id.message)).getText().toString();
        assertTrue("must name OverDrive transport: " + message, message.contains("OverDrive"));
        assertTrue("must name masked VIN: " + message, message.contains("000A"));
        assertEquals(0, transport.startCount.get());

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        settle();

        assertEquals(1, transport.startCount.get());
        assertEquals("BYD Cloud must not be called", 0, gateway.cloudStarts.get());
    }

    @Test
    public void timeoutSetsOutcomeUnknownAndBlocksRetryOrFallbackUntilReconcile() {
        gateway.page = page(1, 15, 50);
        transport.startFailure = new IOException("socket timeout");
        ChargingActivity activity = launchExpanded(VIN_A);

        activity.findViewById(R.id.btnStartOverdrive).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        settle();

        assertEquals(1, transport.startCount.get());
        assertTrue(ChargingStartGuard.isOutcomeUnknown(VIN_A));
        assertEquals(View.GONE, activity.findViewById(R.id.btnStartOverdrive).getVisibility());
        String status = ((TextView) activity.findViewById(R.id.tvOverdriveStartStatus))
                .getText().toString();
        assertTrue(status.toLowerCase().contains("unknown"));

        // Attempting Cloud Charge Now while outcome unknown must also be blocked.
        activity.findViewById(R.id.btnChargeNow).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(0, gateway.cloudStarts.get());

        // Explicit OverDrive refresh alone (with cloud still plugged-in waiting) must NOT unlock.
        transport.startFailure = null;
        activity.findViewById(R.id.btnOdRefresh).performClick();
        settle();
        assertTrue("merely successful read must not clear unknown start outcome",
                ChargingStartGuard.isOutcomeUnknown(VIN_A));

        // Fresh cloud status proving charging IS active unlocks the stale unknown state.
        gateway.page = page(1, 1, 50);
        activity.findViewById(R.id.btnOdRefresh).performClick();
        settle();
        assertFalse("active charging status proves outcome",
                ChargingStartGuard.isOutcomeUnknown(VIN_A));
    }

    @Test
    public void timeoutOutcomeUnknownClearedByExplicitUserActionWithoutReplay() {
        gateway.page = page(1, 15, 50);
        transport.startFailure = new IOException("socket timeout");
        ChargingActivity activity = launchExpanded(VIN_A);

        activity.findViewById(R.id.btnStartOverdrive).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog startDialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(startDialog);
        startDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        settle();

        assertEquals(1, transport.startCount.get());
        assertTrue(ChargingStartGuard.isOutcomeUnknown(VIN_A));

        // Tapping the unknown status opens explicit confirmation; confirming unlocks with zero replay.
        activity.findViewById(R.id.tvOverdriveStartStatus).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog unlockDialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(unlockDialog);
        unlockDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        settle();

        assertFalse(ChargingStartGuard.isOutcomeUnknown(VIN_A));
        assertEquals("must not replay start command", 1, transport.startCount.get());
        assertEquals(0, gateway.cloudStarts.get());
    }

    @Test
    public void deferredWriteOdCurrentLimitBlockedAfterDisconnectAccountChangeAndDestroy() {
        gateway.fetchFailure = new IOException("cloud offline");
        ChargingActivity activity = launchExpanded(VIN_A);

        DeferredExecutor deferred = new DeferredExecutor();
        OverdriveWork.setExecutorForTesting(deferred);

        // Case 1: disconnect before deferred worker executes.
        activity.findViewById(R.id.btnOdCurrent10).performClick();
        assertEquals(1, deferred.size());
        OverdriveSession.disconnect(context, VIN_A);
        deferred.drainAll();
        settle();
        assertEquals(0, transport.currentLimitPostCount.get());

        // Reconnect and refresh for Case 2: account change before deferred worker executes.
        OverdriveWork.setExecutorForTesting(Runnable::run);
        OverdriveSession.saveCredentials(context, VIN_A, "dev-alpha", "code-alpha-1",
                "jwt-a", 3600L, 1_700_000_000_000L);
        activity.findViewById(R.id.btnOdRefresh).performClick();
        settle();
        OverdriveWork.setExecutorForTesting(deferred);
        activity.findViewById(R.id.btnOdCurrent16).performClick();
        assertEquals(1, deferred.size());
        store.setUsername("other@example.com");
        deferred.drainAll();
        settle();
        assertEquals(0, transport.currentLimitPostCount.get());

        // Restore account and refresh for Case 3: Activity destroyed before deferred worker executes.
        store.setUsername("owner@example.com");
        OverdriveWork.setExecutorForTesting(Runnable::run);
        activity.findViewById(R.id.btnOdRefresh).performClick();
        settle();
        OverdriveWork.setExecutorForTesting(deferred);
        // Pick a state different from the mocked initial state (5 = Max).
        activity.findViewById(R.id.btnOdCurrent8).performClick();
        assertEquals(1, deferred.size());
        controller.destroy();
        controller = null;
        deferred.drainAll();
        ShadowLooper.idleMainLooper();
        assertEquals(0, transport.currentLimitPostCount.get());
    }

    @Test
    public void onlyCloudScheduleSectionExistsAndNoOverdriveScheduleViewsRemain() throws Exception {
        java.io.File xmlFile = new java.io.File("src/main/res/layout/activity_charging.xml");
        if (!xmlFile.isFile()) xmlFile = new java.io.File("app/src/main/res/layout/activity_charging.xml");
        String layout = new String(java.nio.file.Files.readAllBytes(xmlFile.toPath()),
                java.nio.charset.StandardCharsets.UTF_8);

        assertFalse(layout.contains("switchOdScheduleEnabled"));
        assertFalse(layout.contains("btnOdScheduleStart"));
        assertFalse(layout.contains("btnOdScheduleEnd"));
        assertFalse(layout.contains("btnOdEndFull"));
        assertFalse(layout.contains("toggleOdScheduleRepeat"));
        assertFalse(layout.contains("tvOdCustomRepeat"));
        assertFalse(layout.contains("btnOdScheduleSave"));
        assertFalse(layout.contains("tvOdScheduleSource"));
        assertEquals("exactly one charging schedule switch must exist",
                1, countOccurrences(layout, "MaterialSwitch"));
        assertTrue(layout.contains("btnStartOverdrive"));
        assertTrue(layout.contains("toggleOdCurrentLimit"));
        assertTrue(layout.contains("btnOdSetup"));
        assertTrue(layout.contains("btnOdOpenDashboard"));
    }

    @Test
    public void acLimitSuccessAvoidsOverdriveScheduleProbeAndNeverWritesSchedule() {
        gateway.page = page(1, 15, 50);
        ChargingActivity activity = launchExpanded(VIN_A);

        assertEquals(View.VISIBLE, activity.findViewById(R.id.btnStartOverdrive).getVisibility());
        assertEquals(0, transport.scheduleGetCount.get());
        assertEquals(0, transport.schedulePostCount.get());
        assertEquals(0, gateway.cloudSaves.get());
    }

    @Test
    public void acLimitUnsupportedStillAllowsOverdriveStartWithoutScheduleProbe() {
        gateway.page = page(1, 15, 50);
        transport.currentJson = "{\"success\":true,\"supported\":false,\"state\":0}";
        ChargingActivity activity = launchExpanded(VIN_A);

        assertEquals(View.VISIBLE, activity.findViewById(R.id.btnStartOverdrive).getVisibility());
        assertFalse(activity.findViewById(R.id.toggleOdCurrentLimit).isEnabled());
        assertEquals(0, transport.scheduleGetCount.get());
        assertEquals(0, transport.schedulePostCount.get());
    }

    @Test
    public void acLimitEndpointFailureFallsBackToReadOnlyAuthProbeForStartEligibility() {
        gateway.page = page(1, 15, 50);
        transport.currentCode = 404;
        transport.scheduleCode = 200;

        ChargingActivity activity = launchExpanded(VIN_A);

        assertTrue("onCreate/onResume fallback read must run",
                transport.scheduleGetCount.get() >= 1);
        assertEquals(0, transport.schedulePostCount.get());
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btnStartOverdrive).getVisibility());

        // Single explicit refresh issues exactly one fallback GET (no schedule POST).
        transport.scheduleGetCount.set(0);
        activity.findViewById(R.id.btnOdRefresh).performClick();
        settle();
        assertEquals(1, transport.scheduleGetCount.get());
        assertEquals(0, transport.schedulePostCount.get());

        activity.findViewById(R.id.btnStartOverdrive).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        settle();

        assertEquals(1, transport.startCount.get());
        assertEquals(0, gateway.cloudStarts.get());
    }

    @Test
    public void acLimitFailureWithFallbackAuthFailureClearsJwtAndHidesStart() {
        gateway.page = page(1, 15, 50);
        transport.currentCode = 500;
        transport.scheduleCode = 401;

        ChargingActivity activity = launchExpanded(VIN_A);

        assertEquals(1, transport.scheduleGetCount.get());
        assertEquals(View.GONE, activity.findViewById(R.id.btnStartOverdrive).getVisibility());
        assertFalse(OverdriveSession.hasJwt(context, VIN_A, 1_700_000_000_000L));
    }

    @Test
    public void cloudScheduleWritesOnlyToCloudAndPreservesModesAndCustomWeekdays() {
        gateway.page = page(1, 15, 50);
        ChargingActivity activity = launchExpanded(VIN_A);
        settleChargingActivityIo(activity);

        // Save button starts disabled until draft is dirty.
        assertFalse(activity.findViewById(R.id.btnSave).isEnabled());

        // Toggle Once -> Daily -> Custom and select Mon-Fri.
        activity.findViewById(R.id.btnRepeatOnce).performClick();
        ShadowLooper.idleMainLooper();
        assertTrue(activity.findViewById(R.id.btnSave).isEnabled());

        activity.findViewById(R.id.btnRepeatDaily).performClick();
        ShadowLooper.idleMainLooper();

        activity.findViewById(R.id.btnRepeatCustom).performClick();
        ShadowLooper.idleMainLooper();
        int[] weekdayIds = {R.id.chipDayMon, R.id.chipDayTue, R.id.chipDayWed,
                R.id.chipDayThu, R.id.chipDayFri};
        for (int id : weekdayIds) {
            activity.findViewById(id).performClick();
        }
        // Set overnight window 23:15 -> 06:30.
        activity.applyPickedTime(true, 23, 15);
        activity.applyPickedTime(false, 6, 30);
        ((MaterialSwitch) activity.findViewById(R.id.switchCharging)).setChecked(false);
        ShadowLooper.idleMainLooper();

        activity.findViewById(R.id.btnSave).performClick();
        settleChargingActivityIo(activity);
        settle();

        assertEquals(1, gateway.cloudSaves.get());
        assertEquals(VIN_A, gateway.lastSaveVin);
        assertEquals("23:15", gateway.lastSaveStart);
        assertEquals("06:30", gateway.lastSaveEnd);
        assertEquals("0,1,2,3,4", gateway.lastSaveWay);
        assertFalse(gateway.lastSaveEnabled);
        assertEquals(0, transport.schedulePostCount.get());
        assertFalse(activity.findViewById(R.id.btnSave).isEnabled());

        // Cloud save failure must NOT fall back to OverDrive schedule endpoint.
        gateway.saveFailure = new IOException("cloud down");
        ((MaterialSwitch) activity.findViewById(R.id.switchCharging)).setChecked(true);
        activity.applyPickedTime(false, 0, 0);
        // Set back to Until full via loaded model check path (verify END_FULL kept separately).
        activity.findViewById(R.id.btnSave).performClick();
        settleChargingActivityIo(activity);
        settle();

        assertEquals(0, transport.schedulePostCount.get());
        assertEquals(0, transport.scheduleGetCount.get());
        assertEquals(ChargingSchedule.END_FULL, gateway.page.optJSONObject("smartChargeDto")
                .optString("endChargeTime"));
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int index = 0;
        while ((index = haystack.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    @Test
    public void deferredStartOverdriveBlockedAfterDestroyAndReleasesGuard() {
        gateway.page = page(1, 15, 50);
        ChargingActivity activity = launchExpanded(VIN_A);

        DeferredExecutor deferred = new DeferredExecutor();
        OverdriveWork.setExecutorForTesting(deferred);

        activity.findViewById(R.id.btnStartOverdrive).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1, deferred.size());
        assertTrue(ChargingStartGuard.isInFlight(VIN_A));

        controller.destroy();
        controller = null;
        deferred.drainAll();
        ShadowLooper.idleMainLooper();

        assertEquals(0, transport.startCount.get());
        assertFalse("aborted pre-send start must release guard",
                ChargingStartGuard.isInFlight(VIN_A));
    }

    @Test
    public void deferredStartOverdriveAbortedWhenStateChangesReenablesCloudButton() {
        gateway.page = page(1, 15, 50);
        ChargingActivity activity = launchExpanded(VIN_A);

        MaterialButton cloudBtn = activity.findViewById(R.id.btnChargeNow);
        assertEquals(View.VISIBLE, cloudBtn.getVisibility());
        assertTrue(cloudBtn.isEnabled());

        DeferredExecutor deferred = new DeferredExecutor();
        OverdriveWork.setExecutorForTesting(deferred);

        activity.findViewById(R.id.btnStartOverdrive).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1, deferred.size());
        assertFalse("cloud button is disabled while start queued", cloudBtn.isEnabled());

        // Invalidate JWT/account before the deferred start worker executes.
        OverdriveSession.clearJwt(context, VIN_A);
        deferred.drainAll();
        settle();

        assertEquals(0, transport.startCount.get());
        assertFalse(ChargingStartGuard.isInFlight(VIN_A));
        assertTrue("cloud button must be re-enabled after aborted start", cloudBtn.isEnabled());
    }

    @Test
    public void deferredStartOverdriveBlockedAfterLocalGenerationChange() {
        gateway.page = page(1, 15, 50);
        ChargingActivity activity = launchExpanded(VIN_A);

        DeferredExecutor deferred = new DeferredExecutor();
        OverdriveWork.setExecutorForTesting(deferred);

        activity.findViewById(R.id.btnStartOverdrive).performClick();
        ShadowLooper.idleMainLooper();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        ShadowLooper.idleMainLooper();
        assertEquals(1, deferred.size());

        // Trigger a refresh (bumps odGeneration / clears activeOdConnected) before start worker runs.
        activity.findViewById(R.id.btnOdRefresh).performClick();
        // Run ONLY the queued start runnable (not the refresh runnable) to prove the abort path restores UI.
        deferred.queue.poll().run();
        ShadowLooper.idleMainLooper();

        assertEquals(0, transport.startCount.get());
        assertFalse(ChargingStartGuard.isInFlight(VIN_A));
        assertTrue(activity.findViewById(R.id.btnChargeNow).isEnabled());
    }

    @Test
    public void switchingToUnconfiguredVehicleClearsOverdriveActionability() {
        gateway.page = page(1, 15, 50);
        ChargingActivity activity = launchExpanded(VIN_A);
        assertEquals(View.VISIBLE, activity.findViewById(R.id.btnStartOverdrive).getVisibility());

        controller.destroy();
        controller = null;
        ChargingActivity activityB = launchExpanded(VIN_B);
        assertEquals(View.GONE, activityB.findViewById(R.id.btnStartOverdrive).getVisibility());
    }

    private static JSONObject page(int connectState, int chargingState, int soc) {
        try {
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
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static final class FakeGateway extends BydRepositoryTest.FakeBydGateway {
        final AtomicInteger cloudStarts = new AtomicInteger();
        final AtomicInteger cloudSaves = new AtomicInteger();
        volatile JSONObject page;
        volatile Exception fetchFailure;
        volatile Exception saveFailure;
        volatile String lastSaveVin;
        volatile String lastSaveStart;
        volatile String lastSaveEnd;
        volatile String lastSaveWay;
        volatile boolean lastSaveEnabled;

        @Override
        public JSONObject fetchSmartChargingStatus(String vin) throws Exception {
            if (fetchFailure != null) throw fetchFailure;
            return page;
        }

        @Override
        public boolean startChargingNow(String vin) {
            cloudStarts.incrementAndGet();
            return true;
        }

        @Override
        public boolean saveChargingSchedule(String vin, String startHhMm, String endHhMm,
                                            String chargeWay, boolean enabled) throws Exception {
            if (saveFailure != null) throw saveFailure;
            cloudSaves.incrementAndGet();
            lastSaveVin = vin;
            lastSaveStart = startHhMm;
            lastSaveEnd = endHhMm;
            lastSaveWay = chargeWay;
            lastSaveEnabled = enabled;
            return true;
        }
    }

    private static final class DeferredExecutor implements java.util.concurrent.Executor {
        final Queue<Runnable> queue = new ArrayDeque<>();

        @Override
        public void execute(Runnable command) {
            queue.add(command);
        }

        int size() {
            return queue.size();
        }

        void drainAll() {
            while (!queue.isEmpty()) {
                queue.poll().run();
            }
        }
    }

    private static final class FakeOverdriveTransport implements OverdriveClient.Transport {
        final List<String> calls = new ArrayList<>();
        final AtomicInteger startCount = new AtomicInteger();
        final AtomicInteger currentLimitPostCount = new AtomicInteger();
        final AtomicInteger scheduleGetCount = new AtomicInteger();
        final AtomicInteger schedulePostCount = new AtomicInteger();
        int currentCode = 200;
        String currentJson = "{\"success\":true,\"supported\":true,\"state\":5,\"label\":\"Max\"}";
        int scheduleCode = 200;
        String scheduleJson = "{\"success\":true,\"supported\":true,\"enabled\":true,"
                + "\"startChargeTime\":\"23:00\",\"endChargeTime\":\"06:00\","
                + "\"chargeWay\":\"e\",\"source\":\"cloud\"}";
        IOException startFailure;
        String lastSchedulePostBody;

        @Override
        public OverdriveClient.Response execute(String method, String url, String jwt, String body)
                throws IOException {
            calls.add(method + " " + url);
            if (url.endsWith("/auth/status")) {
                if (url.startsWith(ORIGIN_A)) {
                    return new OverdriveClient.Response(200, "{\"deviceId\":\"dev-alpha\"}");
                }
                if (url.startsWith(ORIGIN_B)) {
                    return new OverdriveClient.Response(200, "{\"deviceId\":\"dev-bravo\"}");
                }
                return new OverdriveClient.Response(404, "{}");
            }
            if (url.endsWith("/ac-charge-current-limit")) {
                if ("POST".equals(method)) currentLimitPostCount.incrementAndGet();
                return new OverdriveClient.Response(currentCode, currentJson);
            }
            if (url.endsWith("/charging-schedule")) {
                if ("POST".equals(method)) {
                    schedulePostCount.incrementAndGet();
                    lastSchedulePostBody = body;
                    return new OverdriveClient.Response(200, "{\"success\":true}");
                }
                scheduleGetCount.incrementAndGet();
                return new OverdriveClient.Response(scheduleCode, scheduleJson);
            }
            if (url.endsWith("/start-charging")) {
                startCount.incrementAndGet();
                if (startFailure != null) throw startFailure;
                return new OverdriveClient.Response(200, "{\"success\":true}");
            }
            return new OverdriveClient.Response(404, "{}");
        }
    }
}
