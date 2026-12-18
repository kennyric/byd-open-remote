package com.bydwatch.companion.ble;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class BleCredentialStoreTest {

    private BleCredentialStore store;

    @Before
    public void setUp() {
        Context context = RuntimeEnvironment.getApplication();
        SharedPreferences prefs = context.getSharedPreferences(
                "ble_store_test", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        store = new BleCredentialStore(prefs);
    }

    @Test
    public void storesVehicleMacAndDkeyFromGainVehicleJson() throws Exception {
        JSONObject vehicle = new JSONObject("{\"cfVechicle\":{\"watchBluetoothDto\":{"
                + "\"macAddress\":\"AA:BB:CC:DD:EE:FF\","
                + "\"watchBluetoothInfo\":{\"dkey\":\"0011223344556677\",\"keyNumber\":4}}}}");

        store.saveVehicle(vehicle);

        assertEquals("AA:BB:CC:DD:EE:FF", store.getBleMacAddress());
        assertEquals("AA:BB:CC:DD:EE:FF", store.getDeviceMac());
        assertEquals("0011223344556677", store.getBleDk());
        assertEquals(4L, store.getBleKeyNo());
        assertTrue(store.isPaired());
    }

    @Test
    public void gainBluetoothOnlySupplementsWithoutErasingExistingDkey() {
        store.saveVehicle(new JSONObject());
        store.setBleDk("AABBCCDD");
        store.setBleMacAddress("AA:BB:CC:DD:EE:FF");

        WatchBlueToothKeyStatInfo key = new WatchBlueToothKeyStatInfo();
        key.setBlueToothPassword("pwd");
        key.setAuthBluetoothProtocol(1);
        key.setVin("VIN1");
        store.saveBluetoothKey(key);

        assertEquals("AABBCCDD", store.getBleDk());
        assertEquals("pwd", store.getBlePassword());
        assertEquals(1, store.getBleAuthProtocol());
        assertEquals("VIN1", store.getWatchVin());
        assertTrue(store.isPaired());
    }

    @Test
    public void tokenRoundTripAndClear() {
        TokenInfoBean token = new TokenInfoBean();
        token.setEncryToken("enc");
        token.setSignToken("sig");
        token.setControlPwd("pwd");
        token.setIdentifier("user-1");
        token.setUserType("0");
        token.setVin("VIN1");

        store.saveToken(token);
        store.setBleDk("0011223344556677");
        store.setBleMacAddress("AA:BB:CC:DD:EE:FF");

        TokenInfoBean restored = store.restoreToken();
        assertNotNull(restored);
        assertEquals("enc", restored.getEncryToken());
        assertEquals("sig", restored.getSignToken());
        assertEquals("user-1", restored.getIdentifier());
        assertEquals("VIN1", restored.getVin());

        store.clearCredentials();
        assertFalse(store.isPaired());
        assertFalse(store.hasBleKey());
        assertNull(store.getBleDk());
        assertNull(store.restoreToken());
    }
}
