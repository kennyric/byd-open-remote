package com.bydwatch.companion.car;

/**
 * Debounces the automatic apply after a fan-level skip: each new skip cancels the previous pending
 * apply and starts the wait again. A delay of 0 turns the feature off.
 */
public final class ClimateAutoApply {

    public interface Scheduler {
        void schedule(Runnable task, long delayMs);

        void cancel(Runnable task);
    }

    private final Scheduler scheduler;
    private final Runnable apply;
    private Runnable pending;

    public ClimateAutoApply(Scheduler scheduler, Runnable apply) {
        this.scheduler = scheduler;
        this.apply = apply;
    }

    /** Cancels any pending apply and schedules one when the delay is enabled. */
    public void afterFanChange(int delayMs) {
        afterFanChange(delayMs, apply);
    }

    /** Schedules a run-specific action, so the caller can capture its generation. */
    public void afterFanChange(int delayMs, Runnable action) {
        cancel();
        if (delayMs <= 0 || action == null) return;
        pending = () -> {
            pending = null;
            action.run();
        };
        scheduler.schedule(pending, delayMs);
    }

    public void cancel() {
        if (pending != null) {
            scheduler.cancel(pending);
            pending = null;
        }
    }

    public boolean hasPending() {
        return pending != null;
    }
}
