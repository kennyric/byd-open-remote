package com.bydwatch.companion.car;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Plain JVM: the media transport row maps onto the fan draft without any car framework. */
public class ClimateTransportTest {

    @Test
    public void skipToNextStepsTheFanDraftUp() {
        ClimateDraft draft = new ClimateDraft(4);

        ClimateTransport.step(draft, ClimateTransport.Transport.NEXT);

        assertEquals(5, draft.fanLevel());
        assertTrue(draft.isDirty());
    }

    @Test
    public void skipToPreviousStepsTheFanDraftDownAndClampsAtOne() {
        ClimateDraft draft = new ClimateDraft(2);

        ClimateTransport.step(draft, ClimateTransport.Transport.PREVIOUS);

        assertEquals(1, draft.fanLevel());

        ClimateTransport.step(draft, ClimateTransport.Transport.PREVIOUS);
        assertEquals("previous at the floor stays at one", 1, draft.fanLevel());
    }

    @Test
    public void theOnlyTransportActionsAreTheTwoSkips() {
        assertEquals("no play/pause transport exists", 2,
                ClimateTransport.Transport.values().length);
        assertFalse(otherTransportNamed("PLAY_PAUSE"));
    }

    private static boolean otherTransportNamed(String name) {
        for (ClimateTransport.Transport transport : ClimateTransport.Transport.values()) {
            if (transport.name().equals(name)) return true;
        }
        return false;
    }
}
