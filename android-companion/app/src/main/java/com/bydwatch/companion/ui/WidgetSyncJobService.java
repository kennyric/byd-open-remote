package com.bydwatch.companion.ui;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.DebugLogStore;
import com.bydwatch.companion.data.LocationStore;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.protocol.WatchProtocol;

/**
 * Background scheduler that refreshes cached EV telemetry for home-screen widgets
 * at the user-configured interval (minutes or hours) without opening the app.
 * Intervals >= 15 min use JobScheduler; shorter intervals chain AlarmManager wakeups.
 */
public class WidgetSyncJobService extends JobService {

    public static final int JOB_ID_PERIODIC_SYNC = 4101;
    public static final int ALARM_REQ_AUTO_SYNC = 4102;
    public static final int MIN_JOB_SCHEDULER_MINUTES = 15;
    public static final int CHARGING_INTERVAL_MINUTES = 5;
    public static final long PERIOD_MS = ConfigStore.DEFAULT_WIDGET_SYNC_MINUTES * 60L * 1000L;
    static final long RECENT_VEHICLE_ON_MAX_AGE_MS = 45L * 60L * 1000L;

    /**
     * An in-app unlock arms this many fast polls. The last one either finds the car moving (and the
     * driving cadence takes over) or confirms it stayed parked, so the idle interval resumes.
     */
    static final int DRIVE_BURST_CYCLES = 2;
    /**
     * Ceiling on how far ahead a burst may point. Guards against a clock jump turning a six-minute
     * burst into a permanently fast cadence.
     */
    static final long DRIVE_BURST_MAX_AGE_MS = 2L * 60L * 60L * 1000L;

    /** Last interval armed on the short-interval alarm, so a cadence change re-arms immediately. */
    private static volatile long lastShortIntervalMs = 0L;

    public static int getConfiguredIntervalMinutes(Context context) {
        BydWatchApp app = BydWatchApp.getInstance();
        if (app == null && context != null && context.getApplicationContext() instanceof BydWatchApp) {
            app = (BydWatchApp) context.getApplicationContext();
        }
        ConfigStore cfg = app != null ? app.getConfigStore() : null;
        if (cfg == null) {
            return ConfigStore.DEFAULT_WIDGET_SYNC_MINUTES;
        }
        int minutes = Math.max(ConfigStore.MIN_WIDGET_SYNC_MINUTES,
                Math.min(ConfigStore.MAX_WIDGET_SYNC_MINUTES, cfg.getWidgetSyncIntervalMinutes()));
        if (isCharging(context)) {
            minutes = Math.min(minutes, CHARGING_INTERVAL_MINUTES);
        }
        if (driveCadenceActive(cfg.isDriveTrackingEnabled(), isDriving(context),
                cfg.getDriveBurstUntilMs(), System.currentTimeMillis())) {
            minutes = Math.min(minutes, cfg.getDriveIntervalMinutes());
        }
        return minutes;
    }

    /**
     * Whether the fast cadence applies right now: the car is moving, or an in-app unlock armed a
     * burst that has not run out yet.
     */
    static boolean driveCadenceActive(boolean trackingEnabled, boolean driving,
                                      long burstUntilMs, long nowMs) {
        if (!trackingEnabled) return false;
        if (driving) return true;
        long remaining = burstUntilMs - nowMs;
        return burstUntilMs > 0L && remaining > 0L && remaining <= DRIVE_BURST_MAX_AGE_MS;
    }

    /** When an unlock burst armed now would end, at two drive cycles from now. */
    public static long driveBurstUntilMs(long nowMs, int driveIntervalMinutes) {
        int minutes = Math.max(1, driveIntervalMinutes);
        return nowMs + DRIVE_BURST_CYCLES * minutes * 60_000L;
    }

    /** The periodic job is needed for widgets, charging, and history while drive tracking is on. */
    public static boolean isSchedulerNeeded(Context context) {
        if (hasAnyActiveWidgets(context)) return true;
        if (isCharging(context)) return true;
        if (com.bydwatch.companion.automation.AutomationStore.anyAlertsEnabled(context)) return true;
        BydWatchApp app = resolveApp(context);
        ConfigStore cfg = app != null ? app.getConfigStore() : null;
        return cfg != null && cfg.isDriveTrackingEnabled();
    }

    /** True while the cached status reports an actively charging battery. */
    private static boolean isCharging(Context context) {
        BydWatchApp app = resolveApp(context);
        if (app == null) return false;
        try {
            if (app.getRepository() != null && app.getRepository().getCachedStatus() != null) {
                return app.getRepository().getCachedStatus().chargingState
                        == VehicleStatus.CHARGING_ACTIVE;
            }
        } catch (Throwable unavailable) {
            // Fall through: no cached telemetry means no charging cadence.
        }
        return false;
    }

    /** True when the car is moving: a recent breadcrumb pair that moved, or the ignition is on. */
    private static boolean isDriving(Context context) {
        BydWatchApp app = resolveApp(context);
        ConfigStore cfg = app != null ? app.getConfigStore() : null;
        if (cfg == null) return false;
        LocationStore store = LocationStore.get(context);
        if (store != null && store.isDriving(cfg.getVin())) return true;
        try {
            if (app.getRepository() != null && app.getRepository().getCachedStatus() != null) {
                return app.getRepository().getCachedStatus().vehicleOn;
            }
        } catch (Throwable unavailable) {
            // Fall through to persisted state when repository is unavailable.
        }
        return cfg.isRecentlyVehicleOn(RECENT_VEHICLE_ON_MAX_AGE_MS);
    }

    private static BydWatchApp resolveApp(Context context) {
        BydWatchApp app = BydWatchApp.getInstance();
        if (app == null && context != null && context.getApplicationContext() instanceof BydWatchApp) {
            app = (BydWatchApp) context.getApplicationContext();
        }
        return app;
    }

    public static boolean hasAnyActiveWidgets(Context context) {
        return VehicleWidgetProvider.hasActiveWidgets(context)
                || LocationWidgetProvider.hasActiveWidgets(context);
    }

    public static void ensurePeriodicSyncScheduled(Context context) {
        scheduleInternal(context, false);
    }

    public static void reschedulePeriodicSync(Context context) {
        scheduleInternal(context, true);
    }

    /** Re-arms the cadence when a driving transition changes the required interval. */
    public static void rescheduleIfIntervalChanged(Context context) {
        scheduleInternal(context, false);
    }

    static void rescheduleShortAlarmIfNeeded(Context context) {
        if (context == null) return;
        if (!isSchedulerNeeded(context)) {
            cancelPeriodicSync(context);
            return;
        }
        int intervalMin = getConfiguredIntervalMinutes(context);
        if (intervalMin < MIN_JOB_SCHEDULER_MINUTES) {
            scheduleShortIntervalAlarm(context, intervalMin * 60L * 1000L, true);
        } else {
            cancelShortIntervalAlarm(context);
            ensurePeriodicSyncScheduled(context);
        }
    }

    private static void scheduleInternal(Context context, boolean forceReschedule) {
        if (context == null) return;
        if (!isSchedulerNeeded(context)) {
            DebugLogStore.append("[job] cancelled");
            cancelPeriodicSync(context);
            return;
        }
        int intervalMin = getConfiguredIntervalMinutes(context);
        long intervalMs = intervalMin * 60L * 1000L;

        JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (intervalMin >= MIN_JOB_SCHEDULER_MINUTES) {
            cancelShortIntervalAlarm(context);
            if (scheduler == null) return;
            JobInfo pending = scheduler.getPendingJob(JOB_ID_PERIODIC_SYNC);
            if (!forceReschedule && pending != null && pending.getIntervalMillis() == intervalMs) {
                return;
            }
            scheduler.cancel(JOB_ID_PERIODIC_SYNC);
            ComponentName component = new ComponentName(context, WidgetSyncJobService.class);
            JobInfo info = new JobInfo.Builder(JOB_ID_PERIODIC_SYNC, component)
                    .setPeriodic(intervalMs)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build();
            scheduler.schedule(info);
            DebugLogStore.append("[job] scheduled intervalMin=" + intervalMin
                    + " force=" + forceReschedule);
        } else {
            if (scheduler != null) {
                scheduler.cancel(JOB_ID_PERIODIC_SYNC);
            }
            scheduleShortIntervalAlarm(context, intervalMs, forceReschedule);
            DebugLogStore.append("[job] scheduled intervalMin=" + intervalMin
                    + " force=" + forceReschedule);
        }
    }

    private static void scheduleShortIntervalAlarm(Context context, long intervalMs, boolean forceReschedule) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;

        int noCreateFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_NO_CREATE;
        Intent intent = new Intent(context, WidgetActionReceiver.class)
                .setAction(VehicleWidgetProvider.ACTION_WIDGET_AUTO_SYNC);
        PendingIntent existing = PendingIntent.getBroadcast(context, ALARM_REQ_AUTO_SYNC, intent, noCreateFlags);
        if (!forceReschedule && existing != null && lastShortIntervalMs == intervalMs) {
            return;
        }

        int updateFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getBroadcast(context, ALARM_REQ_AUTO_SYNC, intent, updateFlags);
        long triggerAt = SystemClock.elapsedRealtime() + intervalMs;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms())) {
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            } catch (SecurityException se) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
        } else {
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
        }
        lastShortIntervalMs = intervalMs;
    }

    private static void cancelShortIntervalAlarm(Context context) {
        lastShortIntervalMs = 0L;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        int noCreateFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_NO_CREATE;
        Intent intent = new Intent(context, WidgetActionReceiver.class)
                .setAction(VehicleWidgetProvider.ACTION_WIDGET_AUTO_SYNC);
        PendingIntent existing = PendingIntent.getBroadcast(context, ALARM_REQ_AUTO_SYNC, intent, noCreateFlags);
        if (existing != null) {
            if (am != null) {
                am.cancel(existing);
            }
            existing.cancel();
        }
    }

    public static void cancelPeriodicSync(Context context) {
        if (context == null) return;
        JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler != null) {
            scheduler.cancel(JOB_ID_PERIODIC_SYNC);
        }
        cancelShortIntervalAlarm(context);
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        Context appCtx = getApplicationContext();
        DebugLogStore.append("[job] onStartJob intervalMin="
                + getConfiguredIntervalMinutes(appCtx));
        if (!isSchedulerNeeded(appCtx)) {
            cancelPeriodicSync(appCtx);
            return false;
        }
        return VehicleWidgetProvider.executeSyncAllWidgets(
                appCtx,
                () -> {
                    // The cadence may have changed between driving and parked. Register the next
                    // schedule before releasing the JobService wakelock. Only touch the periodic
                    // job when the interval actually changed: cancelling and re-scheduling the
                    // running job makes JobScheduler fire it again right away.
                    rescheduleIfIntervalChanged(appCtx);
                    jobFinished(params, false);
                }
        );
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}
