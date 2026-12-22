package com.bydwatch.companion.backup;

import android.content.Context;
import android.content.SharedPreferences;

import com.bydwatch.companion.data.LocationStore;
import com.bydwatch.companion.data.SecureConfigStore;
import com.bydwatch.companion.model.VehicleStatus;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import javax.crypto.AEADBadTagException;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Hermetic proof of the backup format and its restore semantics: crypto round trip, wrong
 * passphrase, tamper detection, header rejection, typed preferences, idempotent ping import and
 * the vehicle photo bytes.
 */
@RunWith(RobolectricTestRunner.class)
public class BackupRoundTripTest {

    private static final String PASSPHRASE = "correct horse battery staple";
    private static final String PREFS_NAME = "backup_round_trip_prefs";

    @Before
    public void setUp() throws Exception {
        resetLocationStoreSingleton();
        Context context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().clear().commit();
        deleteRecursively(new File(context.getFilesDir(), "vehicle_icons"));
    }

    @After
    public void tearDown() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        deleteRecursively(new File(context.getFilesDir(), "vehicle_icons"));
        resetLocationStoreSingleton();
    }

    // 1. seal -> open survives with byte equality.
    @Test
    public void sealThenOpenReturnsTheExactPayloadBytes() throws Exception {
        byte[] payload = "byd-backup-payload-\u0000-\u00e9-\u4e16"
                .getBytes(StandardCharsets.UTF_8);

        String sealed = BackupCrypto.seal(payload, PASSPHRASE.toCharArray());
        byte[] opened = BackupCrypto.open(sealed, PASSPHRASE.toCharArray());

        assertArrayEquals(payload, opened);
    }

    // 2. Wrong passphrase must be an authentication failure, not silent garbage.
    @Test
    public void wrongPassphraseThrowsAeadBadTagException() throws Exception {
        String sealed = BackupCrypto.seal(
                "payload".getBytes(StandardCharsets.UTF_8), PASSPHRASE.toCharArray());

        assertThrows(AEADBadTagException.class,
                () -> BackupCrypto.open(sealed, "definitely-not-the-passphrase".toCharArray()));
    }

    // 3. A single flipped ciphertext byte must fail GCM authentication.
    @Test
    public void tamperedEnvelopePayloadFailsAuthentication() throws Exception {
        String sealed = BackupCrypto.seal(
                "payload".getBytes(StandardCharsets.UTF_8), PASSPHRASE.toCharArray());
        JSONObject envelope = new JSONObject(sealed);
        byte[] cipherText = Base64.getDecoder().decode(envelope.getString("payload"));
        cipherText[cipherText.length / 2] ^= 0x01;
        envelope.put("payload", Base64.getEncoder().encodeToString(cipherText));

        assertThrows(AEADBadTagException.class,
                () -> BackupCrypto.open(envelope.toString(), PASSPHRASE.toCharArray()));
    }

    // 4. Magic mismatch and a future format are rejected distinctly.
    @Test
    public void headerRejectsWrongMagicAndFutureFormat() throws Exception {
        String sealed = BackupCrypto.seal(
                new byte[]{1, 2, 3}, PASSPHRASE.toCharArray());
        JSONObject envelope = new JSONObject(sealed);

        envelope.put("magic", "NOT-A-BYDBACKUP");
        BackupCrypto.UnsupportedFormatException wrongMagic = assertThrows(
                BackupCrypto.UnsupportedFormatException.class,
                () -> BackupCrypto.readHeader(envelope.toString()));
        assertFalse(wrongMagic.newerVersion);

        envelope.put("magic", BackupCrypto.MAGIC);
        envelope.put("format", BackupCrypto.FORMAT + 1);
        BackupCrypto.UnsupportedFormatException future = assertThrows(
                BackupCrypto.UnsupportedFormatException.class,
                () -> BackupCrypto.readHeader(envelope.toString()));
        assertTrue(future.newerVersion);
    }

    // 5. Every SharedPreferences type survives dump -> clear -> restore with its type intact.
    @Test
    public void everyPrefTypeSurvivesDumpClearRestore() {
        Context context = RuntimeEnvironment.getApplication();
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SecureConfigStore store = new SecureConfigStore(prefs);

        store.setUsername("driver@example.com");
        store.setPassword("SecretPass123");
        store.setPin("123456");
        store.setVin("LC0TESTVIN1234567");
        store.setRegion("eu");
        store.setAlertsEnabled(true);
        store.setDefaultTempC(22);
        store.setDriveBurstUntilMs(1_700_000_000_123L);
        store.setBatteryCapacityKwh(60.5f);
        // No public Set<String> setter exists, so seed the wrapped prefs directly.
        prefs.edit().putStringSet("byd_test_string_set",
                new HashSet<>(Arrays.asList("alpha", "beta", "gamma"))).commit();

        Map<String, ?> snapshot = store.dumpAllPrefs();
        assertEquals(10, snapshot.size());

        store.clear();
        assertTrue(store.dumpAllPrefs().isEmpty());

        int restored = store.restoreAllPrefs(snapshot);
        assertEquals(snapshot.size(), restored);

        Map<String, ?> after = store.dumpAllPrefs();
        assertEquals(snapshot.keySet(), after.keySet());
        for (String key : snapshot.keySet()) {
            Object expected = snapshot.get(key);
            Object actual = after.get(key);
            assertNotNull("missing restored key " + key, actual);
            if (expected instanceof Set) {
                assertTrue("wrong type for " + key, actual instanceof Set);
                assertEquals(expected, actual);
            } else {
                assertEquals("wrong type for " + key, expected.getClass(), actual.getClass());
                assertEquals("wrong value for " + key, expected, actual);
            }
        }
    }

    // 5b. Export must not contain credentials, auth state or unknown future keys.
    @Test
    public void exportOmitsCredentialsBiometricStateAndUnknownKeys() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        SharedPreferences prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        SecureConfigStore store = new SecureConfigStore(prefs);
        store.setUsername("driver@example.com");
        store.setPassword("SecretPass123");
        store.setPin("654321");
        store.setVin("LC0TESTVIN1234567");
        store.setRegion("eu");
        store.setAlertsEnabled(true);
        store.setOverdriveAccessCode("OVERDRIVE-CODE");
        store.setOverdriveJwt("JWT-TOKEN");
        store.setOverdriveDeviceId("DEVICE-ID");
        store.setOverdriveOrigin("ORIGIN");
        store.setOverdriveJwtExpiry(123456789L);
        store.setOverdriveVehiclesJson("{\"VIN_A\":{\"accessCode\":\"PER-VIN-SECRET\",\"jwt\":\"PER-VIN-JWT\",\"deviceId\":\"dev-a\",\"origin\":\"http://10.0.0.10:8080/\"}}");
        store.setBiometricScope("both");
        store.setBiometricGraceMinutes(30);
        store.setBiometricWidgetSyncRequired(true);
        store.setLastBiometricAuthElapsedMs(123456L);
        store.setLastBiometricAuthBootCount(2);
        prefs.edit().putString("byd_future_secret", "future-value").commit();

        BackupManager.ExportSummary summary = new BackupManager.ExportSummary();
        JSONObject payload = BackupManager.buildPayload(app, summary, null, store);
        JSONObject secure = payload.getJSONObject("securePrefs");

        assertTrue(secure.has("byd_username"));
        assertTrue(secure.has("byd_region"));
        assertTrue(secure.has("byd_alerts_enabled"));
        assertFalse(secure.has("byd_password"));
        assertFalse(secure.has("byd_pin"));
        assertFalse(secure.has("byd_overdrive_access_code"));
        assertFalse(secure.has("byd_overdrive_jwt"));
        assertFalse(secure.has("byd_overdrive_jwt_expiry"));
        assertFalse(secure.has("byd_overdrive_device_id"));
        assertFalse(secure.has("byd_overdrive_origin"));
        assertFalse(secure.has("byd_overdrive_vehicles_json"));
        assertFalse(secure.has("byd_biometric_scope"));
        assertFalse(secure.has("byd_biometric_grace_minutes"));
        assertFalse(secure.has("byd_biometric_widget_sync"));
        assertFalse(secure.has("byd_biometric_last_auth_elapsed_ms"));
        assertFalse(secure.has("byd_biometric_last_auth_boot_count"));
        assertFalse(secure.has("byd_future_secret"));
        assertFalse(payload.toString().contains("SecretPass123"));
        assertFalse(payload.toString().contains("654321"));
        assertFalse(payload.toString().contains("OVERDRIVE-CODE"));
        assertFalse(payload.toString().contains("JWT-TOKEN"));
        assertFalse(payload.toString().contains("PER-VIN-SECRET"));
        assertFalse(payload.toString().contains("PER-VIN-JWT"));
        assertEquals(secure.length(), summary.settingsKeys);
    }

    // 5c. A forged or legacy payload cannot inject credentials/auth state; safe settings still restore.
    @Test
    public void legacyPayloadCannotRestoreSecretsButRestoresSafeSettingsAndRequiresSignIn()
            throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        SharedPreferences prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        SecureConfigStore store = new SecureConfigStore(prefs);

        Map<String, Object> legacySecure = new HashMap<>();
        legacySecure.put("byd_username", "driver@example.com");
        legacySecure.put("byd_vin", "LC0TESTVIN1234567");
        legacySecure.put("byd_region", "eu");
        legacySecure.put("byd_alerts_enabled", true);
        legacySecure.put("byd_password", "LegacyPass123");
        legacySecure.put("byd_pin", "654321");
        legacySecure.put("byd_overdrive_access_code", "LEGACY-CODE");
        legacySecure.put("byd_overdrive_jwt", "LEGACY-JWT");
        legacySecure.put("byd_biometric_scope", "both");
        legacySecure.put("byd_biometric_grace_minutes", 30);
        legacySecure.put("byd_biometric_last_auth_elapsed_ms", 123456L);
        legacySecure.put("byd_biometric_last_auth_boot_count", 1);
        legacySecure.put("byd_future_secret", "future-value");

        JSONObject payload = new JSONObject();
        payload.put("securePrefs", invokeBackupManager(
                "encodePrefs", new Class<?>[]{Map.class}, legacySecure));

        BackupManager.apply(app, payload, store);

        assertFalse(prefs.contains("byd_password"));
        assertFalse(prefs.contains("byd_pin"));
        assertFalse(prefs.contains("byd_overdrive_access_code"));
        assertFalse(prefs.contains("byd_overdrive_jwt"));
        assertFalse(prefs.contains("byd_biometric_scope"));
        assertFalse(prefs.contains("byd_biometric_grace_minutes"));
        assertFalse(prefs.contains("byd_biometric_last_auth_elapsed_ms"));
        assertFalse(prefs.contains("byd_biometric_last_auth_boot_count"));
        assertFalse(prefs.contains("byd_future_secret"));
        assertEquals("driver@example.com", store.getUsername());
        assertEquals("eu", store.getRegion());
        assertTrue(store.isAlertsEnabled());
        assertFalse("restored user must sign in again", store.isConfigured());
    }

    // 6. Export -> import inserts every row once; importing the same archive again adds none.
    @Test
    public void pingExportAndImportAreIdempotent() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        LocationStore store = LocationStore.get(app);
        clearLocationStore(store);

        recordPing(store, status("VIN_A", -5.420587, 105.269643, 1_795_782_647L));
        recordPing(store, status("VIN_B", -6.200000, 106.800000, 1_795_782_700L));
        recordPing(store, status("VIN_C", -7.200000, 110.400000, 1_795_782_800L));

        JSONArray exported = store.exportPingsJson();
        assertEquals(3, exported.length());

        clearLocationStore(store);
        assertEquals(0, store.exportPingsJson().length());

        int firstImport = store.importPingsJson(exported);
        assertEquals("first import should insert every exported ping", 3, firstImport);

        int secondImport = store.importPingsJson(exported);
        assertEquals("re-importing the same archive must insert nothing", 0, secondImport);

        assertEquals(3, store.exportPingsJson().length());
    }

    // 7. Vehicle photo name + bytes survive BackupManager's icon collection and restore.
    @Test
    public void vehiclePhotosRoundTripThroughBackupManager() throws Exception {
        Context app = RuntimeEnvironment.getApplication();
        File dir = new File(app.getFilesDir(), "vehicle_icons");
        assertTrue(dir.mkdirs() || dir.isDirectory());

        byte[] png = new byte[]{
                (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
                0x00, 0x01, 0x02, 0x03, (byte) 0xFF, (byte) 0x7F
        };
        File original = new File(dir, "car_test.png");
        writeBytes(original, png);

        JSONArray icons = (JSONArray) invokeBackupManager(
                "readIcons", new Class<?>[]{Context.class}, app);
        assertEquals(1, icons.length());
        JSONObject icon = icons.getJSONObject(0);
        assertEquals("car_test.png", icon.getString("name"));
        assertArrayEquals(png, Base64.getDecoder().decode(icon.getString("data")));

        assertTrue(original.delete());
        int restored = (Integer) invokeBackupManager(
                "writeIcons", new Class<?>[]{Context.class, JSONArray.class}, app, icons);
        assertEquals(1, restored);
        assertArrayEquals(png, readBytes(original));
    }

    // ---------------------------------------------------------------- helpers

    private static VehicleStatus status(String vin, double lat, double lng, long ts) {
        return new VehicleStatus.Builder(46, 145, false, false, null, 17, ts)
                .vin(vin)
                .location(lat, lng, ts)
                .build();
    }

    private static void resetLocationStoreSingleton() throws Exception {
        Method reset = LocationStore.class.getDeclaredMethod("resetSingletonForTesting");
        reset.setAccessible(true);
        reset.invoke(null);
    }

    private static void clearLocationStore(LocationStore store) throws Exception {
        Method reset = LocationStore.class.getDeclaredMethod("resetForTesting");
        reset.setAccessible(true);
        reset.invoke(store);
    }

    private static void recordPing(LocationStore store, VehicleStatus status) throws Exception {
        Method record = LocationStore.class.getDeclaredMethod(
                "recordNowForTesting", VehicleStatus.class, String.class);
        record.setAccessible(true);
        record.invoke(store, status, "test");
    }

    private static Object invokeBackupManager(String name, Class<?>[] parameterTypes,
                                              Object... arguments) throws Exception {
        Method method = BackupManager.class.getDeclaredMethod(name, parameterTypes);
        method.setAccessible(true);
        return method.invoke(null, arguments);
    }

    private static void writeBytes(File file, byte[] bytes) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
    }

    private static byte[] readBytes(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int offset = 0;
            while (offset < bytes.length) {
                int read = in.read(bytes, offset, bytes.length - offset);
                if (read < 0) break;
                offset += read;
            }
            return bytes;
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
