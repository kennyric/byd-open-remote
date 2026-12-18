package com.bydwatch.companion.ble;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;

import androidx.core.content.ContextCompat;

import java.security.MessageDigest;
import java.util.Locale;
import java.util.UUID;

/**
 * Device identity fields sent in BYD Watch API requests.
 *
 * <p>Ported from PoorGrammerA/BydBleAutoLock (MIT).
 */
public final class DeviceInfoProvider {
    private static final String KEY_IMEI = "SP_IMEI";
    private final Context context;
    private final SharedPreferences prefs;

    public DeviceInfoProvider(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences("byd_ble_device_prefs", Context.MODE_PRIVATE);
    }

    /**
     * Returns a 32-character uppercase hexadecimal watchImei derived from Android's
     * per-device Secure.ANDROID_ID. This is not the phone's hardware IMEI and needs no
     * READ_PHONE_STATE permission. A stored random value is used only on devices that
     * unexpectedly provide no ANDROID_ID.
     */
    public String imeiMd5() {
        String androidId = Settings.Secure.getString(
                context.getContentResolver(), Settings.Secure.ANDROID_ID);
        if (!TextUtils.isEmpty(androidId)) {
            return md5Hex(androidId.trim().toUpperCase(Locale.US));
        }
        String stored = this.prefs.getString(KEY_IMEI, null);
        if (stored != null && !stored.trim().isEmpty() && stored.length() == 32) {
            return stored;
        }
        String rawUuid = UUID.randomUUID().toString().replaceAll("-", "")
                .toUpperCase(Locale.US);
        String md5Result = md5Hex(rawUuid);
        this.prefs.edit().putString(KEY_IMEI, md5Result).apply();
        return md5Result;
    }

    /** Model name in uppercase, matching h.m() -> Build.MODEL.toUpperCase() */
    public String model() {
        String str = Build.MODEL;
        return str == null ? "" : str.toUpperCase(Locale.US);
    }

    /** Brand name in uppercase, matching h.l() -> Build.BRAND.toUpperCase() */
    public String brand() {
        String str = Build.BRAND;
        return str == null ? "" : str.toUpperCase(Locale.US);
    }

    public String deviceName() {
        BluetoothAdapter defaultAdapter = BluetoothAdapter.getDefaultAdapter();
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED && defaultAdapter != null) {
            try {
                String name = defaultAdapter.getName();
                if (name != null && !name.trim().isEmpty()) {
                    return name;
                }
            } catch (SecurityException ignored) {
                // Fall through to the generic name when permission is revoked mid-call.
            }
        }
        return "WATCH";
    }

    public String appVersionCodeString() {
        // Must match official BYD Watch app versionCode (341 = v3.4.1).
        return "341";
    }

    private static String md5Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                String hex = Integer.toHexString(b & 0xFF);
                if (hex.length() == 1) {
                    hex = "0" + hex;
                }
                sb.append(hex.toUpperCase(Locale.US));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new RuntimeException("MD5 failed", e);
        }
    }
}
