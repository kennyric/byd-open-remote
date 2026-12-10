package com.bydwatch.companion.car;

import androidx.annotation.Nullable;

/**
 * The BYD cloud refuses OPENAIR while the car is in READY or moving (code 6042), and there is no
 * alternative endpoint, so the panel must not send while driving.
 */
public final class ClimateApplyGate {

    public static final String DRIVING_REJECTION_CODE = "6042";

    private ClimateApplyGate() {
    }

    /** True only when the car is parked; a driving car never receives a climate command. */
    public static boolean canSend(boolean driving) {
        return !driving;
    }

    /** Recognises the cloud's driving rejection so it can be shown as a friendly message. */
    public static boolean isDrivingRejection(@Nullable String errorText) {
        return errorText != null && errorText.contains(DRIVING_REJECTION_CODE);
    }
}
