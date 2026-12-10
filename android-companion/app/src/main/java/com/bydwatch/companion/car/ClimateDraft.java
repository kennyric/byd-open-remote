package com.bydwatch.companion.car;

import com.bydwatch.companion.data.ConfigStore;

/**
 * Pending fan level for the Android Auto climate panel. Plain Java on purpose: the value rules can
 * be exercised without a car host.
 */
public final class ClimateDraft {

    /** Clamps any level into the fan range the car accepts. */
    public static int clamp(int level) {
        return Math.max(ConfigStore.MIN_FAN_LEVEL, Math.min(ConfigStore.MAX_FAN_LEVEL, level));
    }

    private int fanLevel;
    private boolean dirty;

    public ClimateDraft(int fanLevel) {
        this.fanLevel = clamp(fanLevel);
    }

    public int fanLevel() {
        return fanLevel;
    }

    /** True when the level differs from what the car last confirmed. */
    public boolean isDirty() {
        return dirty;
    }

    public void minus() {
        setFanLevel(fanLevel - 1);
    }

    public void plus() {
        setFanLevel(fanLevel + 1);
    }

    /** Adopts the level the car reports, without counting it as an unsent edit. */
    public void sync(int level) {
        fanLevel = clamp(level);
        dirty = false;
    }

    /** The command reached the car, so the draft is no longer pending. */
    public void applied() {
        dirty = false;
    }

    /** Forgets the pending edit without marking anything as sent, e.g. when the panel goes away. */
    public void markClean() {
        dirty = false;
    }

    private void setFanLevel(int level) {
        int next = clamp(level);
        if (next == fanLevel) return;
        fanLevel = next;
        dirty = true;
    }
}
