package com.bydwatch.companion.lab;

import android.content.Context;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.WebStorage;

import androidx.annotation.VisibleForTesting;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.data.ConfigStore;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-vehicle OverDrive configuration, device binding, and encrypted session storage.
 *
 * <p>Every record is keyed explicitly by normalized VIN in {@link ConfigStore#getOverdriveVehiclesJson()}
 * (Keystore-backed encrypted preferences, never included in backups). There is NO implicit fallback
 * to another vehicle or to legacy singleton preferences.
 *
 * <p>Duplicate {@code deviceId} values and overlapping WebView cookie scopes (same origin, same
 * host even on different ports/schemes, or DNS parent/subdomain pairs) across different VINs are
 * rejected. Note: Android {@code CookieManager} is process-global and keys cookies by host/path
 * rather than port; sibling subdomains under a shared non-PSL parent domain remain a WebView-only
 * limitation. Native API credentials ({@code Authorization: Bearer}) are strictly VIN-keyed in
 * encrypted preferences and never cleared for another VIN.
 */
public final class OverdriveSession {

    private static final String TAG = "OverdriveSession";
    static final int MIN_ACCESS_CODE = 8;
    public static final String DEFAULT_PAGE = "/vehicle-control.html";
    private static final long DEFAULT_JWT_TTL_SECONDS = 30L * 24 * 60 * 60;

    private static final ConcurrentHashMap<String, AtomicLong> REVISIONS = new ConcurrentHashMap<>();

    public enum BindError {
        NONE,
        INVALID_VIN,
        INVALID_URL,
        INVALID_DEVICE_ID,
        DUPLICATE_ORIGIN,
        DUPLICATE_DEVICE,
        AMBIGUOUS_BINDING,
        STORAGE_UNAVAILABLE
    }

    public static final class BindResult {
        public final BindError error;
        public final String conflictingVin;

        BindResult(BindError error, String conflictingVin) {
            this.error = error;
            this.conflictingVin = conflictingVin != null ? conflictingVin : "";
        }

        public boolean ok() {
            return error == BindError.NONE;
        }

        static BindResult success() {
            return new BindResult(BindError.NONE, "");
        }

        static BindResult fail(BindError error) {
            return new BindResult(error, "");
        }

        static BindResult conflict(BindError error, String conflictingVin) {
            return new BindResult(error, conflictingVin);
        }
    }

    /** Immutable snapshot of one VIN's OverDrive configuration and session. */
    public static final class Record {
        public final String vin;
        public final String entryUrl;
        public final String origin;
        public final String defaultPage;
        public final String accessCode;
        public final String jwt;
        public final long jwtExpiry;
        public final String deviceId;
        public final boolean ownerAttested;
        public final long attestedAtMs;
        public final String accountKey;

        Record(String vin, String entryUrl, String origin, String defaultPage,
               String accessCode, String jwt, long jwtExpiry, String deviceId,
               boolean ownerAttested, long attestedAtMs, String accountKey) {
            this.vin = vin;
            this.entryUrl = entryUrl != null ? entryUrl : "";
            this.origin = origin != null ? origin : "";
            this.defaultPage = !isBlank(defaultPage) ? defaultPage.trim() : DEFAULT_PAGE;
            this.accessCode = accessCode != null ? accessCode : "";
            this.jwt = jwt != null ? jwt : "";
            this.jwtExpiry = jwtExpiry;
            this.deviceId = deviceId != null ? deviceId : "";
            this.ownerAttested = ownerAttested;
            this.attestedAtMs = attestedAtMs;
            this.accountKey = accountKey != null ? accountKey : "";
        }

        JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("entryUrl", entryUrl);
            obj.put("origin", origin);
            obj.put("defaultPage", defaultPage);
            obj.put("accessCode", accessCode);
            obj.put("jwt", jwt);
            obj.put("jwtExpiry", jwtExpiry);
            obj.put("deviceId", deviceId);
            obj.put("ownerAttested", ownerAttested);
            obj.put("attestedAtMs", attestedAtMs);
            obj.put("accountKey", accountKey);
            return obj;
        }

        static Record fromJson(String vin, JSONObject obj) {
            if (obj == null) return empty(vin);
            String entry = CarWebUrl.normalize(obj.optString("entryUrl", ""));
            String storedOrigin = CarWebUrl.origin(obj.optString("origin", ""));
            String origin = !storedOrigin.isEmpty() ? storedOrigin : CarWebUrl.origin(entry);
            if (entry.isEmpty() && !origin.isEmpty()) entry = origin;
            return new Record(
                    vin,
                    entry,
                    origin,
                    obj.optString("defaultPage", DEFAULT_PAGE),
                    trimOrEmpty(obj.optString("accessCode", "")),
                    trimOrEmpty(obj.optString("jwt", "")),
                    obj.optLong("jwtExpiry", 0L),
                    trimOrEmpty(obj.optString("deviceId", "")),
                    obj.optBoolean("ownerAttested", false),
                    obj.optLong("attestedAtMs", 0L),
                    trimOrEmpty(obj.optString("accountKey", "")));
        }

        static Record empty(String vin) {
            return new Record(vin, "", "", DEFAULT_PAGE, "", "", 0L, "", false, 0L, "");
        }

        Record withEndpoint(String newEntryUrl, String newOrigin, String newDefaultPage,
                            boolean clearCredentials) {
            if (clearCredentials) {
                return new Record(vin, newEntryUrl, newOrigin, newDefaultPage,
                        "", "", 0L, "", false, 0L, "");
            }
            return new Record(vin, newEntryUrl, newOrigin, newDefaultPage,
                    accessCode, jwt, jwtExpiry, deviceId, ownerAttested, attestedAtMs, accountKey);
        }

        Record withCredentials(String newDeviceId, String newAccessCode, String newJwt,
                               long newJwtExpiry, boolean newAttested, long newAttestedAtMs,
                               String newAccountKey) {
            return new Record(vin, entryUrl, origin, defaultPage,
                    newAccessCode, newJwt, newJwtExpiry, newDeviceId,
                    newAttested, newAttestedAtMs, newAccountKey);
        }
    }

    private OverdriveSession() {}

    public static String normalizeVin(String vin) {
        if (vin == null) return "";
        String clean = vin.trim().toUpperCase(Locale.ROOT);
        return clean;
    }

    /** Matches OverDrive's own minimum-length check before it hits the network. */
    public static boolean isPlausibleAccessCode(String code) {
        return code != null && code.trim().length() >= MIN_ACCESS_CODE;
    }

    /** One-way non-reversible identifier for the active BYD Cloud account (never stores secrets). */
    public static String currentAccountKey(ConfigStore store) {
        if (store == null) return "";
        String user = store.getUsername();
        if (user == null) return "";
        String normalized = user.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(normalized.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8 && i < digest.length; i++) {
                hex.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xff));
            }
            return hex.toString();
        } catch (Exception e) {
            return Integer.toHexString(normalized.hashCode());
        }
    }

    public static long revision(String vin) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return 0L;
        AtomicLong counter = REVISIONS.get(key);
        return counter != null ? counter.get() : 0L;
    }

    public static long bumpRevision(String vin) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return 0L;
        return REVISIONS.computeIfAbsent(key, k -> new AtomicLong(0L)).incrementAndGet();
    }

    @VisibleForTesting
    public static void resetRevisionsForTesting() {
        REVISIONS.clear();
    }

    // ── Read API (strictly VIN-keyed, zero fallback) ───────────────────

    public static Record record(Context context, String vin) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return null;
        ConfigStore store = store(context);
        if (store == null) return null;
        return readAll(store).get(key);
    }

    /** Server root (scheme://host:port/) for the given VIN, or empty string. */
    public static String baseUrl(Context context, String vin) {
        Record rec = record(context, vin);
        if (rec == null) return "";
        return CarWebUrl.origin(rec.origin);
    }

    /** Entry URL as entered (preserving path/query for WebView), or empty string. */
    public static String entryUrl(Context context, String vin) {
        Record rec = record(context, vin);
        if (rec == null) return "";
        return CarWebUrl.normalize(rec.entryUrl);
    }

    public static String origin(Context context, String vin) {
        return baseUrl(context, vin);
    }

    public static String defaultPage(Context context, String vin) {
        Record rec = record(context, vin);
        return rec != null ? rec.defaultPage : DEFAULT_PAGE;
    }

    public static boolean isOwnerAttested(Context context, String vin) {
        Record rec = record(context, vin);
        return rec != null && rec.ownerAttested && !isBlank(rec.origin) && !isBlank(rec.deviceId);
    }

    /** False when a binding was created under a different BYD account (or before sign-out). */
    public static boolean isAccountValid(Context context, String vin) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return false;
        ConfigStore store = store(context);
        if (store == null) return false;
        Record rec = readAll(store).get(key);
        if (rec == null) return false;
        if (isBlank(rec.accountKey)) return true;
        return rec.accountKey.equals(currentAccountKey(store));
    }

    /**
     * True when another VIN in storage shares the same non-empty origin or deviceId.
     * Prevents ambiguous same-origin cookie sharing and duplicate device bindings.
     */
    public static boolean isBindingAmbiguous(Context context, String vin) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return true;
        ConfigStore store = store(context);
        if (store == null) return true;
        Map<String, Record> all = readAll(store);
        Record target = all.get(key);
        if (target == null) return false;
        return findOriginConflict(all, key, target.origin) != null
                || findDeviceConflict(all, key, target.deviceId) != null;
    }

    /** True only when the VIN has a non-ambiguous, account-valid, owner-attested origin+device binding. */
    public static boolean hasVerifiedBinding(Context context, String vin) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return false;
        ConfigStore store = store(context);
        if (store == null) return false;
        Map<String, Record> all = readAll(store);
        Record rec = all.get(key);
        if (rec == null || isBlank(rec.origin) || isBlank(rec.deviceId) || !rec.ownerAttested) {
            return false;
        }
        if (!isBlank(rec.accountKey) && !rec.accountKey.equals(currentAccountKey(store))) {
            return false;
        }
        return findOriginConflict(all, key, rec.origin) == null
                && findDeviceConflict(all, key, rec.deviceId) == null;
    }

    /** Returns the conflicting VIN if another vehicle already uses {@code origin}, else null. */
    public static String conflictingVinForOrigin(Context context, String vin, String origin) {
        ConfigStore store = store(context);
        if (store == null) return null;
        return findOriginConflict(readAll(store), normalizeVin(vin), CarWebUrl.origin(origin));
    }

    /** Returns the conflicting VIN if another vehicle already uses {@code deviceId}, else null. */
    public static String conflictingVinForDevice(Context context, String vin, String deviceId) {
        ConfigStore store = store(context);
        if (store == null) return null;
        return findDeviceConflict(readAll(store), normalizeVin(vin), deviceId);
    }

    public static String accessCode(Context context, String vin) {
        Record rec = validCredentialRecord(context, vin);
        return rec != null ? trimOrNull(rec.accessCode) : null;
    }

    public static boolean hasAccessCode(Context context, String vin) {
        return accessCode(context, vin) != null;
    }

    public static String jwt(Context context, String vin) {
        Record rec = validCredentialRecord(context, vin);
        return rec != null ? trimOrNull(rec.jwt) : null;
    }

    public static boolean hasJwt(Context context, String vin, long nowMs) {
        Record rec = validCredentialRecord(context, vin);
        if (rec == null) return false;
        return trimOrNull(rec.jwt) != null && rec.jwtExpiry > nowMs;
    }

    public static String deviceId(Context context, String vin) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return null;
        ConfigStore store = store(context);
        if (store == null) return null;
        Map<String, Record> all = readAll(store);
        Record rec = all.get(key);
        if (rec == null) return null;
        if (!isBlank(rec.accountKey) && !rec.accountKey.equals(currentAccountKey(store))) {
            return null;
        }
        if (findOriginConflict(all, key, rec.origin) != null
                || findDeviceConflict(all, key, rec.deviceId) != null) {
            return null;
        }
        return trimOrNull(rec.deviceId);
    }

    // ── Write API (duplicate-checked, revision-bumped) ─────────────────

    public static BindResult saveEndpoint(Context context, String vin, String rawUrl,
                                          String defaultPage) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return BindResult.fail(BindError.INVALID_VIN);
        ConfigStore store = store(context);
        if (store == null) return BindResult.fail(BindError.STORAGE_UNAVAILABLE);

        String normalizedEntry = CarWebUrl.normalize(rawUrl);
        String nextOrigin = CarWebUrl.origin(normalizedEntry);
        if (!isBlank(rawUrl) && nextOrigin.isEmpty()) {
            return BindResult.fail(BindError.INVALID_URL);
        }

        Map<String, Record> all = readAll(store);
        if (!nextOrigin.isEmpty()) {
            String conflict = findOriginConflict(all, key, nextOrigin);
            if (conflict != null) {
                return BindResult.conflict(BindError.DUPLICATE_ORIGIN, conflict);
            }
        }

        Record existing = all.get(key);
        String oldOrigin = existing != null ? existing.origin : "";
        boolean originChanged = !oldOrigin.equalsIgnoreCase(nextOrigin);
        boolean cookieHostShared = !oldOrigin.isEmpty()
                && findOriginConflict(all, key, oldOrigin) != null;
        boolean exactOriginShared = !oldOrigin.isEmpty()
                && findExactOriginConflict(all, key, oldOrigin) != null;
        String safePage = !isBlank(defaultPage) ? defaultPage.trim() : DEFAULT_PAGE;

        Record updated = (existing != null ? existing : Record.empty(key))
                .withEndpoint(normalizedEntry, nextOrigin, safePage, originChanged);
        all.put(key, updated);
        writeAll(store, all);

        if (originChanged) {
            if (!oldOrigin.isEmpty()) {
                clearWebSessionForOrigin(oldOrigin, !cookieHostShared, !exactOriginShared);
            }
            bumpRevision(key);
        }
        return BindResult.success();
    }

    public static BindResult saveCredentials(Context context, String vin, String deviceId,
                                             String accessCode, String jwt,
                                             long expiresInSeconds, long nowMs) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return BindResult.fail(BindError.INVALID_VIN);
        String cleanDevice = trimOrEmpty(deviceId);
        if (cleanDevice.isEmpty() || "unknown".equalsIgnoreCase(cleanDevice)) {
            return BindResult.fail(BindError.INVALID_DEVICE_ID);
        }
        ConfigStore store = store(context);
        if (store == null) return BindResult.fail(BindError.STORAGE_UNAVAILABLE);

        Map<String, Record> all = readAll(store);
        Record existing = all.get(key);
        if (existing == null || isBlank(existing.origin)) {
            return BindResult.fail(BindError.INVALID_URL);
        }
        String originConflict = findOriginConflict(all, key, existing.origin);
        if (originConflict != null) {
            return BindResult.conflict(BindError.DUPLICATE_ORIGIN, originConflict);
        }
        String deviceConflict = findDeviceConflict(all, key, cleanDevice);
        if (deviceConflict != null) {
            return BindResult.conflict(BindError.DUPLICATE_DEVICE, deviceConflict);
        }

        long seconds = expiresInSeconds > 0 ? expiresInSeconds : DEFAULT_JWT_TTL_SECONDS;
        String cleanCode = trimOrEmpty(accessCode);
        String cleanJwt = trimOrEmpty(jwt);
        long expiry = cleanJwt.isEmpty() ? 0L : nowMs + seconds * 1000L;

        all.put(key, existing.withCredentials(
                cleanDevice, cleanCode, cleanJwt, expiry,
                true, nowMs, currentAccountKey(store)));
        writeAll(store, all);
        bumpRevision(key);
        return BindResult.success();
    }

    public static BindResult setJwt(Context context, String vin, String jwt,
                                    long expiresInSeconds, long nowMs) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return BindResult.fail(BindError.INVALID_VIN);
        ConfigStore store = store(context);
        if (store == null) return BindResult.fail(BindError.STORAGE_UNAVAILABLE);
        Map<String, Record> all = readAll(store);
        Record existing = all.get(key);
        if (existing == null || isBlank(existing.origin)) {
            return BindResult.fail(BindError.INVALID_URL);
        }
        if (findOriginConflict(all, key, existing.origin) != null
                || findDeviceConflict(all, key, existing.deviceId) != null) {
            return BindResult.fail(BindError.AMBIGUOUS_BINDING);
        }
        long seconds = expiresInSeconds > 0 ? expiresInSeconds : DEFAULT_JWT_TTL_SECONDS;
        String cleanJwt = trimOrEmpty(jwt);
        long expiry = cleanJwt.isEmpty() ? 0L : nowMs + seconds * 1000L;
        String acct = !isBlank(existing.accountKey) ? existing.accountKey : currentAccountKey(store);
        all.put(key, existing.withCredentials(
                existing.deviceId, existing.accessCode, cleanJwt, expiry,
                existing.ownerAttested, existing.attestedAtMs, acct));
        writeAll(store, all);
        bumpRevision(key);
        return BindResult.success();
    }

    public static void clearJwt(Context context, String vin) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return;
        ConfigStore store = store(context);
        if (store == null) return;
        Map<String, Record> all = readAll(store);
        Record existing = all.get(key);
        if (existing == null) return;
        all.put(key, existing.withCredentials(
                existing.deviceId, existing.accessCode, "", 0L,
                existing.ownerAttested, existing.attestedAtMs, existing.accountKey));
        writeAll(store, all);
        bumpRevision(key);
    }

    /**
     * Clears the VIN's JWT only when its session revision and stored JWT still match the failed
     * request, so a stale 401/403 cannot wipe a newly issued token or touch any other VIN.
     */
    public static boolean clearJwtIfMatches(Context context, String vin,
                                            long expectedRevision, String expectedJwt) {
        String key = normalizeVin(vin);
        if (key.isEmpty() || expectedJwt == null || expectedJwt.trim().isEmpty()) return false;
        if (revision(key) != expectedRevision) return false;
        ConfigStore store = store(context);
        if (store == null) return false;
        Map<String, Record> all = readAll(store);
        Record existing = all.get(key);
        if (existing == null) return false;
        if (!expectedJwt.trim().equals(trimOrEmpty(existing.jwt))) return false;
        if (revision(key) != expectedRevision) return false;
        all.put(key, existing.withCredentials(
                existing.deviceId, existing.accessCode, "", 0L,
                existing.ownerAttested, existing.attestedAtMs, existing.accountKey));
        writeAll(store, all);
        bumpRevision(key);
        return true;
    }

    /** Disconnect one VIN's credentials/device binding while keeping its URL and all other VINs intact. */
    public static void disconnect(Context context, String vin) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return;
        ConfigStore store = store(context);
        if (store == null) return;
        Map<String, Record> all = readAll(store);
        Record existing = all.get(key);
        if (existing == null) return;
        String oldOrigin = existing.origin;
        boolean cookieHostShared = !oldOrigin.isEmpty()
                && findOriginConflict(all, key, oldOrigin) != null;
        boolean exactOriginShared = !oldOrigin.isEmpty()
                && findExactOriginConflict(all, key, oldOrigin) != null;
        all.put(key, existing.withCredentials("", "", "", 0L, false, 0L, ""));
        writeAll(store, all);
        if (!oldOrigin.isEmpty()) {
            clearWebSessionForOrigin(oldOrigin, !cookieHostShared, !exactOriginShared);
        }
        bumpRevision(key);
    }

    /** Completely remove one VIN's OverDrive configuration and credentials. Other VINs remain intact. */
    public static void unlink(Context context, String vin) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return;
        ConfigStore store = store(context);
        if (store == null) return;
        Map<String, Record> all = readAll(store);
        Record existing = all.get(key);
        boolean cookieHostShared = existing != null && !existing.origin.isEmpty()
                && findOriginConflict(all, key, existing.origin) != null;
        boolean exactOriginShared = existing != null && !existing.origin.isEmpty()
                && findExactOriginConflict(all, key, existing.origin) != null;
        Record removed = all.remove(key);
        writeAll(store, all);
        if (removed != null && !removed.origin.isEmpty()) {
            clearWebSessionForOrigin(removed.origin, !cookieHostShared, !exactOriginShared);
        }
        bumpRevision(key);
    }

    /** Clear every VIN's OverDrive config (used in tests/reset). */
    public static void clearAll(Context context) {
        ConfigStore store = store(context);
        if (store != null) {
            Map<String, Record> all = readAll(store);
            for (String vin : all.keySet()) {
                bumpRevision(vin);
            }
            store.setOverdriveVehiclesJson("");
        }
    }

    /**
     * Expire cookies and delete WebStorage only for the given origin when not shared with another
     * VIN. Callers must check {@link #findOriginConflict} before clearing host-keyed cookies.
     */
    public static void clearWebSessionForOrigin(String origin) {
        clearWebSessionForOrigin(origin, true, true);
    }

    static void clearWebSessionForOrigin(String origin, boolean clearCookies, boolean clearStorage) {
        String safeOrigin = CarWebUrl.origin(origin);
        if (safeOrigin.isEmpty()) return;
        if (clearCookies) {
            try {
                CookieManager cookies = CookieManager.getInstance();
                String existing = cookies.getCookie(safeOrigin);
                if (existing != null && !existing.isEmpty()) {
                    String[] pairs = existing.split(";");
                    for (String pair : pairs) {
                        int eq = pair.indexOf('=');
                        String name = (eq >= 0 ? pair.substring(0, eq) : pair).trim();
                        if (!name.isEmpty()) {
                            cookies.setCookie(safeOrigin, name + "=; Max-Age=0; Path=/");
                        }
                    }
                }
                cookies.flush();
            } catch (Throwable ignored) {
                // WebView not available (JVM tests without WebView); nothing to clear.
            }
        }
        if (clearStorage) {
            try {
                WebStorage.getInstance().deleteOrigin(safeOrigin);
            } catch (Throwable ignored) {
                // Same.
            }
        }
    }

    // ── Internal storage helpers ───────────────────────────────────────

    static Map<String, Record> readAll(ConfigStore store) {
        Map<String, Record> map = new LinkedHashMap<>();
        if (store == null) return map;
        String raw = store.getOverdriveVehiclesJson();
        if (isBlank(raw)) return map;
        try {
            JSONObject root = new JSONObject(raw);
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                String rawKey = keys.next();
                String normKey = normalizeVin(rawKey);
                if (normKey.isEmpty()) continue;
                JSONObject obj = root.optJSONObject(rawKey);
                if (obj != null) map.put(normKey, Record.fromJson(normKey, obj));
            }
        } catch (JSONException e) {
            Log.w(TAG, "Unreadable per-VIN OverDrive store; failing closed", e);
        }
        return map;
    }

    static void writeAll(ConfigStore store, Map<String, Record> records) {
        if (store == null) return;
        if (records == null || records.isEmpty()) {
            store.setOverdriveVehiclesJson("");
            return;
        }
        JSONObject root = new JSONObject();
        try {
            for (Map.Entry<String, Record> entry : records.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                root.put(entry.getKey(), entry.getValue().toJson());
            }
        } catch (JSONException e) {
            Log.w(TAG, "Failed to serialize per-VIN OverDrive store", e);
            return;
        }
        store.setOverdriveVehiclesJson(root.toString());
    }

    private static Record validCredentialRecord(Context context, String vin) {
        String key = normalizeVin(vin);
        if (key.isEmpty()) return null;
        ConfigStore store = store(context);
        if (store == null) return null;
        Map<String, Record> all = readAll(store);
        Record rec = all.get(key);
        if (rec == null || isBlank(rec.origin)) return null;
        if (!isBlank(rec.accountKey) && !rec.accountKey.equals(currentAccountKey(store))) {
            return null;
        }
        if (findOriginConflict(all, key, rec.origin) != null
                || findDeviceConflict(all, key, rec.deviceId) != null) {
            return null;
        }
        return rec;
    }

    /**
     * True when two endpoints collide on exact origin OR on WebView {@code CookieManager} scope
     * (same host across different ports/schemes, or DNS parent/subdomain pairs).
     */
    public static boolean originsConflictForCookieScope(String firstOrigin, String secondOrigin) {
        if (isBlank(firstOrigin) || isBlank(secondOrigin)) return false;
        if (firstOrigin.equalsIgnoreCase(secondOrigin)) return true;
        return CarWebUrl.hostsShareCookieScope(firstOrigin, secondOrigin);
    }

    private static String findOriginConflict(Map<String, Record> all, String selfVin, String origin) {
        if (isBlank(origin)) return null;
        for (Map.Entry<String, Record> entry : all.entrySet()) {
            if (selfVin.equals(entry.getKey())) continue;
            Record other = entry.getValue();
            if (other != null && originsConflictForCookieScope(origin, other.origin)) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static String findExactOriginConflict(Map<String, Record> all, String selfVin,
                                                  String origin) {
        if (isBlank(origin)) return null;
        for (Map.Entry<String, Record> entry : all.entrySet()) {
            if (selfVin.equals(entry.getKey())) continue;
            Record other = entry.getValue();
            if (other != null && !isBlank(other.origin)
                    && origin.equalsIgnoreCase(other.origin)) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static String findDeviceConflict(Map<String, Record> all, String selfVin, String deviceId) {
        if (isBlank(deviceId)) return null;
        String wanted = deviceId.trim();
        for (Map.Entry<String, Record> entry : all.entrySet()) {
            if (selfVin.equals(entry.getKey())) continue;
            Record other = entry.getValue();
            if (other != null && !isBlank(other.deviceId)
                    && wanted.equalsIgnoreCase(other.deviceId.trim())) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static ConfigStore store(Context context) {
        try {
            BydWatchApp app = BydWatchApp.getInstance();
            return app != null ? app.getConfigStore() : null;
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Encrypted config store unavailable; OverDrive session disabled", unavailable);
            return null;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String trimOrEmpty(String value) {
        return value != null ? value.trim() : "";
    }

    private static String trimOrNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
