package com.bydwatch.companion.lab;

import com.bydwatch.companion.model.ChargingStatus;

/**
 * Strict eligibility gate for the secondary "Start via OverDrive" button and send-time check.
 *
 * <p>Requires fresh native authentication, reachability, matching deviceId, non-ambiguous
 * owner-attested binding, unchanged account and session revision, and no known incompatible
 * vehicle charging state.
 */
public final class OverdriveStartEligibility {

    public static final long OVERDRIVE_FRESHNESS_MS = 60_000L;

    public static final class FreshCheck {
        public final String vin;
        public final String origin;
        public final String deviceId;
        public final String liveDeviceId;
        public final String accountKey;
        public final long sessionRevision;
        public final long verifiedAtMs;
        public final boolean reachable;
        public final boolean authenticated;

        public FreshCheck(String vin, String origin, String deviceId, String liveDeviceId,
                          String accountKey, long sessionRevision, long verifiedAtMs,
                          boolean reachable, boolean authenticated) {
            this.vin = OverdriveSession.normalizeVin(vin);
            this.origin = origin != null ? origin.trim() : "";
            this.deviceId = deviceId != null ? deviceId.trim() : "";
            this.liveDeviceId = liveDeviceId != null ? liveDeviceId.trim() : "";
            this.accountKey = accountKey != null ? accountKey.trim() : "";
            this.sessionRevision = sessionRevision;
            this.verifiedAtMs = verifiedAtMs;
            this.reachable = reachable;
            this.authenticated = authenticated;
        }
    }

    private OverdriveStartEligibility() {}

    /** True only when BYD Cloud explicitly reported a state where starting charge makes no sense. */
    public static boolean isCloudStateIncompatible(ChargingStatus cloudStatus) {
        if (cloudStatus == null) return false;
        if (cloudStatus.connectState() == 0) return true;
        if (cloudStatus.isCharging()) return true;
        return cloudStatus.soc() != null && cloudStatus.soc() >= 100;
    }

    public static boolean canStart(FreshCheck check,
                                   String displayedVin,
                                   String currentOrigin,
                                   String currentDeviceId,
                                   String currentAccountKey,
                                   long currentRevision,
                                   boolean hasValidJwt,
                                   boolean bindingAmbiguous,
                                   boolean ownerAttested,
                                   ChargingStatus cloudStatus,
                                   boolean inFlight,
                                   boolean outcomeUnknown,
                                   boolean demoBuild,
                                   long nowMs) {
        if (demoBuild || inFlight || outcomeUnknown || check == null) return false;
        String vinKey = OverdriveSession.normalizeVin(displayedVin);
        if (vinKey.isEmpty() || !vinKey.equals(check.vin)) return false;
        if (!ownerAttested || bindingAmbiguous || !hasValidJwt) return false;
        if (!check.reachable || !check.authenticated) return false;
        if (check.verifiedAtMs <= 0L || nowMs < check.verifiedAtMs
                || (nowMs - check.verifiedAtMs) > OVERDRIVE_FRESHNESS_MS) {
            return false;
        }
        String origin = currentOrigin != null ? currentOrigin.trim() : "";
        if (origin.isEmpty() || !origin.equalsIgnoreCase(check.origin)) return false;
        String device = currentDeviceId != null ? currentDeviceId.trim() : "";
        if (device.isEmpty()
                || !device.equalsIgnoreCase(check.deviceId)
                || !device.equalsIgnoreCase(check.liveDeviceId)) {
            return false;
        }
        String acct = currentAccountKey != null ? currentAccountKey.trim() : "";
        if (!acct.equals(check.accountKey)) return false;
        if (currentRevision != check.sessionRevision) return false;
        return !isCloudStateIncompatible(cloudStatus);
    }
}
