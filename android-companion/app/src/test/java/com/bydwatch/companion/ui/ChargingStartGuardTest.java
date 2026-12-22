package com.bydwatch.companion.ui;

import com.bydwatch.companion.model.ChargingStatus;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ChargingStartGuardTest {

    private static final String VIN_A = "TESTVIN000000000A";
    private static final String VIN_B = "TESTVIN000000000B";

    @Before
    public void setUp() {
        ChargingStartGuard.resetForTesting();
    }

    @After
    public void tearDown() {
        ChargingStartGuard.resetForTesting();
    }

    @Test
    public void blocksSecondStartAcrossRoutesWhileInFlight() {
        ChargingStartGuard.Token first = ChargingStartGuard.begin(
                VIN_A, ChargingStartGuard.Transport.CLOUD);
        assertNotNull(first);
        assertTrue(ChargingStartGuard.isInFlight(VIN_A));
        assertEquals(ChargingStartGuard.Transport.CLOUD,
                ChargingStartGuard.inFlightTransport(VIN_A));

        assertNull("second Cloud tap blocked",
                ChargingStartGuard.begin(VIN_A, ChargingStartGuard.Transport.CLOUD));
        assertNull("cross-route OverDrive tap blocked",
                ChargingStartGuard.begin(VIN_A, ChargingStartGuard.Transport.OVERDRIVE));

        assertNotNull("other VIN stays independent",
                ChargingStartGuard.begin(VIN_B, ChargingStartGuard.Transport.OVERDRIVE));
    }

    @Test
    public void timeoutMarksOutcomeUnknownUntilReconciled() {
        ChargingStartGuard.Token token = ChargingStartGuard.begin(
                VIN_A, ChargingStartGuard.Transport.OVERDRIVE);
        assertNotNull(token);

        ChargingStartGuard.completeUnknown(token);

        assertFalse(ChargingStartGuard.isInFlight(VIN_A));
        assertTrue(ChargingStartGuard.isOutcomeUnknown(VIN_A));
        assertNull("retry blocked until reconciled",
                ChargingStartGuard.begin(VIN_A, ChargingStartGuard.Transport.OVERDRIVE));
        assertNull("cross-route fallback blocked until reconciled",
                ChargingStartGuard.begin(VIN_A, ChargingStartGuard.Transport.CLOUD));

        ChargingStartGuard.reconcile(VIN_A);
        assertFalse(ChargingStartGuard.isOutcomeUnknown(VIN_A));
        assertNotNull("allowed after reconcile",
                ChargingStartGuard.begin(VIN_A, ChargingStartGuard.Transport.OVERDRIVE));
    }

    @Test
    public void staleTokenCannotClearNewerGuardState() {
        ChargingStartGuard.Token first = ChargingStartGuard.begin(
                VIN_A, ChargingStartGuard.Transport.CLOUD);
        ChargingStartGuard.completeKnown(first);

        ChargingStartGuard.Token second = ChargingStartGuard.begin(
                VIN_A, ChargingStartGuard.Transport.OVERDRIVE);
        assertNotNull(second);

        ChargingStartGuard.completeKnown(first);
        assertTrue("stale token must not release active guard",
                ChargingStartGuard.isInFlight(VIN_A));
    }

    @Test
    public void reconcileDoesNotClearActiveInFlight() {
        ChargingStartGuard.Token token = ChargingStartGuard.begin(
                VIN_A, ChargingStartGuard.Transport.CLOUD);
        assertNotNull(token);

        ChargingStartGuard.reconcile(VIN_A);
        assertTrue(ChargingStartGuard.isInFlight(VIN_A));
        assertNull(ChargingStartGuard.begin(VIN_A, ChargingStartGuard.Transport.OVERDRIVE));
    }

    @Test
    public void reconcileIfProvenRequiresChargingOrUnpluggedStatus() {
        ChargingStartGuard.Token token = ChargingStartGuard.begin(
                VIN_A, ChargingStartGuard.Transport.OVERDRIVE);
        ChargingStartGuard.completeUnknown(token);

        assertFalse(ChargingStartGuard.reconcileIfProven(VIN_A, null));
        assertTrue(ChargingStartGuard.isOutcomeUnknown(VIN_A));

        assertFalse("unknown state must not unlock",
                ChargingStartGuard.reconcileIfProven(VIN_A, new ChargingStatus(-1, -1, 50)));
        assertTrue(ChargingStartGuard.isOutcomeUnknown(VIN_A));

        assertFalse("plugged-in waiting does not prove whether start reached car",
                ChargingStartGuard.reconcileIfProven(VIN_A, new ChargingStatus(1, 0, 50)));
        assertTrue(ChargingStartGuard.isOutcomeUnknown(VIN_A));

        assertTrue("active charging proves start outcome",
                ChargingStartGuard.reconcileIfProven(VIN_A, new ChargingStatus(1, 1, 50)));
        assertFalse(ChargingStartGuard.isOutcomeUnknown(VIN_A));

        ChargingStartGuard.Token second = ChargingStartGuard.begin(
                VIN_A, ChargingStartGuard.Transport.CLOUD);
        ChargingStartGuard.completeUnknown(second);
        assertTrue("unplugged proves start cannot be running",
                ChargingStartGuard.reconcileIfProven(VIN_A, new ChargingStatus(0, 0, 50)));
        assertFalse(ChargingStartGuard.isOutcomeUnknown(VIN_A));

        ChargingStartGuard.Token third = ChargingStartGuard.begin(
                VIN_A, ChargingStartGuard.Transport.OVERDRIVE);
        assertNotNull(third);
        assertFalse("must never clear active in-flight",
                ChargingStartGuard.reconcileIfProven(VIN_A, new ChargingStatus(1, 1, 50)));
        assertTrue(ChargingStartGuard.isInFlight(VIN_A));
    }
}
