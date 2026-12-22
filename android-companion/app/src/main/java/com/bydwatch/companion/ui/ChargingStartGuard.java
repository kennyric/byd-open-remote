package com.bydwatch.companion.ui;

import androidx.annotation.VisibleForTesting;

import com.bydwatch.companion.lab.OverdriveSession;
import com.bydwatch.companion.model.ChargingStatus;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared process-scoped guard preventing duplicate charging start commands across routes
 * (BYD Cloud and OverDrive), rapid taps, and Activity rotation/recreation.
 *
 * <p>A timeout or transport failure marks the outcome UNKNOWN for that VIN, blocking retries
 * and cross-route fallbacks until the user explicitly refreshes/reconciles vehicle status.
 */
public final class ChargingStartGuard {

    public enum Transport {
        CLOUD,
        OVERDRIVE
    }

    public static final class Token {
        public final String vin;
        public final Transport transport;
        final long id;

        Token(String vin, Transport transport, long id) {
            this.vin = vin;
            this.transport = transport;
            this.id = id;
        }
    }

    private static final class Entry {
        long inFlightId;
        Transport inFlightTransport;
        boolean outcomeUnknown;
        Transport unknownTransport;
    }

    private static final AtomicLong IDS = new AtomicLong(0L);
    private static final Map<String, Entry> ENTRIES = new HashMap<>();

    private ChargingStartGuard() {}

    public static synchronized Token begin(String vin, Transport transport) {
        String key = OverdriveSession.normalizeVin(vin);
        if (key.isEmpty() || transport == null) return null;
        Entry entry = ENTRIES.get(key);
        if (entry == null) {
            entry = new Entry();
            ENTRIES.put(key, entry);
        }
        if (entry.inFlightId != 0L || entry.outcomeUnknown) {
            return null;
        }
        long id = IDS.incrementAndGet();
        entry.inFlightId = id;
        entry.inFlightTransport = transport;
        return new Token(key, transport, id);
    }

    public static synchronized void completeKnown(Token token) {
        if (token == null) return;
        Entry entry = ENTRIES.get(token.vin);
        if (entry == null || entry.inFlightId != token.id) return;
        entry.inFlightId = 0L;
        entry.inFlightTransport = null;
        entry.outcomeUnknown = false;
        entry.unknownTransport = null;
    }

    public static synchronized void completeUnknown(Token token) {
        if (token == null) return;
        Entry entry = ENTRIES.get(token.vin);
        if (entry == null || entry.inFlightId != token.id) return;
        entry.inFlightId = 0L;
        entry.inFlightTransport = null;
        entry.outcomeUnknown = true;
        entry.unknownTransport = token.transport;
    }

    /**
     * Clears an outcome-unknown lock ONLY when fresh vehicle charging status proves the outcome:
     * either charging is now active ({@link ChargingStatus#isCharging()}) or the plug is
     * disconnected ({@code connectState == 0}). A merely successful read returning plugged-in/waiting
     * or unknown state keeps the guard locked. Never clears active in-flight state.
     */
    public static synchronized boolean reconcileIfProven(String vin, ChargingStatus status) {
        String key = OverdriveSession.normalizeVin(vin);
        Entry entry = ENTRIES.get(key);
        if (entry == null || entry.inFlightId != 0L || !entry.outcomeUnknown) return false;
        if (status == null || (!status.isCharging() && status.connectState() != 0)) {
            return false;
        }
        entry.outcomeUnknown = false;
        entry.unknownTransport = null;
        return true;
    }

    /**
     * Clears an outcome-unknown lock after explicit user confirmation following actual status
     * reconciliation. Never call this automatically from a read that did not prove the outcome,
     * and never clears active in-flight state.
     */
    public static synchronized void reconcile(String vin) {
        String key = OverdriveSession.normalizeVin(vin);
        Entry entry = ENTRIES.get(key);
        if (entry == null || entry.inFlightId != 0L) return;
        entry.outcomeUnknown = false;
        entry.unknownTransport = null;
    }

    public static synchronized boolean isInFlight(String vin) {
        Entry entry = ENTRIES.get(OverdriveSession.normalizeVin(vin));
        return entry != null && entry.inFlightId != 0L;
    }

    public static synchronized Transport inFlightTransport(String vin) {
        Entry entry = ENTRIES.get(OverdriveSession.normalizeVin(vin));
        return entry != null && entry.inFlightId != 0L ? entry.inFlightTransport : null;
    }

    public static synchronized boolean isOutcomeUnknown(String vin) {
        Entry entry = ENTRIES.get(OverdriveSession.normalizeVin(vin));
        return entry != null && entry.outcomeUnknown;
    }

    public static synchronized Transport outcomeUnknownTransport(String vin) {
        Entry entry = ENTRIES.get(OverdriveSession.normalizeVin(vin));
        return entry != null && entry.outcomeUnknown ? entry.unknownTransport : null;
    }

    @VisibleForTesting
    public static synchronized void resetForTesting() {
        ENTRIES.clear();
    }
}
