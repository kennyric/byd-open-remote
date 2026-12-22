package com.bydwatch.companion.lab;

import android.content.Context;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.data.BydRepositoryTest;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class OverdriveSessionTest {

    private static final String VIN = "TESTVIN000000000A";

    private Context context;
    private BydRepositoryTest.InMemoryConfigStore configStore;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        configStore = new BydRepositoryTest.InMemoryConfigStore();
        BydWatchApp.setTestDependencies(configStore, null, null);
        CarWebPrefs.reset(context);
    }

    @After
    public void tearDown() {
        CarWebPrefs.reset(context);
        BydWatchApp.resetForTesting();
    }

    @Test
    public void changingTheAddressInvalidatesTheSession() {
        OverdriveSession.saveEndpoint(context, VIN, "http://10.0.0.10:8080", "/");
        OverdriveSession.saveCredentials(context, VIN, "dev-alpha", "x7k9m2p5",
                "jwt-1", 3600L, System.currentTimeMillis());

        OverdriveSession.saveEndpoint(context, VIN, "http://10.0.0.99:8080", "/");

        assertNull(OverdriveSession.accessCode(context, VIN));
        assertFalse(OverdriveSession.hasJwt(context, VIN, System.currentTimeMillis()));
    }

    @Test
    public void repastingHttpsAddressWithExplicit443KeepsTheSession() {
        OverdriveSession.saveEndpoint(context, VIN, "https://car.local", "/");
        OverdriveSession.saveCredentials(context, VIN, "dev-alpha", "x7k9m2p5",
                "jwt-1", 3600L, System.currentTimeMillis());

        OverdriveSession.saveEndpoint(context, VIN, "https://car.local:443", "/");

        assertEquals("https://car.local:443/", OverdriveSession.baseUrl(context, VIN));
        assertEquals("x7k9m2p5", OverdriveSession.accessCode(context, VIN));
        assertTrue(OverdriveSession.hasJwt(context, VIN, System.currentTimeMillis()));
    }

    @Test
    public void correctingStoredHttps8080ToImplicit443InvalidatesTheSession() {
        OverdriveSession.saveEndpoint(context, VIN, "https://car.local:8080", "/");
        assertEquals("https://car.local:8080/", OverdriveSession.baseUrl(context, VIN));
        assertEquals("https://car.local:8080/", OverdriveSession.entryUrl(context, VIN));
        OverdriveSession.saveCredentials(context, VIN, "dev-alpha", "x7k9m2p5",
                "jwt-1", 3600L, System.currentTimeMillis());

        OverdriveSession.saveEndpoint(context, VIN, "https://car.local", "/");

        assertEquals("https://car.local:443/", OverdriveSession.baseUrl(context, VIN));
        assertNull(OverdriveSession.accessCode(context, VIN));
        assertFalse(OverdriveSession.hasJwt(context, VIN, System.currentTimeMillis()));
    }

    @Test
    public void changingHttpsPortInvalidatesTheSession() {
        OverdriveSession.saveEndpoint(context, VIN, "https://car.local", "/");
        OverdriveSession.saveCredentials(context, VIN, "dev-alpha", "x7k9m2p5",
                "jwt-1", 3600L, System.currentTimeMillis());

        OverdriveSession.saveEndpoint(context, VIN, "https://car.local:8443", "/");

        assertEquals("https://car.local:8443/", OverdriveSession.baseUrl(context, VIN));
        assertNull(OverdriveSession.accessCode(context, VIN));
        assertFalse(OverdriveSession.hasJwt(context, VIN, System.currentTimeMillis()));
    }

    @Test
    public void accessCodeIsStoredEncryptedNotInPlainPrefs() {
        OverdriveSession.saveEndpoint(context, VIN, "http://10.0.0.10:8080", "/");
        OverdriveSession.saveCredentials(context, VIN, "dev-alpha", "x7k9m2p5",
                "jwt-1", 3600L, System.currentTimeMillis());

        assertTrue(configStore.getOverdriveVehiclesJson().contains("x7k9m2p5"));
        assertNull(context.getSharedPreferences("car_web", Context.MODE_PRIVATE)
                .getString("overdrive_access_code", null));
    }

    @Test
    public void startsEmpty() {
        assertFalse(OverdriveSession.hasAccessCode(context, VIN));
        assertNull(OverdriveSession.jwt(context, VIN));
        assertFalse(OverdriveSession.hasJwt(context, VIN, 0L));
    }

    @Test
    public void storesAccessCodeTrimmed() {
        OverdriveSession.saveEndpoint(context, VIN, "http://10.0.0.10:8080", "/");
        OverdriveSession.saveCredentials(context, VIN, "dev-alpha", "  X7K9M2P5 ",
                "", 3600L, 1L);
        assertEquals("X7K9M2P5", OverdriveSession.accessCode(context, VIN));
        assertTrue(OverdriveSession.hasAccessCode(context, VIN));
    }

    @Test
    public void rejectsShortAccessCode() {
        assertFalse(OverdriveSession.isPlausibleAccessCode("short"));
        assertTrue(OverdriveSession.isPlausibleAccessCode("x7k9m2p5"));
    }

    @Test
    public void storesJwtWithExpiry() {
        long now = 1_700_000_000_000L;
        OverdriveSession.saveEndpoint(context, VIN, "http://10.0.0.10:8080", "/");
        OverdriveSession.setJwt(context, VIN, "header.payload.sig", 3600L, now);
        assertEquals("header.payload.sig", OverdriveSession.jwt(context, VIN));
        assertTrue(OverdriveSession.hasJwt(context, VIN, now + 1000L));
        assertFalse(OverdriveSession.hasJwt(context, VIN, now + 3601L * 1000L));
    }

    @Test
    public void disconnectForgetsCredentialsAndDevice() {
        OverdriveSession.saveEndpoint(context, VIN, "http://10.0.0.10:8080", "/");
        OverdriveSession.saveCredentials(context, VIN, "dev-alpha", "x7k9m2p5",
                "a.b.c", 3600L, 1L);
        OverdriveSession.disconnect(context, VIN);
        assertFalse(OverdriveSession.hasAccessCode(context, VIN));
        assertNull(OverdriveSession.deviceId(context, VIN));
        assertNull(OverdriveSession.jwt(context, VIN));
    }

    @Test
    public void clearJwtKeepsAccessCode() {
        OverdriveSession.saveEndpoint(context, VIN, "http://10.0.0.10:8080", "/");
        OverdriveSession.saveCredentials(context, VIN, "dev-alpha", "x7k9m2p5",
                "a.b.c", 3600L, 1L);
        OverdriveSession.clearJwt(context, VIN);
        assertNull(OverdriveSession.jwt(context, VIN));
        assertTrue(OverdriveSession.hasAccessCode(context, VIN));
    }

    @Test
    public void carWebResetClearsPerVinSessions() {
        OverdriveSession.saveEndpoint(context, VIN, "http://10.0.0.10:8080", "/");
        OverdriveSession.saveCredentials(context, VIN, "dev-alpha", "x7k9m2p5",
                "a.b.c", 3600L, 1L);
        CarWebPrefs.reset(context);
        assertFalse(OverdriveSession.hasAccessCode(context, VIN));
    }
}
