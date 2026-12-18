package com.bydwatch.companion.ble;

import org.json.JSONObject;

/**
 * Watch auth token payload returned by watch/login/gain/token.
 *
 * <p>Ported from PoorGrammerA/BydBleAutoLock (MIT), Gson annotations replaced with
 * org.json parsing.
 */
public class TokenInfoBean {
    private String encryToken;
    private String signToken;
    private String uuid;
    private String timeStamp;
    private String acquireTokenTimestamp;
    private String identifier;
    private String identifierType;
    private String objective;
    private String passWord;
    private String softType;
    private String appVersion;
    private String appChannel;
    private String terminalType;
    private String vehicleBrand;
    private String watchImei;
    private String support;
    private String vin;
    private String userType;
    private String userId;
    private int accountStatus;
    private String controlPwd;
    private String language;

    static TokenInfoBean fromJson(JSONObject json) {
        if (json == null) return null;
        TokenInfoBean t = new TokenInfoBean();
        t.encryToken = JsonFields.optString(json, "encryToken");
        t.signToken = JsonFields.optString(json, "signToken");
        t.uuid = JsonFields.optString(json, "uuid");
        t.timeStamp = JsonFields.optString(json, "timeStamp");
        t.acquireTokenTimestamp = JsonFields.optString(json, "acquireTokenTimestamp");
        t.identifier = JsonFields.optString(json, "identifier");
        t.identifierType = JsonFields.optString(json, "identifierType");
        t.objective = JsonFields.optString(json, "objective");
        t.passWord = JsonFields.optString(json, "passWord");
        t.softType = JsonFields.optString(json, "softType");
        t.appVersion = JsonFields.optString(json, "appVersion");
        t.appChannel = JsonFields.optString(json, "appChannel");
        t.terminalType = JsonFields.optString(json, "terminalType");
        t.vehicleBrand = JsonFields.optString(json, "vehicleBrand");
        t.watchImei = JsonFields.optString(json, "watchImei");
        t.support = JsonFields.optString(json, "support");
        t.vin = JsonFields.optString(json, "vin");
        t.userType = JsonFields.optString(json, "userType");
        t.userId = JsonFields.optString(json, "userId");
        t.accountStatus = JsonFields.optInt(json, "accountStatus", 0);
        t.controlPwd = JsonFields.optString(json, "controlPwd");
        t.language = JsonFields.optString(json, "language");
        return t;
    }

    public String getEncryToken() { return encryToken; }
    public void setEncryToken(String encryToken) { this.encryToken = encryToken; }
    public String getSignToken() { return signToken; }
    public void setSignToken(String signToken) { this.signToken = signToken; }
    public String getUuid() { return uuid; }
    public void setUuid(String uuid) { this.uuid = uuid; }
    public String getTimeStamp() { return timeStamp; }
    public void setTimeStamp(String timeStamp) { this.timeStamp = timeStamp; }
    public String getAcquireTokenTimestamp() { return acquireTokenTimestamp; }
    public void setAcquireTokenTimestamp(String acquireTokenTimestamp) { this.acquireTokenTimestamp = acquireTokenTimestamp; }
    public String getIdentifier() {
        return identifier != null ? identifier : userId;
    }
    public void setIdentifier(String identifier) { this.identifier = identifier; }
    public String getIdentifierType() { return identifierType; }
    public void setIdentifierType(String identifierType) { this.identifierType = identifierType; }
    public String getObjective() { return objective; }
    public void setObjective(String objective) { this.objective = objective; }
    public String getPassWord() { return passWord; }
    public void setPassWord(String passWord) { this.passWord = passWord; }
    public String getSoftType() { return softType; }
    public void setSoftType(String softType) { this.softType = softType; }
    public String getAppVersion() { return appVersion; }
    public void setAppVersion(String appVersion) { this.appVersion = appVersion; }
    public String getAppChannel() { return appChannel; }
    public void setAppChannel(String appChannel) { this.appChannel = appChannel; }
    public String getTerminalType() { return terminalType; }
    public void setTerminalType(String terminalType) { this.terminalType = terminalType; }
    public String getVehicleBrand() { return vehicleBrand; }
    public void setVehicleBrand(String vehicleBrand) { this.vehicleBrand = vehicleBrand; }
    public String getWatchImei() { return watchImei; }
    public void setWatchImei(String watchImei) { this.watchImei = watchImei; }
    public String getSupport() { return support; }
    public void setSupport(String support) { this.support = support; }
    public String getVin() { return vin; }
    public void setVin(String vin) { this.vin = vin; }
    public String getUserType() { return userType; }
    public void setUserType(String userType) { this.userType = userType; }
    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public int getAccountStatus() { return accountStatus; }
    public void setAccountStatus(int accountStatus) { this.accountStatus = accountStatus; }
    public String getControlPwd() { return controlPwd; }
    public void setControlPwd(String controlPwd) { this.controlPwd = controlPwd; }
    public String getLanguage() { return language; }
    public void setLanguage(String language) { this.language = language; }
}
