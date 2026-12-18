package com.bydwatch.companion.ble;

import android.Manifest;
import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.SharedPreferences;

import com.bydwatch.companion.data.BleLockTransport;
import com.bydwatch.companion.data.BydRepositoryTest;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class WatchBleLockTransportStateTest {

    private Application app;
    private BydRepositoryTest.InMemoryConfigStore configStore;
    private BleCredentialStore credentialStore;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).grantPermissions(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT);
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter != null) {
            Shadows.shadowOf(adapter).setEnabled(true);
        }
        configStore = new BydRepositoryTest.InMemoryConfigStore();
        configStore.setRegion("id");
        SharedPreferences prefs = app.getSharedPreferences(
                "watch_ble_transport_state_test", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        credentialStore = new BleCredentialStore(prefs);
    }

    private WatchBleLockTransport newTransport() throws Exception {
        WatchBleLockTransport transport = new WatchBleLockTransport(app, configStore);
        Field field = WatchBleLockTransport.class.getDeclaredField("credentialStore");
        field.setAccessible(true);
        field.set(transport, credentialStore);
        return transport;
    }

    private void seedPairedCredentials() {
        credentialStore.setBleDk("00112233445566778899AABBCCDDEEFF");
        credentialStore.setBleMacAddress("AA:BB:CC:DD:EE:FF");
        credentialStore.setBlePassword("pwd");
    }

    @Test
    public void unpairedTransportReportsNotPaired() throws Exception {
        WatchBleLockTransport transport = newTransport();

        assertFalse(transport.isPaired());
        assertEquals(BleLockTransport.SessionState.NOT_PAIRED,
                transport.getSessionState());

        transport.requestAuthentication();
        assertEquals(BleLockTransport.SessionState.NOT_PAIRED,
                transport.getSessionState());
    }

    @Test
    public void observerReceivesAuthStartAndDisconnect() throws Exception {
        seedPairedCredentials();
        WatchBleLockTransport transport = newTransport();
        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                transport.getSessionState());

        List<BleLockTransport.SessionState> seen = new ArrayList<>();
        BleLockTransport.SessionStateListener listener = seen::add;
        transport.addSessionStateListener(listener);

        transport.requestAuthentication();
        assertTrue("auth start must be reported immediately",
                seen.contains(BleLockTransport.SessionState.AUTHENTICATING));
        ShadowLooper.idleMainLooper();

        transport.disconnect();
        assertTrue(seen.size() >= 2);
        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                seen.get(seen.size() - 1));
        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                transport.getSessionState());

        int beforeRemove = seen.size();
        transport.removeSessionStateListener(listener);
        credentialStore.clearCredentials();
        transport.disconnect();
        assertEquals("removed listener must not be called", beforeRemove, seen.size());
    }

    @Test
    public void clearingCredentialsChangesStateToNotPaired() throws Exception {
        seedPairedCredentials();
        WatchBleLockTransport transport = newTransport();
        List<BleLockTransport.SessionState> seen = new ArrayList<>();
        transport.addSessionStateListener(seen::add);

        credentialStore.clearCredentials();
        transport.disconnect();

        assertEquals(BleLockTransport.SessionState.NOT_PAIRED,
                transport.getSessionState());
        assertTrue(seen.contains(BleLockTransport.SessionState.NOT_PAIRED));
    }

    @Test
    public void pairedVinComesFromCredentialStore() throws Exception {
        WatchBleLockTransport transport = newTransport();
        assertNull(transport.getPairedVin());

        credentialStore.setWatchVin("LC0TESTVIN1234567");
        assertEquals("LC0TESTVIN1234567", transport.getPairedVin());

        credentialStore.clearCredentials();
        assertNull(transport.getPairedVin());
    }

    @Test
    public void authenticationTimeoutReturnsToNotConnectedAndCancelsManager() throws Exception {
        seedPairedCredentials();
        WatchBleLockTransport transport = newTransport();
        assertTrue("test precondition: paired", transport.isPaired());
        assertTrue("test precondition: bluetooth available", transport.canUseBluetooth());
        List<BleLockTransport.SessionState> seen = new ArrayList<>();
        transport.addSessionStateListener(seen::add);
        AtomicReference<StubFlowManager> created = new AtomicReference<>();
        configureStubFactory(transport, created, new AtomicInteger());

        transport.requestAuthentication();
        ShadowLooper.idleMainLooper();
        assertEquals(BleLockTransport.SessionState.AUTHENTICATING,
                transport.getSessionState());
        StubFlowManager manager = created.get();
        assertNotNull(manager);
        assertTrue(manager.resumeCalled);
        assertFalse(manager.cancelled);

        ShadowLooper.idleMainLooper(WatchBleLockTransport.AUTH_TIMEOUT_MS - 1,
                TimeUnit.MILLISECONDS);
        assertEquals(BleLockTransport.SessionState.AUTHENTICATING,
                transport.getSessionState());
        assertFalse(manager.cancelled);

        ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS);
        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                transport.getSessionState());
        assertTrue("flow manager must be cancelled on timeout", manager.cancelled);
        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                seen.get(seen.size() - 1));
        assertFalse(transport.isAuthenticated());
    }

    @Test
    public void authenticationDoesNotAutoRetryAfterTimeout() throws Exception {
        seedPairedCredentials();
        WatchBleLockTransport transport = newTransport();
        AtomicReference<StubFlowManager> created = new AtomicReference<>();
        AtomicInteger createdCount = new AtomicInteger();
        configureStubFactory(transport, created, createdCount);

        transport.requestAuthentication();
        ShadowLooper.idleMainLooper();
        ShadowLooper.idleMainLooper(WatchBleLockTransport.AUTH_TIMEOUT_MS,
                TimeUnit.MILLISECONDS);
        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                transport.getSessionState());

        ShadowLooper.idleMainLooper(30, TimeUnit.SECONDS);
        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                transport.getSessionState());
        assertEquals("timeout must not trigger an automatic retry", 1,
                createdCount.get());
        assertTrue(created.get().cancelled);
    }

    @Test
    public void requestAuthenticationAfterTimeoutStartsFreshAttempt() throws Exception {
        seedPairedCredentials();
        WatchBleLockTransport transport = newTransport();
        AtomicInteger createdCount = new AtomicInteger();
        List<StubFlowManager> managers = new ArrayList<>();
        transport.setFlowManagerFactoryForTesting((ctx, cfg, listener) -> {
            StubFlowManager manager = new StubFlowManager(ctx, cfg, listener);
            managers.add(manager);
            createdCount.incrementAndGet();
            return manager;
        });

        transport.requestAuthentication();
        ShadowLooper.idleMainLooper();
        int firstAttemptId = transport.getAuthenticationAttemptId();
        assertTrue(firstAttemptId != 0);
        ShadowLooper.idleMainLooper(WatchBleLockTransport.AUTH_TIMEOUT_MS,
                TimeUnit.MILLISECONDS);
        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                transport.getSessionState());
        assertEquals(firstAttemptId, transport.getAuthenticationAttemptId());
        assertTrue(managers.get(0).cancelled);

        transport.requestAuthentication();
        assertEquals(BleLockTransport.SessionState.AUTHENTICATING,
                transport.getSessionState());
        int secondAttemptId = transport.getAuthenticationAttemptId();
        assertTrue("fresh attempt must get a new id", secondAttemptId != firstAttemptId);
        ShadowLooper.idleMainLooper();
        assertEquals(2, createdCount.get());
        assertTrue(managers.get(1).resumeCalled);
        assertFalse(managers.get(1).cancelled);
    }

    @Test
    public void authenticatedCommandConfirmWaitIsCappedAtThreeSeconds() throws Exception {
        assertEquals(3000L, WatchBleLockTransport.COMMAND_TIMEOUT_MS);

        seedPairedCredentials();
        WatchBleLockTransport transport = newTransport();
        List<StubFlowManager> managers = new ArrayList<>();
        transport.setFlowManagerFactoryForTesting((ctx, cfg, listener) -> {
            StubFlowManager manager = new StubFlowManager(ctx, cfg, listener);
            managers.add(manager);
            return manager;
        });
        transport.requestAuthentication();
        ShadowLooper.idleMainLooper();
        StubFlowManager manager = managers.get(0);
        manager.completeAuthentication();
        assertTrue(transport.isAuthenticated());

        long startedAt = System.nanoTime();
        boolean confirmed = transport.execute(true);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

        assertFalse(confirmed);
        assertTrue("execute must wait for the 3 s cap, elapsed=" + elapsedMs,
                elapsedMs >= 2900L);
        assertTrue("execute must not wait far past the 3 s cap, elapsed=" + elapsedMs,
                elapsedMs < 6000L);
        assertTrue(manager.cancelled);
        assertEquals(BleLockTransport.SessionState.NOT_CONNECTED,
                transport.getSessionState());
    }

    private void configureStubFactory(WatchBleLockTransport transport,
                                      AtomicReference<StubFlowManager> created,
                                      AtomicInteger createdCount) {
        transport.setFlowManagerFactoryForTesting((ctx, cfg, listener) -> {
            StubFlowManager manager = new StubFlowManager(ctx, cfg, listener);
            created.set(manager);
            createdCount.incrementAndGet();
            return manager;
        });
    }

    private static final class StubFlowManager extends WatchBleKeyFlowManager {
        private final FlowListener listener;
        boolean resumeCalled;
        boolean cancelled;
        boolean commandSent;

        StubFlowManager(Context context, BydConfig config, FlowListener listener) {
            super();
            this.listener = listener;
        }

        @Override
        public void resumeWithCachedKey() {
            resumeCalled = true;
            // Intentionally stall to exercise the transport's hard deadline.
        }

        @Override
        public void cancel() {
            cancelled = true;
        }

        @Override
        public void sendCommand(int functionId, CommandCallback commandCallback) {
            commandSent = true;
            // Intentionally never confirm to exercise the command timeout.
        }

        void completeAuthentication() {
            listener.onFlowComplete("stub auth complete");
        }
    }
}
