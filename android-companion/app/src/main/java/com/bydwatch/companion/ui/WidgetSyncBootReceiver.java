package com.bydwatch.companion.ui;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Re-arms the widget / drive-tracking cadence after a reboot or an in-place APK update: the
 * AlarmManager wakeup and the persisted periodic job do not outlive either event on every OEM.
 */
public class WidgetSyncBootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            WidgetSyncJobService.ensurePeriodicSyncScheduled(context);
            com.bydwatch.companion.automation.AutomationScheduler.reschedule(context);
        }
    }
}
