package com.bydwatch.companion.car;

/**
 * The centre play button is a manual apply, so the host also fires onPlay on startup. A play may
 * only apply when a transport already came from the driver in this panel session AND the draft
 * still holds an unsent edit.
 */
public final class ClimateResumeGuard {

    private final ClimateDraft draft;
    private boolean userTransport;

    public ClimateResumeGuard(ClimateDraft draft) {
        this.draft = draft;
    }

    /** A skip press in this panel session. */
    public void onUserTransport() {
        userTransport = true;
    }

    /** True only for an explicit play with an unsent draft. */
    public boolean shouldApplyOnPlay() {
        return userTransport && draft.isDirty();
    }
}
