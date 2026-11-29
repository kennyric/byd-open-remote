package com.bydwatch.companion.model;

/**
 * How stale a reading is, in the unit a person would say it in: "just now", "4 min ago", "3 h ago".
 *
 * <p>Pure so the wording decision is testable; the actual string lives in resources.
 */
public final class Freshness {

    public enum Unit { NOW, MINUTES, HOURS, DAYS }

    public final Unit unit;
    public final int value;

    private Freshness(Unit unit, int value) {
        this.unit = unit;
        this.value = value;
    }

    public static Freshness of(long ageSeconds) {
        long age = Math.max(0L, ageSeconds);
        if (age < 60L) return new Freshness(Unit.NOW, 0);
        if (age < 3600L) return new Freshness(Unit.MINUTES, (int) (age / 60L));
        if (age < 86400L) return new Freshness(Unit.HOURS, (int) (age / 3600L));
        return new Freshness(Unit.DAYS, (int) (age / 86400L));
    }

    /** Green dot territory: the reading is recent enough to trust without thinking. */
    public boolean isFresh() {
        return unit == Unit.NOW || (unit == Unit.MINUTES && value <= 5);
    }
}
