package com.bydwatch.companion.automation;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.ui.MainActivity;
import com.bydwatch.companion.wear.VehicleAlertNotifier;

import java.util.List;

/**
 * Emits VIN-scoped Smart Alert and schedule-run notifications on the existing alert channel.
 */
public final class AutomationNotifier {

    private static final int NOTIF_BASE = 5200;

    private AutomationNotifier() {}

    public static void evaluateStatus(Context context, String vin, VehicleStatus status) {
        if (context == null || status == null) return;
        String safeVin = ClimateSchedule.normalizeVin(vin != null ? vin : status.vin);
        if (safeVin.isEmpty()) return;

        SmartAlertSettings settings = AutomationStore.getAlertSettings(context, safeVin);
        SmartAlertEvaluator.AlertState state = AutomationStore.getAlertState(context, safeVin);
        BydWatchApp app = BydWatchApp.getInstance();
        ConfigStore configStore = app != null ? app.getConfigStore() : null;
        String label;
        if (configStore != null) {
            label = configStore.resolveVehicleDisplayName(safeVin, status.modelName);
        } else {
            label = (status.modelName != null && !status.modelName.trim().isEmpty())
                    ? status.modelName.trim() : "Vehicle";
        }

        List<GeofenceZone> zones = AutomationStore.getZones(context);
        List<SmartAlertEvaluator.Alert> alerts = SmartAlertEvaluator.evaluate(
                safeVin, label, status, settings, zones, state, System.currentTimeMillis());
        AutomationStore.saveAlertState(context, safeVin, state);

        for (SmartAlertEvaluator.Alert alert : alerts) {
            postAlert(context, alert);
        }
    }

    public static int notificationId(String vin, SmartAlertEvaluator.AlertType type) {
        return notificationId(vin, type, "");
    }

    public static int notificationId(String vin, SmartAlertEvaluator.AlertType type, String zoneId) {
        String z = zoneId != null ? zoneId : "";
        int hash = Math.abs((ClimateSchedule.normalizeVin(vin) + "_" + type.name() + "_" + z).hashCode());
        return NOTIF_BASE + (hash % 10000);
    }

    public static void cancel(Context context, int notifId) {
        if (context == null) return;
        try {
            NotificationManagerCompat.from(context).cancel(notifId);
        } catch (Throwable ignored) {
        }
    }

    public static void postScheduleOutcome(Context context, ClimateSchedule schedule,
                                           String outcome, String detail) {
        if (context == null || schedule == null || !schedule.notifyOnRun) return;
        if (!canPostNotifications(context)) return;
        ensureChannel(context);

        int notifId = NOTIF_BASE + 20000 + Math.abs(schedule.id.hashCode() % 10000);
        String title = schedule.name + " · " + outcome;
        NotificationCompat.Builder builder = new NotificationCompat.Builder(
                context, VehicleAlertNotifier.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_ev_watch_logo)
                .setContentTitle(title)
                .setContentText(detail)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent(context, notifId));
        NotificationManagerCompat.from(context).notify(notifId, builder.build());
    }

    private static void postAlert(Context context, SmartAlertEvaluator.Alert alert) {
        if (!canPostNotifications(context)) return;
        ensureChannel(context);

        int notifId = notificationId(alert.vin, alert.type, alert.zoneId);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(
                context, VehicleAlertNotifier.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_ev_watch_logo)
                .setContentTitle(alert.title)
                .setContentText(alert.message)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent(context, notifId));

        if (alert.offerLockAction) {
            Intent dismiss = new Intent(context, AutomationActionReceiver.class)
                    .setAction(AutomationActionReceiver.ACTION_DISMISS_ALERT)
                    .putExtra(AutomationActionReceiver.EXTRA_NOTIF_ID, notifId);
            Intent lock = new Intent(context, AutomationActionReceiver.class)
                    .setAction(AutomationActionReceiver.ACTION_LOCK_FROM_ALERT)
                    .putExtra(AutomationActionReceiver.EXTRA_VIN, alert.vin)
                    .putExtra(AutomationActionReceiver.EXTRA_NOTIF_ID, notifId);
            builder.addAction(0, context.getString(R.string.auto_notif_dismiss),
                    broadcastPendingIntent(context, notifId + 1, dismiss));
            builder.addAction(0, context.getString(R.string.auto_notif_lock_now),
                    broadcastPendingIntent(context, notifId + 2, lock));
        }

        NotificationManagerCompat.from(context).notify(notifId, builder.build());
    }

    private static boolean canPostNotifications(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private static PendingIntent openAppIntent(Context context, int requestCode) {
        Intent launch = new Intent(context, MainActivity.class);
        launch.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getActivity(context, requestCode, launch, flags);
    }

    private static PendingIntent broadcastPendingIntent(Context context, int requestCode, Intent intent) {
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getBroadcast(context, requestCode, intent, flags);
    }

    private static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null && nm.getNotificationChannel(VehicleAlertNotifier.CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        VehicleAlertNotifier.CHANNEL_ID,
                        "Vehicle Smart Alerts",
                        NotificationManager.IMPORTANCE_DEFAULT);
                channel.setDescription("Alerts when your vehicle stays unlocked, open, low battery, or finishes charging");
                nm.createNotificationChannel(channel);
            }
        }
    }
}
