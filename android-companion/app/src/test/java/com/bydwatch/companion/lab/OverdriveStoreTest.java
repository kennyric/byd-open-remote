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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class OverdriveStoreTest {

    private static final String VIN_A = "TESTVIN000000000A";
    private static final String VIN_B = "TESTVIN000000000B";
    private static final String URL_A = "http://10.0.0.10:8080/";
    private static final String URL_B = "http://10.0.0.20:8080/";

    private Context context;
    private BydRepositoryTest.InMemoryConfigStore store;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        store = new BydRepositoryTest.InMemoryConfigStore();
        store.setUsername("owner@example.com");
        BydWatchApp.setTestDependencies(store, null, null);
        CarWebPrefs.reset(context);
        OverdriveSession.resetRevisionsForTesting();
    }

    @After
    public void tearDown() {
        CarWebPrefs.reset(context);
        OverdriveSession.resetRevisionsForTesting();
        BydWatchApp.resetForTesting();
    }

    @Test
    public void perVinRecordsAreStrictlyIsolated() {
        assertTrue(OverdriveSession.saveEndpoint(context, VIN_A, URL_A, "/events.html").ok());
        assertTrue(OverdriveSession.saveEndpoint(context, VIN_B, URL_B, "/charging.html").ok());

        long now = 1_700_000_000_000L;
        assertTrue(OverdriveSession.saveCredentials(context, VIN_A, "dev-alpha", "code-alpha-1",
                "jwt-alpha", 3600L, now).ok());
        assertTrue(OverdriveSession.saveCredentials(context, VIN_B, "dev-bravo", "code-bravo-1",
                "jwt-bravo", 3600L, now).ok());

        assertEquals(URL_A, OverdriveSession.baseUrl(context, VIN_A));
        assertEquals("/events.html", OverdriveSession.defaultPage(context, VIN_A));
        assertEquals("dev-alpha", OverdriveSession.deviceId(context, VIN_A));
        assertEquals("code-alpha-1", OverdriveSession.accessCode(context, VIN_A));
        assertEquals("jwt-alpha", OverdriveSession.jwt(context, VIN_A));

        assertEquals(URL_B, OverdriveSession.baseUrl(context, VIN_B));
        assertEquals("/charging.html", OverdriveSession.defaultPage(context, VIN_B));
        assertEquals("dev-bravo", OverdriveSession.deviceId(context, VIN_B));
        assertEquals("code-bravo-1", OverdriveSession.accessCode(context, VIN_B));
        assertEquals("jwt-bravo", OverdriveSession.jwt(context, VIN_B));
    }

    @Test
    public void perVinHttpsEndpointsUse443AndPreserveExplicit8080() {
        long now = 1_700_000_000_000L;
        assertTrue(OverdriveSession.saveEndpoint(context, VIN_A, "https://car-a.local", "/events.html").ok());
        assertTrue(OverdriveSession.saveEndpoint(context, VIN_B, "https://car-b.local:8080", "/charging.html").ok());
        assertTrue(OverdriveSession.saveCredentials(context, VIN_A, "dev-alpha", "code-alpha-1",
                "jwt-alpha", 3600L, now).ok());
        assertTrue(OverdriveSession.saveCredentials(context, VIN_B, "dev-bravo", "code-bravo-1",
                "jwt-bravo", 3600L, now).ok());

        assertEquals("https://car-a.local:443/", OverdriveSession.baseUrl(context, VIN_A));
        assertEquals("https://car-a.local:443/", OverdriveSession.entryUrl(context, VIN_A));
        assertEquals("https://car-b.local:8080/", OverdriveSession.baseUrl(context, VIN_B));
        assertEquals("https://car-b.local:8080/", OverdriveSession.entryUrl(context, VIN_B));

        // Re-saving VIN_A with explicit :443 preserves credentials and leaves VIN_B untouched.
        assertTrue(OverdriveSession.saveEndpoint(context, VIN_A, "https://car-a.local:443", "/events.html").ok());
        assertEquals("jwt-alpha", OverdriveSession.jwt(context, VIN_A));
        assertEquals("https://car-b.local:8080/", OverdriveSession.baseUrl(context, VIN_B));
        assertEquals("jwt-bravo", OverdriveSession.jwt(context, VIN_B));
    }

    @Test
    public void blankOrUnknownVinNeverFallsBackToAnotherCarOrLegacy() {
        store.setOverdriveOrigin(URL_A);
        store.setOverdriveDeviceId("dev-legacy");
        store.setOverdriveAccessCode("legacy-code-1");
        store.setOverdriveJwt("legacy-jwt");
        store.setOverdriveJwtExpiry(System.currentTimeMillis() + 60_000L);

        assertEquals("", OverdriveSession.baseUrl(context, null));
        assertEquals("", OverdriveSession.baseUrl(context, "  "));
        assertNull(OverdriveSession.jwt(context, null));
        assertNull(OverdriveSession.jwt(context, ""));
        assertNull(OverdriveSession.accessCode(context, VIN_A));
        assertNull(OverdriveSession.deviceId(context, VIN_A));
        assertFalse(OverdriveSession.hasJwt(context, VIN_A, System.currentTimeMillis()));
    }

    @Test
    public void duplicateDeviceIdAcrossVinsIsRejected() {
        long now = 1_700_000_000_000L;
        assertTrue(OverdriveSession.saveEndpoint(context, VIN_A, URL_A, "/").ok());
        assertTrue(OverdriveSession.saveCredentials(context, VIN_A, "dev-shared", "code-alpha-1",
                "jwt-a", 3600L, now).ok());

        assertTrue(OverdriveSession.saveEndpoint(context, VIN_B, URL_B, "/").ok());
        OverdriveSession.BindResult result = OverdriveSession.saveCredentials(
                context, VIN_B, "DEV-SHARED", "code-bravo-1", "jwt-b", 3600L, now);

        assertFalse(result.ok());
        assertEquals(OverdriveSession.BindError.DUPLICATE_DEVICE, result.error);
        assertNull(OverdriveSession.deviceId(context, VIN_B));
        assertNull(OverdriveSession.jwt(context, VIN_B));
    }

    @Test
    public void duplicateOriginAcrossVinsIsRejectedForCookieIsolation() {
        assertTrue(OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.10:8080/login.html", "/").ok());

        OverdriveSession.BindResult sameOrigin = OverdriveSession.saveEndpoint(
                context, VIN_B, "http://10.0.0.10:8080/", "/");
        assertFalse(sameOrigin.ok());
        assertEquals(OverdriveSession.BindError.DUPLICATE_ORIGIN, sameOrigin.error);

        OverdriveSession.BindResult sameHostDifferentPort = OverdriveSession.saveEndpoint(
                context, VIN_B, "http://10.0.0.10:8081/", "/");
        assertFalse("CookieManager keys by host/path, not port", sameHostDifferentPort.ok());
        assertEquals(OverdriveSession.BindError.DUPLICATE_ORIGIN, sameHostDifferentPort.error);

        OverdriveSession.BindResult sameHostDifferentScheme = OverdriveSession.saveEndpoint(
                context, VIN_B, "https://10.0.0.10:8443/", "/");
        assertFalse("same host across scheme shares non-Secure cookies", sameHostDifferentScheme.ok());
        assertEquals(OverdriveSession.BindError.DUPLICATE_ORIGIN, sameHostDifferentScheme.error);

        assertTrue("distinct host IP is allowed",
                OverdriveSession.saveEndpoint(context, VIN_B, "http://10.0.0.20:8080/", "/").ok());
    }

    @Test
    public void parentSubdomainDnsAcrossVinsIsRejectedForCookieScope() {
        assertTrue(OverdriveSession.saveEndpoint(context, VIN_A, "http://example.com:8080/", "/").ok());
        OverdriveSession.BindResult sub = OverdriveSession.saveEndpoint(
                context, VIN_B, "http://car.example.com:8080/", "/");
        assertFalse(sub.ok());
        assertEquals(OverdriveSession.BindError.DUPLICATE_ORIGIN, sub.error);

        assertTrue(CarWebUrl.hostsShareCookieScope("http://10.0.0.10:8080/", "http://10.0.0.10:9090/"));
        assertTrue(CarWebUrl.hostsShareCookieScope("http://CAR.EXAMPLE.COM.:8080/", "https://example.com:443/"));
        assertFalse(CarWebUrl.hostsShareCookieScope("http://10.0.0.10:8080/", "http://10.0.0.20:8080/"));
        assertFalse(CarWebUrl.hostsShareCookieScope("http://[::1]:8080/", "http://[::2]:8080/"));
        assertTrue(CarWebUrl.hostsShareCookieScope("http://[::1]:8080/", "http://[::1]:9090/"));
        assertFalse(CarWebUrl.hostsShareCookieScope("http://car-a.local:8080/", "http://car-b.local:8080/"));
    }

    @Test
    public void preExistingSameHostDifferentPortIsAmbiguousAndDisconnectPreservesOtherVinNativeCredentials() {
        String acct = OverdriveSession.currentAccountKey(store);
        store.setOverdriveVehiclesJson("{"
                + "\"" + VIN_A + "\":{\"entryUrl\":\"http://10.0.0.10:8080/\",\"origin\":\"http://10.0.0.10:8080/\","
                + "\"deviceId\":\"dev-alpha\",\"accessCode\":\"code-alpha-1\",\"jwt\":\"jwt-alpha\","
                + "\"jwtExpiry\":2999999999000,\"ownerAttested\":true,\"accountKey\":\"" + acct + "\"},"
                + "\"" + VIN_B + "\":{\"entryUrl\":\"http://10.0.0.10:8081/\",\"origin\":\"http://10.0.0.10:8081/\","
                + "\"deviceId\":\"dev-bravo\",\"accessCode\":\"code-bravo-1\",\"jwt\":\"jwt-bravo\","
                + "\"jwtExpiry\":2999999999000,\"ownerAttested\":true,\"accountKey\":\"" + acct + "\"}"
                + "}");

        assertTrue(OverdriveSession.isBindingAmbiguous(context, VIN_A));
        assertTrue(OverdriveSession.isBindingAmbiguous(context, VIN_B));
        assertFalse(OverdriveSession.hasVerifiedBinding(context, VIN_A));
        assertFalse(OverdriveSession.hasVerifiedBinding(context, VIN_B));
        assertNull(OverdriveSession.jwt(context, VIN_A));
        assertNull(OverdriveSession.jwt(context, VIN_B));

        long revBBefore = OverdriveSession.revision(VIN_B);
        OverdriveSession.disconnect(context, VIN_A);

        OverdriveSession.Record rawB = OverdriveSession.record(context, VIN_B);
        assertNotNull(rawB);
        assertEquals("http://10.0.0.10:8081/", rawB.origin);
        assertEquals("dev-bravo", rawB.deviceId);
        assertEquals("code-bravo-1", rawB.accessCode);
        assertEquals("jwt-bravo", rawB.jwt);
        assertTrue(rawB.ownerAttested);
        assertEquals(revBBefore, OverdriveSession.revision(VIN_B));

        // Unlinking VIN_A removes the conflict and restores VIN_B's native credentials untouched.
        OverdriveSession.unlink(context, VIN_A);
        assertFalse(OverdriveSession.isBindingAmbiguous(context, VIN_B));
        assertEquals("dev-bravo", OverdriveSession.deviceId(context, VIN_B));
        assertEquals("jwt-bravo", OverdriveSession.jwt(context, VIN_B));
    }

    @Test
    public void clearJwtIfMatchesDoesNotClearNewerTokenOrOtherVin() {
        long now = 1_700_000_000_000L;
        OverdriveSession.saveEndpoint(context, VIN_A, URL_A, "/");
        OverdriveSession.saveCredentials(context, VIN_A, "dev-alpha", "code-alpha-1",
                "jwt-old", 3600L, now);
        OverdriveSession.saveEndpoint(context, VIN_B, URL_B, "/");
        OverdriveSession.saveCredentials(context, VIN_B, "dev-bravo", "code-bravo-1",
                "jwt-bravo", 3600L, now);

        long oldRev = OverdriveSession.revision(VIN_A);
        assertTrue(OverdriveSession.setJwt(context, VIN_A, "jwt-new", 3600L, now).ok());

        assertFalse(OverdriveSession.clearJwtIfMatches(context, VIN_A, oldRev, "jwt-old"));
        assertEquals("jwt-new", OverdriveSession.jwt(context, VIN_A));
        assertEquals("jwt-bravo", OverdriveSession.jwt(context, VIN_B));

        long newRev = OverdriveSession.revision(VIN_A);
        assertTrue(OverdriveSession.clearJwtIfMatches(context, VIN_A, newRev, "jwt-new"));
        assertNull(OverdriveSession.jwt(context, VIN_A));
        assertEquals("jwt-bravo", OverdriveSession.jwt(context, VIN_B));
    }

    @Test
    public void disconnectingOneVinKeepsOtherVinIntact() {
        long now = 1_700_000_000_000L;
        OverdriveSession.saveEndpoint(context, VIN_A, URL_A, "/events.html");
        OverdriveSession.saveCredentials(context, VIN_A, "dev-alpha", "code-alpha-1",
                "jwt-a", 3600L, now);
        OverdriveSession.saveEndpoint(context, VIN_B, URL_B, "/trips.html");
        OverdriveSession.saveCredentials(context, VIN_B, "dev-bravo", "code-bravo-1",
                "jwt-b", 3600L, now);

        long revABefore = OverdriveSession.revision(VIN_A);
        long revBBefore = OverdriveSession.revision(VIN_B);

        OverdriveSession.disconnect(context, VIN_A);

        assertNull(OverdriveSession.accessCode(context, VIN_A));
        assertNull(OverdriveSession.jwt(context, VIN_A));
        assertNull(OverdriveSession.deviceId(context, VIN_A));
        assertFalse(OverdriveSession.isOwnerAttested(context, VIN_A));
        assertEquals("URL remains configured after disconnect", URL_A,
                OverdriveSession.baseUrl(context, VIN_A));
        assertNotEquals(revABefore, OverdriveSession.revision(VIN_A));

        assertEquals(URL_B, OverdriveSession.baseUrl(context, VIN_B));
        assertEquals("dev-bravo", OverdriveSession.deviceId(context, VIN_B));
        assertEquals("code-bravo-1", OverdriveSession.accessCode(context, VIN_B));
        assertEquals("jwt-b", OverdriveSession.jwt(context, VIN_B));
        assertTrue(OverdriveSession.isOwnerAttested(context, VIN_B));
        assertEquals(revBBefore, OverdriveSession.revision(VIN_B));
    }

    @Test
    public void changingOriginClearsOldVinCredentialsAndPreservesOtherVin() {
        long now = 1_700_000_000_000L;
        OverdriveSession.saveEndpoint(context, VIN_A, URL_A, "/");
        OverdriveSession.saveCredentials(context, VIN_A, "dev-alpha", "code-alpha-1",
                "jwt-a", 3600L, now);
        OverdriveSession.saveEndpoint(context, VIN_B, URL_B, "/");
        OverdriveSession.saveCredentials(context, VIN_B, "dev-bravo", "code-bravo-1",
                "jwt-b", 3600L, now);

        assertTrue(OverdriveSession.saveEndpoint(context, VIN_A, "http://10.0.0.30:8080/", "/").ok());

        assertNull(OverdriveSession.accessCode(context, VIN_A));
        assertNull(OverdriveSession.jwt(context, VIN_A));
        assertNull(OverdriveSession.deviceId(context, VIN_A));
        assertFalse(OverdriveSession.isOwnerAttested(context, VIN_A));

        assertEquals("dev-bravo", OverdriveSession.deviceId(context, VIN_B));
        assertEquals("jwt-b", OverdriveSession.jwt(context, VIN_B));
    }

    @Test
    public void accountChangeFailsClosedForPreviouslyBoundVin() {
        long now = 1_700_000_000_000L;
        OverdriveSession.saveEndpoint(context, VIN_A, URL_A, "/");
        OverdriveSession.saveCredentials(context, VIN_A, "dev-alpha", "code-alpha-1",
                "jwt-a", 3600L, now);
        assertTrue(OverdriveSession.hasJwt(context, VIN_A, now));

        store.setUsername("other@example.com");

        assertFalse(OverdriveSession.isAccountValid(context, VIN_A));
        assertNull(OverdriveSession.jwt(context, VIN_A));
        assertNull(OverdriveSession.accessCode(context, VIN_A));
        assertFalse(OverdriveSession.hasJwt(context, VIN_A, now));
    }

    @Test
    public void legacySingletonIsRecoverableWithoutSilentMigration() {
        context.getSharedPreferences("car_web", Context.MODE_PRIVATE)
                .edit()
                .putString("car_base_url", "http://10.0.0.99:8080/")
                .putString("default_page", "/events.html")
                .putString("overdrive_access_code", "legacy-secret-1")
                .putString("overdrive_jwt", "legacy-jwt-1")
                .putLong("overdrive_jwt_expiry", 1_900_000_000_000L)
                .putString("overdrive_device_id", "dev-legacy")
                .commit();

        assertTrue(OverdriveLegacy.hasRecoverable(context, store));
        OverdriveLegacy.LegacySnapshot snapshot = OverdriveLegacy.inspect(context, store);
        assertNotNull(snapshot);
        assertEquals("http://10.0.0.99:8080/", snapshot.origin);
        assertEquals("dev-legacy", snapshot.deviceId);
        assertTrue(snapshot.hasAccessCode);
        assertTrue(snapshot.hasJwt);

        // Reading must never silently mutate or assign to any VIN.
        assertEquals("", OverdriveSession.baseUrl(context, VIN_A));
        assertNull(OverdriveSession.accessCode(context, VIN_A));
        assertTrue("legacy must remain recoverable until explicit import",
                OverdriveLegacy.hasRecoverable(context, store));

        OverdriveSession.BindResult imported = OverdriveLegacy.importToVin(context, store, VIN_A);
        assertTrue(imported.ok());
        assertEquals("http://10.0.0.99:8080/", OverdriveSession.baseUrl(context, VIN_A));
        assertEquals("/events.html", OverdriveSession.defaultPage(context, VIN_A));
        assertEquals("dev-legacy", OverdriveSession.deviceId(context, VIN_A));
        assertEquals("legacy-secret-1", OverdriveSession.accessCode(context, VIN_A));
        assertEquals("legacy-jwt-1", OverdriveSession.jwt(context, VIN_A));
        assertTrue(OverdriveSession.isOwnerAttested(context, VIN_A));
        assertFalse(OverdriveLegacy.hasRecoverable(context, store));
        assertNull(context.getSharedPreferences("car_web", Context.MODE_PRIVATE)
                .getString("overdrive_access_code", null));
    }

    @Test
    public void legacyImportRejectsDuplicateDeviceOrOrigin() {
        long now = 1_700_000_000_000L;
        OverdriveSession.saveEndpoint(context, VIN_A, URL_A, "/");
        OverdriveSession.saveCredentials(context, VIN_A, "dev-alpha", "code-alpha-1",
                "jwt-a", 3600L, now);

        store.setOverdriveOrigin("http://10.0.0.10:8081/");
        store.setOverdriveDeviceId("dev-bravo");
        store.setOverdriveAccessCode("legacy-secret-1");

        OverdriveSession.BindResult result = OverdriveLegacy.importToVin(context, store, VIN_B);
        assertFalse("same host on different port must be rejected on legacy import", result.ok());
        assertEquals(OverdriveSession.BindError.DUPLICATE_ORIGIN, result.error);
        assertTrue(OverdriveLegacy.hasRecoverable(context, store));
        assertEquals("", OverdriveSession.baseUrl(context, VIN_B));
        assertNull(OverdriveSession.accessCode(context, VIN_B));
    }
}
