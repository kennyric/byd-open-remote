package com.bydwatch.companion.data;

import android.content.Context;
import android.content.SharedPreferences;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class SecureConfigStoreTest {

    private SecureConfigStore store;

    @Before
    public void setUp() {
        Context context = RuntimeEnvironment.getApplication();
        SharedPreferences testPrefs = context.getSharedPreferences("test_secure_prefs", Context.MODE_PRIVATE);
        testPrefs.edit().clear().commit();
        store = new SecureConfigStore(testPrefs);
    }

    @Test
    public void defaultsRegionToIdAndDefaultTempTo17() {
        assertEquals("id", store.getRegion());
        assertEquals(17, store.getDefaultTempC());
        assertFalse(store.isConfigured());
    }

    @Test
    public void miniMapPreviewDefaultsOnAndPersists() {
        assertTrue(store.isMiniMapEnabled());
        store.setMiniMapEnabled(false);
        assertFalse(store.isMiniMapEnabled());
        store.setMiniMapEnabled(true);
        assertTrue(store.isMiniMapEnabled());
    }

    @Test
    public void storesAndRetrievesAllFields() {
        store.setUsername("driver@example.com");
        store.setPassword("MyPassword");
        store.setPin("654321");
        store.setVin("LC0TEST1234567890");
        store.setRegion("eu");
        store.setDefaultTempC(20);

        assertEquals("driver@example.com", store.getUsername());
        assertEquals("MyPassword", store.getPassword());
        assertEquals("654321", store.getPin());
        assertEquals("LC0TEST1234567890", store.getVin());
        assertEquals("eu", store.getRegion());
        assertEquals(20, store.getDefaultTempC());
        assertTrue(store.isConfigured());

        store.clear();
        assertFalse(store.isConfigured());
        assertEquals("id", store.getRegion());
        assertEquals(17, store.getDefaultTempC());
    }

    @Test
    public void appLanguageDefaultsToSystemAndNormalizesChoices() {
        assertEquals(ConfigStore.LANG_SYSTEM, store.getAppLanguage());

        store.setAppLanguage("in");
        assertEquals(ConfigStore.LANG_ID, store.getAppLanguage());

        store.setAppLanguage("id-ID");
        assertEquals(ConfigStore.LANG_ID, store.getAppLanguage());

        store.setAppLanguage("en-US");
        assertEquals(ConfigStore.LANG_EN, store.getAppLanguage());

        store.setAppLanguage("unknown");
        assertEquals(ConfigStore.LANG_SYSTEM, store.getAppLanguage());
    }

    @Test
    public void vehicleStatusTargetPackagePersists() {
        assertEquals(VehicleStatusBroadcaster.DEFAULT_TARGET_PACKAGE,
                store.getVehicleStatusTargetPackage());

        store.setVehicleStatusTargetPackage(VehicleStatusBroadcaster.MICROG_TARGET_PACKAGE);
        assertEquals(VehicleStatusBroadcaster.MICROG_TARGET_PACKAGE,
                store.getVehicleStatusTargetPackage());

        store.setVehicleStatusTargetPackage("  ");
        assertEquals(VehicleStatusBroadcaster.DEFAULT_TARGET_PACKAGE,
                store.getVehicleStatusTargetPackage());
    }

    @Test
    public void previewSpeedDefaultsToFifteenSecondsAndPersistsTheChosenOne() {
        assertEquals(15, store.getTimelapsePreviewSeconds());

        store.setTimelapsePreviewSeconds(30);
        assertEquals(30, store.getTimelapsePreviewSeconds());
    }

    @Test
    public void vehiclePlateBadgePreferenceDefaultsOffAndPersistsPerVin() {
        assertFalse(store.isVehicleShowPlate("VIN_A"));
        assertFalse(store.isVehicleShowPlate("VIN_B"));

        store.setVehicleShowPlate("VIN_A", true);
        assertTrue(store.isVehicleShowPlate("VIN_A"));
        assertFalse(store.isVehicleShowPlate("VIN_B"));

        store.setVehicleShowPlate("VIN_A", false);
        assertFalse(store.isVehicleShowPlate("VIN_A"));
        store.setVehicleShowPlate("", true);
        assertFalse(store.isVehicleShowPlate(""));
    }

    @Test
    public void vehiclePlatePersistsPerVinTrimsAndClearsWhenBlank() {
        assertEquals("", store.getVehiclePlate("VIN_A"));
        assertEquals("", store.getVehiclePlate("VIN_B"));

        store.setVehiclePlate("VIN_A", "  B 1234 XYZ  ");
        assertEquals("B 1234 XYZ", store.getVehiclePlate("VIN_A"));
        assertEquals("", store.getVehiclePlate("VIN_B"));

        store.setVehiclePlate("VIN_A", "B 9999 ZZZ");
        assertEquals("B 9999 ZZZ", store.getVehiclePlate("VIN_A"));

        store.setVehiclePlate("VIN_A", "   ");
        assertEquals("", store.getVehiclePlate("VIN_A"));

        store.setVehiclePlate("VIN_B", "B 5555 ABC");
        store.setVehiclePlate("VIN_B", null);
        assertEquals("", store.getVehiclePlate("VIN_B"));

        store.setVehiclePlate("", "B 1234 XYZ");
        assertEquals("", store.getVehiclePlate(""));
        assertEquals("", store.getVehiclePlate(null));
    }

    @Test
    public void batteryTariffsDefaultAndPersist() {
        assertEquals(2050f, store.getAcTariffPerKwh(), 0.001f);
        assertEquals(2466f, store.getDcTariffPerKwh(), 0.001f);

        store.setAcTariffPerKwh(1500f);
        store.setDcTariffPerKwh(3200f);

        assertEquals(1500f, store.getAcTariffPerKwh(), 0.001f);
        assertEquals(3200f, store.getDcTariffPerKwh(), 0.001f);
    }

    @Test
    public void theUnlockBurstStartsEmptyAndIsClearedByZero() {
        assertEquals(0L, store.getDriveBurstUntilMs());

        store.setDriveBurstUntilMs(1_800_000_000_000L);
        assertEquals(1_800_000_000_000L, store.getDriveBurstUntilMs());

        store.setDriveBurstUntilMs(0L);
        assertEquals(0L, store.getDriveBurstUntilMs());
    }

    @Test(expected = IllegalStateException.class)
    public void contextConstructorFailsWithoutAndroidKeyStoreInJvm() {
        // Must reject without silent plaintext fallback when hardware KeyStore is absent
        new SecureConfigStore(RuntimeEnvironment.getApplication());
    }
}
