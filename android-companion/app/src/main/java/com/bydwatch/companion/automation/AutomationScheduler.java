package com.bydwatch.companion.automation;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.List;
import java.util.TimeZone;

/**
 * Arms a single next AlarmManager wakeup across all enabled {@link ClimateSchedule} entries.
 */
public final class AutomationScheduler {

    static final int REQ_NEXT_SCHEDULE = 5210;

    private AutomationScheduler() {}

    public static final class NextRun {
        public final ClimateSchedule schedule;
        public final long triggerMs;

        public NextRun(ClimateSchedule schedule, long triggerMs) {
            this.schedule = schedule;
            this.triggerMs = triggerMs;
        }
    }

    public static NextRun findNextRun(List<ClimateSchedule> schedules, long nowMs, TimeZone tz) {
        NextRun best = null;
        if (schedules == null) return null;
        for (ClimateSchedule s : schedules) {
            if (s == null || !s.enabled) continue;
            long trigger = s.nextTriggerMs(nowMs, tz);
            if (trigger > nowMs && (best == null || trigger < best.triggerMs)) {
                best = new NextRun(s, trigger);
            }
        }
        return best;
    }

    public static NextRun findNextRunForVin(Context context, String vin) {
        return findNextRun(
                AutomationStore.getSchedulesForVin(context, vin),
                System.currentTimeMillis(),
                TimeZone.getDefault());
    }

    public static void reschedule(Context context) {
        if (context == null) return;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;

        cancelExisting(context, am);
        NextRun next = findNextRun(
                AutomationStore.getAllSchedules(context),
                System.currentTimeMillis(),
                TimeZone.getDefault());
        if (next == null) return;

        Intent intent = new Intent(context, AutomationActionReceiver.class)
                .setAction(AutomationActionReceiver.ACTION_RUN_SCHEDULE)
                .putExtra(AutomationActionReceiver.EXTRA_SCHEDULE_ID, next.schedule.id);
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getBroadcast(context, REQ_NEXT_SCHEDULE, intent, flags);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms())) {
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.triggerMs, pi);
            } catch (SecurityException se) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.triggerMs, pi);
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.triggerMs, pi);
        } else {
            am.set(AlarmManager.RTC_WAKEUP, next.triggerMs, pi);
        }
    }

    private static void cancelExisting(Context context, AlarmManager am) {
        Intent intent = new Intent(context, AutomationActionReceiver.class)
                .setAction(AutomationActionReceiver.ACTION_RUN_SCHEDULE);
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_NO_CREATE;
        PendingIntent existing = PendingIntent.getBroadcast(context, REQ_NEXT_SCHEDULE, intent, flags);
        if (existing != null) {
            am.cancel(existing);
            existing.cancel();
        }
    }
}
