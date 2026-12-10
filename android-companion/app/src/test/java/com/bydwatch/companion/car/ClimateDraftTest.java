package com.bydwatch.companion.car;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Plain JVM: the fan draft is state only, no car framework or codec involved. */
public class ClimateDraftTest {

    @Test
    public void theDraftNeverGoesBelowOneOrAboveSeven() {
        assertEquals(1, new ClimateDraft(0).fanLevel());
        assertEquals(7, new ClimateDraft(99).fanLevel());

        ClimateDraft low = new ClimateDraft(1);
        low.minus();
        assertEquals(1, low.fanLevel());
        assertFalse("no change, so nothing to send", low.isDirty());

        ClimateDraft high = new ClimateDraft(7);
        high.plus();
        assertEquals(7, high.fanLevel());
        assertFalse("no change, so nothing to send", high.isDirty());

        ClimateDraft previous = new ClimateDraft(6);
        previous.plus();
        assertEquals(7, previous.fanLevel());
        assertTrue(previous.isDirty());
    }

    @Test
    public void aSuccessfulApplyClearsTheDirtyFlag() {
        ClimateDraft draft = new ClimateDraft(4);
        draft.plus();
        assertTrue(draft.isDirty());

        draft.applied();

        assertFalse(draft.isDirty());
        assertEquals(5, draft.fanLevel());
    }

    @Test
    public void theCarsOwnLevelIsAdoptedWithoutMarkingTheDraftDirty() {
        ClimateDraft draft = new ClimateDraft(7);

        draft.sync(3);

        assertEquals(3, draft.fanLevel());
        assertFalse(draft.isDirty());
    }
}
