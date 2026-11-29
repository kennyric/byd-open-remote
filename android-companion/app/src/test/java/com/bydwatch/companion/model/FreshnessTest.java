package com.bydwatch.companion.model;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FreshnessTest {

    @Test
    public void bucketsAnAgeIntoTheLargestUnitThatFits() {
        assertEquals(Freshness.Unit.NOW, Freshness.of(0).unit);
        assertEquals(Freshness.Unit.NOW, Freshness.of(59).unit);
        assertEquals(Freshness.Unit.MINUTES, Freshness.of(60).unit);
        assertEquals(1, Freshness.of(60).value);
        assertEquals(59, Freshness.of(3599).value);
        assertEquals(Freshness.Unit.HOURS, Freshness.of(3600).unit);
        assertEquals(5, Freshness.of(5 * 3600 + 120).value);
        assertEquals(Freshness.Unit.DAYS, Freshness.of(26 * 3600).unit);
        assertEquals(1, Freshness.of(26 * 3600).value);
    }

    @Test
    public void negativeAgesAreClampedToNow() {
        assertEquals(Freshness.Unit.NOW, Freshness.of(-500).unit);
    }

    @Test
    public void freshMeansWithinFiveMinutes() {
        assertTrue(Freshness.of(0).isFresh());
        assertTrue(Freshness.of(5 * 60 + 59).isFresh());
        assertFalse(Freshness.of(6 * 60).isFresh());
        assertFalse(Freshness.of(2 * 3600).isFresh());
    }
}
