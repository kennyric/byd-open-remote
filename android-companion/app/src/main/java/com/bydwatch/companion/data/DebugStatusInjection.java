package com.bydwatch.companion.data;

import android.content.Context;
import android.util.Log;

import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.model.VehicleStatus;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * DEBUG ONLY — inert in release builds.
 *
 * <p>When a debug build starts and {@code files/debug_status.json} exists, this reads the raw
 * cloud payload from that file and runs it through {@link CloudBydGateway#mapRawStatus}, the same
 * mapping the live poll uses. Production builds never enter this path: {@link #load} returns
 * {@code null} immediately unless {@link BuildConfig#DEBUG} is true, so no file is touched and no
 * status is synthesized.
 *
 * <p>The payload is pushed from a debug shell with:
 * {@code adb shell run-as <pkg> cp /sdcard/payload.json files/debug_status.json}
 */
public final class DebugStatusInjection {

    public static final String FILE_NAME = "debug_status.json";
    private static final String TAG = "DebugStatusInjection";

    private DebugStatusInjection() {
    }

    /** Release-safe entry point: the file is read only when this is a debug build. */
    public static VehicleStatus load(Context context, ConfigStore configStore) {
        return load(context, configStore, BuildConfig.DEBUG);
    }

    /** Test seam: lets a unit test prove the debug-off path is a no-op. */
    static VehicleStatus load(Context context, ConfigStore configStore, boolean debugEnabled) {
        if (!debugEnabled || context == null) return null;

        File file = new File(context.getFilesDir(), FILE_NAME);
        if (!file.isFile()) return null;

        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8 * 1024];
            int read;
            while ((read = in.read(chunk)) != -1) {
                buffer.write(chunk, 0, read);
            }
            JSONObject raw = new JSONObject(buffer.toString(StandardCharsets.UTF_8.name()));

            String activeVin = configStore != null ? configStore.getVin() : "";
            if (activeVin == null || activeVin.trim().isEmpty()) {
                activeVin = raw.optString("vin", "").trim();
            }
            return CloudBydGateway.mapRawStatus(raw, activeVin, configStore);
        } catch (Exception failure) {
            Log.w(TAG, "Ignoring unreadable debug status payload " + file, failure);
            return null;
        }
    }
}
