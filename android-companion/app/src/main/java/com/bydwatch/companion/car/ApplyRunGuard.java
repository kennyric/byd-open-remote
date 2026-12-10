package com.bydwatch.companion.car;

/**
 * Owns the generation of the delayed apply and its watchdog, so only the newest run may tear the
 * foreground service down. A cloud call that never answers is stopped by the 15 s watchdog.
 */
public final class ApplyRunGuard {

    public static final long WATCHDOG_MS = 15_000L;

    public interface Scheduler {
        void postDelayed(Runnable task, long delayMs);

        void removeCallbacks(Runnable task);
    }

    private final Scheduler scheduler;
    private final Runnable onWatchdogTimeout;
    private long generation;
    private Runnable watchdog;

    public ApplyRunGuard(Scheduler scheduler, Runnable onWatchdogTimeout) {
        this.scheduler = scheduler;
        this.onWatchdogTimeout = onWatchdogTimeout;
    }

    /** A skip starts a new run; anything older becomes stale. */
    public long begin() {
        return ++generation;
    }

    public boolean isCurrent(long run) {
        return run == generation;
    }

    /** The runnable entry arms the watchdog for its own generation. */
    public void armWatchdog(long run) {
        removeWatchdog();
        watchdog = () -> {
            if (run != generation) return;
            watchdog = null;
            onWatchdogTimeout.run();
        };
        scheduler.postDelayed(watchdog, WATCHDOG_MS);
    }

    /** Cloud answered: returns true when this run is still the one that owns the foreground. */
    public boolean complete(long run) {
        if (run != generation) return false;
        removeWatchdog();
        return true;
    }

    public boolean hasWatchdog() {
        return watchdog != null;
    }

    private void removeWatchdog() {
        if (watchdog == null) return;
        scheduler.removeCallbacks(watchdog);
        watchdog = null;
    }
}
