package com.bydwatch.companion.car;

import com.bydwatch.companion.data.ConfigStore;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The debounce that sends a skipped fan level after the driver stops tapping. */
public class ClimateAutoApplyTest {

    private static final class FakeScheduler implements ClimateAutoApply.Scheduler {
        final List<Runnable> scheduled = new ArrayList<>();
        final List<Long> delays = new ArrayList<>();
        int cancels;

        @Override
        public void schedule(Runnable task, long delayMs) {
            scheduled.add(task);
            delays.add(delayMs);
        }

        @Override
        public void cancel(Runnable task) {
            cancels++;
        }
    }

    @Test
    public void anotherSkipCancelsThePreviousPendingApply() {
        FakeScheduler scheduler = new FakeScheduler();
        ClimateAutoApply auto = new ClimateAutoApply(scheduler, () -> {
        });

        auto.afterFanChange(1000);
        auto.afterFanChange(1000);

        assertEquals("the first pending apply is cancelled", 1, scheduler.cancels);
        assertEquals(2, scheduler.scheduled.size());
        assertEquals(1000L, scheduler.delays.get(1).longValue());
        assertTrue(auto.hasPending());
    }

    @Test
    public void zeroDelayMeansNoAutoApply() {
        FakeScheduler scheduler = new FakeScheduler();
        ClimateAutoApply auto = new ClimateAutoApply(scheduler, () -> {
        });

        auto.afterFanChange(0);

        assertEquals("0 turns auto-apply off", 0, scheduler.scheduled.size());
        assertFalse(auto.hasPending());
    }

    @Test
    public void cancellingRemovesThePendingApply() {
        FakeScheduler scheduler = new FakeScheduler();
        ClimateAutoApply auto = new ClimateAutoApply(scheduler, () -> {
        });

        auto.afterFanChange(1000);
        auto.cancel();

        assertFalse("a play during the debounce window cancels the pending apply", auto.hasPending());
        assertEquals(1, scheduler.cancels);
        assertEquals("nothing extra was scheduled", 1, scheduler.scheduled.size());
    }

    @Test
    public void zeroDelayAlsoCancelsAnAlreadyPendingApply() {
        FakeScheduler scheduler = new FakeScheduler();
        ClimateAutoApply auto = new ClimateAutoApply(scheduler, () -> {
        });

        auto.afterFanChange(1000);
        auto.afterFanChange(0);

        assertEquals(1, scheduler.cancels);
        assertEquals("nothing new was scheduled", 1, scheduler.scheduled.size());
        assertFalse(auto.hasPending());
    }

    @Test
    public void aThousandMillisecondDelaySchedules() {
        FakeScheduler scheduler = new FakeScheduler();
        ClimateAutoApply auto = new ClimateAutoApply(scheduler, () -> {
        });

        auto.afterFanChange(1000);

        assertEquals(1, scheduler.scheduled.size());
        assertEquals(1000L, scheduler.delays.get(0).longValue());
        assertTrue(auto.hasPending());
    }

    @Test
    public void theScheduledApplyRunsOnceAndClearsThePendingState() {
        FakeScheduler scheduler = new FakeScheduler();
        int[] runs = {0};
        ClimateAutoApply auto = new ClimateAutoApply(scheduler, () -> runs[0]++);

        auto.afterFanChange(300);
        scheduler.scheduled.get(0).run();

        assertEquals(1, runs[0]);
        assertFalse("nothing left to cancel", auto.hasPending());
    }

    @Test
    public void theDelayIsClampedToTheSupportedRange() {
        assertEquals(0, ConfigStore.normalizeMediaApplyDelayMs(0));
        assertEquals("negatives clamp to 0 (off)", 0, ConfigStore.normalizeMediaApplyDelayMs(-250));
        assertEquals("values above 5000 clamp to 5000",
                ConfigStore.MAX_MEDIA_APPLY_DELAY_MS, ConfigStore.normalizeMediaApplyDelayMs(6_000));
        assertEquals(1_000, ConfigStore.normalizeMediaApplyDelayMs(1_000));
        assertEquals("small steps stay valid", 100, ConfigStore.normalizeMediaApplyDelayMs(100));
        assertEquals(1_000, ConfigStore.DEFAULT_MEDIA_APPLY_DELAY_MS);
    }
}
