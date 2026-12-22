package com.bydwatch.companion.lab;

import com.bydwatch.companion.model.ChargingStatus;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class OverdriveStartEligibilityTest {

    private static final String VIN_A = "TESTVIN000000000A";
    private static final String VIN_B = "TESTVIN000000000B";
    private static final String ORIGIN = "http://10.0.0.10:8080/";
    private static final String DEVICE = "dev-alpha";
    private static final String ACCOUNT = "acct-1";
    private static final long NOW = 1_700_000_000_000L;

    private static OverdriveStartEligibility.FreshCheck validCheck() {
        return new OverdriveStartEligibility.FreshCheck(
                VIN_A, ORIGIN, DEVICE, DEVICE, ACCOUNT, 3L, NOW - 10_000L, true, true);
    }

    @Test
    public void allowsWhenFreshNativeAuthBindingAndStateAllPass() {
        assertTrue(OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, new ChargingStatus(1, 15, 50),
                false, false, false, NOW));
    }

    @Test
    public void allowsWhenCloudIsOfflineAndStateUnknown() {
        assertTrue(OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, null,
                false, false, false, NOW));
    }

    @Test
    public void blocksKnownIncompatibleCloudStates() {
        assertFalse("unplugged", OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, new ChargingStatus(0, 15, 50),
                false, false, false, NOW));
        assertFalse("already charging", OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, new ChargingStatus(1, 1, 50),
                false, false, false, NOW));
        assertFalse("full", OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, new ChargingStatus(1, 15, 100),
                false, false, false, NOW));
    }

    @Test
    public void blocksUnauthenticatedStaleMismatchedOrAmbiguousState() {
        // Not natively authenticated (e.g. only public /auth/status or cookie).
        OverdriveStartEligibility.FreshCheck reachOnly = new OverdriveStartEligibility.FreshCheck(
                VIN_A, ORIGIN, DEVICE, DEVICE, ACCOUNT, 3L, NOW, true, false);
        assertFalse(OverdriveStartEligibility.canStart(
                reachOnly, VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, null, false, false, false, NOW));

        // Stale check.
        assertFalse(OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, null, false, false, false,
                NOW + OverdriveStartEligibility.OVERDRIVE_FRESHNESS_MS + 1L));

        // Different VIN.
        assertFalse(OverdriveStartEligibility.canStart(
                validCheck(), VIN_B, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, null, false, false, false, NOW));

        // Different deviceId from /auth/status.
        OverdriveStartEligibility.FreshCheck wrongDevice = new OverdriveStartEligibility.FreshCheck(
                VIN_A, ORIGIN, DEVICE, "dev-other", ACCOUNT, 3L, NOW, true, true);
        assertFalse(OverdriveStartEligibility.canStart(
                wrongDevice, VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, null, false, false, false, NOW));

        // Changed revision (disconnect/reauth).
        assertFalse(OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 4L,
                true, false, true, null, false, false, false, NOW));

        // Changed account.
        assertFalse(OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, "acct-2", 3L,
                true, false, true, null, false, false, false, NOW));

        // Ambiguous or unattested binding.
        assertFalse(OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, true, true, null, false, false, false, NOW));
        assertFalse(OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, false, null, false, false, false, NOW));

        // In-flight, outcome unknown, demo build.
        assertFalse(OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, null, true, false, false, NOW));
        assertFalse(OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, null, false, true, false, NOW));
        assertFalse(OverdriveStartEligibility.canStart(
                validCheck(), VIN_A, ORIGIN, DEVICE, ACCOUNT, 3L,
                true, false, true, null, false, false, true, NOW));
    }
}
