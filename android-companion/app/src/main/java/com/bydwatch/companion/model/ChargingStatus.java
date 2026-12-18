package com.bydwatch.companion.model;

import org.json.JSONObject;

/**
 * Live charging connection state from BYD's smartCharge homePage.
 *
 * <p>Wire contract: {@code connectState} is {@code 1} when the charging plug is
 * physically connected ({@code 0} disconnected, {@code -1} unknown), and
 * {@code chargingState} is {@code 1} while power is flowing. The realtime
 * {@code chargeState} field is deliberately not used for plug detection: BYD
 * leaves it at {@code 15} even when the car is unplugged.
 */
public final class ChargingStatus {

    private static final int CONNECT_CONNECTED = 1;
    private static final int CHARGING_ACTIVE = 1;
    private static final int FULL_SOC = 100;

    private final int connectState;
    private final int chargingState;
    private final Integer soc;

    public ChargingStatus(int connectState, int chargingState, Integer soc) {
        this.connectState = connectState;
        this.chargingState = chargingState;
        this.soc = soc;
    }

    public int connectState() {
        return connectState;
    }

    public int chargingState() {
        return chargingState;
    }

    public Integer soc() {
        return soc;
    }

    public boolean isPluggedIn() {
        return connectState == CONNECT_CONNECTED;
    }

    public boolean isCharging() {
        return chargingState == CHARGING_ACTIVE;
    }

    /** True only for a plugged-in car that is waiting, not charging, and not full. */
    public boolean offersChargeNow() {
        return isPluggedIn() && !isCharging() && (soc == null || soc < FULL_SOC);
    }

    /** Reads the smartCharge homePage payload, returning null when no state fields exist. */
    public static ChargingStatus parse(JSONObject homePage) {
        if (homePage == null) return null;
        JSONObject source = homePage;
        boolean hasConnect = hasValue(source, "connectState");
        boolean hasCharging = hasValue(source, "chargingState");
        if (!hasConnect && !hasCharging) {
            JSONObject data = homePage.optJSONObject("data");
            if (data == null) return null;
            source = data;
            hasConnect = hasValue(source, "connectState");
            hasCharging = hasValue(source, "chargingState");
            if (!hasConnect && !hasCharging) return null;
        }
        int connectState = hasConnect ? source.optInt("connectState", -1) : -1;
        int chargingState = hasCharging ? source.optInt("chargingState", -1) : -1;
        Integer soc = null;
        if (hasValue(source, "soc")) {
            int value = source.optInt("soc", -1);
            if (value >= 0 && value <= FULL_SOC) soc = value;
        }
        return new ChargingStatus(connectState, chargingState, soc);
    }

    private static boolean hasValue(JSONObject source, String key) {
        return source != null && source.has(key) && !source.isNull(key);
    }
}
