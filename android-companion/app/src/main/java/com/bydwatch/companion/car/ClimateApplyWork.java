package com.bydwatch.companion.car;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.OneTimeWorkRequest;
import androidx.work.OutOfQuotaPolicy;
import androidx.work.WorkManager;
import androidx.work.WorkRequest;

/**
 * The expedited one-off request used when a foreground service start is refused. It carries the
 * serialized AC command so the fan change still reaches the car.
 */
public final class ClimateApplyWork {

    public static final String KEY_PAYLOAD = "climate_command_payload";

    private ClimateApplyWork() {
    }

    @NonNull
    public static WorkRequest request(@NonNull String commandJson) {
        return new OneTimeWorkRequest.Builder(ClimateApplyWorker.class)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(new Data.Builder().putString(KEY_PAYLOAD, commandJson).build())
                .build();
    }

    public static void enqueue(@NonNull Context context, @NonNull String commandJson) {
        WorkManager.getInstance(context.getApplicationContext()).enqueue(request(commandJson));
    }
}
