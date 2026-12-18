package com.bydwatch.companion.ble;

import org.json.JSONObject;

/**
 * Ported from PoorGrammerA/BydBleAutoLock (MIT).
 */
public class QrCodeState {
    private String appChannel;
    private String codeStatus;
    private String uuid;
    private String watchImei;

    public QrCodeState() {
    }

    public QrCodeState(String codeStatus, String uuid, String watchImei, String appChannel) {
        this.codeStatus = codeStatus;
        this.uuid = uuid;
        this.watchImei = watchImei;
        this.appChannel = appChannel;
    }

    static QrCodeState fromJson(JSONObject json) {
        if (json == null) return null;
        QrCodeState state = new QrCodeState();
        state.appChannel = JsonFields.optString(json, "appChannel");
        state.codeStatus = JsonFields.optString(json, "codeStatus");
        if (state.codeStatus == null || state.codeStatus.isEmpty()) {
            state.codeStatus = JsonFields.optString(json, "status");
        }
        state.uuid = JsonFields.optString(json, "uuid");
        state.watchImei = JsonFields.optString(json, "watchImei");
        return state;
    }

    public String getAppChannel() { return appChannel; }
    public void setAppChannel(String appChannel) { this.appChannel = appChannel; }
    public String getCodeStatus() { return codeStatus; }
    public void setCodeStatus(String codeStatus) { this.codeStatus = codeStatus; }
    public String getUuid() { return uuid; }
    public void setUuid(String uuid) { this.uuid = uuid; }
    public String getWatchImei() { return watchImei; }
    public void setWatchImei(String watchImei) { this.watchImei = watchImei; }
}
