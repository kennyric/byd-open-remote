package com.bydwatch.companion.ui;

import android.animation.ValueAnimator;

/** Single place to respect the system animator duration scale (including battery saver). */
final class ChargingMotion {

    private static Boolean testEnabled;

    private ChargingMotion() {
    }

    static boolean enabled() {
        return testEnabled != null ? testEnabled : ValueAnimator.areAnimatorsEnabled();
    }

    static void setEnabledForTesting(Boolean enabled) {
        testEnabled = enabled;
    }

    static void resetForTesting() {
        testEnabled = null;
    }
}
