package com.bydwatch.companion.ble;

import org.json.JSONObject;

/**
 * Ported from PoorGrammerA/BydBleAutoLock (MIT).
 */
public class QrCodeInfo {
    private String uuid;
    private String watchImei;

    public QrCodeInfo() {
    }

    public QrCodeInfo(String uuid, String watchImei) {
        this.uuid = uuid;
        this.watchImei = watchImei;
    }

    static QrCodeInfo fromJson(JSONObject json) {
        if (json == null) return null;
        QrCodeInfo info = new QrCodeInfo();
        info.uuid = JsonFields.optString(json, "uuid");
        info.watchImei = JsonFields.optString(json, "watchImei");
        return info;
    }

    public String getUuid() { return uuid; }
    public void setUuid(String uuid) { this.uuid = uuid; }
    public String getWatchImei() { return watchImei; }
    public void setWatchImei(String watchImei) { this.watchImei = watchImei; }
}
