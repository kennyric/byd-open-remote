package com.bydwatch.companion.car;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The delayed apply owns a foreground service, so only the newest run may tear it down. The
 * watchdog covers a cloud call that never answers.
 */
public class ApplyRunGuardTest {

    private static final class FakeScheduler implements ApplyRunGuard.Scheduler {
        final List<Runnable> tasks = new ArrayList<>();
        final List<Long> delays = new ArrayList<>();
        final List<Runnable> removed = new ArrayList<>();

        @Override
        public void postDelayed(Runnable task, long delayMs) {
            tasks.add(task);
            delays.add(delayMs);
        }

        @Override
        public void removeCallbacks(Runnable task) {
            removed.add(task);
        }
    }

    @Test
    public void onlyTheNewestRunCanComplete() {
        FakeScheduler scheduler = new FakeScheduler();
        ApplyRunGuard guard = new ApplyRunGuard(scheduler, () -> {
        });

        long first = guard.begin();
        long second = guard.begin();

        assertFalse("a superseded run must not tear the service down", guard.complete(first));
        assertTrue(guard.complete(second));
    }

    @Test
    public void theWatchdogTearsDownTheCurrentRunAfterFifteenSeconds() {
        FakeScheduler scheduler = new FakeScheduler();
        int[] timeouts = {0};
        ApplyRunGuard guard = new ApplyRunGuard(scheduler, () -> timeouts[0]++);

        long run = guard.begin();
        guard.armWatchdog(run);

        assertEquals("one watchdog scheduled", 1, scheduler.tasks.size());
        assertEquals(15_000L, scheduler.delays.get(0).longValue());

        scheduler.tasks.get(0).run();

        assertEquals(1, timeouts[0]);
        assertFalse("a fired watchdog is not left armed", guard.hasWatchdog());
    }

    @Test
    public void aSupersededWatchdogDoesNothing() {
        FakeScheduler scheduler = new FakeScheduler();
        int[] timeouts = {0};
        ApplyRunGuard guard = new ApplyRunGuard(scheduler, () -> timeouts[0]++);

        long oldRun = guard.begin();
        guard.armWatchdog(oldRun);
        Runnable staleWatchdog = scheduler.tasks.get(0);

        guard.begin();
        staleWatchdog.run();

        assertEquals("a stale watchdog must not stop the newer run", 0, timeouts[0]);
    }

    @Test
    public void completionDisarmsTheWatchdog() {
        FakeScheduler scheduler = new FakeScheduler();
        ApplyRunGuard guard = new ApplyRunGuard(scheduler, () -> {
        });

        long run = guard.begin();
        guard.armWatchdog(run);

        assertTrue(guard.complete(run));

        assertFalse("the watchdog is removed on completion", guard.hasWatchdog());
        assertEquals(1, scheduler.removed.size());
    }
}
