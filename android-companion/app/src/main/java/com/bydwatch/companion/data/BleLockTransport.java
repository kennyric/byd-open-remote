package com.bydwatch.companion.data;

/**
 * Optional Bluetooth-key transport for lock/unlock commands.
 *
 * <p>The transport keeps an authenticated BLE session alive. Unauthenticated commands never wait
 * for BLE: the repository sends them over the cloud gateway and then asks the transport to
 * authenticate in the background. Once authenticated, lock/unlock is sent over BLE and only falls
 * back to the cloud when the vehicle does not confirm it.
 */
public interface BleLockTransport {
    enum SessionState {
        /** No Bluetooth key credentials stored yet. */
        NOT_PAIRED,
        /** Paired, but the live BLE session is not authenticated. */
        NOT_CONNECTED,
        /** Paired and a connect + authenticate attempt is in flight. */
        AUTHENTICATING,
        /** Connected and authenticated to the vehicle. */
        CONNECTED
    }

    interface SessionStateListener {
        void onSessionStateChanged(SessionState state);
    }

    boolean isPaired();

    /** VIN of the vehicle this Bluetooth key is paired with, or null when unknown. */
    default String getPairedVin() {
        return null;
    }

    boolean canUseBluetooth();

    /** Whether the BLE key session is already connected and authenticated. */
    boolean isAuthenticated();

    /** Current session state used by the UI indicator. */
    default SessionState getSessionState() {
        if (!isPaired()) return SessionState.NOT_PAIRED;
        return isAuthenticated() ? SessionState.CONNECTED : SessionState.NOT_CONNECTED;
    }

    /** Observe live session changes; transports that do not support it ignore the listener. */
    default void addSessionStateListener(SessionStateListener listener) {
    }

    default void removeSessionStateListener(SessionStateListener listener) {
    }

    /** Start (or join) a background connect + authenticate attempt; never blocks the caller. */
    void requestAuthentication();

    /**
     * Identifier of the current or most recently finished authentication attempt, stable across
     * that attempt's outcome and changed when a new attempt starts. Zero when unknown/none.
     */
    default int getAuthenticationAttemptId() {
        return 0;
    }

    /**
     * Send the requested command over BLE and wait for the vehicle confirmation.
     *
     * <p>Only called when {@link #isAuthenticated()} is {@code true}. Any failure must leave the
     * transport unauthenticated so the caller can fall back to the cloud and the next trigger can
     * authenticate again.
     *
     * @param targetLocked {@code true} to lock, {@code false} to unlock.
     * @return {@code true} only when the vehicle confirmed the command.
     */
    boolean execute(boolean targetLocked);

    /** Drop the authenticated session (failure or unpair). */
    default void disconnect() {
    }
}
