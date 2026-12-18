package com.bydwatch.companion.ble;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.json.JSONObject;
import org.junit.Test;

public class BleJsonParsingTest {

    @Test
    public void qrCodeStateAcceptsStatusAlternateName() throws Exception {
        QrCodeState state = QrCodeState.fromJson(new JSONObject(
                "{\"status\":\"2\",\"appChannel\":\"byd\",\"uuid\":\"u-1\"}"));

        assertNotNull(state);
        assertEquals("2", state.getCodeStatus());
        assertEquals("byd", state.getAppChannel());
        assertEquals("u-1", state.getUuid());
    }

    @Test
    public void bluetoothKeyInfoAcceptsGsonAlternateFieldNames() throws Exception {
        WatchBlueToothKeyStatInfo info = WatchBlueToothKeyStatInfo.fromJson(new JSONObject(
                "{\"dkey\":\"00112233445566778899AABBCCDDEEFF\","
                        + "\"bluetoothMACAddress\":\"AA:BB:CC:DD:EE:FF\","
                        + "\"keyNumber\":7,"
                        + "\"bluetoothPassword\":\"legacy\","
                        + "\"authBluetoothProtocol\":2,"
                        + "\"vin\":\"VIN1\"}"));

        assertNotNull(info);
        assertEquals("00112233445566778899AABBCCDDEEFF", info.getDk());
        assertEquals("AA:BB:CC:DD:EE:FF", info.getBluetoothMacAddress());
        assertEquals(Long.valueOf(7L), info.getEmpowerBluetoothKeyNo());
        assertEquals("legacy", info.getBlueToothPassword());
        assertEquals(Integer.valueOf(2), info.getAuthBluetoothProtocol());
        assertEquals("VIN1", info.getVin());
    }

    @Test
    public void tokenInfoFallsBackToUserIdAsIdentifier() throws Exception {
        TokenInfoBean token = TokenInfoBean.fromJson(new JSONObject(
                "{\"encryToken\":\"enc\",\"signToken\":\"sig\",\"userId\":\"user-1\","
                        + "\"userType\":\"0\",\"vin\":\"VIN1\"}"));

        assertNotNull(token);
        assertEquals("enc", token.getEncryToken());
        assertEquals("sig", token.getSignToken());
        assertEquals("user-1", token.getIdentifier());
        assertNull(token.getControlPwd());
    }
}
