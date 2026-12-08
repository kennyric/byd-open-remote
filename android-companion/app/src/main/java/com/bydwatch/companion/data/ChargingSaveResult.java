package com.bydwatch.companion.data;

/** Outcome of a smart-charging save request. */
public enum ChargingSaveResult {
    /** The cloud accepted the change and the car confirmed it. */
    APPLIED,
    /** The cloud accepted the request but the car has not confirmed yet. */
    NOT_CONFIRMED
}
