package com.bydwatch.companion.car;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.protocol.WatchResponse;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Sends the AC command carried by {@link ClimateApplyWork} when the foreground start was refused. */
public final class ClimateApplyWorker extends Worker {

    private static final String TAG = "ClimateApplyWorker";
    private static final long CLOUD_TIMEOUT_SECONDS = 20L;

    public ClimateApplyWorker(@NonNull Context appContext, @NonNull WorkerParameters params) {
        super(appContext, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        String payload = getInputData().getString(ClimateApplyWork.KEY_PAYLOAD);
        if (payload == null || payload.trim().isEmpty()) {
            Log.w(TAG, "no payload in work request");
            return Result.failure();
        }
        BydRepository repository = ((BydWatchApp) getApplicationContext()).getRepository();
        CountDownLatch latch = new CountDownLatch(1);
        boolean[] ok = {false};
        try {
            repository.handleWatchJson(payload, responseJson -> {
                WatchResponse response = parse(responseJson);
                ok[0] = response != null && response.ok;
                latch.countDown();
            });
        } catch (RuntimeException e) {
            Log.e(TAG, "dispatch failed", e);
            return Result.failure();
        }
        try {
            if (!latch.await(CLOUD_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                Log.w(TAG, "cloud timeout");
                return Result.failure();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.retry();
        }
        Log.i(TAG, ok[0] ? "cloud OK" : "cloud FAILED");
        return ok[0] ? Result.success() : Result.failure();
    }

    @Nullable
    private static WatchResponse parse(@Nullable String responseJson) {
        if (responseJson == null) return null;
        try {
            return WatchResponse.fromJson(new JSONObject(responseJson));
        } catch (JSONException e) {
            return null;
        }
    }
}
