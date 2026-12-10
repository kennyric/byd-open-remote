package com.bydwatch.companion.car;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The centre play button is the manual apply, but Android Auto also fires onPlay on startup. A play
 * only applies when the driver pressed a transport in this panel session and the draft is dirty.
 */
public class ClimateResumeGuardTest {

    @Test
    public void aPlayWithACleanDraftDoesNothing() {
        ClimateDraft draft = new ClimateDraft(4);
        ClimateResumeGuard guard = new ClimateResumeGuard(draft);
        guard.onUserTransport();

        assertFalse("nothing pending to send", guard.shouldApplyOnPlay());
    }

    @Test
    public void aPlayAfterASkipApplies() {
        ClimateDraft draft = new ClimateDraft(4);
        ClimateResumeGuard guard = new ClimateResumeGuard(draft);

        draft.plus();
        guard.onUserTransport();

        assertTrue(guard.shouldApplyOnPlay());
    }

    @Test
    public void anAutoPlayWithoutAnyUserTransportDoesNothing() {
        ClimateDraft draft = new ClimateDraft(4);
        ClimateResumeGuard guard = new ClimateResumeGuard(draft);
        draft.plus();

        assertFalse("the startup auto play must not actuate the car", guard.shouldApplyOnPlay());
    }
}
