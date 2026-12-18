package com.bydwatch.companion.data;

import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.model.VehicleSummary;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BleLockTransportTest {

    private BydRepositoryTest.InMemoryConfigStore configStore;
    private BydRepositoryTest.FakeBydGateway gateway;
    private FakeBleLockTransport ble;
    private BydRepository repository;

    @Before
    public void setUp() {
        configStore = new BydRepositoryTest.InMemoryConfigStore();
        configStore.setUsername("driver@example.com");
        configStore.setPassword("SecretPass123");
        configStore.setPin("123456");
        configStore.setVin("LC0TESTVIN1234567");
        configStore.setRegion("id");
        configStore.setDefaultTempC(17);

        gateway = new BydRepositoryTest.FakeBydGateway();
        ble = new FakeBleLockTransport();
        ble.pairedVin = configStore.getVin();
        repository = new BydRepository(gateway, configStore, ble);
        repository.setCachedStatus(new VehicleStatus(
                80, 300, false, false, null, 22, System.currentTimeMillis() / 1000L));
    }

    @After
    public void tearDown() {
        repository.shutdown();
    }

    private JSONObject command(String id, String action) throws Exception {
        return new JSONObject(repository.processWatchJson(
                "{\"id\":\"" + id + "\",\"action\":\"" + action + "\"}"));
    }

    @Test
    public void authenticatedCommandsUseBleWithoutGateway() throws Exception {
        ble.paired = true;
        ble.bluetoothAvailable = true;
        ble.authenticated = true;
        ble.result = true;

        JSONObject lock = command("ble-ok-1", "lock");

        assertTrue(lock.getBoolean("ok"));
        assertEquals("Locked via Bluetooth", lock.getString("msg"));
        assertTrue(lock.getJSONObject("state").getBoolean("locked"));
        assertEquals(1, ble.executeCalls);
        assertTrue(ble.lastTargetLocked);
        assertEquals(0, ble.authRequests);
        assertEquals(0, gateway.lockCalls.get());
        assertEquals(0, gateway.unlockCalls.get());
        assertEquals(0, gateway.verifyPinCalls.get());

        JSONObject unlock = command("ble-ok-2", "unlock");

        assertTrue(unlock.getBoolean("ok"));
        assertEquals("Unlocked via Bluetooth", unlock.getString("msg"));
        assertFalse(unlock.getJSONObject("state").getBoolean("locked"));
        assertEquals(2, ble.executeCalls);
        assertFalse(ble.lastTargetLocked);
        assertEquals(0, ble.authRequests);
        assertEquals(0, gateway.lockCalls.get());
        assertEquals(0, gateway.unlockCalls.get());
    }

    @Test
    public void unauthenticatedCommandUsesCloudThenRequestsBleAuth() throws Exception {
        ble.paired = true;
        ble.bluetoothAvailable = true;
        ble.authenticated = false;
        ble.result = true;
        ble.onAuthRequest = () -> ble.lockCallsAtAuthRequest = gateway.lockCalls.get();

        JSONObject lock = command("ble-unauth-1", "lock");

        assertTrue(lock.getBoolean("ok"));
        assertEquals("Locked", lock.getString("msg"));
        assertTrue(lock.getJSONObject("state").getBoolean("locked"));
        assertEquals(0, ble.executeCalls);
        assertEquals(1, gateway.lockCalls.get());
        assertEquals(1, gateway.verifyPinCalls.get());
        assertEquals(1, ble.authRequests);
        assertEquals(1, ble.lockCallsAtAuthRequest);
    }

    @Test
    public void authenticatedBleFailureFallsBackToCloudAndClearsAuth() throws Exception {
        ble.paired = true;
        ble.bluetoothAvailable = true;
        ble.authenticated = true;
        ble.result = false;

        JSONObject lock = command("ble-fail-1", "lock");

        assertTrue(lock.getBoolean("ok"));
        assertEquals("Locked", lock.getString("msg"));
        assertTrue(lock.getJSONObject("state").getBoolean("locked"));
        assertEquals(1, ble.executeCalls);
        assertTrue(ble.lastTargetLocked);
        assertFalse(ble.authenticated);
        assertEquals(1, gateway.lockCalls.get());
        assertEquals(0, gateway.unlockCalls.get());
        assertEquals(1, ble.authRequests);

        JSONObject unlock = command("ble-fail-2", "unlock");

        assertTrue(unlock.getBoolean("ok"));
        assertEquals("Unlocked", unlock.getString("msg"));
        assertFalse(unlock.getJSONObject("state").getBoolean("locked"));
        assertEquals(1, ble.executeCalls);
        assertEquals(1, gateway.lockCalls.get());
        assertEquals(1, gateway.unlockCalls.get());
        assertEquals(2, ble.authRequests);
    }

    @Test
    public void notPairedUsesCloudDirectlyWithoutAuthRequest() throws Exception {
        ble.paired = false;
        ble.bluetoothAvailable = true;
        ble.authenticated = true;
        ble.result = true;

        JSONObject response = command("ble-unpaired-1", "lock");

        assertTrue(response.getBoolean("ok"));
        assertEquals("Locked", response.getString("msg"));
        assertEquals(0, ble.executeCalls);
        assertEquals(0, ble.authRequests);
        assertEquals(1, gateway.lockCalls.get());
        assertEquals(1, gateway.verifyPinCalls.get());
    }

    @Test
    public void missingPermissionsUsesCloudDirectlyWithoutAuthRequest() throws Exception {
        ble.paired = true;
        ble.bluetoothAvailable = false;
        ble.authenticated = true;
        ble.result = true;

        JSONObject response = command("ble-noperm-1", "unlock");

        assertTrue(response.getBoolean("ok"));
        assertEquals("Unlocked", response.getString("msg"));
        assertEquals(0, ble.executeCalls);
        assertEquals(0, ble.authRequests);
        assertEquals(1, gateway.unlockCalls.get());
        assertEquals(0, gateway.lockCalls.get());
    }

    @Test
    public void bleExceptionFallsBackSilently() throws Exception {
        ble.paired = true;
        ble.bluetoothAvailable = true;
        ble.authenticated = true;
        ble.throwOnExecute = true;

        JSONObject response = command("ble-throw-1", "lock");

        assertTrue(response.getBoolean("ok"));
        assertEquals("Locked", response.getString("msg"));
        assertEquals(1, ble.executeCalls);
        assertEquals(1, gateway.lockCalls.get());
    }

    @Test
    public void failedCloudFallbackDoesNotMarkLocked() throws Exception {
        gateway.lockResult = false;
        ble.paired = true;
        ble.bluetoothAvailable = true;
        ble.authenticated = true;
        ble.result = false;

        JSONObject response = command("ble-bothfail-1", "lock");

        assertFalse(response.getBoolean("ok"));
        assertFalse(repository.getCachedStatus().locked);
        assertEquals(1, gateway.lockCalls.get());
    }

    @Test
    public void bluetoothUnlockArmsDriveBurstAndLockClearsIt() throws Exception {
        configStore.setDriveTrackingEnabled(true);
        configStore.setDriveBurstUntilMs(0L);
        ble.paired = true;
        ble.bluetoothAvailable = true;
        ble.authenticated = true;
        ble.result = true;

        JSONObject unlock = command("ble-burst-1", "unlock");
        assertTrue(unlock.getBoolean("ok"));
        assertTrue(configStore.getDriveBurstUntilMs() > 0L);

        JSONObject lock = command("ble-burst-2", "lock");
        assertTrue(lock.getBoolean("ok"));
        assertEquals(0L, configStore.getDriveBurstUntilMs());
    }

    @Test
    public void unrelatedCommandRequestsBleAuthentication() throws Exception {
        ble.paired = true;
        ble.bluetoothAvailable = true;
        ble.authenticated = false;

        JSONObject status = command("ble-status-1", "status");

        assertTrue(status.getBoolean("ok"));
        assertEquals(1, ble.authRequests);
        assertEquals(0, ble.executeCalls);
    }

    @Test
    public void repositoryExposesSessionStateAndForwardsObserver() {
        ble.paired = true;
        ble.bluetoothAvailable = true;
        ble.authenticated = false;

        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                repository.getBleSessionState());

        List<BleLockTransport.SessionState> seen = new ArrayList<>();
        BleLockTransport.SessionStateListener listener = seen::add;
        repository.addBleSessionStateListener(listener);

        ble.emitSessionState(BleLockTransport.SessionState.AUTHENTICATING);
        ble.emitSessionState(BleLockTransport.SessionState.CONNECTED);
        assertEquals(BleLockTransport.SessionState.CONNECTED,
                repository.getBleSessionState());
        assertEquals(Arrays.asList(
                BleLockTransport.SessionState.AUTHENTICATING,
                BleLockTransport.SessionState.CONNECTED), seen);

        repository.removeBleSessionStateListener(listener);
        ble.emitSessionState(BleLockTransport.SessionState.NOT_CONNECTED);
        assertEquals("removed listener must not receive further updates", 2, seen.size());
        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                repository.getBleSessionState());
    }

    @Test
    public void repositoryWithNoTransportReportsNotPaired() {
        BydRepository noBle = new BydRepository(gateway, configStore);
        try {
            assertEquals(BleLockTransport.SessionState.NOT_PAIRED,
                    noBle.getBleSessionState());
        } finally {
            noBle.shutdown();
        }
    }

    @Test
    public void defaultSessionStateMapsPairedAndAuthenticated() {
        ble.sessionStateOverride = null;

        ble.paired = false;
        ble.authenticated = true;
        assertEquals(BleLockTransport.SessionState.NOT_PAIRED,
                repository.getBleSessionState());

        ble.paired = true;
        ble.authenticated = false;
        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                repository.getBleSessionState());

        ble.authenticated = true;
        assertEquals(BleLockTransport.SessionState.CONNECTED,
                repository.getBleSessionState());
    }

    @Test
    public void wrongCarLockUsesCloudForRequestedVinWithoutExecutingBle() throws Exception {
        configStore.setVehicles(Arrays.asList(
                new VehicleSummary("LC0TESTVIN1234567", "Atto 1", "B1", "EV"),
                new VehicleSummary("LC0SECONDVIN99999", "Seal U", "B2", "EV")));
        ble.paired = true;
        ble.bluetoothAvailable = true;
        ble.authenticated = true;
        ble.result = true;
        ble.pairedVin = "LC0TESTVIN1234567";

        JSONObject response = new JSONObject(repository.processWatchJson(
                "{\"id\":\"ble-wrong-lock\",\"action\":\"lock\",\"vin\":\"LC0SECONDVIN99999\"}"));

        assertTrue(response.getBoolean("ok"));
        assertEquals("Locked", response.getString("msg"));
        assertEquals(0, ble.executeCalls);
        assertEquals(1, gateway.lockCalls.get());
        assertEquals("LC0SECONDVIN99999", gateway.lastLockVin);
        assertEquals(0, gateway.unlockCalls.get());
        assertEquals(0, ble.authRequests);
    }

    @Test
    public void wrongCarUnlockUsesCloudForRequestedVinWithoutExecutingBle() throws Exception {
        configStore.setVehicles(Arrays.asList(
                new VehicleSummary("LC0TESTVIN1234567", "Atto 1", "B1", "EV"),
                new VehicleSummary("LC0SECONDVIN99999", "Seal U", "B2", "EV")));
        ble.paired = true;
        ble.bluetoothAvailable = true;
        ble.authenticated = true;
        ble.result = true;
        ble.pairedVin = "LC0TESTVIN1234567";

        JSONObject response = new JSONObject(repository.processWatchJson(
                "{\"id\":\"ble-wrong-unlock\",\"action\":\"unlock\",\"vin\":\"LC0SECONDVIN99999\"}"));

        assertTrue(response.getBoolean("ok"));
        assertEquals("Unlocked", response.getString("msg"));
        assertEquals(0, ble.executeCalls);
        assertEquals(1, gateway.unlockCalls.get());
        assertEquals("LC0SECONDVIN99999", gateway.lastUnlockVin);
        assertEquals(0, gateway.lockCalls.get());
        assertEquals(0, ble.authRequests);
    }

    @Test
    public void missingPairedVinFallsBackToCloud() throws Exception {
        ble.paired = true;
        ble.bluetoothAvailable = true;
        ble.authenticated = true;
        ble.result = true;
        ble.pairedVin = null;

        JSONObject response = command("ble-no-paired-vin", "lock");

        assertTrue(response.getBoolean("ok"));
        assertEquals("Locked", response.getString("msg"));
        assertEquals(0, ble.executeCalls);
        assertEquals(1, gateway.lockCalls.get());
    }

    private static final class FakeBleLockTransport implements BleLockTransport {
        boolean paired;
        String pairedVin;
        boolean bluetoothAvailable;
        boolean authenticated;
        boolean result;
        boolean throwOnExecute;
        int executeCalls;
        int authRequests;
        int lockCallsAtAuthRequest = -1;
        boolean lastTargetLocked;
        Runnable onAuthRequest;
        BleLockTransport.SessionState sessionStateOverride;
        final List<BleLockTransport.SessionStateListener> stateListeners = new ArrayList<>();

        @Override
        public boolean isPaired() {
            return paired;
        }

        @Override
        public String getPairedVin() {
            return pairedVin;
        }

        @Override
        public boolean canUseBluetooth() {
            return bluetoothAvailable;
        }

        @Override
        public boolean isAuthenticated() {
            return authenticated;
        }

        @Override
        public BleLockTransport.SessionState getSessionState() {
            if (sessionStateOverride != null) return sessionStateOverride;
            if (!paired) return BleLockTransport.SessionState.NOT_PAIRED;
            return authenticated
                    ? BleLockTransport.SessionState.CONNECTED
                    : BleLockTransport.SessionState.NOT_CONNECTED;
        }

        @Override
        public void addSessionStateListener(BleLockTransport.SessionStateListener listener) {
            if (listener != null && !stateListeners.contains(listener)) {
                stateListeners.add(listener);
            }
        }

        @Override
        public void removeSessionStateListener(BleLockTransport.SessionStateListener listener) {
            stateListeners.remove(listener);
        }

        void emitSessionState(BleLockTransport.SessionState state) {
            sessionStateOverride = state;
            for (BleLockTransport.SessionStateListener listener : new ArrayList<>(stateListeners)) {
                listener.onSessionStateChanged(state);
            }
        }

        @Override
        public void requestAuthentication() {
            authRequests++;
            if (onAuthRequest != null) onAuthRequest.run();
        }

        @Override
        public boolean execute(boolean targetLocked) {
            executeCalls++;
            lastTargetLocked = targetLocked;
            if (throwOnExecute) {
                authenticated = false;
                throw new IllegalStateException("BLE boom");
            }
            if (!result) authenticated = false;
            return result;
        }

        @Override
        public void disconnect() {
            authenticated = false;
        }
    }
}
