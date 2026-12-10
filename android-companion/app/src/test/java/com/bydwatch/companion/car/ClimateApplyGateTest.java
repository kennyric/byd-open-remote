package com.bydwatch.companion.car;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The cloud refuses OPENAIR while the car is READY or moving (code 6042). */
public class ClimateApplyGateTest {

    @Test
    public void drivingBlocksTheSend() {
        assertFalse(ClimateApplyGate.canSend(true));
    }

    @Test
    public void parkedSendsNormally() {
        assertTrue(ClimateApplyGate.canSend(false));
    }

    @Test
    public void the6042RejectionIsRecognised() {
        assertTrue(ClimateApplyGate.isDrivingRejection(
                "Failed to start AC (OPENAIR rejected: code=6042, message=vehicle is ready)"));
        assertTrue(ClimateApplyGate.isDrivingRejection("OPENAIR rejected: code=6042"));
    }

    @Test
    public void otherRejectionsAreNotDrivingRejections() {
        assertFalse(ClimateApplyGate.isDrivingRejection("OPENAIR rejected: code=5001"));
        assertFalse(ClimateApplyGate.isDrivingRejection(null));
        assertFalse(ClimateApplyGate.isDrivingRejection(""));
    }
}
