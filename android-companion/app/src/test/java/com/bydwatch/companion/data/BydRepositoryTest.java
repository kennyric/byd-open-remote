package com.bydwatch.companion.data;

import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.model.VehicleSummary;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

import javax.net.ssl.SSLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class BydRepositoryTest {

    private InMemoryConfigStore configStore;
    private FakeBydGateway fakeGateway;
    private BydRepository repository;

    @Before
    public void setUp() {
        configStore = new InMemoryConfigStore();
        configStore.setUsername("driver@example.com");
        configStore.setPassword("SecretPass123");
        configStore.setPin("123456");
        configStore.setVin("LC0TESTVIN1234567");
        configStore.setRegion("id");
        configStore.setDefaultTempC(17);

        fakeGateway = new FakeBydGateway();
        repository = new BydRepository(fakeGateway, configStore);
    }

    @After
    public void tearDown() {
        repository.shutdown();
    }

    private JSONObject executeCommand(String rawJson) throws Exception {
        CompletableFuture<String> future = new CompletableFuture<>();
        repository.handleWatchJson(rawJson, future::complete);
        String resultStr = future.get(5, TimeUnit.SECONDS);
        return new JSONObject(resultStr);
    }

    @Test
    public void returnsNotConfiguredWhenCredentialsMissing() throws Exception {
        configStore.clear();

        JSONObject resp = executeCommand("{\"id\":\"1\",\"action\":\"status\"}");

        assertEquals("1", resp.getString("id"));
        assertFalse(resp.getBoolean("ok"));
        assertEquals("status", resp.getString("action"));
        assertEquals("NOT_CONFIGURED", resp.getString("err"));
        assertEquals(0, fakeGateway.fetchRealtimeCalls.get());
        assertEquals(0, fakeGateway.loginCalls.get());
    }

    @Test
    public void mapsInvalidPinToPinInvalidWithoutRetrying() throws Exception {
        fakeGateway.pinValid = false;

        JSONObject resp = executeCommand("{\"id\":\"2\",\"action\":\"lock\"}");

        assertEquals("2", resp.getString("id"));
        assertFalse(resp.getBoolean("ok"));
        assertEquals("lock", resp.getString("action"));
        assertEquals("PIN_INVALID", resp.getString("err"));
        assertEquals(1, fakeGateway.verifyPinCalls.get());
        assertEquals(0, fakeGateway.lockCalls.get());
    }

    @Test
    public void mapsCode2003AccountUnboundWithoutMisclassifyingAsPinInvalid() throws Exception {
        fakeGateway.transportError = new IOException(
                "Control PIN verification failed: code=2003 Akun ini tidak terikat dengan kendaraan.");

        JSONObject resp = executeCommand("{\"id\":\"2b\",\"action\":\"unlock\"}");

        assertEquals("2b", resp.getString("id"));
        assertFalse(resp.getBoolean("ok"));
        assertEquals("ACCOUNT_UNBOUND", resp.getString("err"));
        assertTrue(resp.getString("msg").contains("Fetch VIN"));
    }

    @Test
    public void serializesConcurrentCommandsAndAutoRefreshesAfterLock() throws Exception {
        fakeGateway.operationDelayMs = 50; // Add latency to observe concurrency

        CompletableFuture<String> f1 = new CompletableFuture<>();
        CompletableFuture<String> f2 = new CompletableFuture<>();

        // Submit concurrent lock and ac_on requests
        repository.handleWatchJson("{\"id\":\"10\",\"action\":\"lock\"}", f1::complete);
        repository.handleWatchJson("{\"id\":\"11\",\"action\":\"ac_on\",\"tempC\":17}", f2::complete);

        JSONObject resp1 = new JSONObject(f1.get(5, TimeUnit.SECONDS));
        JSONObject resp2 = new JSONObject(f2.get(5, TimeUnit.SECONDS));

        assertTrue(resp1.getBoolean("ok"));
        assertEquals("10", resp1.getString("id"));
        assertEquals("lock", resp1.getString("action"));

        assertTrue(resp2.getBoolean("ok"));
        assertEquals("11", resp2.getString("id"));
        assertEquals("ac_on", resp2.getString("action"));

        // Max concurrency must be strictly 1 (serialized queue)
        assertEquals(1, fakeGateway.maxObservedConcurrency.get());
        assertEquals(1, fakeGateway.lockCalls.get());
        assertEquals(1, fakeGateway.startClimateCalls.get());
        // Only lock auto-refreshes telemetry; ac_on answers optimistically from the cached status.
        assertEquals(1, fakeGateway.fetchRealtimeCalls.get());
        assertTrue(resp2.getJSONObject("state").getBoolean("acOn"));
        assertEquals(17, resp2.getJSONObject("state").getInt("targetTempC"));
    }

    @Test
    public void returnsBadRequestOnMalformedWatchPayload() throws Exception {
        // Corrupt string
        JSONObject resp1 = executeCommand("invalid-json");
        assertFalse(resp1.getBoolean("ok"));
        assertEquals("BAD_REQUEST", resp1.getString("err"));

        // Unknown action
        JSONObject resp2 = executeCommand("{\"id\":\"99\",\"action\":\"explode\"}");
        assertFalse(resp2.getBoolean("ok"));
        assertEquals("99", resp2.getString("id"));
        assertEquals("explode", resp2.getString("action"));
        assertEquals("BAD_REQUEST", resp2.getString("err"));
    }

    @Test
    public void mapsAuthFailureToAuthFailed() throws Exception {
        fakeGateway.authValid = false;

        JSONObject resp = executeCommand("{\"id\":\"30\",\"action\":\"status\"}");

        assertFalse(resp.getBoolean("ok"));
        assertEquals("AUTH_FAILED", resp.getString("err"));
    }

    @Test
    public void mapsCarOfflineToCarOffline() throws Exception {
        fakeGateway.carOnline = false;

        JSONObject resp = executeCommand("{\"id\":\"31\",\"action\":\"status\"}");

        assertFalse(resp.getBoolean("ok"));
        assertEquals("CAR_OFFLINE", resp.getString("err"));
    }

    @Test
    public void mapsTimeoutToTimeout() throws Exception {
        fakeGateway.timeout = true;

        JSONObject resp = executeCommand("{\"id\":\"32\",\"action\":\"status\"}");

        assertFalse(resp.getBoolean("ok"));
        assertEquals("TIMEOUT", resp.getString("err"));
    }

    @Test
    public void mapsOfflinePhoneTransportExceptionsToTimeout() throws Exception {
        fakeGateway.transportError = new UnknownHostException("dilinkappoversea-id.byd.auto");

        JSONObject resp = executeCommand("{\"id\":\"34\",\"action\":\"status\"}");

        assertFalse(resp.getBoolean("ok"));
        assertEquals("TIMEOUT", resp.getString("err"));
    }

    @Test
    public void doesNotMisclassifyWordsContainingPinSubstring() throws Exception {
        fakeGateway.genericError = "stopping motor failed due to spinning tires";

        JSONObject resp = executeCommand("{\"id\":\"35\",\"action\":\"status\"}");

        assertFalse(resp.getBoolean("ok"));
        assertNotEquals("PIN_INVALID", resp.getString("err"));
        assertEquals("ERROR", resp.getString("err"));
    }

    @Test
    public void statusCommandFetchesTelemetryWithoutCallingMutatingCommands() throws Exception {
        JSONObject resp = executeCommand("{\"id\":\"33\",\"action\":\"status\"}");

        assertTrue(resp.getBoolean("ok"));
        assertEquals("status", resp.getString("action"));
        assertTrue(resp.has("state"));
        assertEquals(1, fakeGateway.fetchRealtimeCalls.get());
        assertEquals(0, fakeGateway.lockCalls.get());
        assertEquals(0, fakeGateway.unlockCalls.get());
        assertEquals(0, fakeGateway.startClimateCalls.get());
    }

    @Test
    public void autoRefreshesAfterUnlockAndAcOff() throws Exception {
        JSONObject respUnlock = executeCommand("{\"id\":\"40\",\"action\":\"unlock\"}");
        assertTrue(respUnlock.getBoolean("ok"));
        assertEquals("unlock", respUnlock.getString("action"));

        JSONObject respAcOff = executeCommand("{\"id\":\"41\",\"action\":\"ac_off\"}");
        assertTrue(respAcOff.getBoolean("ok"));
        assertEquals("ac_off", respAcOff.getString("action"));

        assertEquals(1, fakeGateway.unlockCalls.get());
        assertEquals(1, fakeGateway.stopClimateCalls.get());
        // Only unlock auto-refreshes telemetry; ac_off answers optimistically from the cached status.
        assertEquals(1, fakeGateway.fetchRealtimeCalls.get());
        assertFalse(respAcOff.getJSONObject("state").getBoolean("acOn"));
    }

    @Test
    public void unlockingArmsTwoDriveCyclesOfFastPolling() throws Exception {
        configStore.setDriveTrackingEnabled(true);
        long before = System.currentTimeMillis();

        JSONObject resp = executeCommand("{\"id\":\"42\",\"action\":\"unlock\"}");

        assertTrue(resp.getBoolean("ok"));
        long burstUntil = configStore.getDriveBurstUntilMs();
        long sixMinutes = 2L * 3L * 60_000L;
        assertTrue("unlock should arm the drive burst, was " + burstUntil,
                burstUntil >= before + sixMinutes);
        assertTrue("the burst must not outlast two drive cycles, was " + burstUntil,
                burstUntil <= System.currentTimeMillis() + sixMinutes);
    }

    @Test
    public void lockingClearsAnArmedUnlockBurst() throws Exception {
        configStore.setDriveTrackingEnabled(true);
        executeCommand("{\"id\":\"43\",\"action\":\"unlock\"}");
        assertTrue(configStore.getDriveBurstUntilMs() > 0L);

        JSONObject resp = executeCommand("{\"id\":\"44\",\"action\":\"lock\"}");

        assertTrue(resp.getBoolean("ok"));
        assertEquals(0L, configStore.getDriveBurstUntilMs());
    }

    @Test
    public void unlockingWithoutDriveTrackingArmsNothing() throws Exception {
        configStore.setDriveTrackingEnabled(false);

        executeCommand("{\"id\":\"45\",\"action\":\"unlock\"}");

        assertEquals(0L, configStore.getDriveBurstUntilMs());
    }

    @Test
    public void acCommandsReturnOptimisticStateWithoutBlockingOnRefreshAndLockUsesFastRefresh() throws Exception {
        class CountingGateway extends FakeBydGateway {
            final AtomicInteger fastCalls = new AtomicInteger();
            final AtomicInteger fullCalls = new AtomicInteger();

            @Override
            public VehicleStatus fetchVehicleRealtime(String vin) throws Exception {
                fullCalls.incrementAndGet();
                return super.fetchVehicleRealtime(vin);
            }

            @Override
            public VehicleStatus fetchVehicleRealtimeFast(String vin) throws Exception {
                fastCalls.incrementAndGet();
                return super.fetchVehicleRealtime(vin);
            }
        }

        VehicleStatus seeded = new VehicleStatus.Builder(91, 320, true, false, null, 22, 1699999999L)
                .location(-6.2, 106.8, 1700000000L)
                .build();
        repository.setCachedStatus(seeded);

        JSONObject respAcOn = executeCommand("{\"id\":\"70\",\"action\":\"ac_on\",\"tempC\":19}");
        assertTrue(respAcOn.getBoolean("ok"));
        JSONObject onState = respAcOn.getJSONObject("state");
        assertTrue(onState.getBoolean("acOn"));
        assertEquals(19, onState.getInt("targetTempC"));
        assertEquals(91, onState.getInt("soc"));
        assertEquals(320, onState.getInt("rangeKm"));
        assertEquals(-6.2, onState.getDouble("lat"), 0.0001);
        assertEquals(106.8, onState.getDouble("lng"), 0.0001);
        assertEquals(0, fakeGateway.fetchRealtimeCalls.get());
        assertEquals(91, repository.getCachedStatus().soc);
        assertTrue(repository.getCachedStatus().acOn);
        assertEquals(19, repository.getCachedStatus().targetTempC);

        JSONObject respAcOff = executeCommand("{\"id\":\"71\",\"action\":\"ac_off\"}");
        assertTrue(respAcOff.getBoolean("ok"));
        JSONObject offState = respAcOff.getJSONObject("state");
        assertFalse(offState.getBoolean("acOn"));
        assertEquals(91, offState.getInt("soc"));
        assertEquals(0, fakeGateway.fetchRealtimeCalls.get());

        CountingGateway counting = new CountingGateway();
        BydRepository countingRepo = new BydRepository(counting, configStore);
        try {
            CompletableFuture<String> lockFuture = new CompletableFuture<>();
            countingRepo.handleWatchJson("{\"id\":\"72\",\"action\":\"lock\"}", lockFuture::complete);
            JSONObject lockResp = new JSONObject(lockFuture.get(5, TimeUnit.SECONDS));
            assertTrue(lockResp.getBoolean("ok"));
            assertEquals(1, counting.fastCalls.get());
            assertEquals(0, counting.fullCalls.get());

            configStore.setDriveTrackingEnabled(true);
            countingRepo.refreshNow(0L);
            long deadline = System.currentTimeMillis() + 2000L;
            while (counting.fullCalls.get() == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            assertEquals(1, counting.fullCalls.get());
            assertEquals(1, counting.fastCalls.get());
        } finally {
            countingRepo.shutdown();
        }
    }

    @Test
    public void lockAndUnlockReturnOptimisticStateWithoutBlockingOnRefreshWhenCached() throws Exception {
        VehicleStatus cached = new VehicleStatus.Builder(77, 280, true, false, null, 22, 1699999999L)
                .vin(configStore.getVin())
                .build();
        repository.setCachedStatus(cached);

        JSONObject unlockResp = executeCommand("{\"id\":\"80\",\"action\":\"unlock\"}");
        assertTrue(unlockResp.getBoolean("ok"));
        JSONObject unlockState = unlockResp.getJSONObject("state");
        assertFalse(unlockState.getBoolean("locked"));
        assertEquals(77, unlockState.getInt("soc"));
        assertEquals(280, unlockState.getInt("rangeKm"));
        assertEquals(1, fakeGateway.unlockCalls.get());
        assertEquals(0, fakeGateway.fetchRealtimeCalls.get());
        assertFalse(repository.getCachedStatus().locked);

        JSONObject lockResp = executeCommand("{\"id\":\"81\",\"action\":\"lock\"}");
        assertTrue(lockResp.getBoolean("ok"));
        assertTrue(lockResp.getJSONObject("state").getBoolean("locked"));
        assertEquals(1, fakeGateway.lockCalls.get());
        assertEquals(0, fakeGateway.fetchRealtimeCalls.get());
        assertTrue(repository.getCachedStatus().locked);
    }

    @Test
    public void statusSyncDebouncesImmediateConsumerRefreshEcho() throws Exception {
        JSONObject resp = executeCommand("{\"id\":\"82\",\"action\":\"status\"}");
        assertTrue(resp.getBoolean("ok"));
        assertEquals(1, fakeGateway.fetchRealtimeCalls.get());

        repository.refreshNow(VehicleStatusContract.CONSUMER_REFRESH_MIN_GAP_MS);
        repository.shutdown();

        assertEquals(1, fakeGateway.fetchRealtimeCalls.get());
    }

    @Test
    public void lightsAndHornCommandsExecuteSuccessfully() throws Exception {
        JSONObject respLights = executeCommand("{\"id\":\"50\",\"action\":\"lights\"}");
        assertTrue(respLights.getBoolean("ok"));
        assertEquals("lights", respLights.getString("action"));
        assertEquals("Lights flashed", respLights.getString("msg"));
        assertEquals(1, fakeGateway.flashLightsCalls.get());

        JSONObject respHorn = executeCommand("{\"id\":\"51\",\"action\":\"horn\"}");
        assertTrue(respHorn.getBoolean("ok"));
        assertEquals("horn", respHorn.getString("action"));
        assertEquals("Horn sounded", respHorn.getString("msg"));
        assertEquals(1, fakeGateway.findCarCalls.get());
    }

    @Test
    public void propagatesErrorWhenGatewayLockReturnsFalse() throws Exception {
        fakeGateway.lockResult = false;

        JSONObject resp = executeCommand("{\"id\":\"52\",\"action\":\"lock\"}");

        assertFalse(resp.getBoolean("ok"));
        assertEquals("ERROR", resp.getString("err"));
        assertEquals("Failed to lock vehicle", resp.getString("msg"));
    }

    @Test
    public void autoRefreshExceptionFallsBackToCachedStatus() throws Exception {
        VehicleStatus cached = new VehicleStatus(88, 350, true, false, 24, 17, 12345L);
        repository.setCachedStatus(cached);
        fakeGateway.failOnFetchAfterMutating = true;

        JSONObject resp = executeCommand("{\"id\":\"53\",\"action\":\"lock\"}");

        assertTrue(resp.getBoolean("ok"));
        assertEquals("lock", resp.getString("action"));
        JSONObject state = resp.getJSONObject("state");
        assertEquals(88, state.getInt("soc"));
        assertEquals(350, state.getInt("rangeKm"));
    }

    @Test
    public void manualAcUsesElectricClimateWithTempGearAndFanLevel() throws Exception {
        configStore.setDetectedManualAc(true);
        JSONObject resp = executeCommand(
                "{\"id\":\"54\",\"action\":\"ac_on\",\"tempGear\":4,\"fanLevel\":6}");

        assertTrue(resp.getBoolean("ok"));
        assertEquals("ac_on", resp.getString("action"));
        assertEquals(1, fakeGateway.startElectricClimateCalls.get());
        assertEquals(0, fakeGateway.startClimateCalls.get());
        assertEquals(4, fakeGateway.lastTempGear);
        assertEquals(6, fakeGateway.lastWindLevel);
        assertEquals(ConfigStore.WIND_MODE_BODY, fakeGateway.lastWindMode);
        assertEquals(4, configStore.getDefaultTempGear());
        assertEquals(6, configStore.getDefaultFanLevel());
        assertEquals(ConfigStore.WIND_MODE_BODY, configStore.getDefaultWindMode());
        assertTrue(resp.getJSONObject("state").optBoolean("manAc", false));

        JSONObject resp2 = executeCommand(
                "{\"id\":\"55\",\"action\":\"ac_on\",\"tempGear\":2,\"fanLevel\":5,\"windMode\":2}");
        assertTrue(resp2.getBoolean("ok"));
        assertEquals(ConfigStore.WIND_MODE_BODY_FEET, fakeGateway.lastWindMode);
        assertEquals(ConfigStore.WIND_MODE_BODY_FEET, configStore.getDefaultWindMode());
    }

    @Test
    public void mapsFlakyNetworkAndRawApiErrorsToGracefulMessages() throws Exception {
        fakeGateway.transportError = new UnknownHostException(
                "Unable to resolve host \"dilinkappoversea-id.byd.auto\": No address associated with hostname");
        JSONObject dnsResp = executeCommand("{\"id\":\"56\",\"action\":\"status\"}");
        assertFalse(dnsResp.getBoolean("ok"));
        assertEquals("TIMEOUT", dnsResp.getString("err"));
        String dnsMsg = dnsResp.getString("msg");
        assertTrue(dnsMsg.contains("Unable to reach BYD Cloud"));
        assertFalse(dnsMsg.contains("dilinkappoversea-id.byd.auto"));
        assertFalse(dnsMsg.contains("No address associated"));

        fakeGateway.transportError = new IOException("wrapped failure", new SSLException("Connection reset by peer"));
        JSONObject tlsResp = executeCommand("{\"id\":\"57\",\"action\":\"status\"}");
        assertFalse(tlsResp.getBoolean("ok"));
        assertEquals("TIMEOUT", tlsResp.getString("err"));
        assertTrue(tlsResp.getString("msg").contains("Unstable internet connection"));

        fakeGateway.transportError = new SocketTimeoutException("Read timed out");
        JSONObject toResp = executeCommand("{\"id\":\"58\",\"action\":\"status\"}");
        assertFalse(toResp.getBoolean("ok"));
        assertEquals("TIMEOUT", toResp.getString("err"));
        assertTrue(toResp.getString("msg").contains("Sync timed out"));

        fakeGateway.transportError = null;
        fakeGateway.genericError = "Realtime request failed: HTTP 502 /vehicleInfo/vehicle/vehicleRealTimeRequest";
        JSONObject apiResp = executeCommand("{\"id\":\"59\",\"action\":\"status\"}");
        assertFalse(apiResp.getBoolean("ok"));
        assertTrue(apiResp.getString("msg").contains("BYD Cloud is temporarily busy"));
        assertFalse(apiResp.getString("msg").contains("502"));
        assertFalse(apiResp.getString("msg").contains("/vehicleInfo"));

        fakeGateway.genericError = null;
        fakeGateway.transportError = new UnknownHostException(
                "Unable to resolve host \"dilinkappoversea-id.byd.auto\": No address associated with hostname");
        CompletableFuture<String> fetchErr = new CompletableFuture<>();
        repository.fetchVehicles(new BydRepository.VehiclesCallback() {
            @Override public void onSuccess(List<VehicleSummary> vehicles, VehicleSummary active) {}
            @Override public void onError(String error) { fetchErr.complete(error); }
        });
        String fetchMsg = fetchErr.get(5, TimeUnit.SECONDS);
        assertTrue(fetchMsg.contains("Unable to reach BYD Cloud"));
        assertFalse(fetchMsg.contains("dilinkappoversea-id.byd.auto"));
    }

    // ── Test Fakes ─────────────────────────────────────────────────────────

    public static class InMemoryConfigStore implements ConfigStore {
        private String username;
        private String password;
        private String pin;
        private String vin;
        private String region = "id";
        private String countryCode = "";
        private String vehicleName = VehicleSummary.DEFAULT_MODEL_NAME;
        private String customVehicleName = "";
        private final java.util.Map<String, String> vehicleCustomNames = new java.util.HashMap<>();
        private final java.util.Map<Integer, String> widgetVehicles = new java.util.HashMap<>();
        private final java.util.Map<String, String> iconEmoji = new java.util.HashMap<>();
        private final java.util.Map<String, String> iconPhoto = new java.util.HashMap<>();
        private final java.util.Map<String, Boolean> vehicleShowPlate = new java.util.HashMap<>();
        private final java.util.Map<String, String> vehiclePlates = new java.util.HashMap<>();
        private boolean swipeHintDismissed = false;
        private List<VehicleSummary> vehicles = java.util.Collections.emptyList();
        private long vehiclesFetchedAt = 0L;
        private String distanceUnit = com.bydwatch.companion.model.UnitPreferences.DIST_KM;
        private String tempUnit = com.bydwatch.companion.model.UnitPreferences.TEMP_C;
        private String pressureUnit = com.bydwatch.companion.model.UnitPreferences.PRES_KPA;
        private String watchTarget = "dev";
        private boolean alertsEnabled = false;
        private boolean disclaimerAccepted = false;
        private int widgetSyncIntervalMinutes = DEFAULT_WIDGET_SYNC_MINUTES;
        private int sessionTtlMinutes = DEFAULT_SESSION_TTL_MINUTES;
        private boolean hideExtraControls = false;
        private boolean hideSeatVentilation = false;
        private boolean verboseLogsEnabled = false;
        private boolean driveTrackingEnabled = false;
        private long driveBurstUntilMs = 0L;
        private String widgetStatusJson = null;
        private long widgetLastSyncMs = 0L;
        private int defaultTempC = 17;
        private int defaultTempGear = DEFAULT_TEMP_GEAR;
        private int defaultFanLevel = DEFAULT_FAN_LEVEL;
        private int defaultWindMode = DEFAULT_WIND_MODE;
        private int defaultAcDurationMinutes = DEFAULT_AC_DURATION_MINUTES;
        private Boolean manualAcOverride = null;
        private boolean detectedManualAc = false;
        private final java.util.Map<String, Boolean> detectedManualAcByVin = new java.util.HashMap<>();
        private boolean singleFlightActionEnabled = true;
        private String biometricScope = DEFAULT_BIOMETRIC_SCOPE;
        private int biometricGraceMinutes = DEFAULT_BIOMETRIC_GRACE_MINUTES;
        private boolean biometricWidgetSyncRequired = false;
        private long lastBiometricAuthElapsedMs = -1L;
        private int lastBiometricAuthBootCount = -1;
        private boolean showWatchBridgeMenu = false;
        private boolean showOverdriveMenu = false;

        @Override public boolean isShowWatchBridgeMenu() { return showWatchBridgeMenu; }
        @Override public void setShowWatchBridgeMenu(boolean show) { this.showWatchBridgeMenu = show; }
        @Override public boolean isShowOverdriveMenu() { return showOverdriveMenu; }
        @Override public void setShowOverdriveMenu(boolean show) { this.showOverdriveMenu = show; }

        @Override public String getUsername() { return username; }
        @Override public void setUsername(String username) { this.username = username; }

        @Override public String getPassword() { return password; }
        @Override public void setPassword(String password) { this.password = password; }

        @Override public String getPin() { return pin; }
        @Override public void setPin(String pin) { this.pin = pin; }

        @Override public String getVin() { return vin; }
        @Override public void setVin(String vin) { this.vin = vin; }

        @Override public String getRegion() { return region != null ? region : "id"; }
        @Override public void setRegion(String region) { this.region = region; }

        @Override public String getCountryCode() { return countryCode != null ? countryCode : ""; }
        @Override public void setCountryCode(String countryCode) { this.countryCode = countryCode != null ? countryCode : ""; }

        @Override public String getVehicleName() { return vehicleName != null ? vehicleName : VehicleSummary.DEFAULT_MODEL_NAME; }
        @Override public void setVehicleName(String vehicleName) { this.vehicleName = vehicleName != null ? vehicleName : VehicleSummary.DEFAULT_MODEL_NAME; }

        @Override public String getCustomVehicleName() { return customVehicleName != null ? customVehicleName : ""; }
        @Override public void setCustomVehicleName(String customVehicleName) { this.customVehicleName = customVehicleName != null ? customVehicleName.trim() : ""; }
        @Override public String getVehicleIconEmoji(String vin) {
            String v = iconEmoji.get(vin);
            return v != null ? v : "";
        }
        @Override public void setVehicleIconEmoji(String vin, String emoji) {
            if (vin == null) return;
            if (emoji == null || emoji.trim().isEmpty()) iconEmoji.remove(vin);
            else iconEmoji.put(vin, emoji);
        }
        @Override public String getVehicleIconPhoto(String vin) {
            String v = iconPhoto.get(vin);
            return v != null ? v : "";
        }
        @Override public void setVehicleIconPhoto(String vin, String path) {
            if (vin == null) return;
            if (path == null || path.trim().isEmpty()) iconPhoto.remove(vin);
            else iconPhoto.put(vin, path);
        }
        @Override public boolean isVehicleShowPlate(String vin) {
            if (vin == null || vin.trim().isEmpty()) return false;
            return Boolean.TRUE.equals(vehicleShowPlate.get(vin.trim()));
        }
        @Override public void setVehicleShowPlate(String vin, boolean showPlate) {
            if (vin == null || vin.trim().isEmpty()) return;
            if (showPlate) vehicleShowPlate.put(vin.trim(), true);
            else vehicleShowPlate.remove(vin.trim());
        }
        @Override public String getVehiclePlate(String vin) {
            if (vin == null || vin.trim().isEmpty()) return "";
            String plate = vehiclePlates.get(vin.trim());
            return plate != null ? plate : "";
        }
        @Override public void setVehiclePlate(String vin, String plate) {
            if (vin == null || vin.trim().isEmpty()) return;
            String val = plate != null ? plate.trim() : "";
            if (val.isEmpty()) vehiclePlates.remove(vin.trim());
            else vehiclePlates.put(vin.trim(), val);
        }
        @Override public boolean isVehicleSwipeHintDismissed() { return swipeHintDismissed; }
        @Override public void setVehicleSwipeHintDismissed(boolean dismissed) { swipeHintDismissed = dismissed; }

        @Override public String getWidgetVehicle(int appWidgetId) {
            String vin = widgetVehicles.get(appWidgetId);
            return vin != null ? vin : "";
        }
        @Override public void setWidgetVehicle(int appWidgetId, String vin) {
            if (vin == null || vin.trim().isEmpty()) widgetVehicles.remove(appWidgetId);
            else widgetVehicles.put(appWidgetId, vin.trim());
        }

        @Override public String getVehicleCustomName(String vin) {
            String name = vehicleCustomNames.get(vin);
            return name != null ? name : "";
        }
        @Override public void setVehicleCustomName(String vin, String customName) {
            if (vin == null || vin.trim().isEmpty()) return;
            String val = customName != null ? customName.trim() : "";
            if (val.isEmpty()) vehicleCustomNames.remove(vin.trim());
            else vehicleCustomNames.put(vin.trim(), val);
        }

        @Override public List<VehicleSummary> getVehicles() { return vehicles != null ? vehicles : java.util.Collections.emptyList(); }
        @Override public void setVehicles(List<VehicleSummary> vehicles) {
            this.vehicles = vehicles != null ? vehicles : java.util.Collections.emptyList();
            this.vehiclesFetchedAt = System.currentTimeMillis();
        }
        @Override public long getVehiclesFetchedAt() { return vehiclesFetchedAt; }
        @Override public void setVehiclesFetchedAt(long epochMillis) { this.vehiclesFetchedAt = epochMillis; }

        @Override public String getDistanceUnit() { return distanceUnit; }
        @Override public void setDistanceUnit(String unit) { this.distanceUnit = com.bydwatch.companion.model.UnitPreferences.normalizeDistanceUnit(unit); }

        private String vehicleStatusTargetPackage = VehicleStatusBroadcaster.DEFAULT_TARGET_PACKAGE;
        @Override public String getVehicleStatusTargetPackage() { return vehicleStatusTargetPackage; }
        @Override public void setVehicleStatusTargetPackage(String targetPackage) {
            this.vehicleStatusTargetPackage = targetPackage != null && !targetPackage.trim().isEmpty()
                    ? targetPackage.trim() : VehicleStatusBroadcaster.DEFAULT_TARGET_PACKAGE;
        }

        private float batteryCapacityKwh;
        @Override public float getBatteryCapacityKwh() { return batteryCapacityKwh; }
        @Override public void setBatteryCapacityKwh(float kwh) {
            this.batteryCapacityKwh = Float.isFinite(kwh) && kwh > 0f ? kwh : 0f;
        }

        @Override public String getTempUnit() { return tempUnit; }
        @Override public void setTempUnit(String unit) { this.tempUnit = com.bydwatch.companion.model.UnitPreferences.normalizeTempUnit(unit); }

        @Override public String getPressureUnit() { return pressureUnit; }
        @Override public void setPressureUnit(String unit) { this.pressureUnit = com.bydwatch.companion.model.UnitPreferences.normalizePressureUnit(unit); }

        @Override public String getWatchTarget() { return watchTarget; }
        @Override public void setWatchTarget(String target) { this.watchTarget = "store".equalsIgnoreCase(target) ? "store" : "dev"; }

        private String overdriveAccessCode = "";
        private String overdriveJwt = "";
        private long overdriveJwtExpiry = 0L;
        private String overdriveDeviceId = "";
        private String overdriveOrigin = "";
        private String overdriveVehiclesJson = "";

        @Override public String getOverdriveAccessCode() { return overdriveAccessCode; }
        @Override public void setOverdriveAccessCode(String code) { this.overdriveAccessCode = code != null ? code : ""; }
        @Override public String getOverdriveJwt() { return overdriveJwt; }
        @Override public void setOverdriveJwt(String jwt) { this.overdriveJwt = jwt != null ? jwt : ""; }
        @Override public long getOverdriveJwtExpiry() { return overdriveJwtExpiry; }
        @Override public void setOverdriveJwtExpiry(long epochMillis) { this.overdriveJwtExpiry = epochMillis; }
        @Override public String getOverdriveDeviceId() { return overdriveDeviceId; }
        @Override public void setOverdriveDeviceId(String deviceId) { this.overdriveDeviceId = deviceId != null ? deviceId : ""; }
        @Override public String getOverdriveOrigin() { return overdriveOrigin; }
        @Override public void setOverdriveOrigin(String origin) { this.overdriveOrigin = origin != null ? origin : ""; }
        @Override public String getOverdriveVehiclesJson() { return overdriveVehiclesJson; }
        @Override public void setOverdriveVehiclesJson(String json) { this.overdriveVehiclesJson = json != null ? json : ""; }
        @Override public void clearOverdriveSession() {
            overdriveAccessCode = "";
            overdriveJwt = "";
            overdriveJwtExpiry = 0L;
            overdriveDeviceId = "";
            overdriveOrigin = "";
        }

        @Override public boolean isAlertsEnabled() { return alertsEnabled; }
        @Override public void setAlertsEnabled(boolean enabled) { this.alertsEnabled = enabled; }

        @Override public boolean isDisclaimerAccepted() { return disclaimerAccepted; }
        @Override public void setDisclaimerAccepted(boolean accepted) { this.disclaimerAccepted = accepted; }

        @Override public int getWidgetSyncIntervalMinutes() { return widgetSyncIntervalMinutes; }
        @Override public void setWidgetSyncIntervalMinutes(int minutes) {
            this.widgetSyncIntervalMinutes = Math.max(
                    MIN_WIDGET_SYNC_MINUTES, Math.min(MAX_WIDGET_SYNC_MINUTES, minutes));
        }

        @Override public int getSessionTtlMinutes() { return sessionTtlMinutes; }
        @Override public void setSessionTtlMinutes(int minutes) {
            this.sessionTtlMinutes = ConfigStore.normalizeSessionTtlMinutes(minutes);
        }

        private int widgetStyle = DEFAULT_WIDGET_STYLE;
        @Override public int getWidgetStyle() { return widgetStyle; }
        @Override public void setWidgetStyle(int style) {
            this.widgetStyle = ConfigStore.normalizeWidgetStyle(style);
        }

        private String appLanguage = DEFAULT_APP_LANGUAGE;
        @Override public String getAppLanguage() { return appLanguage; }
        @Override public void setAppLanguage(String language) {
            this.appLanguage = ConfigStore.normalizeAppLanguage(language);
        }

        @Override public boolean isHideExtraControls() { return hideExtraControls; }
        @Override public void setHideExtraControls(boolean hide) { this.hideExtraControls = hide; }

        @Override public boolean isHideSeatVentilation() { return hideSeatVentilation; }
        @Override public void setHideSeatVentilation(boolean hide) { this.hideSeatVentilation = hide; }

        @Override public boolean isVerboseLogsEnabled() { return verboseLogsEnabled; }
        @Override public void setVerboseLogsEnabled(boolean enabled) { this.verboseLogsEnabled = enabled; }

        @Override public boolean isDriveTrackingEnabled() { return driveTrackingEnabled; }
        @Override public void setDriveTrackingEnabled(boolean enabled) { this.driveTrackingEnabled = enabled; }

        @Override public long getDriveBurstUntilMs() { return driveBurstUntilMs; }
        @Override public void setDriveBurstUntilMs(long untilMs) { this.driveBurstUntilMs = untilMs; }

        @Override public String getWidgetStatusJson() { return widgetStatusJson; }
        @Override public void setWidgetStatusJson(String json) { this.widgetStatusJson = json; }

        @Override public long getWidgetLastSyncMs() { return widgetLastSyncMs; }
        @Override public void setWidgetLastSyncMs(long syncMs) { this.widgetLastSyncMs = Math.max(0L, syncMs); }

        @Override public int getDefaultTempC() { return defaultTempC; }
        @Override public void setDefaultTempC(int defaultTempC) { this.defaultTempC = defaultTempC; }

        @Override public int getDefaultTempGear() { return defaultTempGear; }
        @Override public void setDefaultTempGear(int gear) {
            this.defaultTempGear = Math.max(MIN_TEMP_GEAR, Math.min(MAX_TEMP_GEAR, gear));
        }

        @Override public int getDefaultFanLevel() { return defaultFanLevel; }
        @Override public void setDefaultFanLevel(int level) {
            this.defaultFanLevel = Math.max(MIN_FAN_LEVEL, Math.min(MAX_FAN_LEVEL, level));
        }

        @Override public int getDefaultWindMode() { return defaultWindMode; }
        @Override public void setDefaultWindMode(int windMode) {
            this.defaultWindMode = (windMode == WIND_MODE_BODY || windMode == WIND_MODE_BODY_FEET
                    || windMode == WIND_MODE_FEET) ? windMode : DEFAULT_WIND_MODE;
        }

        @Override public int getDefaultAcDurationMinutes() { return defaultAcDurationMinutes; }
        @Override public void setDefaultAcDurationMinutes(int minutes) {
            this.defaultAcDurationMinutes = ConfigStore.normalizeAcDurationMinutes(minutes);
        }

        @Override public boolean isManualAcMode() {
            return manualAcOverride != null ? manualAcOverride.booleanValue() : detectedManualAc;
        }
        @Override public void setManualAcMode(boolean manual) { this.manualAcOverride = Boolean.valueOf(manual); }
        @Override public Boolean getManualAcOverride() { return manualAcOverride; }
        @Override public boolean isDetectedManualAc() { return detectedManualAc; }
        @Override public void setDetectedManualAc(boolean detected) {
            this.detectedManualAc = detected;
            if (vin != null && !vin.trim().isEmpty()) {
                detectedManualAcByVin.put(vin.trim(), Boolean.valueOf(detected));
            }
        }
        @Override public Boolean getDetectedManualAcForVin(String vin) {
            if (vin == null || vin.trim().isEmpty()) return null;
            return detectedManualAcByVin.get(vin.trim());
        }
        @Override public void setDetectedManualAcForVin(String vin, boolean detected) {
            if (vin == null || vin.trim().isEmpty()) {
                setDetectedManualAc(detected);
                return;
            }
            String clean = vin.trim();
            detectedManualAcByVin.put(clean, Boolean.valueOf(detected));
            if (this.vin != null && clean.equals(this.vin.trim())) {
                this.detectedManualAc = detected;
            }
        }

        private String actionCombosJson = null;
        private String widgetSlotsJson = null;
        private String homeCustomButtonsJson = null;
        private boolean showHomeClimate = true;
        private boolean showHomeAlerts = true;
        private boolean showHomeLocation = true;
        private boolean showHomeHealth = true;
        private long lastUpdateCheckMs = 0L;
        private boolean supportCardDismissed = false;

        @Override public String getActionCombosJson() { return actionCombosJson; }
        @Override public void setActionCombosJson(String json) { this.actionCombosJson = json; }
        @Override public String getWidgetSlotsJson() { return widgetSlotsJson; }
        @Override public void setWidgetSlotsJson(String json) { this.widgetSlotsJson = json; }
        @Override public String getHomeCustomButtonsJson() { return homeCustomButtonsJson; }
        @Override public void setHomeCustomButtonsJson(String json) { this.homeCustomButtonsJson = json; }
        @Override public boolean isShowHomeClimate() { return showHomeClimate; }
        @Override public void setShowHomeClimate(boolean show) { this.showHomeClimate = show; }
        @Override public boolean isShowHomeAlerts() { return showHomeAlerts; }
        @Override public void setShowHomeAlerts(boolean show) { this.showHomeAlerts = show; }
        @Override public boolean isShowHomeLocation() { return showHomeLocation; }
        @Override public void setShowHomeLocation(boolean show) { this.showHomeLocation = show; }
        @Override public boolean isShowHomeHealth() { return showHomeHealth; }
        @Override public void setShowHomeHealth(boolean show) { this.showHomeHealth = show; }
        @Override public long getLastUpdateCheckMs() { return lastUpdateCheckMs; }
        @Override public void setLastUpdateCheckMs(long checkMs) { this.lastUpdateCheckMs = Math.max(0L, checkMs); }
        @Override public boolean isSupportCardDismissed() { return supportCardDismissed; }
        @Override public void setSupportCardDismissed(boolean dismissed) { this.supportCardDismissed = dismissed; }

        @Override public boolean isSingleFlightActionEnabled() { return singleFlightActionEnabled; }
        @Override public void setSingleFlightActionEnabled(boolean enabled) { this.singleFlightActionEnabled = enabled; }

        @Override public String getBiometricScope() { return biometricScope; }
        @Override public void setBiometricScope(String scope) { this.biometricScope = ConfigStore.normalizeBiometricScope(scope); }

        @Override public int getBiometricGraceMinutes() { return biometricGraceMinutes; }
        @Override public void setBiometricGraceMinutes(int minutes) { this.biometricGraceMinutes = ConfigStore.normalizeBiometricGraceMinutes(minutes); }

        @Override public boolean isBiometricWidgetSyncRequired() { return biometricWidgetSyncRequired; }
        @Override public void setBiometricWidgetSyncRequired(boolean required) { this.biometricWidgetSyncRequired = required; }

        @Override public long getLastBiometricAuthElapsedMs() { return lastBiometricAuthElapsedMs; }
        @Override public void setLastBiometricAuthElapsedMs(long elapsedMs) { this.lastBiometricAuthElapsedMs = elapsedMs; }

        @Override public int getLastBiometricAuthBootCount() { return lastBiometricAuthBootCount; }
        @Override public void setLastBiometricAuthBootCount(int bootCount) { this.lastBiometricAuthBootCount = bootCount; }

        @Override
        public boolean isConfigured() {
            return username != null && !username.trim().isEmpty()
                    && password != null && !password.trim().isEmpty()
                    && pin != null && !pin.trim().isEmpty()
                    && vin != null && !vin.trim().isEmpty();
        }

        @Override
        public void clear() {
            username = null;
            password = null;
            pin = null;
            vin = null;
            region = "id";
            defaultTempC = 17;
            defaultTempGear = DEFAULT_TEMP_GEAR;
            defaultFanLevel = DEFAULT_FAN_LEVEL;
            defaultWindMode = DEFAULT_WIND_MODE;
            manualAcOverride = null;
            detectedManualAc = false;
            detectedManualAcByVin.clear();
            actionCombosJson = null;
            widgetSlotsJson = null;
            homeCustomButtonsJson = null;
            showHomeClimate = true;
            showHomeAlerts = true;
            showHomeLocation = true;
            showHomeHealth = true;
        }
    }

    public static class FakeBydGateway implements BydGateway {
        public final AtomicInteger loginCalls = new AtomicInteger();
        public final AtomicInteger verifyPinCalls = new AtomicInteger();
        public final AtomicInteger fetchRealtimeCalls = new AtomicInteger();
        public final AtomicInteger lockCalls = new AtomicInteger();
        public final AtomicInteger unlockCalls = new AtomicInteger();
        public volatile String lastLockVin = null;
        public volatile String lastUnlockVin = null;
        public final AtomicInteger startClimateCalls = new AtomicInteger();
        public final AtomicInteger startElectricClimateCalls = new AtomicInteger();
        public final AtomicInteger stopClimateCalls = new AtomicInteger();
        public volatile double lastTempCelsius = -1;
        public volatile int lastTempGear = -1;
        public volatile int lastWindLevel = -1;
        public volatile int lastWindMode = -1;
        public volatile int lastAcDurationMinutes = -1;
        public final AtomicInteger flashLightsCalls = new AtomicInteger();
        public final AtomicInteger findCarCalls = new AtomicInteger();
        public final AtomicInteger fetchGpsCalls = new AtomicInteger();

        public final AtomicInteger activeConcurrentOperations = new AtomicInteger();
        public final AtomicInteger maxObservedConcurrency = new AtomicInteger();

        public volatile boolean pinValid = true;
        public volatile boolean authValid = true;
        public volatile boolean carOnline = true;
        public volatile boolean timeout = false;
        public volatile boolean lockResult = true;
        public volatile boolean failOnFetchAfterMutating = false;
        public volatile long operationDelayMs = 0;
        public volatile IOException transportError = null;
        public volatile String genericError = null;

        public final AtomicInteger enrichCalls = new AtomicInteger();
        public volatile VehicleStatus enrichResult = null;
        public volatile java.util.concurrent.CountDownLatch enrichGate = null;

        @Override
        public VehicleStatus enrichStatusAsync(String vin, VehicleStatus baseStatus) {
            enrichCalls.incrementAndGet();
            java.util.concurrent.CountDownLatch gate = enrichGate;
            if (gate != null) {
                try {
                    gate.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
            return enrichResult;
        }

        public volatile VehicleStatus currentStatus =
                new VehicleStatus(80, 300, false, false, 25, 17, 1700000000L);
        public volatile VehicleLocation currentLocation = null;

        @Override
        public VehicleLocation fetchGpsInfo(String vin) throws Exception {
            enterOp();
            try {
                fetchGpsCalls.incrementAndGet();
                if (transportError != null) throw transportError;
                if (!authValid) {
                    throw new IOException("Login failed: code=1001 unauthorized");
                }
                return currentLocation;
            } finally {
                exitOp();
            }
        }

        private void enterOp() {
            int active = activeConcurrentOperations.incrementAndGet();
            maxObservedConcurrency.accumulateAndGet(active, Math::max);
            if (operationDelayMs > 0) {
                try {
                    Thread.sleep(operationDelayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private void exitOp() {
            activeConcurrentOperations.decrementAndGet();
        }

        @Override
        public void login() throws Exception {
            enterOp();
            try {
                loginCalls.incrementAndGet();
                if (transportError != null) throw transportError;
                if (!authValid) {
                    throw new IOException("Login failed: code=1001 invalid username or password");
                }
            } finally {
                exitOp();
            }
        }

        @Override
        public void verifyControlPassword(String vin) throws Exception {
            enterOp();
            try {
                verifyPinCalls.incrementAndGet();
                if (transportError != null) throw transportError;
                if (!authValid) {
                    throw new IOException("Login failed: code=1001 unauthorized");
                }
                if (!pinValid) {
                    throw new IOException("Control PIN verification failed: code=6011 invalid pin");
                }
            } finally {
                exitOp();
            }
        }

        @Override
        public VehicleStatus fetchVehicleRealtime(String vin) throws Exception {
            enterOp();
            try {
                fetchRealtimeCalls.incrementAndGet();
                if (failOnFetchAfterMutating) {
                    throw new IOException("Auto-refresh failed");
                }
                if (transportError != null) throw transportError;
                if (genericError != null) {
                    throw new IOException(genericError);
                }
                if (timeout) {
                    throw new SocketTimeoutException("Read timed out");
                }
                if (!authValid) {
                    throw new IOException("Login failed: code=1001 unauthorized");
                }
                if (!carOnline) {
                    throw new IOException("CAR_OFFLINE: vehicle t-box offline");
                }
                return currentStatus;
            } finally {
                exitOp();
            }
        }

        @Override
        public boolean lock(String vin) throws Exception {
            enterOp();
            try {
                lockCalls.incrementAndGet();
                lastLockVin = vin;
                if (!lockResult) return false;
                currentStatus = new VehicleStatus(currentStatus.soc, currentStatus.rangeKm,
                        true, currentStatus.acOn, currentStatus.cabinTempC, currentStatus.targetTempC, System.currentTimeMillis());
                return true;
            } finally {
                exitOp();
            }
        }

        @Override
        public boolean unlock(String vin) throws Exception {
            enterOp();
            try {
                unlockCalls.incrementAndGet();
                lastUnlockVin = vin;
                currentStatus = new VehicleStatus(currentStatus.soc, currentStatus.rangeKm,
                        false, currentStatus.acOn, currentStatus.cabinTempC, currentStatus.targetTempC, System.currentTimeMillis());
                return true;
            } finally {
                exitOp();
            }
        }

        @Override
        public boolean startClimate(String vin, double tempCelsius) throws Exception {
            return startClimate(vin, tempCelsius, ConfigStore.DEFAULT_AC_DURATION_MINUTES);
        }

        @Override
        public boolean startClimate(String vin, double tempCelsius, int durationMinutes) throws Exception {
            enterOp();
            try {
                startClimateCalls.incrementAndGet();
                lastTempCelsius = tempCelsius;
                lastAcDurationMinutes = durationMinutes;
                currentStatus = new VehicleStatus.Builder(
                        currentStatus.soc, currentStatus.rangeKm, currentStatus.locked,
                        true, currentStatus.cabinTempC, (int) Math.round(tempCelsius),
                        System.currentTimeMillis())
                        .manualAc(currentStatus.manualAc)
                        .build();
                return true;
            } finally {
                exitOp();
            }
        }

        @Override
        public boolean startElectricClimate(String vin, int tempGear, int windLevel) throws Exception {
            return startElectricClimate(vin, tempGear, windLevel, ConfigStore.DEFAULT_WIND_MODE);
        }

        @Override
        public boolean startElectricClimate(String vin, int tempGear, int windLevel, int windMode) throws Exception {
            return startElectricClimate(vin, tempGear, windLevel, windMode, ConfigStore.DEFAULT_AC_DURATION_MINUTES);
        }

        @Override
        public boolean startElectricClimate(
                String vin, int tempGear, int windLevel, int windMode, int durationMinutes) throws Exception {
            enterOp();
            try {
                startElectricClimateCalls.incrementAndGet();
                lastTempGear = tempGear;
                lastWindLevel = windLevel;
                lastWindMode = windMode;
                lastAcDurationMinutes = durationMinutes;
                currentStatus = new VehicleStatus.Builder(
                        currentStatus.soc, currentStatus.rangeKm, currentStatus.locked,
                        true, currentStatus.cabinTempC, currentStatus.targetTempC,
                        System.currentTimeMillis())
                        .manualAc(true)
                        .build();
                return true;
            } finally {
                exitOp();
            }
        }

        @Override
        public boolean stopClimate(String vin) throws Exception {
            enterOp();
            try {
                stopClimateCalls.incrementAndGet();
                currentStatus = new VehicleStatus(currentStatus.soc, currentStatus.rangeKm,
                        currentStatus.locked, false, currentStatus.cabinTempC, currentStatus.targetTempC, System.currentTimeMillis());
                return true;
            } finally {
                exitOp();
            }
        }

        @Override
        public boolean flashLights(String vin) throws Exception {
            enterOp();
            try {
                flashLightsCalls.incrementAndGet();
                return true;
            } finally {
                exitOp();
            }
        }

        @Override
        public boolean findCar(String vin) throws Exception {
            enterOp();
            try {
                findCarCalls.incrementAndGet();
                return true;
            } finally {
                exitOp();
            }
        }

        public final AtomicInteger ventCalls = new AtomicInteger();
        public final AtomicInteger batHeatCalls = new AtomicInteger();
        public final AtomicInteger seatHeatCalls = new AtomicInteger();
        public final AtomicInteger seatClimateCalls = new AtomicInteger();
        public int lastSeatLevel = -1;
        public volatile String lastSeatChairType = null;
        public volatile int lastSeatDriverHeat = -1;
        public volatile int lastSeatDriverVent = -1;
        public volatile int lastSeatPassengerHeat = -1;
        public volatile int lastSeatPassengerVent = -1;
        public volatile int lastSteeringWheelHeatWireState = -1;

        @Override
        public boolean ventAllWindows(String vin) {
            ventCalls.incrementAndGet();
            return true;
        }

        @Override
        public boolean closeAllWindows(String vin) {
            return true;
        }

        @Override
        public boolean setBatteryHeat(String vin, boolean enable) {
            batHeatCalls.incrementAndGet();
            return true;
        }

        @Override
        public boolean setDriverSeatHeat(String vin, int level) {
            seatHeatCalls.incrementAndGet();
            lastSeatLevel = level;
            return true;
        }

        @Override
        public boolean setSeatClimate(String vin, String chairType,
                                      int driverHeatUi, int driverVentUi,
                                      int passengerHeatUi, int passengerVentUi,
                                      int steeringWheelHeatWireState) {
            enterOp();
            try {
                seatClimateCalls.incrementAndGet();
                lastSeatChairType = chairType;
                lastSeatDriverHeat = driverHeatUi;
                lastSeatDriverVent = driverVentUi;
                lastSeatPassengerHeat = passengerHeatUi;
                lastSeatPassengerVent = passengerVentUi;
                lastSteeringWheelHeatWireState = steeringWheelHeatWireState;
                return true;
            } finally {
                exitOp();
            }
        }

        public volatile List<VehicleSummary> customVehicles = null;

        @Override
        public List<VehicleSummary> fetchVehicles() throws Exception {
            if (customVehicles != null) {
                return customVehicles;
            }
            return BydGateway.super.fetchVehicles();
        }
    }

    @Test
    public void comfortCommandsAndSwitchCarUpdateConfigAndState() throws Exception {
        fakeGateway.customVehicles = Arrays.asList(
                new VehicleSummary("LC0TESTVIN1234567", "Atto 1", "B1", "EV"),
                new VehicleSummary("LC0SECONDVIN99999", "Seal U", "B2", "EV")
        );
        configStore.setVehicles(fakeGateway.customVehicles);
        JSONObject vent = executeCommand("{\"id\":\"c1\",\"action\":\"vent_windows\"}");
        assertTrue(vent.getBoolean("ok"));
        assertEquals(1, fakeGateway.ventCalls.get());

        JSONObject bat = executeCommand("{\"id\":\"c2\",\"action\":\"bat_heat_on\"}");
        assertTrue(bat.getBoolean("ok"));
        assertEquals(1, fakeGateway.batHeatCalls.get());

        JSONObject seat = executeCommand("{\"id\":\"c3\",\"action\":\"seat_heat\",\"level\":2}");
        assertTrue(seat.getBoolean("ok"));
        assertEquals(2, fakeGateway.lastSeatLevel);

        JSONObject sw = executeCommand("{\"id\":\"c4\",\"action\":\"switch_car\",\"vin\":\"LC0SECONDVIN99999\"}");
        assertTrue(sw.getBoolean("ok"));
        assertEquals("LC0SECONDVIN99999", configStore.getVin());
        assertEquals("Seal U", configStore.getVehicleName());
        assertEquals("SEAL U", sw.getJSONObject("state").getString("modelName"));

        JSONObject replay = executeCommand("{\"id\":\"c4\",\"action\":\"switch_car\",\"vin\":\"LC0SECONDVIN99999\"}");
        assertFalse(replay.getBoolean("ok"));
        assertEquals("BAD_REQUEST", replay.getString("err"));

        JSONObject unknownVin = executeCommand("{\"id\":\"c5\",\"action\":\"switch_car\",\"vin\":\"UNKNOWN_VIN_999\"}");
        assertFalse(unknownVin.getBoolean("ok"));
        assertEquals("BAD_REQUEST", unknownVin.getString("err"));
        assertEquals("LC0SECONDVIN99999", configStore.getVin());
    }

    @Test
    public void seatVentCommandsPreserveOtherSeatAndSteeringWheelState() throws Exception {
        VehicleStatus seeded = new VehicleStatus.Builder(80, 300, false, false, 25, 17, 1700000000L)
                .driverSeatLevel(1)
                .driverSeatVentLevel(0)
                .passengerSeatHeatLevel(2)
                .passengerSeatVentLevel(1)
                .steeringWheelHeatWireState(1)
                .build();
        repository.setCachedStatus(seeded);

        JSONObject driverLow = executeCommand("{\"id\":\"sv1\",\"action\":\"SEAT_VENT\",\"level\":1}");
        assertTrue(driverLow.getBoolean("ok"));
        assertEquals("1", fakeGateway.lastSeatChairType);
        assertEquals(1, fakeGateway.lastSeatDriverHeat);
        assertEquals(1, fakeGateway.lastSeatDriverVent);
        assertEquals(2, fakeGateway.lastSeatPassengerHeat);
        assertEquals(1, fakeGateway.lastSeatPassengerVent);
        assertEquals(1, fakeGateway.lastSteeringWheelHeatWireState);
        assertEquals(1, repository.getCachedStatus().driverSeatVentLevel);
        assertEquals(1, repository.getCachedStatus().passengerSeatVentLevel);

        JSONObject driverCycled = executeCommand("{\"id\":\"sv2\",\"action\":\"SEAT_VENT\"}");
        assertTrue(driverCycled.getBoolean("ok"));
        assertEquals(2, fakeGateway.lastSeatDriverVent);
        assertEquals(2, repository.getCachedStatus().driverSeatVentLevel);

        JSONObject passengerOff = executeCommand(
                "{\"id\":\"sv3\",\"action\":\"PASSENGER_SEAT_VENT\",\"level\":0}");
        assertTrue(passengerOff.getBoolean("ok"));
        assertEquals("2", fakeGateway.lastSeatChairType);
        assertEquals(2, fakeGateway.lastSeatDriverVent);
        assertEquals(2, fakeGateway.lastSeatPassengerHeat);
        assertEquals(0, fakeGateway.lastSeatPassengerVent);
        assertEquals(1, fakeGateway.lastSteeringWheelHeatWireState);
        assertEquals(0, repository.getCachedStatus().passengerSeatVentLevel);
    }

    @Test
    public void backgroundStatusEnrichesItsOwnCarWithoutHijackingTheActiveCar() throws Exception {
        configStore.setVehicles(Arrays.asList(
                new VehicleSummary("LC0TESTVIN1234567", "Atto 1", "B1", "EV"),
                new VehicleSummary("LC0SECONDVIN99999", "Seal U", "B2", "EV")
        ));
        VehicleStatus activeStatus = new VehicleStatus.Builder(78, 268, true, false, 24, 22, 1700000000L)
                .vin("LC0TESTVIN1234567")
                .build();
        repository.setCachedStatus(activeStatus);

        fakeGateway.currentStatus = new VehicleStatus.Builder(64, 352, true, false, 24, 22, 1700000001L)
                .vin("LC0SECONDVIN99999")
                .build();

        JSONObject resp = executeCommand(
                "{\"id\":\"bg1\",\"action\":\"status\",\"vin\":\"LC0SECONDVIN99999\"}");

        assertTrue(resp.getBoolean("ok"));
        assertEquals("the active car's cache must not be hijacked",
                "LC0TESTVIN1234567", repository.getCachedStatus().vin);
        assertEquals(78, repository.getCachedStatus().soc);
        assertNotNull(repository.getStatusForVin("LC0SECONDVIN99999"));
        assertEquals(64, repository.getStatusForVin("LC0SECONDVIN99999").soc);

        long deadline = System.currentTimeMillis() + 2000L;
        while (fakeGateway.enrichCalls.get() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L);
        }
        assertEquals("a background car must still trigger enrichment",
                1, fakeGateway.enrichCalls.get());
    }

    @Test
    public void delayedBackgroundEnrichmentCannotRevertAFreshAcOn() throws Exception {
        VehicleStatus seeded = new VehicleStatus.Builder(80, 300, true, false, 25, 17, 1700000000L)
                .vin("LC0TESTVIN1234567")
                .build();
        repository.setCachedStatus(seeded);
        fakeGateway.currentStatus = seeded;

        java.util.concurrent.CountDownLatch gate = new java.util.concurrent.CountDownLatch(1);
        fakeGateway.enrichGate = gate;
        fakeGateway.enrichResult = new VehicleStatus.Builder(80, 300, true, false, 25, 17, 1700000005L)
                .vin("LC0TESTVIN1234567")
                .build();

        JSONObject statusResp = executeCommand("{\"id\":\"gen1\",\"action\":\"status\"}");
        assertTrue(statusResp.getBoolean("ok"));

        long deadline = System.currentTimeMillis() + 2000L;
        while (fakeGateway.enrichCalls.get() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L);
        }
        assertEquals(1, fakeGateway.enrichCalls.get());

        // The user turns AC on while the enrichment is still in flight.
        JSONObject acOn = executeCommand("{\"id\":\"gen2\",\"action\":\"ac_on\",\"tempC\":19}");
        assertTrue(acOn.getBoolean("ok"));
        assertTrue(repository.getCachedStatus().acOn);

        gate.countDown();
        long verifyUntil = System.currentTimeMillis() + 1200L;
        while (System.currentTimeMillis() < verifyUntil) {
            assertTrue("a late enrichment must never revert AC On",
                    repository.getCachedStatus().acOn);
            assertTrue(repository.getStatusForVin("LC0TESTVIN1234567").acOn);
            Thread.sleep(20L);
        }
        assertTrue(repository.getCachedStatus().acOn);
        assertEquals("LC0TESTVIN1234567", repository.getCachedStatus().vin);
    }

    @Test
    public void acOnForAutoAcCarInTwoCarGarageUsesAutoClimateAfterManualCarSynced() throws Exception {
        configStore.setVehicles(Arrays.asList(
                new VehicleSummary("LC0TESTVIN1234567", "Atto 1", "B1", "EV"),
                new VehicleSummary("LC0SECONDVIN99999", "Seal U", "B2", "EV")
        ));
        // Car A (the active car) was synced as a manual-AC car.
        configStore.setDetectedManualAcForVin("LC0TESTVIN1234567", true);
        assertTrue(configStore.isDetectedManualAc());

        JSONObject resp = executeCommand(
                "{\"id\":\"acB1\",\"action\":\"ac_on\",\"vin\":\"LC0SECONDVIN99999\",\"tempC\":22}");

        assertTrue(resp.getBoolean("ok"));
        assertEquals(1, fakeGateway.startClimateCalls.get());
        assertEquals(0, fakeGateway.startElectricClimateCalls.get());
        assertEquals(22.0, fakeGateway.lastTempCelsius, 0.01);
        assertTrue("Car A must keep its manual AC detection",
                configStore.isManualAcModeForVin("LC0TESTVIN1234567"));
        assertFalse(configStore.isManualAcModeForVin("LC0SECONDVIN99999"));
    }

    @Test
    public void acOnHonorsPerStepAcModeOverrideAndModelJsonRoundTrip() throws Exception {
        // Global Manual AC enabled, but command asks for explicit Auto mode & 15m timer
        configStore.setManualAcMode(true);
        configStore.setDefaultAcDurationMinutes(25);
        JSONObject autoOverride = executeCommand(
                "{\"id\":\"ac_auto_1\",\"action\":\"ac_on\",\"acMode\":\"auto\",\"tempC\":21,\"acDurationMin\":15}");
        assertTrue(autoOverride.getBoolean("ok"));
        assertEquals(1, fakeGateway.startClimateCalls.get());
        assertEquals(0, fakeGateway.startElectricClimateCalls.get());
        assertEquals(21.0, fakeGateway.lastTempCelsius, 0.01);
        assertEquals(15, fakeGateway.lastAcDurationMinutes);

        // Global Auto AC enabled, but command asks for explicit Manual preset (falls back to saved 25m timer)
        configStore.setManualAcMode(false);
        JSONObject manualOverride = executeCommand(
                "{\"id\":\"ac_man_1\",\"action\":\"ac_on\",\"acMode\":\"manual\",\"tempGear\":5,\"fanLevel\":6,\"windMode\":2}");
        assertTrue(manualOverride.getBoolean("ok"));
        assertEquals(1, fakeGateway.startElectricClimateCalls.get());
        assertEquals(5, fakeGateway.lastTempGear);
        assertEquals(6, fakeGateway.lastWindLevel);
        assertEquals(2, fakeGateway.lastWindMode);
        assertEquals(25, fakeGateway.lastAcDurationMinutes);

        // Model JSON serialization round-trips including acDurationMinutes
        com.bydwatch.companion.model.CustomActionCombo combo =
                new com.bydwatch.companion.model.CustomActionCombo(
                        "cmb_test",
                        "Cool Ride",
                        com.bydwatch.companion.model.CustomActionCombo.ICON_FROST,
                        com.bydwatch.companion.model.CustomActionCombo.TONE_CYAN,
                        Arrays.asList(
                                new com.bydwatch.companion.model.CustomActionCombo.ComboStep(
                                        com.bydwatch.companion.protocol.WatchProtocol.ACTION_UNLOCK),
                                new com.bydwatch.companion.model.CustomActionCombo.ComboStep(
                                        com.bydwatch.companion.protocol.WatchProtocol.ACTION_AC_ON,
                                        true, true, 19, 6, 5, 2, -1, 30)
                        )
                );
        configStore.setActionCombos(java.util.Collections.singletonList(combo));
        java.util.List<com.bydwatch.companion.model.CustomActionCombo> restoredCombos =
                configStore.getActionCombos();
        assertEquals(1, restoredCombos.size());
        assertEquals("Cool Ride", restoredCombos.get(0).name);
        assertEquals("frost", restoredCombos.get(0).iconKey);
        assertEquals("cyan", restoredCombos.get(0).tone);
        assertEquals(2, restoredCombos.get(0).steps.size());
        assertTrue(restoredCombos.get(0).steps.get(1).manualAc);
        assertEquals(6, restoredCombos.get(0).steps.get(1).tempGear);
        assertEquals(30, restoredCombos.get(0).steps.get(1).acDurationMinutes);

        configStore.setWidgetSlots(Arrays.asList(
                com.bydwatch.companion.model.WidgetSlotConfig.combo("cmb_test", "Chill"),
                com.bydwatch.companion.model.WidgetSlotConfig.single(
                        com.bydwatch.companion.model.WidgetSlotConfig.SINGLE_LIGHTS),
                com.bydwatch.companion.model.WidgetSlotConfig.single(
                        com.bydwatch.companion.model.WidgetSlotConfig.SINGLE_VENT_WINDOWS),
                com.bydwatch.companion.model.WidgetSlotConfig.single(
                        com.bydwatch.companion.model.WidgetSlotConfig.SINGLE_LOCATION)
        ));
        java.util.List<com.bydwatch.companion.model.WidgetSlotConfig> restoredSlots =
                configStore.getWidgetSlots();
        assertEquals(4, restoredSlots.size());
        assertTrue(restoredSlots.get(0).isCombo());
        assertEquals("cmb_test", restoredSlots.get(0).targetId);
        assertEquals("Chill", restoredSlots.get(0).customLabel);
        assertEquals("lights", restoredSlots.get(1).targetId);
        assertEquals("vent_windows", restoredSlots.get(2).targetId);
        assertEquals("location", restoredSlots.get(3).targetId);
    }

    @Test
    public void queuedCommandWithoutVinKeepsCapturedVinAfterActiveCarSwitch() throws Exception {
        String vinA = "LC0TESTVIN1234567";
        String vinB = "LC0SECONDVIN99999";
        configStore.setVehicles(Arrays.asList(
                new VehicleSummary(vinA, "Atto 1", "B1", "EV"),
                new VehicleSummary(vinB, "Seal U", "B2", "EV")));
        configStore.setVin(vinA);

        ExecutorService queuedExecutor = Executors.newSingleThreadExecutor();
        CountDownLatch release = new CountDownLatch(1);
        queuedExecutor.execute(() -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        BydRepository queuedRepo = new BydRepository(fakeGateway, configStore, queuedExecutor);
        try {
            queuedRepo.setCachedStatus(new VehicleStatus.Builder(
                    80, 300, false, false, 25, 17, 1700000000L).vin(vinA).build());
            CompletableFuture<String> future = new CompletableFuture<>();
            queuedRepo.handleWatchJson(
                    "{\"id\":\"queued-vin-a\",\"action\":\"lock\"}", future::complete);

            configStore.setVin(vinB);
            queuedRepo.setCachedStatus(new VehicleStatus.Builder(
                    64, 250, false, false, 24, 17, 1700000001L).vin(vinB).build());
            List<VehicleStatus> activeListenerEvents = new ArrayList<>();
            queuedRepo.addStatusListener(activeListenerEvents::add);

            release.countDown();
            JSONObject resp = new JSONObject(future.get(5, TimeUnit.SECONDS));

            assertTrue(resp.getBoolean("ok"));
            assertEquals("deferred tap must target the VIN captured when queued",
                    vinA, fakeGateway.lastLockVin);
            assertEquals(1, fakeGateway.lockCalls.get());
            assertEquals(vinA, resp.getJSONObject("state").getString("vin"));
            assertEquals(vinB, configStore.getVin());
            VehicleStatus activeAfter = queuedRepo.getCachedStatus();
            assertEquals(vinB, activeAfter.vin);
            assertEquals(64, activeAfter.soc);
            assertFalse("old request must not mutate newly selected active cache",
                    activeAfter.locked);
            assertTrue("old request must not notify active listeners",
                    activeListenerEvents.isEmpty());
            assertNotNull(queuedRepo.getStatusForVin(vinA));
            assertTrue(queuedRepo.getStatusForVin(vinA).locked);
        } finally {
            release.countDown();
            queuedExecutor.shutdownNow();
        }
    }

    @Test
    public void queuedCommandExplicitVinOverridesCapturedDefault() throws Exception {
        String vinA = "LC0TESTVIN1234567";
        String vinB = "LC0SECONDVIN99999";
        configStore.setVehicles(Arrays.asList(
                new VehicleSummary(vinA, "Atto 1", "B1", "EV"),
                new VehicleSummary(vinB, "Seal U", "B2", "EV")));
        configStore.setVin(vinB);

        ExecutorService queuedExecutor = Executors.newSingleThreadExecutor();
        CountDownLatch release = new CountDownLatch(1);
        queuedExecutor.execute(() -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        BydRepository queuedRepo = new BydRepository(fakeGateway, configStore, queuedExecutor);
        try {
            queuedRepo.setCachedStatus(new VehicleStatus.Builder(
                    64, 250, false, false, 24, 17, 1700000001L).vin(vinB).build());
            CompletableFuture<String> future = new CompletableFuture<>();
            queuedRepo.handleWatchJson(
                    "{\"id\":\"queued-explicit-a\",\"action\":\"lock\",\"vin\":\"" + vinA + "\"}",
                    future::complete);
            List<VehicleStatus> activeListenerEvents = new ArrayList<>();
            queuedRepo.addStatusListener(activeListenerEvents::add);

            release.countDown();
            JSONObject resp = new JSONObject(future.get(5, TimeUnit.SECONDS));

            assertTrue(resp.getBoolean("ok"));
            assertEquals("explicit command VIN must remain authoritative",
                    vinA, fakeGateway.lastLockVin);
            assertEquals(1, fakeGateway.lockCalls.get());
            assertEquals(vinA, resp.getJSONObject("state").getString("vin"));
            assertEquals(vinB, queuedRepo.getCachedStatus().vin);
            assertEquals(64, queuedRepo.getCachedStatus().soc);
            assertFalse(queuedRepo.getCachedStatus().locked);
            assertTrue(activeListenerEvents.isEmpty());
            assertNotNull(queuedRepo.getStatusForVin(vinA));
        } finally {
            release.countDown();
            queuedExecutor.shutdownNow();
        }
    }
}
