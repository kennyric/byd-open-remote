package com.overdrive.app.byd.cloud;

import com.overdrive.app.byd.cloud.crypto.BydCryptoUtils;
import com.overdrive.app.byd.cloud.crypto.EnvelopeCodec;
import com.overdrive.app.byd.cloud.crypto.EnvelopeCodecFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.Iterator;
import java.util.concurrent.atomic.AtomicLong;

/**
 * High-level BYD cloud API client.
 * 
 * Handles login, vehicle list, control PIN verification, and remote commands.
 * 
 * Port of: pyBYD/src/pybyd/client.py (BydClient)
 * Also matches: Niek/BYD-re/client.js (login, remote control flow)
 */
public class BydCloudClient {

    private static final String TAG = "BydCloudClient";
    private static final CloudLog logger = CloudLog.getInstance(TAG);

    private final BydCloudConfig config;
    private final EnvelopeCodec codec;
    private BydCloudTransport transport;
    private volatile BydCloudSession session;
    private final java.util.Set<String> verifiedVins =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private final java.util.Map<String, Boolean> guestVinMap = new java.util.concurrent.ConcurrentHashMap<>();

    private static final long CAPABILITY_CACHE_TTL_MS = 30L * 60L * 1000L;
    private final java.util.Map<String, CloudCapabilities> cloudCapabilitiesByVin =
            new java.util.concurrent.ConcurrentHashMap<>();
    static final String SMART_CHARGE_REQUEST_ORDER_KEY =
            "__overdriveSmartChargeRequestOrder";
    public static final String DRIVING_SAFETY_BLOCKED_CODE =
            "OVERDRIVE_BLOCKED_DRIVING";
    private static final AtomicLong smartChargeRequestOrder = new AtomicLong();

    public BydCloudClient(BydCloudConfig config) {
        this.config = config;
        // Region selects the transport codec: WBSK for China, Bangcle otherwise.
        this.codec = EnvelopeCodecFactory.createCodec(config.isChinaRegion());
    }

    /**
     * Initialize the codec by loading its white-box tables (Bangcle or WBSK,
     * per region). Must be called before any API operations.
     */
    public void init(InputStream tablesStream) throws IOException {
        codec.loadTables(tablesStream);
        transport = new BydCloudTransport(config, codec);
    }

    /**
     * Check if the client is initialized and ready.
     */
    public boolean isReady() {
        return codec.isReady() && transport != null;
    }

    // ── Authentication ──────────────────────────────────────────────────

    /**
     * Login to BYD cloud API and obtain session tokens.
     * Synchronized so the connect path and the periodic refresh path can't
     * race — concurrent logins invalidate each other's tokens, which surfaces
     * as a "broker lookup 1005 → force re-login" loop in MQTT subscriber logs.
     */
    public synchronized void login() throws IOException {
        if (!isReady()) throw new IllegalStateException("Client not initialized");

        long nowMs = System.currentTimeMillis();
        boolean cn = config.isChinaRegion();
        JSONObject outer = cn ? buildCnLoginRequest(nowMs) : buildLoginRequest(nowMs);
        JSONObject response = transport.postSecure(
                cn ? "/app/auth/login" : "/app/account/login", outer);

        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            String msg = response.optString("message", "Unknown error");
            // 1009 = server temporarily unavailable (rate limit or overload)
            // Don't throw a hard error — the session will be retried on next command
            if ("1009".equals(code)) {
                logger.warn("Login got server error 1009 — BYD cloud temporarily unavailable");
                throw new IOException("BYD cloud temporarily unavailable (1009)");
            }
            throw new IOException("Login failed: code=" + code + " message=" + msg);
        }

        String respondData = response.optString("respondData", "");
        JSONObject loginInner = BydCloudTransport.decryptRespondData(respondData, config.loginKey);
        JSONObject token = loginInner.optJSONObject("token");
        if (token == null) {
            throw new IOException("Login response missing token");
        }

        String signToken = token.optString("signToken", "");
        String encryToken = token.optString("encryToken", "");
        if (encryToken.isEmpty()) {
            encryToken = token.optString("encryptToken", "");
        }

        String userId;
        String superId = "";
        if (cn) {
            // CN: token carries superId + a per-brand relation map. The
            // effective userId is the brand-specific one (targetBrand), falling
            // back to superId. superId is also used for MQTT / outer identifier.
            superId = token.optString("superId", "");
            String brandUserId = "";
            JSONObject rel = token.optJSONObject("superBindRelationDtoMap");
            if (rel != null) {
                JSONObject entry = rel.optJSONObject(BydCloudConfig.CN_TARGET_BRAND);
                if (entry != null) {
                    String uid = entry.optString("userId", "");
                    if (!uid.isEmpty() && !"null".equals(uid)) {
                        brandUserId = uid;
                    }
                }
            }
            userId = !brandUserId.isEmpty() ? brandUserId : superId;
        } else {
            userId = token.optString("userId", "");
        }

        if (userId.isEmpty() || signToken.isEmpty() || encryToken.isEmpty()) {
            throw new IOException("Login response missing token fields");
        }

        session = new BydCloudSession(userId, signToken, encryToken, superId,
                config.sessionTtlMs);
        // The cloud binds control-PIN verification to the session token.
        verifiedVins.clear();
        logger.info("Login succeeded: userId=***" + userId.substring(Math.max(0, userId.length() - 4)));
    }

    /**
     * Ensure we have a valid session, re-authenticating if needed.
     * Retries login once with a short backoff on transient server errors (1009).
     * Synchronized so the check-then-login is atomic — without this two
     * concurrent callers can both decide the session is expired and both
     * issue logins, invalidating the first caller's token.
     */
    public synchronized BydCloudSession ensureSession() throws IOException {
        throwIfInterrupted();
        if (session != null && config.sessionTtlMs > 0
                && session.ttlMs() != config.sessionTtlMs) {
            // The Advanced setting changed: reuse the existing tokens under the new window.
            session.setTtlMs(config.sessionTtlMs);
        }
        if (session == null || session.isExpired()) {
            try {
                login();
            } catch (IOException e) {
                throwIfInterrupted();
                // On transient server error, retry once after a brief pause
                if (e.getMessage() != null && e.getMessage().contains("1009")) {
                    try {
                        Thread.sleep(3000);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("BYD cloud session request cancelled");
                    }
                    throwIfInterrupted();
                    login();  // Second attempt — if this fails, propagate the exception
                } else {
                    throw e;
                }
            }
        }
        return session;
    }

    private static void throwIfInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("BYD cloud session request cancelled");
        }
    }

    // ── Session rejection (token no longer accepted by BYD) ──────────────

    /**
     * BYD answers a request with a non-zero code when the token minted at login
     * is no longer accepted: it expired server-side, or another client signed
     * into the same account and rotated it. The login response carries no
     * expiry, so a rejection is the only signal available.
     *
     * <p>Codes are a heuristic and deliberately narrow: 1001 drives the
     * guest/owner fallback, 1009 means "cloud busy", and 2003 means "vehicle not
     * bound" — signing in again fixes none of those.
     */
    private static final java.util.Set<String> SESSION_REJECT_CODES =
            new java.util.HashSet<>(java.util.Arrays.asList("401", "1003", "1005"));

    /** True when {@code response} means "this token is dead, log in again". */
    static boolean isSessionRejection(JSONObject response) {
        if (response == null) return false;
        String code = response.optString("code", "").trim();
        if (code.isEmpty() || "0".equals(code)) return false;
        if (SESSION_REJECT_CODES.contains(code)) return true;

        String text = (response.optString("message", "") + " "
                + response.optString("msg", "") + " "
                + response.optString("messageInfo", "")).trim().toLowerCase(java.util.Locale.US);
        if (text.isEmpty()) return false;
        return text.contains("token")
                || text.contains("expire")
                || text.contains("unauthorized")
                || text.contains("not login")
                || text.contains("login again")
                || text.contains("re-login")
                || text.contains("relogin")
                || text.contains("session invalid")
                || text.contains("invalid session");
    }

    /**
     * Endpoints that change vehicle state. A rejection on one of these is
     * reported, never retried: the command may already have reached the car, so
     * re-sending could double-execute a lock, unlock or climate start.
     */
    static boolean isMutatingEndpoint(String endpoint) {
        if (endpoint == null) return false;
        return endpoint.contains("/control/remoteControl")
                || endpoint.contains("/control/smartCharge/change")
                || endpoint.contains("/control/smartCharge/saveOrUpdate");
    }

    /**
     * Stop trusting the current tokens. The next {@link #ensureSession()} mints
     * new ones, so recovery no longer waits for the configured TTL to elapse.
     */
    private void invalidateSession(String reason) {
        boolean hadSession = session != null;
        session = null;
        verifiedVins.clear();
        if (hadSession) {
            logger.warn("BYD Cloud rejected the session token (" + reason
                    + ") — signing in again on the next request");
        }
    }

    // ── Vehicle List ────────────────────────────────────────────────────

    /**
     * Fetch all vehicles and return the first VIN.
     */
    public String fetchFirstVin() throws IOException {
        String[] result = fetchFirstVinAndEnergyType();
        return result[0];
    }

    /**
     * Fetch all vehicles and return [VIN, energyType].
     */
    public String[] fetchFirstVinAndEnergyType() throws IOException {
        JSONArray list = fetchVehicleList();

        for (int i = 0; i < list.length(); i++) {
            JSONObject vehicle = list.optJSONObject(i);
            if (vehicle != null) {
                String vin = vehicle.optString("vin", "");
                if (!vin.isEmpty()) {
                    String energyType = vehicle.optString("energyType", "");
                    logger.info("Found vehicle: VIN=***" + vin.substring(Math.max(0, vin.length() - 4))
                            + " energyType=" + energyType);
                    return new String[]{vin, energyType};
                }
            }
        }

        throw new IOException("No vehicle with VIN found");
    }

    public JSONArray fetchVehicleList() throws IOException {
        BydCloudSession s = ensureSession();
        boolean cn = config.isChinaRegion();
        String endpoint = cn ? "/app/auth/getAllListByUserId" : "/app/account/getAllListByUserId";

        JSONObject response = postVehicleList(endpoint, System.currentTimeMillis(), s, cn);
        if (isSessionRejection(response)) {
            // postVehicleList already dropped the dead tokens; the list read is
            // safe to repeat with a token minted just now.
            s = ensureSession();
            response = postVehicleList(endpoint, System.currentTimeMillis(), s, cn);
        }

        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            throw new IOException("Vehicle list failed: code=" + code);
        }

        String respondDataHex = response.optString("respondData", "");
        if (respondDataHex.isEmpty()) {
            throw new IOException("Vehicle list: empty respondData");
        }

        // respondData is encrypted with MD5(encryToken) of the session that sent
        // the request, so keep using the one that produced this response.
        String plain = BydCryptoUtils.aesDecryptUtf8(respondDataHex, s.contentKey());
        plain = plain.trim();

        JSONArray list = null;
        try {
            list = new JSONArray(plain);
        } catch (Exception e) {
            try {
                JSONObject obj = new JSONObject(plain);
                list = obj.optJSONArray("diLinkAutoInfoList");
                if (list == null) list = obj.optJSONArray("autoInfoList");
                if (list == null) list = obj.optJSONArray("vehicleList");
                if (list == null) list = obj.optJSONArray("list");
                if (list == null) list = obj.optJSONArray("data");
            } catch (Exception e2) {
                throw new IOException("Could not parse vehicle list response");
            }
        }

        if (list == null || list.length() == 0) {
            throw new IOException("No vehicles found on account");
        }

        for (int i = 0; i < list.length(); i++) {
            JSONObject v = list.optJSONObject(i);
            if (v != null) {
                String vin = v.optString("vin", "");
                if (!vin.isEmpty()) {
                    boolean isGuest = !v.optString("empowerId", "").trim().isEmpty()
                            || v.optInt("empowerType", 0) < 0;
                    guestVinMap.put(vin, isGuest);
                }
            }
        }

        return list;
    }

    /** Return cached capability data when it still belongs to {@code vin}. */
    public CloudCapabilities getCachedCloudCapabilities(String vin) {
        if (vin == null || vin.isEmpty()) return null;
        CloudCapabilities cached = cloudCapabilitiesByVin.get(vin);
        if (cached == null || !cached.isForVin(vin)) return null;
        if (System.currentTimeMillis() - cached.getFetchedAtMs() > CAPABILITY_CACHE_TTL_MS) {
            cloudCapabilitiesByVin.remove(vin, cached);
            return null;
        }
        return cached;
    }

    /**
     * Fetch BYD's per-VIN cloud command configuration before a router-managed
     * cloud feature is dispatched. A discovery failure leaves SDK-first
     * controls local-only for that attempt and blocks cloud-only controls.
     */
    public synchronized CloudCapabilities fetchCloudCapabilities(String vin) throws IOException {
        CloudCapabilities cached = getCachedCloudCapabilities(vin);
        if (cached != null) return cached;
        if (vin == null || vin.isEmpty()) throw new IOException("vin required");

        JSONObject vehicle = null;
        try {
            JSONArray vehicles = fetchVehicleList();
            for (int i = 0; i < vehicles.length(); i++) {
                JSONObject candidate = vehicles.optJSONObject(i);
                if (candidate != null && vin.equals(candidate.optString("vin", ""))) {
                    vehicle = candidate;
                    break;
                }
            }
        } catch (IOException e) {
            // getLatestConfig still gives the coarse function gate. For
            // OPENWINDOW, pyBYD intentionally falls back to function 1026 when
            // vehicleFunLearnInfo is unavailable; an explicit returned 0/0 is
            // still honored by CloudCapabilities.
            logger.info("Capability vehicle metadata unavailable: " + e.getMessage());
        }

        BydCloudSession s = ensureSession();
        long nowMs = System.currentTimeMillis();
        JSONObject inner = buildInner(nowMs);
        try {
            inner.put("appConfigVersion", "2");
            inner.put("terminalType", "0");
            JSONArray vinList = new JSONArray();
            vinList.put(vin);
            inner.put("vinList", vinList.toString());
        } catch (Exception e) {
            throw new IOException("Failed to build latest-config request", e);
        }
        TokenEnvelope env = buildTokenOuterEnvelope(nowMs, s, inner);
        JSONObject response = postAccountSecure("/vehicle/vehicleswitch/getLatestConfig", env.outer);
        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            throw new IOException("Latest-config fetch failed: code=" + code + " "
                    + response.optString("message", ""));
        }
        JSONObject decoded = decodeRespondData(response, env.contentKey);
        if (decoded == null) throw new IOException("Latest-config response was empty");
        JSONObject perVin = decoded.optJSONObject(vin);
        if (perVin == null) {
            throw new IOException("Latest-config response missing requested VIN");
        }
        CloudCapabilities parsed = CloudCapabilities.fromResponses(
                vin, perVin, vehicle, System.currentTimeMillis());
        cloudCapabilitiesByVin.put(vin, parsed);
        logger.info("Cloud window-vent gate: " + parsed.windowVentGateSummary());
        return parsed;
    }

    // ── Control PIN Verification ────────────────────────────────────────

    /**
     * Verify the control PIN. Must be called once before remote commands.
     */
    /** True once {@link #verifyControlPassword(String)} has succeeded this session. */
    public boolean isControlPasswordVerified() {
        return !verifiedVins.isEmpty();
    }

    /** True once the control PIN was verified for this VIN in the current session. */
    public boolean isControlPasswordVerified(String vin) {
        return vin != null && verifiedVins.contains(vin);
    }

    public void verifyControlPassword(String vin) throws IOException {
        // Idempotent — once we've verified the PIN for this car this session, every subsequent
        // /control/remoteControl call piggybacks on the same verification flag.
        // Re-posting wastes a round-trip and adds 2-4s of latency to every command.
        if (vin != null && !vin.isEmpty() && verifiedVins.contains(vin)) return;

        JSONObject response = postVerifyControlPassword(vin, ensureSession());
        if (isSessionRejection(response)) {
            // A PIN check changes nothing on the car, so absorbing a dead token
            // here is safe: the command that follows runs with a fresh session.
            invalidateSession("verifyControlPassword code=" + response.optString("code", "?"));
            response = postVerifyControlPassword(vin, ensureSession());
        }

        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            String msg = response.optString("message", "");
            throw new IOException("Control PIN verification failed: code=" + code + " " + msg);
        }

        if (vin != null && !vin.isEmpty()) {
            verifiedVins.add(vin);
        }
        logger.info("Control PIN verified for VIN=***" + vin.substring(Math.max(0, vin.length() - 4)));
    }

    private JSONObject postVerifyControlPassword(String vin, BydCloudSession s) throws IOException {
        long nowMs = System.currentTimeMillis();

        JSONObject inner = new JSONObject();
        try {
            inner.put("commandPwd", config.commandPwd);
            inner.put("deviceType", "0");
            inner.put("functionType", "remoteControl");
            inner.put("imeiMD5", config.imeiMd5);
            inner.put("networkType", "wifi");
            inner.put("random", BydCryptoUtils.randomHex16());
            inner.put("timeStamp", String.valueOf(nowMs));
            inner.put("version", config.appInnerVersion);
            inner.put("vin", vin);
        } catch (Exception e) {
            throw new IOException("Failed to build verify request", e);
        }

        TokenEnvelope env = buildTokenOuterEnvelope(nowMs, s, inner);
        return transport.postSecure(
                "/vehicle/vehicleswitch/verifyControlPassword", env.outer);
    }

    // ── Remote Commands ─────────────────────────────────────────────────

    /**
     * Flash the vehicle's lights.
     */
    public boolean flashLights(String vin) throws IOException {
        return executeRemoteCommand(vin, "FLASHLIGHTNOWHISTLE", true);
    }

    /**
     * Flash lights without waiting for result polling.
     */
    public boolean flashLightsNoWait(String vin) throws IOException {
        return executeRemoteCommand(vin, "FLASHLIGHTNOWHISTLE", false);
    }

    /**
     * Find car (horn + lights).
     */
    public boolean findCar(String vin) throws IOException {
        return executeRemoteCommand(vin, "FINDCAR", true);
    }

    /**
     * Find car without waiting for result polling.
     */
    public boolean findCarNoWait(String vin) throws IOException {
        return executeRemoteCommand(vin, "FINDCAR", false);
    }

    /**
     * Lock the vehicle.
     */
    public boolean lock(String vin) throws IOException {
        return executeRemoteCommand(vin, "LOCKDOOR", true);
    }

    /**
     * Unlock the vehicle.
     */
    public boolean unlock(String vin) throws IOException {
        return executeRemoteCommand(vin, "OPENDOOR", true);
    }

    /**
     * Start remote AC with target temp and 20-minute default timer.
     */
    public boolean startClimate(String vin, double tempCelsius) throws IOException {
        return startClimate(vin, tempCelsius, 20);
    }

    /**
     * Start remote AC with target temp and explicit session timer (10, 15, 20, 25, or 30 min).
     * BYD OPENAIR: temperature applies to driver+copilot, cycle_mode=2 (auto),
     * remote_mode=4 (cool/heat auto), time_span=1..5 (10..30 min).
     */
    public boolean startClimate(String vin, double tempCelsius, int durationMinutes) throws IOException {
        int duration = normalizeClimateDurationMinutes(durationMinutes);
        CloudCapabilities cached = getCachedCloudCapabilities(vin);
        if (cached != null && cached.isElectricAc()) {
            int raw = (int) Math.round(tempCelsius);
            int gear = raw <= 9 ? Math.max(1, raw) : Math.max(1, Math.min(9, raw - 14));
            return startElectricClimate(vin, gear, 4, 2, duration);
        }
        return executeRemoteCommand(vin, "OPENAIR", climateStartParams(tempCelsius, duration), true).success;
    }

    /**
     * Start electric/manual AC (EleAir, airType=1, no Celsius thermostat) using a
     * temperature gear (1..9, cold to warm) and fan wind level (1..7).
     */
    public boolean startElectricClimate(String vin, int tempGear, int windLevel) throws IOException {
        return startElectricClimate(vin, tempGear, windLevel, 2, 20);
    }

    /**
     * Start electric/manual AC (EleAir, airType=1, no Celsius thermostat) using a
     * temperature gear (1..9), fan wind level (1..7), and vent windMode (1=Body, 2=Body+Feet, 3=Feet).
     */
    public boolean startElectricClimate(String vin, int tempGear, int windLevel, int windMode) throws IOException {
        return startElectricClimate(vin, tempGear, windLevel, windMode, 20);
    }

    /**
     * Start electric/manual AC (EleAir, airType=1, no Celsius thermostat) with explicit
     * timer duration (10, 15, 20, 25, or 30 minutes).
     */
    public boolean startElectricClimate(
            String vin, int tempGear, int windLevel, int windMode, int durationMinutes) throws IOException {
        int duration = normalizeClimateDurationMinutes(durationMinutes);
        return executeRemoteCommand(
                vin, "OPENAIR", climateStartElectricParams(tempGear, windLevel, windMode, duration), true).success;
    }

    private static int normalizeClimateDurationMinutes(int durationMinutes) {
        if (durationMinutes == 10 || durationMinutes == 15 || durationMinutes == 20
                || durationMinutes == 25 || durationMinutes == 30) {
            return durationMinutes;
        }
        return 20;
    }

    /**
     * Stop remote AC.
     */
    public boolean stopClimate(String vin) throws IOException {
        return executeRemoteCommand(vin, "CLOSEAIR", null, true).success;
    }

    /**
     * Close all four windows.
     */
    public boolean closeAllWindows(String vin) throws IOException {
        return executeRemoteCommand(vin, "CLOSEWINDOW", null, true).success;
    }

    /** Cloud OPENWINDOW only cracks all windows for ventilation; it is not a full-open command. */
    public boolean ventAllWindows(String vin) throws IOException {
        return executeRemoteCommand(vin, "OPENWINDOW", null, true).success;
    }

    /**
     * Toggle traction battery preconditioning heat.
     * BATTERYHEAT: batteryHeatSwitch=1 enables, 0 disables.
     */
    public boolean setBatteryHeat(String vin, boolean on) throws IOException {
        JSONObject extra = new JSONObject();
        try {
            extra.put("batteryHeatSwitch", on ? 1 : 0);
        } catch (Exception e) {
            throw new IOException("Failed to build BATTERYHEAT params", e);
        }
        return executeRemoteCommand(vin, "BATTERYHEAT", extra, true).success;
    }

    /** Build pyBYD-compatible OPENAIR controlParamsMap with the OEM default 20-minute session. */
    public static JSONObject climateStartParams(double tempCelsius) throws IOException {
        return climateStartParams(tempCelsius, 20);
    }

    /**
     * Build pyBYD-compatible OPENAIR controlParamsMap.
     *
     * <p>The remote app exposes five fixed session lengths. Keep that discrete BYD
     * wire contract rather than accepting a minute count that would be rounded or ignored.
     */
    public static JSONObject climateStartParams(double tempCelsius, int durationMinutes)
            throws IOException {
        int celsius = (int) Math.round(Math.max(15, Math.min(31, tempCelsius)));
        int rawTemp = celsius - 14; // BYD raw HVAC scale: 15C=1 .. 31C=17
        int timeSpan = climateDurationToTimeSpan(durationMinutes);
        JSONObject params = new JSONObject();
        try {
            params.put("mainSettingTemp", rawTemp);
            params.put("copilotSettingTemp", rawTemp);
            params.put("cycleMode", 2);
            params.put("timeSpan", timeSpan);
            params.put("remoteMode", 4);
            params.put("airAccuracy", 1);
            params.put("airConditioningMode", 1);
            params.put("airSet", JSONObject.NULL);
        } catch (Exception e) {
            throw new IOException("Failed to build OPENAIR control parameters", e);
        }
        return params;
    }

    /**
     * Build remote OPENAIR parameters for manual/electric AC vehicles without
     * automatic Celsius climate control (airType == 1, EleAir).
     */
    public static JSONObject climateStartElectricParams(int tempGear, int windLevel)
            throws IOException {
        return climateStartElectricParams(tempGear, windLevel, 20);
    }

    /**
     * Build remote OPENAIR parameters for manual/electric AC vehicles (e.g. Atto 1 / Seagull):
     * remoteMode=5, airConditioningMode=2, temp gear 1..9, fan windLevel 1..7, acSwitch=2.
     */
    public static JSONObject climateStartElectricParams(
            int tempGear, int windLevel, int durationMinutes) throws IOException {
        return climateStartElectricParams(tempGear, windLevel, 2, durationMinutes);
    }

    /**
     * Build remote OPENAIR parameters for manual/electric AC vehicles (e.g. Atto 1 / Seagull):
     * remoteMode=5, airConditioningMode=2, temp gear 1..9, fan windLevel 1..7,
     * windMode (1=Body, 2=Body+Feet, 3=Feet), acSwitch=2.
     */
    public static JSONObject climateStartElectricParams(
            int tempGear, int windLevel, int windMode, int durationMinutes) throws IOException {
        int gear = Math.max(1, Math.min(9, tempGear));
        int fan = windLevel <= 0 ? 4 : Math.max(1, Math.min(7, windLevel));
        int vent = windMode <= 0 ? 1 : Math.max(1, Math.min(5, windMode));
        int timeSpan = climateDurationToTimeSpan(durationMinutes);
        JSONObject params = new JSONObject();
        try {
            params.put("mainSettingTemp", gear);
            params.put("copilotSettingTemp", gear);
            params.put("cycleMode", 2);
            params.put("timeSpan", timeSpan);
            params.put("remoteMode", 5);
            params.put("windLevel", fan);
            params.put("windMode", vent);
            params.put("acSwitch", 2);
            params.put("airAccuracy", 1);
            params.put("airConditioningMode", 2);
            params.put("airSet", JSONObject.NULL);
        } catch (Exception e) {
            throw new IOException("Failed to build electric OPENAIR control parameters", e);
        }
        return params;
    }

    /**
     * Build a pyBYD-compatible BOOKINGAIR payload.
     *
     * <p>{@code remoteMode}: 1=create, 2=modify, 3=remove. The cloud expects the
     * normal HVAC defaults even for a removal, while temperature/time-span are meaningful only
     * for create/modify.
     */
    public static JSONObject climateScheduleParams(int remoteMode, Long bookingId,
                                                    Long bookingTimeSeconds,
                                                    Double tempCelsius,
                                                    Integer durationMinutes)
            throws IOException {
        if (remoteMode < 1 || remoteMode > 3) {
            throw new IOException("BOOKINGAIR remoteMode must be 1, 2, or 3");
        }
        if ((remoteMode == 2 || remoteMode == 3)
                && (bookingId == null || bookingId.longValue() <= 0L)) {
            throw new IOException("BOOKINGAIR modify/remove requires bookingId");
        }
        if (remoteMode != 3 && (bookingTimeSeconds == null
                || bookingTimeSeconds.longValue() <= 0L)) {
            throw new IOException("BOOKINGAIR create/modify requires bookingTime");
        }
        int timeSpan = 0;
        if (remoteMode != 3) {
            if (tempCelsius == null) throw new IOException("BOOKINGAIR temperature is required");
            if (durationMinutes == null) throw new IOException("BOOKINGAIR duration is required");
            timeSpan = climateDurationToTimeSpan(durationMinutes.intValue());
        }
        try {
            JSONObject params = new JSONObject();
            // ClimateScheduleParams inherits these defaults from ClimateStartParams.
            params.put("cycleMode", 2);
            params.put("remoteMode", remoteMode);
            params.put("airAccuracy", 1);
            params.put("airConditioningMode", 1);
            params.put("acSwitch", 0);
            if (bookingId != null) params.put("bookingId", bookingId.longValue());
            if (bookingTimeSeconds != null) params.put("bookingTime", bookingTimeSeconds.longValue());
            if (remoteMode != 3) {
                int celsius = (int) Math.round(tempCelsius.doubleValue());
                if (celsius < 15 || celsius > 31) {
                    throw new IOException("BOOKINGAIR temperature must be 15..31 C");
                }
                int rawTemp = celsius - 14;
                params.put("mainSettingTemp", rawTemp);
                params.put("copilotSettingTemp", rawTemp);
                params.put("timeSpan", timeSpan);
            }
            return params;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to build BOOKINGAIR control parameters", e);
        }
    }

    private static int climateDurationToTimeSpan(int durationMinutes) throws IOException {
        switch (durationMinutes) {
            case 10: return 1;
            case 15: return 2;
            case 20: return 3;
            case 25: return 4;
            case 30: return 5;
            default: throw new IOException("BOOKINGAIR duration must be 10, 15, 20, 25, or 30 minutes");
        }
    }

    /**
     * Read BOOKINGAIR entries. The endpoint can return an empty object despite an existing booking,
     * so callers must treat an empty response as "none reported", not a deletion confirmation.
     */
    public JSONObject fetchClimateBookingList(String vin) throws IOException {
        BydCloudSession session = ensureSession();
        long nowMs = System.currentTimeMillis();
        JSONObject inner = buildInner(nowMs);
        try {
            inner.put("vin", vin);
        } catch (Exception e) {
            throw new IOException("Failed to build BOOKINGAIR list request", e);
        }
        TokenEnvelope env = buildTokenOuterEnvelope(nowMs, session, inner);
        JSONObject response = postAccountSecure("/control/getBookingList", env.outer);
        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            throw new IOException("BOOKINGAIR list failed: code=" + code
                    + " message=" + response.optString("message", ""));
        }
        String respondData = response.optString("respondData", "");
        if (respondData.isEmpty()) return new JSONObject();
        try {
            return BydCloudTransport.decryptRespondData(respondData, env.contentKey);
        } catch (Exception e) {
            throw new IOException("Failed to decode BOOKINGAIR list response", e);
        }
    }

    /**
     * Set seat heating/ventilation via cloud (commandType VENTILATIONHEATING).
     *
     * <p>BYD's cloud command requires sending the FULL seat-climate snapshot in
     * one POST — there's no "just change one seat" variant. We pass the current
     * state of all known seats (driver+passenger heat+vent), zero out unknown
     * surfaces (rear seats, steering wheel), and let the BMS apply the diff.
     *
     * <p>Level scale is INVERTED on the wire vs. our 0..2 UI convention:
     * <ul>
     *   <li>UI 0 (off) → wire 3</li>
     *   <li>UI 1 (low) → wire 2</li>
     *   <li>UI 2 (high) → wire 1</li>
     *   <li>0 = "not applicable / feature absent" — used for seats we don't track</li>
     * </ul>
     *
     * @param chairType "1"=driver changed, "2"=copilot, "5"=steering wheel
     */
    public boolean setSeatClimate(String vin, String chairType,
                                   int driverHeatUi, int driverVentUi,
                                   int passengerHeatUi, int passengerVentUi) throws IOException {
        // Retained for callers built before the router supplied a confirmed
        // steering-wheel state. New routed calls must use the overload below:
        // wire value 3 is an explicit steering-wheel OFF command.
        return setSeatClimate(vin, chairType, driverHeatUi, driverVentUi,
                passengerHeatUi, passengerVentUi, 3);
    }

    /**
     * Send a complete, state-preserving front-seat command. The steering-wheel
     * field is also part of BYD's composite payload, so it must be a known wire
     * state (1=on or 3=off), never an assumed default.
     */
    public boolean setSeatClimate(String vin, String chairType,
                                   int driverHeatUi, int driverVentUi,
                                   int passengerHeatUi, int passengerVentUi,
                                   int steeringWheelHeatWireState) throws IOException {
        driverHeatUi = normalizeLegacyUiSeatLevel(driverHeatUi);
        driverVentUi = normalizeLegacyUiSeatLevel(driverVentUi);
        passengerHeatUi = normalizeLegacyUiSeatLevel(passengerHeatUi);
        passengerVentUi = normalizeLegacyUiSeatLevel(passengerVentUi);
        if (!isUiSeatLevel(driverHeatUi) || !isUiSeatLevel(driverVentUi)
                || !isUiSeatLevel(passengerHeatUi) || !isUiSeatLevel(passengerVentUi)) {
            throw new IOException("Seat climate levels must be 0=off, 1=low, or 2=high");
        }
        JSONObject extra = seatClimateParams(chairType, driverHeatUi, driverVentUi,
                passengerHeatUi, passengerVentUi, steeringWheelHeatWireState);
        logger.info("VENTILATIONHEATING request extra=" + extra.toString());
        return executeRemoteCommand(vin, "VENTILATIONHEATING", extra, true).success;
    }

    /**
     * Build pyBYD-compatible VENTILATIONHEATING parameters. BYD's current
     * API model declares the level and mode fields as JSON numbers; only
     * chairType is a string selector.
     */
    static JSONObject seatClimateParams(String chairType,
                                        int driverHeatUi, int driverVentUi,
                                        int passengerHeatUi, int passengerVentUi) throws IOException {
        return seatClimateParams(chairType, driverHeatUi, driverVentUi,
                passengerHeatUi, passengerVentUi, 3);
    }

    static JSONObject seatClimateParams(String chairType,
                                        int driverHeatUi, int driverVentUi,
                                        int passengerHeatUi, int passengerVentUi,
                                        int steeringWheelHeatWireState) throws IOException {
        if (!isUiSeatLevel(driverHeatUi) || !isUiSeatLevel(driverVentUi)
                || !isUiSeatLevel(passengerHeatUi) || !isUiSeatLevel(passengerVentUi)) {
            throw new IOException("Seat climate levels must be 0=off, 1=low, or 2=high");
        }
        if (steeringWheelHeatWireState != 1 && steeringWheelHeatWireState != 3) {
            throw new IOException("Steering wheel heat must be a known wire state (1=on or 3=off)");
        }
        JSONObject extra = new JSONObject();
        try {
            extra.put("chairType", chairType);
            extra.put("remoteMode", 1);
            extra.put("mainHeat", uiToWireSeatLevel(driverHeatUi));
            extra.put("mainVentilation", uiToWireSeatLevel(driverVentUi));
            extra.put("copilotHeat", uiToWireSeatLevel(passengerHeatUi));
            extra.put("copilotVentilation", uiToWireSeatLevel(passengerVentUi));
            // Rear seats are not locally modeled. Zero is the documented
            // no-data/no-action value for those fields. Steering-wheel heat
            // differs: 3 explicitly turns it off, so its known current value
            // is supplied by the router above.
            extra.put("lrSeatHeatState", 0);
            extra.put("lrSeatVentilationState", 0);
            extra.put("lrThirdHeatState", 0);
            extra.put("lrThirdVentilationState", 0);
            extra.put("rrSeatHeatState", 0);
            extra.put("rrSeatVentilationState", 0);
            extra.put("rrThirdHeatState", 0);
            extra.put("rrThirdVentilationState", 0);
            extra.put("steeringWheelHeatState", steeringWheelHeatWireState);
        } catch (Exception e) {
            throw new IOException("Failed to build VENTILATIONHEATING params", e);
        }
        return extra;
    }

    /**
     * Translate UI level (0=off, 1=low, 2=high) to BYD wire level
     * (3=off, 2=low, 1=high). Legacy local level 3 is accepted as high.
     */
    static int uiToWireSeatLevel(int uiLevel) {
        switch (uiLevel) {
            case 0: return 3;  // off
            case 1: return 2;  // low
            case 2:
            case 3: return 1;  // high; 3 is the legacy local four-level "high"
            default: throw new IllegalArgumentException("Invalid seat climate level: " + uiLevel);
        }
    }

    private static int normalizeLegacyUiSeatLevel(int uiLevel) {
        return uiLevel == 3 ? 2 : uiLevel;
    }

    private static boolean isUiSeatLevel(int uiLevel) {
        return uiLevel >= 0 && uiLevel <= 2;
    }

    // ── Smart Charging ──────────────────────────────────────────────────
    // Smart-charge endpoints are config writes, not /control/remoteControl
    // commands. They use the same token-envelope path as data fetches and do
    // NOT require commandPwd. Schedule and immediate-charge writes do require
    // a changeResult terminal confirmation.

    /**
     * BYD response code 1001 has overloaded semantics — pyBYD documents this
     * in `_api/control.py:171-172`:
     *   - For data-fetch endpoints: "endpoint not supported on this region/account"
     *   - For write/command endpoints: "generic server-side rejection of the request"
     * We only treat 1001 as "unsupported" on read paths (homePage). On writes
     * (changeChargeStatue, saveOrUpdate, /control/remoteControl) it just means
     * the request was rejected — could be bad payload, missing pre-condition,
     * server-side state issue, etc. — and must surface as a normal failure.
     */
    private static final String CLOUD_CODE_ENDPOINT_NOT_SUPPORTED = "1001";
    /** Smart-charge write accepted by the cloud but the vehicle is currently unreachable. */
    private static final String CLOUD_CODE_VEHICLE_UNREACHABLE = "6002";

    /** Thrown only when a READ endpoint reports 1001 (genuine "not supported on this region/account"). */
    public static final class SmartChargeNotSupportedException extends IOException {
        public SmartChargeNotSupportedException(String msg) { super(msg); }
    }

    /** A retryable smart-charge write failure; callers must not retry physical commands for us. */
    public static final class SmartChargeVehicleUnreachableException extends IOException {
        public SmartChargeVehicleUnreachableException(String operation, String message) {
            super(operation + ": vehicle unreachable (BYD cloud code 6002)"
                    + (message == null || message.isEmpty() ? "" : ": " + message));
        }
    }

    /**
     * Toggle smart charging on/off via cloud.
     * Endpoint: /control/smartCharge/changeChargeStatue
     * Field: smartChargeSwitch="1"|"0". This is the schedule master switch,
     * not the unsupported "stop charging now" operation.
     */
    public boolean toggleSmartCharging(String vin, boolean enable) throws IOException {
        BydCloudSession s = ensureSession();
        long nowMs = System.currentTimeMillis();
        JSONObject inner = buildInner(nowMs);
        try {
            inner.put("vin", vin);
            inner.put("smartChargeSwitch", enable ? "1" : "0");
        } catch (Exception e) {
            throw new IOException("Failed to build smartCharge toggle request", e);
        }
        logger.info("smartCharge toggle request inner=" + redactVin(inner));
        TokenEnvelope env = buildTokenOuterEnvelope(nowMs, s, inner);
        JSONObject response = postAccountSecure("/control/smartCharge/changeChargeStatue", env.outer);
        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            String msg = response.optString("message", "");
            logger.warn("smartCharge toggle failed: code=" + code + " message=" + msg);
            if (CLOUD_CODE_VEHICLE_UNREACHABLE.equals(code)) {
                throw new SmartChargeVehicleUnreachableException("smartCharge toggle", msg);
            }
            // 1001 on write endpoints = generic rejection, NOT "unsupported".
            return false;
        }
        // The outer ACK only proves receipt. Confirm the master switch from
        // homePage before updating cache or reporting success.
        for (int attempt = 0; attempt < SMART_CHARGE_CONFIRM_ATTEMPTS; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new IOException("smartCharge toggle cancelled");
            }
            try {
                JSONObject homePage = fetchSmartChargingStatus(vin);
                Boolean effective = SmartChargeCache.cloudEnabled(homePage);
                if (effective != null && effective.booleanValue() == enable) {
                    // A confirmed toggle supersedes a prior schedule save's
                    // propagation grace. Otherwise a recent save can reject
                    // this confirmed enabled-state change for two minutes.
                    SmartChargeCache.confirmEnabled(vin, enable);
                    SmartChargeCache.updateFromCloud(vin, homePage);
                    return true;
                }
            } catch (IOException e) {
                logger.info("smartCharge toggle confirmation read failed: " + e.getMessage());
            }
            if (attempt < SMART_CHARGE_CONFIRM_ATTEMPTS - 1) {
                try {
                    Thread.sleep(SMART_CHARGE_CONFIRM_SLEEP_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("smartCharge toggle cancelled", e);
                }
            }
        }
        logger.warn("smartCharge toggle was acknowledged but homePage did not confirm enabled=" + enable);
        return false;
    }

    /**
     * Start charging now. The cloud's status="0" counterpart is not exposed:
     * it can report success while leaving the vehicle charging.
     */
    public boolean startChargingNow(String vin) throws IOException {
        BydCloudSession s = ensureSession();
        long nowMs = System.currentTimeMillis();
        JSONObject inner = buildInner(nowMs);
        try {
            inner.put("vin", vin);
            inner.put("timeZone", "");
            inner.put("status", "1");
        } catch (Exception e) {
            throw new IOException("Failed to build immediate-charge request", e);
        }
        TokenEnvelope env = buildTokenOuterEnvelope(nowMs, s, inner);
        JSONObject response = postAccountSecure("/control/smartCharge/changeChargeStatue", env.outer);
        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            String msg = response.optString("message", "");
            logger.warn("Immediate charge start failed: code=" + code + " message=" + msg);
            if (CLOUD_CODE_VEHICLE_UNREACHABLE.equals(code)) {
                throw new SmartChargeVehicleUnreachableException("immediate charge start", msg);
            }
            return false;
        }
        String requestSerial = extractRequestSerial(response, env.contentKey);
        boolean confirmed = false;
        JSONObject homePage = null;
        if (requestSerial != null) {
            SmartChargePollOutcome outcome;
            try {
                outcome = pollSmartChargeResult(vin, requestSerial,
                        IMMEDIATE_CHARGE_START_POLL_ATTEMPTS,
                        IMMEDIATE_CHARGE_START_POLL_SLEEP_MS);
            } catch (IOException pollFailure) {
                logger.info("Immediate charge start changeResult poll failed; checking homePage: "
                        + pollFailure.getMessage());
                outcome = SmartChargePollOutcome.PENDING;
            }
            if (outcome == SmartChargePollOutcome.FAILURE) {
                return false;
            }
            confirmed = outcome == SmartChargePollOutcome.SUCCESS;
        } else {
            logger.warn("Immediate charge start accepted without requestSerial; checking homePage");
        }
        if (!confirmed) {
            try {
                homePage = fetchSmartChargingStatus(vin);
                confirmed = homePageConfirmsChargeStarted(homePage);
            } catch (Exception e) {
                logger.info("Immediate charge start homePage confirmation failed: " + e.getMessage());
                return false;
            }
        }
        if (confirmed) {
            try {
                if (homePage == null) homePage = fetchSmartChargingStatus(vin);
                SmartChargeCache.updateFromCloud(vin, homePage);
            } catch (Exception e) {
                logger.info("Immediate charge start confirmed; smart-charge refresh failed: " + e.getMessage());
            }
        }
        return confirmed;
    }

    /**
     * True only when smartCharge homePage reports active charging ({@code chargingState=1}).
     * A connected plug ({@code connectState=1}) alone does not mean charging has started.
     */
    static boolean homePageConfirmsChargeStarted(JSONObject homePage) {
        if (homePage == null) return false;
        JSONObject source = homePage;
        if (!source.has("chargingState") && !source.has("connectState")) {
            source = homePage.optJSONObject("data");
            if (source == null) return false;
        }
        int chargingState = source.has("chargingState") && !source.isNull("chargingState")
                ? source.optInt("chargingState", -1) : -1;
        return chargingState == 1;
    }

    /**
     * Best-effort decryption of `respondData` for diagnostic logging. Returns the
     * decrypted JSON as a string, or a placeholder describing why we couldn't
     * decode it. Never throws — used in failure paths where we already have an
     * error and just want extra context.
     */
    private static String decodeRespondDataSafe(JSONObject response, String contentKey) {
        try {
            String hex = response.optString("respondData", "");
            if (hex.isEmpty()) return "<empty>";
            return BydCryptoUtils.aesDecryptUtf8(hex, contentKey);
        } catch (Exception e) {
            return "<decrypt-failed:" + e.getMessage() + ">";
        }
    }

    /** Mirror an inner request for logging with VIN redacted. */
    private static JSONObject redactVin(JSONObject src) {
        try {
            JSONObject copy = new JSONObject(src.toString());
            if (copy.has("vin")) {
                String v = copy.optString("vin", "");
                if (v.length() > 4) copy.put("vin", "***" + v.substring(v.length() - 4));
            }
            return copy;
        } catch (Exception e) {
            return src;
        }
    }

    /**
     * Save the smart-charging schedule (window + repeat + on/off).
     * Endpoint: /control/smartCharge/saveOrUpdate
     *
     * <p>Wire payload mirrors pyBYD's {@code trigger_save_charging_schedule}:
     * <pre>
     *   startChargeTime: "HH:MM"
     *   endChargeTime:   "HH:MM" or sentinel "full"
     *   chargeWay:       "s" one-shot | "e" every day | "0,1,2,3,4" weekday list (Mon=0)
     *   status:          "1" enabled | "0" disabled
     *   timeZone:        "" (always empty)
     * </pre>
     *
     * <p>The save endpoint is asynchronous — a successful POST returns a
     * {@code requestSerial} that must be polled against
     * {@code /control/smartCharge/changeResult} until {@code res != 1}. This
     * helper drives the trigger leg and the polling loop, returning true only
     * once the cloud reports terminal success ({@code res == 2}).
     */
    public boolean saveChargingSchedule(String vin,
                                         String startChargeTime,
                                         String endChargeTime,
                                         String chargeWay,
                                         boolean enabled) throws IOException {
        if (vin == null || vin.isEmpty()) throw new IOException("vin required");
        if (startChargeTime == null || !startChargeTime.matches("\\d{2}:\\d{2}")) {
            throw new IOException("startChargeTime must be HH:MM, got: " + startChargeTime);
        }
        if (endChargeTime == null
                || (!endChargeTime.equals("full") && !endChargeTime.matches("\\d{2}:\\d{2}"))) {
            throw new IOException("endChargeTime must be HH:MM or 'full', got: " + endChargeTime);
        }
        if (chargeWay == null || chargeWay.isEmpty()) {
            throw new IOException("chargeWay required");
        }

        BydCloudSession s = ensureSession();
        long nowMs = System.currentTimeMillis();
        JSONObject inner = buildInner(nowMs);
        try {
            inner.put("vin", vin);
            inner.put("startChargeTime", startChargeTime);
            inner.put("endChargeTime", endChargeTime);
            inner.put("chargeWay", chargeWay);
            inner.put("status", enabled ? "1" : "0");
            inner.put("timeZone", "");
        } catch (Exception e) {
            throw new IOException("Failed to build smartCharge save request", e);
        }
        logger.info("smartCharge save request inner=" + redactVin(inner));
        TokenEnvelope env = buildTokenOuterEnvelope(nowMs, s, inner);
        JSONObject response = postAccountSecure("/control/smartCharge/saveOrUpdate", env.outer);
        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            String msg = response.optString("message", "");
            String detail = decodeRespondDataSafe(response, env.contentKey);
            logger.warn("smartCharge save failed: code=" + code + " message=" + msg
                    + " respondData=" + detail + " fullResponse=" + response.toString());
            if (CLOUD_CODE_VEHICLE_UNREACHABLE.equals(code)) {
                throw new SmartChargeVehicleUnreachableException("smartCharge save", msg);
            }
            return false;
        }

        String requestSerial = extractRequestSerial(response, env.contentKey);
        if (requestSerial == null || requestSerial.isEmpty()) {
            logger.warn("smartCharge save accepted without requestSerial; cannot confirm completion");
            return false;
        }
        boolean confirmed = pollSmartChargeResult(vin, requestSerial,
                SMART_CHARGE_CONFIRM_ATTEMPTS, SMART_CHARGE_CONFIRM_SLEEP_MS)
                == SmartChargePollOutcome.SUCCESS;
        if (!confirmed) return false;
        SmartChargeCache.setSchedule(vin, startChargeTime, endChargeTime, chargeWay, enabled);
        try {
            JSONObject homePage = fetchSmartChargingStatus(vin);
            if (confirmsSavedSchedule(homePage, startChargeTime, endChargeTime, chargeWay, enabled)) {
                SmartChargeCache.updateFromCloud(vin, homePage);
            } else {
                logger.info("smartCharge save confirmed; homePage has not caught up, preserving confirmed cache");
            }
        } catch (Exception e) {
            logger.info("smartCharge save confirmed; homePage refresh failed: " + e.getMessage());
        }
        return true;
    }

    /** Bounded terminal confirmation for saveOrUpdate and immediate start. */
    private static final int SMART_CHARGE_CONFIRM_ATTEMPTS = 6;
    private static final long SMART_CHARGE_CONFIRM_SLEEP_MS = 2_000L;
    private static final int IMMEDIATE_CHARGE_START_POLL_ATTEMPTS = 10;
    private static final long IMMEDIATE_CHARGE_START_POLL_SLEEP_MS = 3_000L;

    private enum SmartChargePollOutcome {
        SUCCESS,
        FAILURE,
        PENDING
    }

    /** True only once homePage reflects the complete confirmed simple schedule. */
    static boolean confirmsSavedSchedule(JSONObject homePage, String start, String end,
                                         String chargeWay, boolean enabled) {
        JSONObject schedule = new JSONObject();
        try {
            schedule.put("startChargeTime", start);
            schedule.put("endChargeTime", end);
            schedule.put("chargeWay", chargeWay);
            schedule.put("enabled", enabled);
        } catch (Exception ignored) {
            return false;
        }
        return SmartChargeCache.homePageMatchesSchedule(homePage, schedule);
    }

    /**
     * Poll /control/smartCharge/changeResult until res != 1 (terminal).
     * Per pyBYD: res == 2 is success; any other terminal int is failure.
     */
    private SmartChargePollOutcome pollSmartChargeResult(String vin, String requestSerial,
                                                          int attempts, long sleepMs) throws IOException {
        BydCloudSession s = ensureSession();
        // The BYD app typically resolves changeResult within ~5–10s. Callers pass
        // a bounded attempts × sleep budget; for the save path this is kept well
        // under the router's cloud timeout since the result is already accepted.
        for (int attempt = 0; attempt < attempts; attempt++) {
            long nowMs = System.currentTimeMillis();
            JSONObject inner = buildInner(nowMs);
            try {
                inner.put("vin", vin);
                inner.put("requestSerial", requestSerial);
            } catch (Exception e) {
                throw new IOException("Failed to build changeResult request", e);
            }
            TokenEnvelope env = buildTokenOuterEnvelope(nowMs, s, inner);
            JSONObject response = postAccountSecure("/control/smartCharge/changeResult", env.outer);
            String code = response.optString("code", "");
            if (!"0".equals(code)) {
                String msg = response.optString("message", "");
                String detail = decodeRespondDataSafe(response, env.contentKey);
                logger.warn("smartCharge changeResult failed: attempt=" + attempt
                        + " code=" + code + " message=" + msg + " respondData=" + detail);
                return SmartChargePollOutcome.FAILURE;
            }
            JSONObject decoded = decodeRespondData(response, env.contentKey);
            if (decoded == null) {
                logger.info("smartCharge changeResult: empty respondData attempt=" + attempt);
            } else {
                int res = decoded.optInt("res", -1);
                if (res != 1) {
                    boolean success = (res == 2);
                    logger.info("smartCharge changeResult terminal: res=" + res
                            + " success=" + success + " attempts=" + (attempt + 1));
                    return success ? SmartChargePollOutcome.SUCCESS : SmartChargePollOutcome.FAILURE;
                }
            }
            if (attempt < attempts - 1) {
                try {
                    sleepForSmartChargePoll(sleepMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return SmartChargePollOutcome.FAILURE;
                }
            }
        }
        logger.warn("smartCharge changeResult: timed out after " + attempts
                + " polls (requestSerial=" + requestSerial + ")");
        return SmartChargePollOutcome.PENDING;
    }

    /** Decrypt requestSerial from a saveOrUpdate / changeChargeStatue response. */
    private static String extractRequestSerial(JSONObject response, String contentKey) {
        JSONObject decoded = decodeRespondData(response, contentKey);
        if (decoded == null) return null;
        String rs = decoded.optString("requestSerial", "");
        return rs.isEmpty() ? null : rs;
    }

    /** Best-effort respondData decode → JSON. Returns null on failure. */
    private static JSONObject decodeRespondData(JSONObject response, String contentKey) {
        try {
            String hex = response.optString("respondData", "");
            if (hex.isEmpty()) return null;
            return BydCloudTransport.decryptRespondData(hex, contentKey);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Fetch the smart-charging home page (charging-state telemetry).
     * Endpoint: /control/smartCharge/homePage
     *
     * <p>The page also carries smartChargeDto and smartJourneyDto when the
     * account supports scheduled charging.
     */
    public JSONObject fetchSmartChargingStatus(String vin) throws IOException {
        long requestOrder = nextSmartChargeRequestOrder();
        BydCloudSession s = ensureSession();
        long nowMs = System.currentTimeMillis();
        JSONObject inner = buildInner(nowMs);
        try { inner.put("vin", vin); }
        catch (Exception e) { throw new IOException("Failed to build smartCharge fetch request", e); }
        TokenEnvelope env = buildTokenOuterEnvelope(nowMs, s, inner);
        JSONObject response = postAccountSecure("/control/smartCharge/homePage", env.outer);
        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            String msg = response.optString("message", "");
            String detail = decodeRespondDataSafe(response, env.contentKey);
            logger.warn("smartCharge fetch failed: code=" + code + " message=" + msg
                    + " respondData=" + detail);
            if (CLOUD_CODE_ENDPOINT_NOT_SUPPORTED.equals(code)) {
                SmartChargeCache.invalidate(vin, requestOrder);
                throw new SmartChargeNotSupportedException(
                        "smartCharge homePage is unsupported for this account");
            }
            throw new IOException("smartCharge fetch failed: code=" + code + " " + msg);
        }
        String respondData = response.optString("respondData", "");
        if (respondData.isEmpty()) return tagSmartChargeResponse(new JSONObject(), requestOrder);
        JSONObject decoded = BydCloudTransport.decryptRespondData(respondData, env.contentKey);
        // Log the keys (not values — could contain SoC/PII) so we can confirm
        // what fields BYD's homePage actually exposes for this account.
        try {
            java.util.Iterator<String> it = decoded.keys();
            StringBuilder keys = new StringBuilder();
            while (it.hasNext()) {
                if (keys.length() > 0) keys.append(",");
                keys.append(it.next());
            }
            logger.info("smartCharge homePage keys=[" + keys + "]");
        } catch (Exception ignored) {}
        return tagSmartChargeResponse(decoded, requestOrder);
    }

    private static long nextSmartChargeRequestOrder() {
        while (true) {
            long previous = smartChargeRequestOrder.get();
            long next = Math.max(System.currentTimeMillis(), previous + 1L);
            if (smartChargeRequestOrder.compareAndSet(previous, next)) {
                return next;
            }
        }
    }

    private static JSONObject tagSmartChargeResponse(JSONObject homePage, long requestOrder) {
        try {
            homePage.put(SMART_CHARGE_REQUEST_ORDER_KEY, requestOrder);
        } catch (Exception ignored) {
            // A cache-order hint must never invalidate an otherwise usable
            // cloud response.
        }
        return homePage;
    }

    /**
     * Result struct for the router-aware overload of executeRemoteCommand.
     * Surfaces the BYD response code so the router can distinguish failure
     * modes (rate-limit 6024, auth, generic failure) from a hard exception.
     */
    public static final class CloudCommandResult {
        public final boolean success;
        public final String code;       // BYD response code, "0" on success
        public final String message;    // BYD response message
        public CloudCommandResult(boolean success, String code, String message) {
            this.success = success;
            this.code = code != null ? code : "";
            this.message = message != null ? message : "";
        }
    }

    /**
     * Router-facing variant that exposes the BYD response code for failure
     * classification (e.g., 6024 = "previous command in progress" → caller
     * should NOT fall back to SDK).
     */
    public CloudCommandResult executeRemoteCommandWithCode(String vin, String commandType,
                                                           JSONObject extraParams,
                                                           boolean waitForResult) throws IOException {
        return executeRemoteCommand(vin, commandType, extraParams, waitForResult);
    }

    private boolean executeRemoteCommand(String vin, String commandType, boolean waitForResult) throws IOException {
        return executeRemoteCommand(vin, commandType, null, waitForResult).success;
    }

    private volatile String lastCommandError = "";

    private static final int MAX_REMOTE_CONTROL_POLLS = 11;

    public String getLastCommandError() {
        return lastCommandError;
    }

    private CloudCommandResult executeRemoteCommand(String vin, String commandType,
                                                    JSONObject extraParams,
                                                    boolean waitForResult) throws IOException {
        lastCommandError = "";
        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("remote command cancelled");
        }
        if (vin == null || !verifiedVins.contains(vin)) {
            throw new IOException("Control PIN not verified. Call verifyControlPassword() first.");
        }

        BydCloudSession s = ensureSession();

        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("remote command cancelled");
        }
        VehicleResponse vr = postVehicleSecure("/control/remoteControl", vin, s, 0L, nowMs -> {
            JSONObject inner = new JSONObject();
            try {
                inner.put("commandPwd", config.commandPwd);
                inner.put("commandType", commandType);
                inner.put("deviceType", "0");
                inner.put("imeiMD5", config.imeiMd5);
                inner.put("networkType", "wifi");
                inner.put("random", BydCryptoUtils.randomHex16());
                inner.put("timeStamp", String.valueOf(nowMs));
                inner.put("version", config.appInnerVersion);
                inner.put("vin", vin);
                // BYD remote-control parameters are a JSON-encoded map. Sending
                // them as top-level fields makes OPENAIR, BATTERYHEAT and seat
                // commands look accepted while the vehicle ignores the payload.
                if (extraParams != null) inner.put("controlParamsMap", extraParams.toString());
            } catch (Exception e) {
                throw new IOException("Failed to build command request", e);
            }
            return inner;
        });
        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("remote command cancelled");
        }
        TokenEnvelope env = vr.env;
        JSONObject response = vr.response;

        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            String msg = response.optString("message", "");
            String detail = decodeRespondDataSafe(response, env.contentKey);
            lastCommandError = commandType + " rejected: code=" + code
                    + (msg.isEmpty() ? "" : " (" + msg + ")")
                    + (detail != null && !detail.isEmpty() ? " data=" + detail : "");
            logger.warn("Remote command " + commandType + " failed: code=" + code
                    + " message=" + msg + " respondData=" + detail);
            return new CloudCommandResult(false, code, msg);
        }

        // Trigger responses are occasionally already terminal. A waited
        // command is successful only after a terminal success result.
        String respondData = response.optString("respondData", "");
        String requestSerial = null;
        JSONObject triggerResult = null;
        if (!respondData.isEmpty()) {
            try {
                triggerResult = BydCloudTransport.decryptRespondData(respondData, env.contentKey);
                requestSerial = triggerResult.optString("requestSerial", null);
            } catch (Exception e) {
                logger.debug("Could not parse remoteControl respondData: " + e.getMessage());
            }
        }

        if (waitForResult) {
            int triggerState = remoteControlTerminalState(triggerResult);
            if (triggerState != 0) {
                if (triggerState != 1 && triggerResult != null) {
                    lastCommandError = commandType + " failed immediately: " + triggerResult.toString();
                }
                return new CloudCommandResult(triggerState == 1, "0", "");
            }
            if (requestSerial == null || requestSerial.isEmpty()) {
                lastCommandError = commandType + " missing requestSerial";
                logger.warn("Remote command " + commandType
                        + " did not provide a terminal result or requestSerial");
                return new CloudCommandResult(false, "0", "missing requestSerial");
            }
            boolean ok = pollRemoteControlResult(vin, requestSerial, commandType, s);
            return new CloudCommandResult(ok, "0", "");
        }

        logger.info("Remote command " + commandType + " dispatched (fire-and-forget)");
        return new CloudCommandResult(true, "0", "");
    }

    /** 0=pending/unknown, 1=success, 2=failure. Supports both BYD result shapes. */
    private static int remoteControlTerminalState(JSONObject result) {
        if (result == null) return 0;
        if (result.has("controlState")) {
            int controlState = result.optInt("controlState", 0);
            if (controlState == 1) return 1;
            if (controlState == 2) return 2;
            return 0;
        }
        if (result.has("res")) {
            int res = result.optInt("res", 1);
            if (res == 1) return 0;
            return res == 2 ? 1 : 2;
        }
        return 0;
    }

    private boolean pollRemoteControlResult(String vin, String requestSerial,
                                            String commandType, BydCloudSession s) throws IOException {
        String lastPollCode = "";
        final int maxPolls = MAX_REMOTE_CONTROL_POLLS;
        for (int attempt = 1; attempt <= maxPolls; attempt++) {
            long delayMs = attempt == 1 ? 750L : (attempt == 2 ? 1000L : 1500L);
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }

            try {
                final String pollSerial = requestSerial;
                VehicleResponse vr = postVehicleSecure("/control/remoteControlResult", vin, s, 0L, nowMs -> {
                    JSONObject inner = new JSONObject();
                    try {
                        // CRITICAL: The result poll must mirror the trigger request structure.
                        // Per pyBYD reference (jkaberg/pyBYD _api/control.py), the poll uses
                        // the same _build_control_inner as the trigger — including commandPwd
                        // and commandType. Without these, the BYD cloud returns 1009.
                        inner.put("commandPwd", config.commandPwd);
                        inner.put("commandType", commandType);
                        inner.put("deviceType", "0");
                        inner.put("imeiMD5", config.imeiMd5);
                        inner.put("networkType", "wifi");
                        inner.put("random", BydCryptoUtils.randomHex16());
                        inner.put("requestSerial", pollSerial);
                        inner.put("timeStamp", String.valueOf(nowMs));
                        inner.put("version", config.appInnerVersion);
                        inner.put("vin", vin);
                    } catch (Exception e) {
                        throw new IOException("Failed to build remoteControlResult request", e);
                    }
                    return inner;
                });
                JSONObject response = vr.response;
                TokenEnvelope env = vr.env;
                String code = response.optString("code", "");
                lastPollCode = code;
                
                if (!"0".equals(code)) continue;

                String rd = response.optString("respondData", "");
                if (rd.isEmpty()) continue;

                JSONObject result = BydCloudTransport.decryptRespondData(rd, env.contentKey);
                int terminalState = remoteControlTerminalState(result);
                if (terminalState == 1) {
                    logger.info("Remote command succeeded (attempt " + attempt + ")");
                    return true;
                } else if (terminalState == 2) {
                    lastCommandError = commandType + " failed (attempt " + attempt + "): " + result.toString();
                    logger.warn("Remote command failed with terminal result");
                    return false;
                }
                // Pending/unknown → continue polling.
            } catch (Exception e) {
                logger.debug("Poll attempt " + attempt + " failed: " + e.getMessage());
            }
        }

        lastCommandError = commandType + " timed out waiting for vehicle result (" + maxPolls + " polls"
                + (lastPollCode.isEmpty() ? "" : ", lastCode=" + lastPollCode) + ")";
        logger.warn("Remote command polling timed out without terminal success");
        return false;
    }

    /** Cancel a timed-out router worker's active transport call, if any. */
    public void cancelRequestForThread(Thread worker) {
        if (transport != null) transport.cancelCallForThread(worker);
    }

    // ── Vehicle Realtime Data ──────────────────────────────────────────

    /**
     * Fetch vehicle realtime data via request/poll pattern.
     * Wakes the T-Box and polls until data is ready (up to 15 attempts, 1.5s apart).
     */
    public JSONObject fetchVehicleRealtime(String vin) throws IOException {
        return fetchVehicleRealtime(vin, 15, 0L);
    }

    /**
     * Bounded realtime request used only by the parked DiLink 5 heartbeat.
     *
     * <p>One result poll is sufficient for the normal ~2s ready path seen in
     * the field. Capping each HTTP leg at six seconds keeps the trigger plus
     * one poll inside the 15-second heartbeat budget even on a degraded route.
     * The regular UI/poller method above retains its full ten-poll behaviour.
     */
    public JSONObject fetchVehicleRealtimeForParkedKeepAlive(String vin)
            throws IOException {
        return fetchVehicleRealtime(vin, 1, 6_000L);
    }

    private JSONObject fetchVehicleRealtime(
            String vin,
            int maxPollAttempts,
            long callTimeoutMs) throws IOException {
        BydCloudSession s = ensureSession();
        VehicleResponse vr = postVehicleSecure("/vehicleInfo/vehicle/vehicleRealTimeRequest", vin, s, callTimeoutMs, nowMs -> {
            JSONObject inner = buildInner(nowMs);
            try {
                inner.put("energyType", "0");
                inner.put("tboxVersion", "3");
                inner.put("vin", vin);
            } catch (Exception e) {
                throw new IOException("Failed to build realtime request", e);
            }
            return inner;
        });
        TokenEnvelope env = vr.env;
        JSONObject response = vr.response;

        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            String msg = response.optString("message", response.optString("msg", "")).trim();
            throw new IOException("Realtime request failed: code=" + code
                    + (msg.isEmpty() ? "" : ", msg=" + msg));
        }

        String respondData = response.optString("respondData", "");
        JSONObject vehicleInfo = null;
        JSONObject bestVehicleInfo = null;
        String requestSerial = null;
        int telemetrySeenCount = 0;

        if (!respondData.isEmpty()) {
            JSONObject decoded = BydCloudTransport.decryptRespondData(respondData, env.contentKey);
            requestSerial = decoded.optString("requestSerial", null);
            if (isRealtimeReady(decoded)) return decoded;
            vehicleInfo = decoded;
            if (hasUsefulTelemetry(decoded)) {
                bestVehicleInfo = decoded;
                telemetrySeenCount++;
            }
        }

        if (requestSerial == null || requestSerial.isEmpty()) {
            return bestVehicleInfo != null ? bestVehicleInfo : vehicleInfo;
        }

        int effectivePolls = maxPollAttempts <= 15 ? 20 : maxPollAttempts;
        for (int attempt = 1; attempt <= effectivePolls; attempt++) {
            try { Thread.sleep(1000); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return bestVehicleInfo != null ? bestVehicleInfo : vehicleInfo;
            }

            try {
                final String pollSerial = requestSerial;
                VehicleResponse pollVr = postVehicleSecure(
                        "/vehicleInfo/vehicle/vehicleRealTimeResult",
                        vin,
                        s,
                        callTimeoutMs,
                        nowMs -> {
                            JSONObject pollInner = buildInner(nowMs);
                            try {
                                pollInner.put("energyType", "0");
                                pollInner.put("tboxVersion", "3");
                                pollInner.put("vin", vin);
                                pollInner.put("requestSerial", pollSerial);
                            } catch (Exception e) {
                                throw new IOException("Failed to build realtime poll request", e);
                            }
                            return pollInner;
                        }
                );
                JSONObject pollResp = pollVr.response;
                TokenEnvelope pollEnv = pollVr.env;
                if (!"0".equals(pollResp.optString("code", ""))) continue;

                String pollData = pollResp.optString("respondData", "");
                if (pollData.isEmpty()) continue;

                JSONObject decoded = BydCloudTransport.decryptRespondData(pollData, pollEnv.contentKey);
                String newSerial = decoded.optString("requestSerial", null);
                if (newSerial != null && !newSerial.isEmpty()) requestSerial = newSerial;

                if (isRealtimeReady(decoded)) {
                    logger.info("Realtime data ready (attempt " + attempt + ")");
                    return decoded;
                }
                vehicleInfo = decoded;
                if (hasUsefulTelemetry(decoded)) {
                    bestVehicleInfo = decoded;
                    telemetrySeenCount++;
                    if (telemetrySeenCount >= 2) {
                        logger.info("Realtime telemetry ready without lock flags (attempt " + attempt + ")");
                        return bestVehicleInfo;
                    }
                }
            } catch (Exception e) {
                logger.debug("Realtime poll " + attempt + " failed: " + e.getMessage());
            }
        }

        return bestVehicleInfo != null ? bestVehicleInfo : vehicleInfo;
    }

    // ── Vehicle GPS Location ────────────────────────────────────────────

    /**
     * Fetch live/parked GPS coordinates via BYD /control/getGpsInfo (+ /control/getGpsInfoResult poll).
     */
    public JSONObject fetchGpsInfo(String vin) throws IOException {
        return fetchGpsInfo(vin, 6, 0L);
    }

    /**
     * Bounded GPS lookup suitable as a best-effort companion call during status refresh.
     */
    public JSONObject fetchGpsInfoFast(String vin) throws IOException {
        return fetchGpsInfo(vin, 4, 5_000L);
    }

    /**
     * Best-effort fast query of BYD /control/getStatusNow for live HVAC / statusNow fields.
     */
    public JSONObject fetchHvacStatusFast(String vin) throws IOException {
        if (vin == null || vin.trim().isEmpty()) {
            return null;
        }
        BydCloudSession s = ensureSession();
        VehicleResponse vr = postVehicleSecure("/control/getStatusNow", vin, s, 3_500L, nowMs -> {
            JSONObject inner = buildInner(nowMs);
            try {
                inner.put("vin", vin);
            } catch (Exception e) {
                throw new IOException("Failed to build statusNow request", e);
            }
            return inner;
        });
        TokenEnvelope env = vr.env;
        JSONObject response = vr.response;
        if (!"0".equals(response.optString("code", ""))) {
            return null;
        }
        String respondData = response.optString("respondData", "");
        if (respondData.isEmpty()) {
            return null;
        }
        return BydCloudTransport.decryptRespondData(respondData, env.contentKey);
    }

    private JSONObject fetchGpsInfo(
            String vin,
            int maxPollAttempts,
            long callTimeoutMs) throws IOException {
        if (vin == null || vin.trim().isEmpty()) {
            throw new IOException("vin required for GPS lookup");
        }
        BydCloudSession s = ensureSession();
        VehicleResponse vr = postVehicleSecure("/control/getGpsInfo", vin, s, callTimeoutMs, nowMs -> {
            JSONObject inner = buildInner(nowMs);
            try {
                inner.put("vin", vin);
            } catch (Exception e) {
                throw new IOException("Failed to build GPS request", e);
            }
            return inner;
        });
        TokenEnvelope env = vr.env;
        JSONObject response = vr.response;

        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            throw new IOException("GPS request failed: code=" + code
                    + " message=" + response.optString("message", ""));
        }

        String respondData = response.optString("respondData", "");
        JSONObject latest = null;
        String requestSerial = null;
        if (!respondData.isEmpty()) {
            JSONObject decoded = BydCloudTransport.decryptRespondData(respondData, env.contentKey);
            requestSerial = extractGpsSerial(decoded);
            if (hasGpsCoordinates(decoded)) {
                return decoded;
            }
            latest = decoded;
        }

        if (requestSerial == null || requestSerial.isEmpty()) {
            return latest;
        }

        for (int attempt = 1; attempt <= maxPollAttempts; attempt++) {
            try {
                Thread.sleep(1500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return latest;
            }

            try {
                final String pollSerial = requestSerial;
                VehicleResponse pollVr = postVehicleSecure("/control/getGpsInfoResult", vin, s, callTimeoutMs, nowMs -> {
                    JSONObject pollInner = buildInner(nowMs);
                    try {
                        pollInner.put("vin", vin);
                        pollInner.put("requestSerial", pollSerial);
                    } catch (Exception e) {
                        throw new IOException("Failed to build GPS poll request", e);
                    }
                    return pollInner;
                });
                JSONObject pollResp = pollVr.response;
                TokenEnvelope pollEnv = pollVr.env;
                if (!"0".equals(pollResp.optString("code", ""))) continue;

                String pollData = pollResp.optString("respondData", "");
                if (pollData.isEmpty()) continue;

                JSONObject decoded = BydCloudTransport.decryptRespondData(pollData, pollEnv.contentKey);
                String nextSerial = extractGpsSerial(decoded);
                if (nextSerial != null && !nextSerial.isEmpty()) {
                    requestSerial = nextSerial;
                }
                if (hasGpsCoordinates(decoded)) {
                    logger.info("GPS coordinates ready (attempt " + attempt + ")");
                    return decoded;
                }
                latest = decoded;
            } catch (Exception e) {
                logger.debug("GPS poll " + attempt + " failed: " + e.getMessage());
            }
        }

        return latest;
    }

    private static String extractGpsSerial(JSONObject obj) {
        if (obj == null) return null;
        String direct = obj.optString("requestSerial", "");
        if (!direct.isEmpty()) return direct;
        JSONObject data = obj.optJSONObject("data");
        if (data != null) {
            String nested = data.optString("requestSerial", "");
            if (!nested.isEmpty()) return nested;
        }
        return null;
    }

    public static boolean hasGpsCoordinates(JSONObject obj) {
        return extractGpsCoordinates(obj) != null;
    }

    /**
     * Extracts [latitude, longitude, timestampSec] from decoded BYD getGpsInfo / getGpsInfoResult payloads.
     */
    public static double[] extractGpsCoordinates(JSONObject root) {
        if (root == null) return null;
        JSONObject[] candidates = new JSONObject[]{
                root,
                root.optJSONObject("data"),
                root.optJSONObject("gpsInfo"),
                root.optJSONObject("resData")
        };
        for (JSONObject candidate : candidates) {
            if (candidate == null) continue;
            Double lat = readCoord(candidate, "latitude", "lat", "Y", "y");
            Double lng = readCoord(candidate, "longitude", "lng", "lon", "X", "x");
            if (lat != null && lng != null
                    && lat >= -90.0 && lat <= 90.0
                    && lng >= -180.0 && lng <= 180.0
                    && !(Math.abs(lat) < 1e-6 && Math.abs(lng) < 1e-6)) {
                long rawTs = candidate.optLong("gpsTimeStamp",
                        candidate.optLong("timeStamp", candidate.optLong("time", 0L)));
                long tsSec = rawTs > 1_000_000_000_000L ? (rawTs / 1000L) : rawTs;
                if (tsSec <= 0L) {
                    tsSec = System.currentTimeMillis() / 1000L;
                }
                return new double[]{lat, lng, (double) tsSec};
            }
        }
        return null;
    }

    /**
     * Heading in degrees clockwise from north from a decoded getGpsInfo payload, or null when the
     * car does not report one. Confirmed on an Atto 1: the field is {@code data.direction}.
     */
    public static Double extractGpsHeading(JSONObject root) {
        if (root == null) return null;
        JSONObject[] candidates = new JSONObject[]{
                root,
                root.optJSONObject("data"),
                root.optJSONObject("gpsInfo"),
                root.optJSONObject("resData")
        };
        for (JSONObject candidate : candidates) {
            if (candidate == null) continue;
            Double raw = readCoord(candidate, "direction", "heading", "course", "angle");
            if (raw != null && Double.isFinite(raw)) {
                double wrapped = ((raw % 360d) + 360d) % 360d;
                return Math.round(wrapped * 10d) / 10d % 360d;
            }
        }
        return null;
    }

    private static Double readCoord(JSONObject obj, String... keys) {
        for (String key : keys) {
            if (!obj.has(key) || obj.isNull(key)) continue;
            Object raw = obj.opt(key);
            if (raw instanceof Number) {
                double val = ((Number) raw).doubleValue();
                if (!Double.isNaN(val) && !Double.isInfinite(val)) {
                    return val;
                }
            } else if (raw != null) {
                String str = raw.toString().trim();
                if (!str.isEmpty()) {
                    try {
                        double val = Double.parseDouble(str);
                        if (!Double.isNaN(val) && !Double.isInfinite(val)) {
                            return val;
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }
        }
        return null;
    }

    private interface InnerSupplier {
        JSONObject build(long nowMs) throws IOException;
    }

    private static final class VehicleResponse {
        final JSONObject response;
        final TokenEnvelope env;

        VehicleResponse(JSONObject response, TokenEnvelope env) {
            this.response = response;
            this.env = env;
        }
    }

    private VehicleResponse postVehicleSecure(
            String endpoint,
            String vin,
            BydCloudSession s,
            long callTimeoutMs,
            InnerSupplier innerBuilder) throws IOException {
        boolean useGuest = !config.isChinaRegion() && vin != null && Boolean.TRUE.equals(guestVinMap.get(vin));
        VehicleResponse first = executeVehicleCall(endpoint, s, callTimeoutMs, innerBuilder, useGuest);
        if (config.isChinaRegion() || vin == null || vin.isEmpty()) {
            return first;
        }
        String code = first.response.optString("code", "");
        if (!useGuest && "1001".equals(code)) {
            guestVinMap.put(vin, Boolean.TRUE);
            return executeVehicleCall(endpoint, s, callTimeoutMs, innerBuilder, true);
        }
        if (useGuest && "8003".equals(code)) {
            guestVinMap.put(vin, Boolean.FALSE);
            return executeVehicleCall(endpoint, s, callTimeoutMs, innerBuilder, false);
        }
        return first;
    }

    private VehicleResponse executeVehicleCall(
            String endpoint,
            BydCloudSession s,
            long callTimeoutMs,
            InnerSupplier innerBuilder,
            boolean declareGuest) throws IOException {
        VehicleResponse first = postVehicleCallOnce(
                endpoint, s, callTimeoutMs, innerBuilder, declareGuest);
        if (!isSessionRejection(first.response)) {
            return first;
        }
        invalidateSession(endpoint + " code=" + first.response.optString("code", "?"));
        if (isMutatingEndpoint(endpoint)) {
            // Report the rejection as-is; the next tap signs in and succeeds.
            return first;
        }
        // Read-only calls are safe to repeat once with tokens minted just now.
        return postVehicleCallOnce(
                endpoint, ensureSession(), callTimeoutMs, innerBuilder, declareGuest);
    }

    private VehicleResponse postVehicleCallOnce(
            String endpoint,
            BydCloudSession s,
            long callTimeoutMs,
            InnerSupplier innerBuilder,
            boolean declareGuest) throws IOException {
        long nowMs = System.currentTimeMillis();
        JSONObject inner = innerBuilder.build(nowMs);
        TokenEnvelope env = buildTokenOuterEnvelope(nowMs, s, inner, declareGuest ? "1" : null);
        JSONObject response = postRealtimeSecure(endpoint, env.outer, callTimeoutMs);
        return new VehicleResponse(response, env);
    }

    private JSONObject postRealtimeSecure(
            String endpoint,
            JSONObject outer,
            long callTimeoutMs) throws IOException {
        return callTimeoutMs > 0L
                ? transport.postSecure(endpoint, outer, callTimeoutMs)
                : transport.postSecure(endpoint, outer);
    }

    /** Build and post the account-scoped vehicle-list request for one session. */
    private JSONObject postVehicleList(
            String endpoint,
            long nowMs,
            BydCloudSession s,
            boolean cn) throws IOException {
        JSONObject inner = buildInner(nowMs);
        if (cn) {
            // CN vehicle-list inner adds appUiName (cn_envelope.build_cn_vehicle_list_inner)
            try { inner.put("appUiName", ""); } catch (Exception ignored) {}
        }
        TokenEnvelope env = buildTokenOuterEnvelope(nowMs, s, inner);
        return postAccountSecure(endpoint, env.outer);
    }

    /**
     * Post an account-scoped request, dropping the session when BYD rejects the
     * token. The response is returned untouched, so every caller keeps its
     * existing error handling and message.
     */
    JSONObject postAccountSecure(String endpoint, JSONObject outer) throws IOException {
        JSONObject response = transport.postSecure(endpoint, outer);
        if (isSessionRejection(response)) {
            invalidateSession(endpoint + " code=" + response.optString("code", "?"));
        }
        return response;
    }

    void sleepForSmartChargePoll(long sleepMs) throws InterruptedException {
        Thread.sleep(sleepMs);
    }

    private static boolean hasUsefulTelemetry(JSONObject vi) {
        if (vi == null) return false;
        if (vi.optInt("onlineState", -1) == 2) return false;
        return vi.optLong("time", 0L) > 0L
                && (vi.optDouble("elecPercent", 0.0) > 0.0
                        || vi.optInt("enduranceMileage", 0) > 0
                        || vi.optInt("enduranceMileageV2", 0) > 0);
    }

    private boolean isRealtimeReady(JSONObject vi) {
        if (vi == null) return false;
        if (vi.optInt("onlineState", -1) == 2) return false;
        // Lock fields are the highest-value signal for our use case — only
        // consider the response "ready" once at least one lock field is
        // populated.  Without this, an early response with telemetry but
        // no lock state would short-circuit the poll loop and we'd miss
        // the lock data that arrives ~1.5 s later.
        int lfLock = vi.optInt("leftFrontDoorLock", -1);
        int rfLock = vi.optInt("rightFrontDoorLock", -1);
        int lrLock = vi.optInt("leftRearDoorLock", -1);
        int rrLock = vi.optInt("rightRearDoorLock", -1);
        boolean hasLock = lfLock > 0 || rfLock > 0 || lrLock > 0 || rrLock > 0
                || (lfLock == 0 && rfLock == 0 && lrLock == 0 && rrLock == 0
                && (vi.optInt("vehicleState", 0) == 2 || vi.optInt("vs", 0) == 2));
        if (!hasLock) return false;
        // Plus a sanity check that telemetry has also landed.
        if (vi.optDouble("leftFrontTirepressure", 0) > 0) return true;
        if (vi.optDouble("rightFrontTirepressure", 0) > 0) return true;
        if (vi.optLong("time", 0) > 0) return true;
        if (vi.optDouble("enduranceMileage", 0) > 0) return true;
        return false;
    }

    // ── Request Builders ────────────────────────────────────────────────

    /**
     * Fetch the EMQ MQTT broker hostname for real-time push subscription.
     */
    public String fetchEmqBrokerHost() throws IOException {
        BydCloudSession s = ensureSession();
        long nowMs = System.currentTimeMillis();

        JSONObject inner = buildInner(nowMs);
        TokenEnvelope env = buildTokenOuterEnvelope(nowMs, s, inner);
        JSONObject response = postAccountSecure("/app/emqAuth/getEmqBrokerIp", env.outer);

        String code = response.optString("code", "");
        if (!"0".equals(code)) {
            throw new IOException("Broker lookup failed: code=" + code
                    + " message=" + response.optString("message", ""));
        }

        String respondData = response.optString("respondData", "");
        if (respondData.isEmpty()) {
            throw new IOException("Broker lookup: empty respondData");
        }

        JSONObject decoded = BydCloudTransport.decryptRespondData(respondData, env.contentKey);
        String broker;
        if (config.isChinaRegion()) {
            // CN: broker field is brand-specific (targetBrand 1..5 → dynasty/ocean/
            // denza/yangwang/fangchengbao). We ship targetBrand=1 (dynasty).
            broker = decoded.optString(cnBrokerField(), "");
        } else {
            // BYD API has a typo: "emqBorker" (sic) — check both spellings
            broker = decoded.optString("emqBorker", "");
            if (broker.isEmpty()) broker = decoded.optString("emqBroker", "");
        }
        if (broker.isEmpty()) {
            throw new IOException("Broker lookup response missing broker hostname");
        }

        logger.info("EMQ broker resolved: " + broker);
        return broker;
    }

    /** CN EMQ broker response field for the configured targetBrand. */
    private static String cnBrokerField() {
        switch (BydCloudConfig.CN_TARGET_BRAND) {
            case "2": return "oceanEmqBroker";
            case "3": return "denzaEmqBroker";
            case "4": return "yangwangEmqBroker";
            case "5": return "fangchengbaoEmqBroker";
            case "1":
            default:  return "dynastyEmqBroker";
        }
    }

    /**
     * Build MQTT credentials for connecting to BYD's EMQ broker.
     * Returns [clientId, username, password].
     *
     * CN uses the "dynasty" client-id prefix + topic root and the effective API
     * identifier (superId preferred); overseas keeps "oversea" + userId. The
     * password derivation (ts + MD5(signToken+clientId+uid+ts)) is identical.
     */
    public String[] buildMqttCredentials() throws IOException {
        BydCloudSession s = ensureSession();
        boolean cn = config.isChinaRegion();
        String prefix = cn ? "dynasty" : "oversea";
        String uid = cn ? s.effectiveApiIdentifier() : s.userId;
        String clientId = prefix + "_" + config.imeiMd5.toUpperCase();
        long tsSeconds = System.currentTimeMillis() / 1000;
        String passwordBase = s.signToken + clientId + uid + tsSeconds;
        String password = tsSeconds + com.overdrive.app.byd.cloud.crypto.BydCryptoUtils.md5Hex(passwordBase);
        return new String[]{clientId, uid, password};
    }

    /**
     * Get the MQTT topic for vehicle push messages.
     */
    public String getMqttTopic() throws IOException {
        BydCloudSession s = ensureSession();
        if (config.isChinaRegion()) {
            return "dynasty/res/" + s.effectiveApiIdentifier();
        }
        return "oversea/res/" + s.userId;
    }

    /**
     * Get the content key for decrypting MQTT messages.
     */
    public String getMqttDecryptKey() throws IOException {
        BydCloudSession s = ensureSession();
        return s.contentKey();
    }

    /**
     * Get the current session (for reconnection credential rebuilding).
     */
    public BydCloudSession getSession() {
        return session;
    }

    private JSONObject buildLoginRequest(long nowMs) {
        try {
            String random = BydCryptoUtils.randomHex16();
            String reqTimestamp = String.valueOf(nowMs);

            // Inner payload (device info)
            JSONObject inner = new JSONObject();
            inner.put("appInnerVersion", config.appInnerVersion);
            inner.put("appVersion", config.appVersion);
            inner.put("deviceName", "XIAOMIPOCO F1");
            inner.put("deviceType", "0");
            inner.put("imeiMD5", config.imeiMd5);
            inner.put("isAuto", "1");
            inner.put("mobileBrand", "XIAOMI");
            inner.put("mobileModel", "POCO F1");
            inner.put("networkType", "wifi");
            inner.put("osType", "15");
            inner.put("osVersion", "35");
            inner.put("random", random);
            inner.put("softType", "0");
            inner.put("timeStamp", reqTimestamp);
            inner.put("timeZone", "Asia/Kolkata");

            String encryData = BydCryptoUtils.aesEncryptHex(
                    inner.toString(), config.loginKey);

            // Sign fields = inner fields + outer context
            JSONObject signFields = new JSONObject(inner.toString());
            signFields.put("countryCode", config.countryCode);
            signFields.put("functionType", "pwdLogin");
            signFields.put("identifier", config.username);
            signFields.put("identifierType", "0");
            signFields.put("language", config.language);
            signFields.put("reqTimestamp", reqTimestamp);

            String sign = BydCryptoUtils.sha1Mixed(
                    BydCryptoUtils.buildSignString(signFields, config.signPassword));

            // Outer payload
            JSONObject outer = new JSONObject();
            outer.put("countryCode", config.countryCode);
            outer.put("encryData", encryData);
            outer.put("functionType", "pwdLogin");
            outer.put("identifier", config.username);
            outer.put("identifierType", "0");
            outer.put("imeiMD5", config.imeiMd5);
            outer.put("isAuto", "1");
            outer.put("language", config.language);
            outer.put("reqTimestamp", reqTimestamp);
            outer.put("sign", sign);
            outer.put("signKey", config.rawPassword);
            // Common device fields
            outer.put("ostype", "and");
            outer.put("imei", "BANGCLE01234");
            outer.put("mac", "00:00:00:00:00:00");
            outer.put("model", "POCO F1");
            outer.put("sdk", "35");
            outer.put("mod", "Xiaomi");
            outer.put("serviceTime", String.valueOf(System.currentTimeMillis()));

            outer.put("checkcode", BydCryptoUtils.computeCheckcode(outer));

            return outer;
        } catch (Exception e) {
            throw new RuntimeException("Failed to build login request", e);
        }
    }

    /**
     * Build the CN login outer payload (/app/auth/login).
     *
     * Differences from overseas {@link #buildLoginRequest}:
     *   - inner carries CN device fields (networkOperator 无, configVersion, etc.)
     *   - sign fields use appChannel/targetBrand/loginType instead of
     *     countryCode/language/functionType
     *   - checkcode is SHA-256 (computeCnCheckcode), not MD5+reorder
     *   - no signKey/rawPassword field on the wire
     *
     * Inner AES key and sign password are the SAME derivations as overseas
     * (loginKey = MD5(MD5(pw)), signPassword = MD5(pw)) — so stored credentials
     * need no CN-specific handling.
     *
     * Port of: pyBYD _api/login_cn.build_cn_login_request.
     */
    private JSONObject buildCnLoginRequest(long nowMs) {
        try {
            String random = BydCryptoUtils.randomHex16();
            String reqTimestamp = String.valueOf(nowMs);

            JSONObject inner = new JSONObject();
            inner.put("appInnerVersion", config.appInnerVersion);
            inner.put("appVersion", config.appVersion);
            inner.put("bluetoothMac", "");
            inner.put("city", "");
            inner.put("configVersion", "10000");
            inner.put("deviceType", "0");
            inner.put("devicename", "XIAOMIPOCO F1");
            inner.put("imeiMD5", config.imeiMd5);
            inner.put("isAuto", "0");
            inner.put("latitude", "");
            inner.put("longitude", "");
            inner.put("mobileBrand", "XIAOMI");
            inner.put("mobileModel", "POCO F1");
            inner.put("networkOperator", BydCloudConfig.CN_NETWORK_OPERATOR);
            inner.put("networkType", "wifi");
            inner.put("osType", "Android");
            inner.put("osVersion", "35");
            inner.put("random", random);
            inner.put("softType", "0");
            inner.put("timeStamp", reqTimestamp);

            String encryData = BydCryptoUtils.aesEncryptHex(inner.toString(), config.loginKey);

            // Sign fields = inner + CN outer context. loginType is an int (0).
            JSONObject signFields = new JSONObject(inner.toString());
            signFields.put("appChannel", BydCloudConfig.CN_APP_CHANNEL);
            signFields.put("identifier", config.username);
            signFields.put("loginType", 0);
            signFields.put("reqTimestamp", reqTimestamp);
            signFields.put("targetBrand", BydCloudConfig.CN_TARGET_BRAND);

            String sign = BydCryptoUtils.sha1Mixed(
                    BydCryptoUtils.buildCnSignString(signFields, config.signPassword));

            JSONObject outer = new JSONObject();
            outer.put("appChannel", BydCloudConfig.CN_APP_CHANNEL);
            outer.put("encryData", encryData);
            outer.put("identifier", config.username);
            outer.put("imeiMD5", config.imeiMd5);
            outer.put("isAuto", "0");
            outer.put("loginType", 0);
            outer.put("reqTimestamp", reqTimestamp);
            outer.put("sign", sign);
            outer.put("targetBrand", BydCloudConfig.CN_TARGET_BRAND);
            // Common device fields
            outer.put("ostype", "and");
            outer.put("imei", "BANGCLE01234");
            outer.put("mac", "00:00:00:00:00:00");
            outer.put("model", "POCO F1");
            outer.put("sdk", "35");
            outer.put("mod", "Xiaomi");
            outer.put("serviceTime", String.valueOf(System.currentTimeMillis()));

            outer.put("checkcode", BydCryptoUtils.computeCnCheckcode(outer));

            return outer;
        } catch (Exception e) {
            throw new RuntimeException("Failed to build CN login request", e);
        }
    }

    private JSONObject buildInner(long nowMs) {
        if (config.isChinaRegion()) {
            return buildCnInnerBase(nowMs);
        }
        try {
            JSONObject inner = new JSONObject();
            inner.put("deviceType", "0");
            inner.put("imeiMD5", config.imeiMd5);
            inner.put("networkType", "wifi");
            inner.put("random", BydCryptoUtils.randomHex16());
            inner.put("timeStamp", String.valueOf(nowMs));
            inner.put("version", config.appInnerVersion);
            return inner;
        } catch (Exception e) {
            throw new RuntimeException("Failed to build inner payload", e);
        }
    }

    /**
     * CN common inner fields for post-login requests
     * (cn_envelope.build_cn_inner_base). Richer than the overseas inner: it
     * carries device identity + networkOperator + version=cn_app_inner_version.
     */
    private JSONObject buildCnInnerBase(long nowMs) {
        try {
            JSONObject inner = new JSONObject();
            inner.put("deviceName", "XIAOMIPOCO F1");
            inner.put("deviceType", "0");
            inner.put("imeiMD5", config.imeiMd5);
            inner.put("mobileBrand", "XIAOMI");
            inner.put("mobileModel", "POCO F1");
            inner.put("networkOperator", BydCloudConfig.CN_NETWORK_OPERATOR);
            inner.put("networkType", "wifi");
            inner.put("osType", "Android");
            inner.put("osVersion", "35");
            inner.put("random", BydCryptoUtils.randomHex16());
            inner.put("softType", "0");
            inner.put("timeStamp", String.valueOf(nowMs));
            inner.put("version", config.appInnerVersion);
            return inner;
        } catch (Exception e) {
            throw new RuntimeException("Failed to build CN inner payload", e);
        }
    }

    /** Envelope result: outer payload + content key for decrypting respondData. */
    private static final class TokenEnvelope {
        final JSONObject outer;
        final String contentKey;
        TokenEnvelope(JSONObject outer, String contentKey) {
            this.outer = outer;
            this.contentKey = contentKey;
        }
    }

    private TokenEnvelope buildTokenOuterEnvelope(long nowMs, BydCloudSession s, JSONObject inner) {
        return buildTokenOuterEnvelope(nowMs, s, inner, null);
    }

    TokenEnvelope buildTokenOuterEnvelope(
            long nowMs, BydCloudSession s, JSONObject inner, String userType) {
        if (config.isChinaRegion()) {
            return buildCnTokenOuterEnvelope(nowMs, s, inner);
        }
        try {
            String reqTimestamp = String.valueOf(nowMs);
            String contentKey = s.contentKey();
            String signKey = s.signKey();

            String encryData = BydCryptoUtils.aesEncryptHex(inner.toString(), contentKey);

            // Build sign fields: inner + outer context
            JSONObject signFields = new JSONObject(inner.toString());
            signFields.put("countryCode", config.countryCode);
            signFields.put("identifier", s.userId);
            signFields.put("imeiMD5", config.imeiMd5);
            signFields.put("language", config.language);
            signFields.put("reqTimestamp", reqTimestamp);
            if (userType != null && !userType.isEmpty()) {
                signFields.put("userType", userType);
            }

            String sign = BydCryptoUtils.sha1Mixed(
                    BydCryptoUtils.buildSignString(signFields, signKey));

            JSONObject outer = new JSONObject();
            outer.put("countryCode", config.countryCode);
            outer.put("encryData", encryData);
            outer.put("identifier", s.userId);
            outer.put("imeiMD5", config.imeiMd5);
            outer.put("language", config.language);
            outer.put("reqTimestamp", reqTimestamp);
            if (userType != null && !userType.isEmpty()) {
                outer.put("userType", userType);
            }
            outer.put("sign", sign);
            // Common device fields
            outer.put("ostype", "and");
            outer.put("imei", "BANGCLE01234");
            outer.put("mac", "00:00:00:00:00:00");
            outer.put("model", "POCO F1");
            outer.put("sdk", "35");
            outer.put("mod", "Xiaomi");
            outer.put("serviceTime", String.valueOf(System.currentTimeMillis()));

            outer.put("checkcode", BydCryptoUtils.computeCheckcode(outer));

            return new TokenEnvelope(outer, contentKey);
        } catch (Exception e) {
            throw new RuntimeException("Failed to build token envelope", e);
        }
    }

    /**
     * Build the CN signed outer envelope for post-login token requests.
     *
     * Differences from overseas {@link #buildTokenOuterEnvelope}:
     *   - identifier = effective API id (superId preferred, else userId)
     *   - adds identifierType (0 with vin, else 2), appChannel, targetBrand,
     *     vehicleBrand, objective (=vin or null), and explicit null fields
     *     (outModelTypes/softType/version) that the CN server expects present
     *   - sign uses the CN field set + CN sign string (null -> "null")
     *   - checkcode is SHA-256
     *
     * contentKey/signKey derivation is identical to overseas
     * (MD5(encryToken)/MD5(signToken)).
     *
     * Port of: pyBYD _api/cn_envelope.build_cn_token_outer_envelope.
     */
    private TokenEnvelope buildCnTokenOuterEnvelope(long nowMs, BydCloudSession s, JSONObject inner) {
        try {
            String reqTimestamp = String.valueOf(nowMs);
            String contentKey = s.contentKey();
            String signKey = s.signKey();
            String apiId = s.effectiveApiIdentifier();

            String encryData = BydCryptoUtils.aesEncryptHex(inner.toString(), contentKey);

            String vin = inner.optString("vin", "");
            boolean hasVin = !vin.isEmpty();
            int idType = hasVin ? 0 : 2;

            // Sign fields: inner + CN outer context.
            JSONObject signFields = new JSONObject(inner.toString());
            signFields.put("appChannel", BydCloudConfig.CN_APP_CHANNEL);
            signFields.put("identifier", apiId);
            signFields.put("identifierType", idType);
            signFields.put("imeiMD5", config.imeiMd5);
            signFields.put("reqTimestamp", reqTimestamp);
            signFields.put("targetBrand", BydCloudConfig.CN_TARGET_BRAND);
            signFields.put("vehicleBrand", BydCloudConfig.CN_VEHICLE_BRAND);
            if (hasVin) {
                signFields.put("objective", vin);
            }

            String sign = BydCryptoUtils.sha1Mixed(
                    BydCryptoUtils.buildCnSignString(signFields, signKey));

            JSONObject outer = new JSONObject();
            outer.put("appChannel", BydCloudConfig.CN_APP_CHANNEL);
            outer.put("encryData", encryData);
            outer.put("identifier", apiId);
            outer.put("identifierType", idType);
            outer.put("imeiMD5", config.imeiMd5);
            outer.put("objective", hasVin ? vin : JSONObject.NULL);
            outer.put("outModelTypes", JSONObject.NULL);
            outer.put("reqTimestamp", reqTimestamp);
            outer.put("sign", sign);
            outer.put("softType", JSONObject.NULL);
            outer.put("targetBrand", BydCloudConfig.CN_TARGET_BRAND);
            outer.put("vehicleBrand", BydCloudConfig.CN_VEHICLE_BRAND);
            outer.put("version", JSONObject.NULL);
            // Common device fields
            outer.put("ostype", "and");
            outer.put("imei", "BANGCLE01234");
            outer.put("mac", "00:00:00:00:00:00");
            outer.put("model", "POCO F1");
            outer.put("sdk", "35");
            outer.put("mod", "Xiaomi");
            outer.put("serviceTime", String.valueOf(System.currentTimeMillis()));

            outer.put("checkcode", BydCryptoUtils.computeCnCheckcode(outer));

            return new TokenEnvelope(outer, contentKey);
        } catch (Exception e) {
            throw new RuntimeException("Failed to build CN token envelope", e);
        }
    }
}
