package com.bydwatch.companion.ble;

import org.json.JSONObject;

/**
 * BLE key material returned by watch/login/gain/bluetooth.
 *
 * <p>Ported from PoorGrammerA/BydBleAutoLock (MIT). Alternate JSON field names from
 * the original Gson {@code @SerializedName} annotations are handled explicitly.
 */
public class WatchBlueToothKeyStatInfo {
    private String vin;
    private String blueToothPassword;
    private String dk;
    private String bluetoothMacAddress;
    private Integer bluetoothActivationState;
    private Integer bluetoothAvaliableState;
    private Integer bluetoothAvaliableSynState;
    private Long bluetoothAvaliableSynTime;
    private Integer bluetoothSynState;
    private Integer bluetoothKeySwitch;
    private Integer authBluetoothProtocol;
    private Integer authBluetoothProtocolState;
    private Integer authNumberKey;
    private Boolean empowerBluetooth;
    private Long empowerBluetoothKeyNo;
    private Long empowerExpireTime;
    private Integer teleoperateDrivingConfig;
    private String ikeyBluetoothVersion;
    private Integer userinfoSycState;
    private Long userinfoSycTime;
    private Integer creditEquipmentSynState;
    private Long creditEquipmentSynTime;

    static WatchBlueToothKeyStatInfo fromJson(JSONObject json) {
        if (json == null) return null;
        WatchBlueToothKeyStatInfo info = new WatchBlueToothKeyStatInfo();
        info.vin = JsonFields.optString(json, "vin");
        info.blueToothPassword = JsonFields.optStringFirst(json,
                "blueToothPassword", "bluetoothPassword", "BluetoothPassword", "blue_tooth_password");
        info.dk = JsonFields.optStringFirst(json, "dk", "DK", "dK", "dkey", "DKEY");
        info.bluetoothMacAddress = JsonFields.optStringFirst(json,
                "bluetoothMacAddress", "bluetoothMACAddress", "bluetooth_mac_address", "macAddress", "mac");
        info.bluetoothActivationState = JsonFields.optInteger(json, "bluetoothActivationState");
        info.bluetoothAvaliableState = JsonFields.optInteger(json, "bluetoothAvaliableState");
        info.bluetoothAvaliableSynState = JsonFields.optInteger(json, "bluetoothAvaliableSynState");
        info.bluetoothAvaliableSynTime = JsonFields.optLongObj(json, "bluetoothAvaliableSynTime");
        info.bluetoothSynState = JsonFields.optInteger(json, "bluetoothSynState");
        info.bluetoothKeySwitch = JsonFields.optInteger(json, "bluetoothKeySwitch");
        info.authBluetoothProtocol = JsonFields.optInteger(json, "authBluetoothProtocol");
        info.authBluetoothProtocolState = JsonFields.optInteger(json, "authBluetoothProtocolState");
        info.authNumberKey = JsonFields.optInteger(json, "authNumberKey");
        info.empowerBluetooth = JsonFields.optBooleanObj(json, "empowerBluetooth");
        info.empowerBluetoothKeyNo = JsonFields.optLongFirst(json,
                "empowerBluetoothKeyNo", "keyNumber", "keyNo");
        info.empowerExpireTime = JsonFields.optLongObj(json, "empowerExpireTime");
        info.teleoperateDrivingConfig = JsonFields.optInteger(json, "teleoperateDrivingConfig");
        info.ikeyBluetoothVersion = JsonFields.optString(json, "ikeyBluetoothVersion");
        info.userinfoSycState = JsonFields.optInteger(json, "userinfoSycState");
        info.userinfoSycTime = JsonFields.optLongObj(json, "userinfoSycTime");
        info.creditEquipmentSynState = JsonFields.optInteger(json, "creditEquipmentSynState");
        info.creditEquipmentSynTime = JsonFields.optLongObj(json, "creditEquipmentSynTime");
        return info;
    }

    public String getVin() { return vin; }
    public void setVin(String vin) { this.vin = vin; }
    public String getBlueToothPassword() { return blueToothPassword; }
    public void setBlueToothPassword(String blueToothPassword) { this.blueToothPassword = blueToothPassword; }
    public String getDk() { return dk; }
    public void setDk(String dk) { this.dk = dk; }
    public String getBluetoothMacAddress() { return bluetoothMacAddress; }
    public void setBluetoothMacAddress(String bluetoothMacAddress) { this.bluetoothMacAddress = bluetoothMacAddress; }
    public Integer getBluetoothActivationState() { return bluetoothActivationState; }
    public void setBluetoothActivationState(Integer value) { this.bluetoothActivationState = value; }
    public Integer getBluetoothAvaliableState() { return bluetoothAvaliableState; }
    public void setBluetoothAvaliableState(Integer value) { this.bluetoothAvaliableState = value; }
    public Integer getBluetoothAvaliableSynState() { return bluetoothAvaliableSynState; }
    public void setBluetoothAvaliableSynState(Integer value) { this.bluetoothAvaliableSynState = value; }
    public Long getBluetoothAvaliableSynTime() { return bluetoothAvaliableSynTime; }
    public void setBluetoothAvaliableSynTime(Long value) { this.bluetoothAvaliableSynTime = value; }
    public Integer getBluetoothSynState() { return bluetoothSynState; }
    public void setBluetoothSynState(Integer value) { this.bluetoothSynState = value; }
    public Integer getBluetoothKeySwitch() { return bluetoothKeySwitch; }
    public void setBluetoothKeySwitch(Integer value) { this.bluetoothKeySwitch = value; }
    public Integer getAuthBluetoothProtocol() { return authBluetoothProtocol; }
    public void setAuthBluetoothProtocol(Integer value) { this.authBluetoothProtocol = value; }
    public Integer getAuthBluetoothProtocolState() { return authBluetoothProtocolState; }
    public void setAuthBluetoothProtocolState(Integer value) { this.authBluetoothProtocolState = value; }
    public Integer getAuthNumberKey() { return authNumberKey; }
    public void setAuthNumberKey(Integer value) { this.authNumberKey = value; }
    public Boolean getEmpowerBluetooth() { return empowerBluetooth; }
    public void setEmpowerBluetooth(Boolean value) { this.empowerBluetooth = value; }
    public Long getEmpowerBluetoothKeyNo() { return empowerBluetoothKeyNo; }
    public void setEmpowerBluetoothKeyNo(Long value) { this.empowerBluetoothKeyNo = value; }
    public Long getEmpowerExpireTime() { return empowerExpireTime; }
    public void setEmpowerExpireTime(Long value) { this.empowerExpireTime = value; }
    public Integer getTeleoperateDrivingConfig() { return teleoperateDrivingConfig; }
    public void setTeleoperateDrivingConfig(Integer value) { this.teleoperateDrivingConfig = value; }
    public String getIkeyBluetoothVersion() { return ikeyBluetoothVersion; }
    public void setIkeyBluetoothVersion(String value) { this.ikeyBluetoothVersion = value; }
    public Integer getUserinfoSycState() { return userinfoSycState; }
    public void setUserinfoSycState(Integer value) { this.userinfoSycState = value; }
    public Long getUserinfoSycTime() { return userinfoSycTime; }
    public void setUserinfoSycTime(Long value) { this.userinfoSycTime = value; }
    public Integer getCreditEquipmentSynState() { return creditEquipmentSynState; }
    public void setCreditEquipmentSynState(Integer value) { this.creditEquipmentSynState = value; }
    public Long getCreditEquipmentSynTime() { return creditEquipmentSynTime; }
    public void setCreditEquipmentSynTime(Long value) { this.creditEquipmentSynTime = value; }
}
