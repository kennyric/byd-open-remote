package com.bydwatch.companion;

/**
 * Single feature flag for the Huawei watch bridge UI.
 *
 * <p>{@link #WATCH_BRIDGE_ENABLED} is {@code false} for now: it hides every watch bridge surface
 * (drawer entry, main-page card, Advanced toggle and the splash notice). Nothing was deleted — the
 * layouts, strings, services and settings stay in the tree, so flipping this to {@code true}
 * restores the whole bridge UI.
 */
public final class FeatureFlags {

    public static final boolean WATCH_BRIDGE_ENABLED = false;

    /** True when the watch bridge surfaces may be shown. */
    public static boolean watchBridgeVisible() {
        return WATCH_BRIDGE_ENABLED;
    }

    private FeatureFlags() {
    }
}
