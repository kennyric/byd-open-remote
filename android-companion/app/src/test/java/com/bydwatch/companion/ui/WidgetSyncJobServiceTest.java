package com.bydwatch.companion.ui;

import android.app.AlarmManager;
import android.app.Application;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.appwidget.AppWidgetManager;
import android.content.Context;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepositoryTest;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.model.VehicleStatus;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowAlarmManager;
import org.robolectric.shadows.ShadowAppWidgetManager;
import org.robolectric.shadows.ShadowJobService;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * The unlock burst: two fast polls after an in-app unlock, so a drive that starts a minute later
 * is still recorded at the driving cadence instead of waiting out the idle interval.
 */
@RunWith(RobolectricTestRunner.class)
public class WidgetSyncJobServiceTest {

    private static final long MINUTE = 60_000L;

    private Application app;
    private BydRepositoryTest.InMemoryConfigStore configStore;
    private BydRepository repository;

    @Before
    public void setUp() {
        BydWatchApp.resetForTesting();
        app = RuntimeEnvironment.getApplication();
        app.getSharedPreferences("byd_widget_prefs", Context.MODE_PRIVATE).edit().clear().commit();

        configStore = new BydRepositoryTest.InMemoryConfigStore();
        configStore.setWidgetSyncIntervalMinutes(30);
        configStore.setDriveTrackingEnabled(false);
        repository = new BydRepository(new BydRepositoryTest.FakeBydGateway(), configStore);
        BydWatchApp.setTestDependencies(configStore, repository);
    }

    private void cachedChargingStatus() {
        repository.setCachedStatus(new VehicleStatus.Builder(60, 250, true, false, null, 22, 1_700_000_000L)
                .vin("VINCHARGING")
                .chargingState(VehicleStatus.CHARGING_ACTIVE)
                .chargePowerKw(7.2)
                .build());
    }

    private static JobScheduler scheduler(Context context) {
        return (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
    }

    private static void createActiveWidget(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        ShadowAppWidgetManager shadowMgr = Shadows.shadowOf(mgr);
        shadowMgr.createWidget(VehicleWidgetProvider.class, R.layout.widget_vehicle_2x2);
    }

    @Test
    public void chargingCapsTheCadenceAtFiveMinutes() {
        assertEquals(5, WidgetSyncJobService.CHARGING_INTERVAL_MINUTES);
        cachedChargingStatus();

        assertEquals(5, WidgetSyncJobService.getConfiguredIntervalMinutes(app));
    }

    @Test
    public void aConnectedButNotChargingCarKeepsTheIdleCadence() {
        repository.setCachedStatus(new VehicleStatus.Builder(60, 250, true, false, null, 22, 1_700_000_000L)
                .vin("VINCONNECTED")
                .chargingState(VehicleStatus.CHARGING_CONNECTED)
                .build());

        assertEquals(30, WidgetSyncJobService.getConfiguredIntervalMinutes(app));
    }

    @Test
    public void chargingKeepsTheSchedulerNeededAndArmsTheShortAlarm() {
        createActiveWidget(app);
        WidgetSyncJobService.rescheduleIfIntervalChanged(app);
        assertEquals(30 * MINUTE,
                scheduler(app).getPendingJob(WidgetSyncJobService.JOB_ID_PERIODIC_SYNC).getIntervalMillis());

        cachedChargingStatus();

        assertTrue(WidgetSyncJobService.isSchedulerNeeded(app));
        assertNull("Charging cadence (<15m) must not stay on JobScheduler",
                scheduler(app).getPendingJob(WidgetSyncJobService.JOB_ID_PERIODIC_SYNC));
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        ShadowAlarmManager shadowAlarm = Shadows.shadowOf(am);
        assertFalse("Charging cadence should arm the short AlarmManager wakeup",
                shadowAlarm.getScheduledAlarms().isEmpty());
        assertEquals(5, WidgetSyncJobService.getConfiguredIntervalMinutes(app));
    }

    @Test
    public void drivingKeepsTheFastCadenceWithNoBurst() {
        assertTrue(WidgetSyncJobService.driveCadenceActive(true, true, 0L, 1_000_000L));
    }

    @Test
    public void theBurstKeepsTheFastCadenceWhileTheCarIsStillParked() {
        long now = 1_000_000L;
        long burstUntil = now + 2 * MINUTE;

        assertTrue(WidgetSyncJobService.driveCadenceActive(true, false, burstUntil, now));
    }

    @Test
    public void theBurstEndsAndTheIdleCadenceReturns() {
        long now = 1_000_000L;
        long burstUntil = now - 1L;

        assertFalse(WidgetSyncJobService.driveCadenceActive(true, false, burstUntil, now));
    }

    @Test
    public void aBurstOnlyAppliesWhenDriveTrackingIsOn() {
        long now = 1_000_000L;

        assertFalse(WidgetSyncJobService.driveCadenceActive(false, true, now + MINUTE, now));
        assertFalse(WidgetSyncJobService.driveCadenceActive(false, false, now + MINUTE, now));
    }

    @Test
    public void aBurstFromAClockJumpIsIgnoredInsteadOfPollingForever() {
        long now = 1_000_000L;

        assertFalse(WidgetSyncJobService.driveCadenceActive(
                true, false, now + 3 * 60 * MINUTE, now));
    }

    @Test
    public void theBurstCoversTwoDriveCycles() {
        long now = 1_000_000L;

        assertEquals(now + 2 * 3 * MINUTE, WidgetSyncJobService.driveBurstUntilMs(now, 3));
        assertEquals(now + 2 * 1 * MINUTE, WidgetSyncJobService.driveBurstUntilMs(now, 1));
    }

    @Test
    public void anUnchangedIntervalLeavesThePeriodicJobAlone() {
        createActiveWidget(app);
        WidgetSyncJobService.rescheduleIfIntervalChanged(app);

        JobScheduler scheduler = scheduler(app);
        JobInfo scheduled = scheduler.getPendingJob(WidgetSyncJobService.JOB_ID_PERIODIC_SYNC);
        assertNotNull(scheduled);
        assertEquals(30 * MINUTE, scheduled.getIntervalMillis());

        WidgetSyncJobService.rescheduleIfIntervalChanged(app);

        // The same JobInfo instance is still there: nothing was cancelled and re-scheduled.
        assertSame(scheduled, scheduler.getPendingJob(WidgetSyncJobService.JOB_ID_PERIODIC_SYNC));
        assertEquals(30 * MINUTE,
                scheduler.getPendingJob(WidgetSyncJobService.JOB_ID_PERIODIC_SYNC).getIntervalMillis());
    }

    @Test
    public void aChangedIntervalReschedulesThePeriodicJob() {
        createActiveWidget(app);
        WidgetSyncJobService.rescheduleIfIntervalChanged(app);
        assertEquals(30 * MINUTE,
                scheduler(app).getPendingJob(WidgetSyncJobService.JOB_ID_PERIODIC_SYNC).getIntervalMillis());

        configStore.setWidgetSyncIntervalMinutes(60);
        WidgetSyncJobService.rescheduleIfIntervalChanged(app);

        JobInfo rescheduled = scheduler(app).getPendingJob(WidgetSyncJobService.JOB_ID_PERIODIC_SYNC);
        assertNotNull(rescheduled);
        assertEquals(60 * MINUTE, rescheduled.getIntervalMillis());
    }

    @Test
    public void onStartJobDoesNotForceRescheduleAnUnchangedInterval() {
        createActiveWidget(app);
        WidgetSyncJobService.rescheduleIfIntervalChanged(app);
        JobInfo before = scheduler(app).getPendingJob(WidgetSyncJobService.JOB_ID_PERIODIC_SYNC);
        assertNotNull(before);
        assertEquals(30 * MINUTE, before.getIntervalMillis());

        WidgetSyncJobService service =
                Robolectric.buildService(WidgetSyncJobService.class).create().get();
        // The config store has no credentials, so the sync path completes synchronously.
        assertFalse(service.onStartJob(null));

        ShadowJobService shadowService = Shadows.shadowOf(service);
        assertTrue(shadowService.getIsJobFinished());

        JobInfo after = scheduler(app).getPendingJob(WidgetSyncJobService.JOB_ID_PERIODIC_SYNC);
        assertNotNull(after);
        assertSame(before, after);
        assertEquals(30 * MINUTE, after.getIntervalMillis());
    }
}
