package com.bydwatch.companion.ble;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

import org.json.JSONObject;

import java.io.File;

/**
 * Keystore-backed encrypted storage for Watch tokens and BLE key material.
 *
 * <p>Follows the same EncryptedSharedPreferences pattern as
 * {@code com.bydwatch.companion.data.SecureConfigStore}. Credentials are never
 * written to logcat.
 */
public class BleCredentialStore {
    private static final String TAG = "BleCredentialStore";
    private static final String PREFS_FILE = "byd_ble_secure_prefs";

    private static final String PREF_WATCH_ENCRY_TOKEN = "ble_watch_encry_token";
    private static final String PREF_WATCH_SIGN_TOKEN = "ble_watch_sign_token";
    private static final String PREF_WATCH_CONTROL_PWD = "ble_watch_control_pwd";
    private static final String PREF_WATCH_IDENTIFIER = "ble_watch_identifier";
    private static final String PREF_WATCH_USER_TYPE = "ble_watch_user_type";
    private static final String PREF_WATCH_VIN = "ble_watch_vin";
    private static final String PREF_QR_UUID = "ble_watch_qr_uuid";

    private static final String PREF_BLE_DK = "ble_dk";
    private static final String PREF_BLE_PASSWORD = "ble_password";
    private static final String PREF_BLE_MAC = "ble_mac_address";
    private static final String PREF_DEVICE_MAC = "ble_device_mac";
    private static final String PREF_BLE_KEY_NO = "ble_key_no";
    private static final String PREF_BLE_AUTH_PROTOCOL = "ble_auth_protocol";
    private static final String PREF_VEHICLE_INFO_JSON = "ble_vehicle_info_json";

    private final SharedPreferences prefs;

    public BleCredentialStore(Context context) {
        this(create(context));
    }

    public BleCredentialStore(SharedPreferences prefs) {
        if (prefs == null) {
            throw new IllegalArgumentException("SharedPreferences cannot be null");
        }
        this.prefs = prefs;
    }

    private static SharedPreferences create(Context context) {
        try {
            return build(context);
        } catch (Exception first) {
            Log.w(TAG, "Encrypted BLE preferences unreadable; recreating");
            recover(context);
            try {
                return build(context);
            } catch (Exception second) {
                throw new IllegalStateException(
                        "Failed to initialize encrypted BLE credential store", second);
            }
        }
    }

    private static SharedPreferences build(Context context) throws Exception {
        MasterKey masterKey = new MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build();
        return EncryptedSharedPreferences.create(
                context,
                PREFS_FILE,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        );
    }

    private static void recover(Context context) {
        try {
            File dir = new File(context.getApplicationInfo().dataDir, "shared_prefs");
            new File(dir, PREFS_FILE + ".xml").delete();
            new File(dir, PREFS_FILE + ".xml.bak").delete();
        } catch (RuntimeException ignored) {
            // Best effort; the retry below will surface anything worse.
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    // ── Watch token ────────────────────────────────────────────────────

    public String getWatchEncryToken() { return prefs.getString(PREF_WATCH_ENCRY_TOKEN, null); }
    public void setWatchEncryToken(String value) { put(PREF_WATCH_ENCRY_TOKEN, value); }

    public String getWatchSignToken() { return prefs.getString(PREF_WATCH_SIGN_TOKEN, null); }
    public void setWatchSignToken(String value) { put(PREF_WATCH_SIGN_TOKEN, value); }

    public String getWatchControlPwd() { return prefs.getString(PREF_WATCH_CONTROL_PWD, null); }
    public void setWatchControlPwd(String value) { put(PREF_WATCH_CONTROL_PWD, value); }

    public String getWatchIdentifier() { return prefs.getString(PREF_WATCH_IDENTIFIER, null); }
    public void setWatchIdentifier(String value) { put(PREF_WATCH_IDENTIFIER, value); }

    public String getWatchUserType() { return prefs.getString(PREF_WATCH_USER_TYPE, null); }
    public void setWatchUserType(String value) { put(PREF_WATCH_USER_TYPE, value); }

    public String getWatchVin() { return prefs.getString(PREF_WATCH_VIN, null); }
    public void setWatchVin(String value) { put(PREF_WATCH_VIN, value); }

    public String getWatchQrUuid() { return prefs.getString(PREF_QR_UUID, null); }
    public void setWatchQrUuid(String value) { put(PREF_QR_UUID, value); }

    // ── BLE key material ───────────────────────────────────────────────

    public String getBleDk() { return prefs.getString(PREF_BLE_DK, null); }
    public void setBleDk(String value) { put(PREF_BLE_DK, value); }

    public String getBlePassword() { return prefs.getString(PREF_BLE_PASSWORD, null); }
    public void setBlePassword(String value) { put(PREF_BLE_PASSWORD, value); }

    public String getBleMacAddress() { return prefs.getString(PREF_BLE_MAC, null); }
    public void setBleMacAddress(String value) { put(PREF_BLE_MAC, value); }

    public String getDeviceMac() { return prefs.getString(PREF_DEVICE_MAC, null); }
    public void setDeviceMac(String value) { put(PREF_DEVICE_MAC, value); }

    public long getBleKeyNo() { return prefs.getLong(PREF_BLE_KEY_NO, -1L); }
    public void setBleKeyNo(long value) { prefs.edit().putLong(PREF_BLE_KEY_NO, value).apply(); }

    public int getBleAuthProtocol() { return prefs.getInt(PREF_BLE_AUTH_PROTOCOL, 0); }
    public void setBleAuthProtocol(int value) {
        prefs.edit().putInt(PREF_BLE_AUTH_PROTOCOL, value).apply();
    }

    public String getWatchVehicleInfoJson() {
        return prefs.getString(PREF_VEHICLE_INFO_JSON, null);
    }

    public void setWatchVehicleInfoJson(String value) {
        put(PREF_VEHICLE_INFO_JSON, value);
    }

    private void put(String key, String value) {
        if (value == null) {
            prefs.edit().remove(key).apply();
        } else {
            prefs.edit().putString(key, value).apply();
        }
    }

    public boolean hasWatchToken() {
        return hasText(getWatchEncryToken()) && hasText(getWatchSignToken());
    }

    public boolean hasBleKey() {
        return hasText(getBleDk());
    }

    /** Paired means the app has both the BLE dkey and the vehicle MAC needed to connect. */
    public boolean isPaired() {
        return hasBleKey() && hasText(getBleMacAddress());
    }

    public TokenInfoBean restoreToken() {
        if (!hasWatchToken()
                || !hasText(getWatchIdentifier())
                || !hasText(getWatchUserType())
                || !hasText(getWatchVin())) {
            return null;
        }
        TokenInfoBean token = new TokenInfoBean();
        token.setEncryToken(getWatchEncryToken());
        token.setSignToken(getWatchSignToken());
        token.setControlPwd(getWatchControlPwd());
        token.setIdentifier(getWatchIdentifier());
        token.setUserType(getWatchUserType());
        token.setVin(getWatchVin());
        return token;
    }

    public void saveToken(TokenInfoBean token) {
        if (token == null) return;
        setWatchEncryToken(token.getEncryToken());
        setWatchSignToken(token.getSignToken());
        setWatchControlPwd(token.getControlPwd());
        setWatchIdentifier(token.getIdentifier());
        setWatchUserType(token.getUserType());
        setWatchVin(token.getVin());
    }

    public void saveVehicle(JSONObject vehicle) {
        if (vehicle == null) return;
        setWatchVehicleInfoJson(vehicle.toString());
        JSONObject dto = objectAt(vehicle, "watchBluetoothDto");
        if (dto == null) {
            dto = objectAt(objectAt(vehicle, "cfVechicle"), "watchBluetoothDto");
        }
        if (dto == null) return;
        String mac = nullableStringAt(dto, "macAddress");
        if (hasText(mac)) {
            setBleMacAddress(mac);
            setDeviceMac(mac);
        }
        JSONObject bluetoothInfo = objectAt(dto, "watchBluetoothInfo");
        if (bluetoothInfo != null) {
            String dkey = nullableStringAt(bluetoothInfo, "dkey");
            if (hasText(dkey)) setBleDk(dkey);
            Long keyNumber = JsonFields.optLongObj(bluetoothInfo, "keyNumber");
            if (keyNumber != null) setBleKeyNo(keyNumber);
        }
    }

    public void saveBluetoothKey(WatchBlueToothKeyStatInfo key) {
        if (key == null) return;
        // Some regional APIs return dkey only from gain/vehicle; never erase it when
        // gain/bluetooth omits fields.
        if (hasText(key.getDk())) setBleDk(key.getDk());
        if (hasText(key.getBlueToothPassword())) setBlePassword(key.getBlueToothPassword());
        if (key.getEmpowerBluetoothKeyNo() != null) {
            setBleKeyNo(key.getEmpowerBluetoothKeyNo());
        }
        if (key.getAuthBluetoothProtocol() != null) {
            setBleAuthProtocol(key.getAuthBluetoothProtocol());
        }
        if (hasText(key.getBluetoothMacAddress())) {
            setBleMacAddress(key.getBluetoothMacAddress());
            setDeviceMac(key.getBluetoothMacAddress());
        }
        if (hasText(key.getVin())) {
            setWatchVin(key.getVin());
        }
    }

    public void clearCredentials() {
        prefs.edit().clear().apply();
    }

    private static JSONObject objectAt(JSONObject object, String key) {
        if (object == null || key == null || !object.has(key) || object.isNull(key)) return null;
        return object.optJSONObject(key);
    }

    private static String nullableStringAt(JSONObject object, String key) {
        return JsonFields.optString(object, key);
    }
}
