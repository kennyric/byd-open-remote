package com.bydwatch.companion.ble;

import android.content.Context;
import android.util.Log;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import org.json.JSONObject;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * BYD Watch Key Service — handles Watch API calls for the BLE key flow.
 *
 * <p>Ported from PoorGrammerA/BydBleAutoLock (MIT). Gson was replaced with org.json,
 * and credential-bearing debug logging was removed.
 */
public class BydWatchKeyService {
    private static final String TAG = "BydWatchKeyService";

    private static final String WATCH_MODEL = "SM-R925N";
    private static final String WATCH_BRAND = "SAMSUNG";

    private final OkHttpClient httpClient;
    private final BydConfig config;
    private final DeviceInfoProvider deviceInfo;

    private long timeDifference = 0;

    public BydWatchKeyService(Context context, BydConfig config) {
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build();
        this.config = config;
        this.deviceInfo = new DeviceInfoProvider(context);
    }

    public interface Callback<T> {
        void onSuccess(T result);
        void onError(String msg, Throwable t);
        default void onTrace(String endpoint, String requestPlain, String responsePlain) {}
    }

    private interface ResponseParser<T> {
        T parse(String decryptedJson) throws Exception;
    }

    public static class PreparedRequest {
        private final String outerJson;
        private final String plainJson;

        public PreparedRequest(String outerJson, String plainJson) {
            this.outerJson = outerJson;
            this.plainJson = plainJson;
        }

        public String getOuterJson() { return outerJson; }
        public String getPlainJson() { return plainJson; }
    }

    // ── Public API methods ─────────────────────────────────────────────

    public void getServerCurrentTime(Callback<String> callback) {
        try {
            String countryCode = getCountryCode();
            PreparedRequest req = buildUnLoginParamsJson(null, 5, null);
            String decryptKey = CryptoUtils.md5Hex(countryCode).toLowerCase(Locale.US);
            executeRequest("watch/login/getServerCurrentTime", req, decryptKey,
                    BydWatchKeyService::parseServerTime, callback);
        } catch (Throwable t) {
            Log.e(TAG, "getServerCurrentTime error", t);
            callback.onError("Server time synchronization failed: " + t.getMessage(), t);
        }
    }

    public void createQrCode(Callback<QrCodeInfo> callback) {
        try {
            String countryCode = getCountryCode();
            PreparedRequest req = buildUnLoginParamsJson(null, null, null);
            String decryptKey = CryptoUtils.md5Hex(countryCode).toLowerCase(Locale.US);
            executeRequest("watch/login/create/qrcode", req, decryptKey,
                    json -> QrCodeInfo.fromJson(new JSONObject(json)), callback);
        } catch (Throwable t) {
            Log.e(TAG, "createQrCode error", t);
            callback.onError("QR creation failed: " + t.getMessage(), t);
        }
    }

    public void getQrCodeStatus(String uuid, Callback<QrCodeState> callback) {
        try {
            String countryCode = getCountryCode();
            PreparedRequest req = buildUnLoginParamsJson(null, 1, uuid);
            String decryptKey = CryptoUtils.md5Hex(countryCode).toLowerCase(Locale.US);
            executeRequest("watch/login/check/qrcode", req, decryptKey,
                    json -> QrCodeState.fromJson(new JSONObject(json)), callback);
        } catch (Throwable t) {
            Log.e(TAG, "getQrCodeStatus error", t);
            callback.onError("QR status request failed: " + t.getMessage(), t);
        }
    }

    /**
     * Step 4: gain/token — exchange uuid for tokens after QR scan confirmed (status==2).
     */
    public void getToken(String uuid, String appChannel, Callback<TokenInfoBean> callback) {
        try {
            String countryCode = getCountryCode();
            PreparedRequest req = buildUnLoginParamsJson(null, 2, uuid);
            String decryptKey = CryptoUtils.md5Hex(countryCode).toLowerCase(Locale.US);
            executeRequest("watch/login/gain/token", req, decryptKey,
                    BydWatchKeyService::parseTokenResponse, new Callback<TokenInfoBean>() {
                        @Override
                        public void onSuccess(TokenInfoBean tokenInfo) {
                            if (tokenInfo != null) {
                                callback.onSuccess(tokenInfo);
                            } else {
                                callback.onError("watchTokenInfo is missing from the token response", null);
                            }
                        }

                        @Override
                        public void onError(String msg, Throwable t) {
                            callback.onError(msg, t);
                        }
                    });
        } catch (Throwable t) {
            Log.e(TAG, "getToken error", t);
            callback.onError("Token exchange failed: " + t.getMessage(), t);
        }
    }

    /**
     * Step 5a: gain/vehicle — get vehicle config including BLE info.
     */
    public void getVehicleConfig(TokenInfoBean tokenInfo, Callback<JSONObject> callback) {
        try {
            TreeMap<String, String> rawParams = new TreeMap<>();
            rawParams.put("appVersion", "2");
            rawParams.put("vin", tokenInfo.getVin());
            PreparedRequest req = buildLoginParamsJson(rawParams, tokenInfo);
            String decryptKey = CryptoUtils.md5Hex(tokenInfo.getEncryToken()).toLowerCase(Locale.US);
            executeRequest("watch/login/gain/vehicle", req, decryptKey,
                    json -> new JSONObject(json), callback);
        } catch (Throwable t) {
            Log.e(TAG, "getVehicleConfig error", t);
            callback.onError("Vehicle information request failed: " + t.getMessage(), t);
        }
    }

    /**
     * Step 5b: gain/bluetooth — get BLE key for vehicle.
     */
    public void getWatchBlueInfo(TokenInfoBean tokenInfo, Callback<WatchBlueToothKeyStatInfo> callback) {
        try {
            TreeMap<String, String> rawParams = new TreeMap<>();
            rawParams.put("appVersion", "2");
            rawParams.put("vin", tokenInfo.getVin());
            PreparedRequest req = buildLoginParamsJson(rawParams, tokenInfo);
            String decryptKey = CryptoUtils.md5Hex(tokenInfo.getEncryToken()).toLowerCase(Locale.US);
            executeRequest("watch/login/gain/bluetooth", req, decryptKey,
                    json -> WatchBlueToothKeyStatInfo.fromJson(new JSONObject(json)), callback);
        } catch (Throwable t) {
            Log.e(TAG, "getWatchBlueInfo error", t);
            callback.onError("Bluetooth key request failed: " + t.getMessage(), t);
        }
    }

    public void updateTimeDifference(long serverTime) {
        this.timeDifference = serverTime - System.currentTimeMillis();
    }

    public long getTimeDifference() {
        return timeDifference;
    }

    private static TokenInfoBean parseTokenResponse(String decryptedJson) throws Exception {
        JSONObject wrapper = new JSONObject(decryptedJson);
        JSONObject info = wrapper.optJSONObject("watchTokenInfo");
        if (info == null) return null;
        TokenInfoBean token = TokenInfoBean.fromJson(info);
        String controlPwd = JsonFields.optString(wrapper, "controlPwd");
        if (controlPwd != null) token.setControlPwd(controlPwd);
        return token;
    }

    private static String parseServerTime(String decryptedJson) {
        String value = decryptedJson == null ? "" : decryptedJson.trim();
        try {
            JSONObject json = new JSONObject(value);
            if (json.has("serverTime") && !json.isNull("serverTime")) {
                value = String.valueOf(json.get("serverTime"));
            }
        } catch (Throwable ignored) {
            // Plain string payloads are handled below.
        }
        if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2) {
            value = value.substring(1, value.length() - 1);
        }
        return value;
    }

    // ── HTTP execution ─────────────────────────────────────────────────

    private <T> void executeRequest(String endpoint, String outerJson, String decryptKey,
                                    ResponseParser<T> parser, Callback<T> callback) {
        executeRequest(endpoint, new PreparedRequest(outerJson, outerJson), decryptKey, parser, callback);
    }

    private <T> void executeRequest(String endpoint, PreparedRequest preparedRequest, String decryptKey,
                                    ResponseParser<T> parser, Callback<T> callback) {
        try {
            String outerJson = preparedRequest.getOuterJson();
            String requestPlain = preparedRequest.getPlainJson();

            RequestBody body = RequestBody.create(
                    outerJson,
                    MediaType.parse("application/json; charset=utf-8")
            );

            Request request = new Request.Builder()
                    .url(config.getBaseUrl() + "/" + endpoint)
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("User-Agent", "okhttp/4.12.0")
                    .post(body)
                    .build();

            httpClient.newCall(request).enqueue(new okhttp3.Callback() {
                @Override
                public void onFailure(Call call, IOException e) {
                    callback.onTrace(endpoint, requestPlain, "Network error: " + e.getMessage());
                    callback.onError("Network error", e);
                }

                @Override
                public void onResponse(Call call, Response response) throws IOException {
                    try (Response ignored = response) {
                        String rawResp = response.body() != null ? response.body().string() : "";
                        JSONObject respJson = new JSONObject(rawResp);

                        String responseStr = respJson.optString("response");
                        if (responseStr.isEmpty()) {
                            responseStr = respJson.optString("respondData");
                        }

                        if (responseStr.isEmpty()) {
                            callback.onTrace(endpoint, requestPlain, "Malformed response envelope");
                            callback.onError("Malformed server response (missing response field)", null);
                            return;
                        }

                        JSONObject envelopeJson = new JSONObject(responseStr);
                        String code = envelopeJson.optString("code", "-1");
                        String message = envelopeJson.optString("message", "");

                        if (!"0".equals(code)) {
                            Log.e(TAG, "[" + endpoint + "] Server error: code=" + code
                                    + " message=" + message);
                            String classified = classifyErrorCode(code);
                            callback.onTrace(endpoint, requestPlain, "Server error");
                            callback.onError("Server error: " + message + " (" + code + ", "
                                    + classified + ")", null);
                            return;
                        }

                        String encryptedBusinessData = envelopeJson.optString("respondData");
                        if (encryptedBusinessData.isEmpty()) {
                            encryptedBusinessData = envelopeJson.optString("response");
                        }

                        if (encryptedBusinessData.isEmpty()) {
                            callback.onTrace(endpoint, requestPlain, "<empty>");
                            callback.onSuccess(null);
                            return;
                        }

                        String decryptedBusinessJson =
                                CryptoUtils.aesDecryptUtf8(encryptedBusinessData, decryptKey);
                        T result = parser.parse(decryptedBusinessJson);
                        callback.onTrace(endpoint, requestPlain, "<decrypted>");
                        callback.onSuccess(result);
                    } catch (Throwable t) {
                        Log.e(TAG, "[" + endpoint + "] Response parsing error", t);
                        callback.onTrace(endpoint, requestPlain, "Response processing error");
                        callback.onError("Response processing error: " + t.getMessage(), t);
                    }
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "[" + endpoint + "] Request creation error", t);
            callback.onTrace(endpoint,
                    preparedRequest != null ? preparedRequest.getPlainJson() : "N/A",
                    "Request creation error");
            callback.onError("Request creation error: " + t.getMessage(), t);
        }
    }

    // ── Request body building ──────────────────────────────────────────

    private PreparedRequest buildUnLoginParamsJson(Map<String, String> rawParams,
                                                   Integer num, String uuid) throws Exception {
        String countryCode = getCountryCode();
        String reqTimestamp = String.valueOf(System.currentTimeMillis() + timeDifference);
        String randomUUID = generateRandom();
        String watchImei = deviceInfo.imeiMd5();
        String watchAppVersion = deviceInfo.appVersionCodeString();

        TreeMap<String, String> treeMapM;
        if (uuid != null) {
            if (num != null && num == 1) {
                treeMapM = new TreeMap<>();
                treeMapM.put("timeStamp", reqTimestamp);
                treeMapM.put("random", randomUUID);
                treeMapM.put("networkType", "wifi");
                treeMapM.put("version", String.valueOf(watchAppVersion));
                treeMapM.put("uuid", uuid);
            } else {
                treeMapM = new TreeMap<>();
                treeMapM.put("timeStamp", reqTimestamp);
                treeMapM.put("uuid", uuid);
                String tz = config.getTimeZone();
                if (tz == null || tz.trim().isEmpty()) {
                    tz = java.util.TimeZone.getDefault().getID();
                }
                treeMapM.put("timeZone", tz);
            }
        } else {
            treeMapM = new TreeMap<>();
            treeMapM.put("timeStamp", reqTimestamp);
            treeMapM.put("random", randomUUID);
            treeMapM.put("networkType", "wifi");
            treeMapM.put("version", String.valueOf(watchAppVersion));
        }

        if (rawParams != null) {
            treeMapM.putAll(rawParams);
        }

        String innerPlainJson = treeToJson(treeMapM);
        String md5CountryHex = CryptoUtils.md5Hex(countryCode);
        String encryData = encryptTreeMap(treeMapM, md5CountryHex);

        treeMapM.put("identifier", countryCode);
        treeMapM.put("watchImei", watchImei);
        treeMapM.put("watchModel", WATCH_MODEL);
        treeMapM.put("watchName", WATCH_BRAND + WATCH_MODEL);
        treeMapM.put("watchBrand", WATCH_BRAND);
        treeMapM.put("watchAppVersion", String.valueOf(watchAppVersion));
        treeMapM.put("watchOs", "0");
        treeMapM.put("reqTimestamp", reqTimestamp);
        String lang = resolveLanguage(countryCode);
        treeMapM.put("language", lang);
        treeMapM.put("countryCode", countryCode);

        String sign = computeSign(treeMapM, countryCode, true);

        JSONObject outerJson = new JSONObject();
        outerJson.put("countryCode", countryCode);
        outerJson.put("encryData", encryData);
        outerJson.put("identifier", countryCode);
        outerJson.put("language", lang);
        outerJson.put("reqTimestamp", reqTimestamp);
        outerJson.put("sign", sign);
        outerJson.put("watchAppVersion", String.valueOf(watchAppVersion));
        outerJson.put("watchBrand", WATCH_BRAND);
        outerJson.put("watchImei", watchImei);
        outerJson.put("watchModel", WATCH_MODEL);
        outerJson.put("watchName", WATCH_BRAND + WATCH_MODEL);
        outerJson.put("watchOs", "0");

        return new PreparedRequest(outerJson.toString(), innerPlainJson);
    }

    private PreparedRequest buildLoginParamsJson(Map<String, String> rawParams,
                                                 TokenInfoBean tokenInfo) throws Exception {
        String countryCode = getCountryCode();
        String reqTimestamp = String.valueOf(System.currentTimeMillis() + timeDifference);
        String randomUUID = generateRandom();
        String watchImei = deviceInfo.imeiMd5();
        String watchAppVersion = deviceInfo.appVersionCodeString();

        TreeMap<String, String> treeMapM = new TreeMap<>();
        treeMapM.put("timeStamp", reqTimestamp);
        treeMapM.put("random", randomUUID);
        treeMapM.put("watchImei", watchImei);
        treeMapM.put("deviceType", "0");
        treeMapM.put("networkType", "wifi");

        if (rawParams != null) {
            treeMapM.putAll(rawParams);
        }

        String innerPlainJson = treeToJson(treeMapM);
        String encryToken = tokenInfo.getEncryToken();
        String encryptKeyHex = CryptoUtils.md5Hex(encryToken);
        String encryData = encryptTreeMap(treeMapM, encryptKeyHex);

        String identifier = tokenInfo.getIdentifier() != null
                ? tokenInfo.getIdentifier() : countryCode;
        treeMapM.put("identifier", identifier);
        treeMapM.put("watchModel", WATCH_MODEL);
        treeMapM.put("watchName", WATCH_BRAND + WATCH_MODEL);
        treeMapM.put("watchBrand", WATCH_BRAND);
        treeMapM.put("watchAppVersion", String.valueOf(watchAppVersion));
        treeMapM.put("watchOs", "0");
        treeMapM.put("reqTimestamp", reqTimestamp);
        String lang = resolveLanguage(countryCode);
        treeMapM.put("language", lang);
        treeMapM.put("countryCode", countryCode);
        String userType = tokenInfo.getUserType() != null ? tokenInfo.getUserType() : "";
        treeMapM.put("userType", userType);

        String signToken = tokenInfo.getSignToken();
        String sign = computeSign(treeMapM, signToken, true);

        JSONObject outerJson = new JSONObject();
        outerJson.put("identifier", identifier);
        outerJson.put("watchImei", watchImei);
        outerJson.put("watchModel", WATCH_MODEL);
        outerJson.put("watchName", WATCH_BRAND + WATCH_MODEL);
        outerJson.put("watchBrand", WATCH_BRAND);
        outerJson.put("watchAppVersion", String.valueOf(watchAppVersion));
        outerJson.put("watchOs", "0");
        outerJson.put("reqTimestamp", reqTimestamp);
        outerJson.put("language", lang);
        outerJson.put("countryCode", countryCode);
        outerJson.put("userType", userType);
        outerJson.put("encryData", encryData);
        outerJson.put("sign", sign);

        return new PreparedRequest(outerJson.toString(), innerPlainJson);
    }

    private static String treeToJson(TreeMap<String, String> treeMap) {
        JSONObject jsonObject = new JSONObject();
        try {
            for (Map.Entry<String, String> entry : treeMap.entrySet()) {
                jsonObject.put(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
            }
        } catch (Exception ignored) {
            // All keys are non-null strings from our own maps.
        }
        return jsonObject.toString();
    }

    private String resolveLanguage(String countryCode) {
        String lang = config.getLanguage();
        if (lang != null && !lang.trim().isEmpty()) {
            return lang;
        }
        return "KR".equalsIgnoreCase(countryCode) ? "ko" : "en";
    }

    private String encryptTreeMap(TreeMap<String, String> treeMap, String hexKey) {
        String jsonStr = treeToJson(treeMap);
        return CryptoUtils.aesEncryptHex(jsonStr, hexKey.toLowerCase(Locale.US));
    }

    private String computeSign(TreeMap<String, String> treeMap, String str, boolean z5) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : treeMap.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key != null && !key.isEmpty()) {
                if (value == null) {
                    value = "";
                }
                sb.append(key).append("=").append(value).append("&");
            }
        }
        if (z5) {
            sb.append("password=").append(CryptoUtils.md5Hex(str));
        } else {
            sb.append("password=").append(str);
        }
        return CryptoUtils.sha1Mixed(sb.toString());
    }

    private String generateRandom() {
        return UUID.randomUUID().toString().replaceAll("-", "").toUpperCase(Locale.US);
    }

    private String classifyErrorCode(String code) {
        switch (code) {
            case "1002": return "Session expired";
            case "1005": return "Authentication failed/version rejected/signature error";
            case "1010": return "Invalid session";
            case "1001": return "Invalid parameter";
            case "1003": return "Insufficient permission";
            case "1004": return "Request rate limit exceeded";
            default: return "Unknown error";
        }
    }

    private String getCountryCode() {
        String cc = config.getCountryCode();
        return (cc != null && !cc.isEmpty()) ? cc : "ID";
    }

    /**
     * Builds the encrypted QR code content string for display.
     */
    public String buildQrCodeContent(String uuid, String watchImei) {
        String countryCode = getCountryCode();
        String plaintext = "watchImei=" + watchImei + "&uuid=" + uuid
                + "&countryCode=" + countryCode;
        String qrKeyHex = CryptoUtils.md5Hex("watch.bydautolink");
        String encryptedHex = CryptoUtils.aesEncryptHex(plaintext, qrKeyHex.toLowerCase(Locale.US));
        return "watchQRCode://" + encryptedHex.toUpperCase(Locale.US);
    }

    public String getWatchImei() {
        return deviceInfo.imeiMd5();
    }
}
