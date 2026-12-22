package com.bydwatch.companion.lab;

import android.content.Context;
import android.content.SharedPreferences;

import com.bydwatch.companion.data.ConfigStore;

import java.util.Map;

/**
 * Explicit recovery and one-time import for the pre-multi-car singleton OverDrive config.
 *
 * <p>Reading or inspecting never mutates storage and never silently assigns legacy settings or
 * credentials to an assumed VIN. The user must explicitly select a vehicle and confirm import.
 */
public final class OverdriveLegacy {

    private static final String PREFS = "car_web";
    private static final String KEY_BASE = "car_base_url";
    private static final String KEY_PAGE = "default_page";
    private static final String KEY_ACCESS_CODE = "overdrive_access_code";
    private static final String KEY_JWT = "overdrive_jwt";
    private static final String KEY_JWT_EXPIRY = "overdrive_jwt_expiry";
    private static final String KEY_DEVICE_ID = "overdrive_device_id";
    private static final String KEY_LEGACY_DISMISSED = "overdrive_legacy_import_dismissed_v1";

    public static final class LegacySnapshot {
        public final String entryUrl;
        public final String origin;
        public final String defaultPage;
        public final String deviceId;
        public final boolean hasAccessCode;
        public final boolean hasJwt;
        final String accessCode;
        final String jwt;
        final long jwtExpiry;

        LegacySnapshot(String entryUrl, String origin, String defaultPage, String deviceId,
                       String accessCode, String jwt, long jwtExpiry) {
            this.entryUrl = entryUrl != null ? entryUrl : "";
            this.origin = origin != null ? origin : "";
            this.defaultPage = defaultPage != null && !defaultPage.trim().isEmpty()
                    ? defaultPage.trim() : OverdriveSession.DEFAULT_PAGE;
            this.deviceId = deviceId != null ? deviceId : "";
            this.accessCode = accessCode != null ? accessCode : "";
            this.jwt = jwt != null ? jwt : "";
            this.jwtExpiry = jwtExpiry;
            this.hasAccessCode = !this.accessCode.isEmpty();
            this.hasJwt = !this.jwt.isEmpty();
        }

        public boolean isEmpty() {
            return origin.isEmpty() && deviceId.isEmpty() && !hasAccessCode && !hasJwt;
        }
    }

    private OverdriveLegacy() {}

    /** Read legacy singleton state from either encrypted singleton fields or legacy car_web prefs. */
    public static LegacySnapshot inspect(Context context, ConfigStore store) {
        if (context == null) return null;
        SharedPreferences legacy = prefs(context);
        String rawBase = trimOrEmpty(legacy.getString(KEY_BASE, ""));
        String rawPage = trimOrEmpty(legacy.getString(KEY_PAGE, OverdriveSession.DEFAULT_PAGE));
        String legacyCode = trimOrEmpty(legacy.getString(KEY_ACCESS_CODE, ""));
        String legacyJwt = trimOrEmpty(legacy.getString(KEY_JWT, ""));
        long legacyExpiry = legacy.getLong(KEY_JWT_EXPIRY, 0L);
        String legacyDevice = trimOrEmpty(legacy.getString(KEY_DEVICE_ID, ""));

        String encOrigin = store != null ? trimOrEmpty(store.getOverdriveOrigin()) : "";
        String encDevice = store != null ? trimOrEmpty(store.getOverdriveDeviceId()) : "";
        String encCode = store != null ? trimOrEmpty(store.getOverdriveAccessCode()) : "";
        String encJwt = store != null ? trimOrEmpty(store.getOverdriveJwt()) : "";
        long encExpiry = store != null ? store.getOverdriveJwtExpiry() : 0L;

        String entryUrl = !rawBase.isEmpty() ? CarWebUrl.normalize(rawBase) : CarWebUrl.normalize(encOrigin);
        String origin = !encOrigin.isEmpty() ? CarWebUrl.origin(encOrigin) : CarWebUrl.origin(entryUrl);
        if (entryUrl.isEmpty() && !origin.isEmpty()) entryUrl = origin;

        String deviceId = !encDevice.isEmpty() ? encDevice : legacyDevice;
        String accessCode = !encCode.isEmpty() ? encCode : legacyCode;
        String jwt = !encJwt.isEmpty() ? encJwt : legacyJwt;
        long expiry = !encJwt.isEmpty() ? encExpiry : legacyExpiry;

        LegacySnapshot snapshot = new LegacySnapshot(
                entryUrl, origin, rawPage, deviceId, accessCode, jwt, expiry);
        return snapshot.isEmpty() ? null : snapshot;
    }

    public static boolean hasRecoverable(Context context, ConfigStore store) {
        if (context == null) return false;
        if (prefs(context).getBoolean(KEY_LEGACY_DISMISSED, false)) return false;
        return inspect(context, store) != null;
    }

    /**
     * Explicitly link and migrate the legacy singleton config to {@code targetVin}.
     * Fails closed without clearing legacy data if the target VIN is invalid, or if the
     * origin/deviceId conflicts with another vehicle.
     */
    public static OverdriveSession.BindResult importToVin(Context context, ConfigStore store,
                                                          String targetVin) {
        String key = OverdriveSession.normalizeVin(targetVin);
        if (key.isEmpty()) return OverdriveSession.BindResult.fail(OverdriveSession.BindError.INVALID_VIN);
        if (store == null) {
            return OverdriveSession.BindResult.fail(OverdriveSession.BindError.STORAGE_UNAVAILABLE);
        }
        LegacySnapshot snapshot = inspect(context, store);
        if (snapshot == null) {
            return OverdriveSession.BindResult.fail(OverdriveSession.BindError.INVALID_URL);
        }
        if (snapshot.origin.isEmpty()) {
            return OverdriveSession.BindResult.fail(OverdriveSession.BindError.INVALID_URL);
        }

        Map<String, OverdriveSession.Record> all = OverdriveSession.readAll(store);
        // Check both origin and device conflicts BEFORE mutating anything.
        for (Map.Entry<String, OverdriveSession.Record> entry : all.entrySet()) {
            if (key.equals(entry.getKey())) continue;
            OverdriveSession.Record other = entry.getValue();
            if (other == null) continue;
            if (!snapshot.origin.isEmpty()
                    && OverdriveSession.originsConflictForCookieScope(snapshot.origin, other.origin)) {
                return OverdriveSession.BindResult.conflict(
                        OverdriveSession.BindError.DUPLICATE_ORIGIN, entry.getKey());
            }
            if (!snapshot.deviceId.isEmpty() && snapshot.deviceId.equalsIgnoreCase(other.deviceId)) {
                return OverdriveSession.BindResult.conflict(
                        OverdriveSession.BindError.DUPLICATE_DEVICE, entry.getKey());
            }
        }

        boolean attested = !snapshot.origin.isEmpty() && !snapshot.deviceId.isEmpty();
        long now = System.currentTimeMillis();
        OverdriveSession.Record imported = new OverdriveSession.Record(
                key,
                snapshot.entryUrl,
                snapshot.origin,
                snapshot.defaultPage,
                snapshot.accessCode,
                snapshot.jwt,
                snapshot.jwtExpiry,
                snapshot.deviceId,
                attested,
                attested ? now : 0L,
                attested ? OverdriveSession.currentAccountKey(store) : "");
        all.put(key, imported);
        OverdriveSession.writeAll(store, all);
        OverdriveSession.bumpRevision(key);

        clearLegacy(context, store);
        return OverdriveSession.BindResult.success();
    }

    public static void dismiss(Context context) {
        if (context == null) return;
        prefs(context).edit().putBoolean(KEY_LEGACY_DISMISSED, true).apply();
    }

    public static void clearLegacy(Context context, ConfigStore store) {
        if (store != null) store.clearOverdriveSession();
        if (context != null) {
            prefs(context).edit()
                    .remove(KEY_BASE)
                    .remove(KEY_PAGE)
                    .remove(KEY_ACCESS_CODE)
                    .remove(KEY_JWT)
                    .remove(KEY_JWT_EXPIRY)
                    .remove(KEY_DEVICE_ID)
                    .remove(KEY_LEGACY_DISMISSED)
                    .apply();
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String trimOrEmpty(String value) {
        return value != null ? value.trim() : "";
    }
}
