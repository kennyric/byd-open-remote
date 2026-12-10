package com.bydwatch.companion.car;

/**
 * Maps the media transport row onto the fan draft. Only the two skips exist: play/pause is not
 * advertised, so a skip is the explicit user action that feeds the debounced apply.
 */
public final class ClimateTransport {

    public enum Transport {
        NEXT, PREVIOUS
    }

    private ClimateTransport() {
    }

    /** Applies a skip to the draft; the caller refreshes metadata and lets the debounce send it. */
    public static void step(ClimateDraft draft, Transport transport) {
        if (transport == Transport.NEXT) {
            draft.plus();
        } else {
            draft.minus();
        }
    }
}
