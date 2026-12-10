package com.bydwatch.companion.car;

import android.Manifest;
import android.app.ForegroundServiceStartNotAllowedException;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.support.v4.media.MediaBrowserCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import androidx.media.MediaBrowserServiceCompat;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.LocationStore;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.protocol.WatchResponse;
import com.bydwatch.companion.ui.MainActivity;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.List;

/**
 * Media pane entry point for Android Auto.
 *
 * <p>There is no audio: the session is paused with only the two skips, so the host keeps the panel
 * beside the map. A skip updates the draft and, after the configured debounce, promotes the service
 * to a short-lived media-playback foreground service so the delayed apply survives the host
 * unbinding. The command is sent through the same {@link ClimateCommand} path the grid uses; if the
 * foreground start is refused it rides an expedited worker instead.
 */
public final class ClimateMediaService extends MediaBrowserServiceCompat {

    private static final String TAG = "ClimateMedia";
    static final String ROOT_ID = "climate_root";
    /**
     * The Android Auto host process that binds this service. It must be allowed or the host never
     * receives the session token and the app is never offered as a media source. It is the only
     * external caller; every other package is rejected.
     */
    static final String GEARHEAD_PACKAGE = "com.google.android.projection.gearhead";
    private static final String SESSION_TAG = "ClimateMedia";
    private static final String CHANNEL_ID = "climate_apply";
    private static final int NOTIFICATION_ID = 4107;
    private static final int ARTWORK_PX = 256;
    private static final int ARTWORK_ACCENT = 0xFF1E8E63;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private BydRepository repository;
    private ConfigStore configStore;
    private ClimateDraft draft;
    private ClimateResumeGuard resumeGuard;
    private ApplyRunGuard applyGuard;
    private ClimateAutoApply autoApply;
    private MediaSessionCompat session;
    private BydRepository.StatusListener statusListener;
    @Nullable
    private String applyError;
    @Nullable
    private Bitmap artwork;

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "onCreate");
        repository = ((BydWatchApp) getApplication()).getRepository();
        configStore = repository.getConfigStore();

        VehicleStatus cached = repository.getCachedStatus();
        int initialLevel = cached != null && cached.fanLevel != null
                ? cached.fanLevel
                : configStore.getDefaultFanLevel();
        draft = new ClimateDraft(initialLevel);
        resumeGuard = new ClimateResumeGuard(draft);

        ensureNotificationChannel();
        checkNotificationPermission();

        applyGuard = new ApplyRunGuard(new ApplyRunGuard.Scheduler() {
            @Override
            public void postDelayed(Runnable task, long delayMs) {
                mainHandler.postDelayed(task, delayMs);
            }

            @Override
            public void removeCallbacks(Runnable task) {
                mainHandler.removeCallbacks(task);
            }
        }, this::finishForegroundRun);

        autoApply = new ClimateAutoApply(new ClimateAutoApply.Scheduler() {
            @Override
            public void schedule(Runnable task, long delayMs) {
                mainHandler.postDelayed(task, delayMs);
            }

            @Override
            public void cancel(Runnable task) {
                mainHandler.removeCallbacks(task);
            }
        }, () -> {
            // The service always schedules a run-specific action.
        });

        session = new MediaSessionCompat(this, SESSION_TAG);
        // The token must be in place synchronously: a client can bind as soon as onCreate returns.
        setSessionToken(session.getSessionToken());
        session.setCallback(new MediaSessionCompat.Callback() {
            @Override
            public void onSkipToNext() {
                userStep(ClimateTransport.Transport.NEXT);
            }

            @Override
            public void onSkipToPrevious() {
                userStep(ClimateTransport.Transport.PREVIOUS);
            }

            @Override
            public void onPlay() {
                // The centre pill is the manual apply, but the host also fires onPlay at startup.
                if (!resumeGuard.shouldApplyOnPlay()) {
                    Log.i(TAG, "play ignored: no user transport or a clean draft");
                    publishPlaybackState();
                    return;
                }
                Log.i(TAG, "play: manual apply");
                // A play during the debounce window sends now and must not send twice.
                autoApply.cancel();
                if (driving()) {
                    showDrivingBlocked();
                    publishPlaybackState();
                    return;
                }
                long run = applyGuard.begin();
                if (!promoteToForeground()) {
                    enqueueWorkFallback();
                    return;
                }
                runApply(run);
            }

            @Override
            public void onPause() {
                publishPlaybackState();
            }

            @Override
            public void onStop() {
                publishPlaybackState();
            }
        });
        session.setActive(true);

        statusListener = status -> {
            if (status == null) return;
            mainHandler.post(() -> {
                if (!draft.isDirty() && status.fanLevel != null) {
                    draft.sync(status.fanLevel);
                }
                refreshMetadata();
            });
        };
        repository.addStatusListener(statusListener);

        artwork = renderArtwork();
        publishPlaybackState();
        refreshMetadata();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        Log.i(TAG, "onBind");
        return super.onBind(intent);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // Never cancel a pending apply here: the foreground service keeps it alive past the unbind.
        Log.i(TAG, "onUnbind");
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        Log.i(TAG, "onDestroy");
        mainHandler.removeCallbacksAndMessages(null);
        if (autoApply != null) autoApply.cancel();
        if (repository != null && statusListener != null) {
            repository.removeStatusListener(statusListener);
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        if (session != null) {
            session.setActive(false);
            session.release();
        }
        super.onDestroy();
    }

    @Nullable
    @Override
    public BrowserRoot onGetRoot(@NonNull String clientPackageName, int clientUid,
                                 @Nullable Bundle rootHints) {
        if (!isAllowedRootCaller(clientPackageName, getPackageName())) return null;
        return new BrowserRoot(ROOT_ID, null);
    }

    /** The Android Auto host and our own app; nobody else. */
    static boolean isAllowedRootCaller(@Nullable String callerPackage, @NonNull String ownPackage) {
        return ownPackage.equals(callerPackage) || GEARHEAD_PACKAGE.equals(callerPackage);
    }

    @Override
    public void onLoadChildren(@NonNull String parentId,
                               @NonNull Result<List<MediaBrowserCompat.MediaItem>> result) {
        // Always answer, even with nothing: a pending result would leave the host waiting.
        result.sendResult(Collections.emptyList());
    }

    /** The last location fixes say the car is moving; the cloud would reject OPENAIR with 6042. */
    private boolean driving() {
        LocationStore store = LocationStore.get(this);
        String vin = configStore != null ? configStore.getVin() : null;
        return store != null && store.isDriving(vin);
    }

    private void showDrivingBlocked() {
        Log.i(TAG, "apply blocked: vehicle is driving");
        applyError = getString(R.string.climate_unavailable_driving);
        refreshMetadata();
    }

    /** A user skip: update the draft/metadata, promote to foreground, then post the debounce. */
    private void userStep(ClimateTransport.Transport transport) {
        resumeGuard.onUserTransport();
        int before = draft.fanLevel();
        ClimateTransport.step(draft, transport);
        applyError = null;
        refreshMetadata();
        Log.i(TAG, "skip " + transport + ": fan " + before + " -> " + draft.fanLevel());
        if (draft.fanLevel() == before) return;

        autoApply.cancel();
        if (driving()) {
            // Keep the draft dirty; the cloud refuses OPENAIR while READY or moving.
            showDrivingBlocked();
            return;
        }
        long run = applyGuard.begin();
        int delayMs = configStore.getMediaApplyDelayMs();
        if (delayMs <= 0) {
            Log.i(TAG, "auto-apply disabled; draft kept locally");
            return;
        }
        if (!promoteToForeground()) {
            enqueueWorkFallback();
            return;
        }
        autoApply.cancel();
        autoApply.afterFanChange(delayMs, () -> runApply(run));
    }

    /** Starts this service as a media-playback foreground service for the delayed apply. */
    private boolean promoteToForeground() {
        try {
            ContextCompat.startForegroundService(this, new Intent(this, ClimateMediaService.class));
        } catch (ForegroundServiceStartNotAllowedException e) {
            Log.w(TAG, "foreground service start not allowed", e);
            return false;
        } catch (RuntimeException e) {
            Log.e(TAG, "foreground service start failed", e);
            return false;
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            Log.i(TAG, "foreground started for the delayed apply");
            return true;
        } catch (RuntimeException e) {
            Log.e(TAG, "startForeground failed", e);
            return false;
        }
    }

    /** The debounced runnable: send the draft, watched by a 15 s watchdog. */
    private void runApply(long run) {
        if (!applyGuard.isCurrent(run)) {
            Log.i(TAG, "stale runnable ignored (run=" + run + ")");
            return;
        }
        Log.i(TAG, "apply runnable enter (run=" + run + ")");
        if (driving()) {
            // The car started moving during the debounce: do not send, drop the foreground.
            showDrivingBlocked();
            finishRun(run);
            return;
        }
        applyGuard.armWatchdog(run);

        ClimateCommand command = ClimateCommand.forApply(draft, repository.getCachedStatus(),
                configStore);
        final String json;
        try {
            json = command.toJson("media_" + System.currentTimeMillis()).toString();
        } catch (JSONException e) {
            Log.e(TAG, "command build failed", e);
            applyError = getString(R.string.car_climate_error_fallback);
            refreshMetadata();
            finishRun(run);
            return;
        }
        try {
            repository.handleWatchJson(json,
                    responseJson -> mainHandler.post(() -> onCloudResult(run, responseJson)));
        } catch (RuntimeException e) {
            Log.e(TAG, "command dispatch failed", e);
            applyError = e.getMessage() != null && !e.getMessage().trim().isEmpty()
                    ? e.getMessage()
                    : getString(R.string.car_climate_error_fallback);
            refreshMetadata();
            finishRun(run);
        }
    }

    private void onCloudResult(long run, @Nullable String responseJson) {
        WatchResponse response = parseResponse(responseJson);
        if (response != null && response.ok) {
            draft.applied();
            applyError = null;
            Log.i(TAG, "cloud result OK: " + (response.msg.isEmpty() ? "Success" : response.msg));
        } else {
            String raw = realErrorText(response);
            applyError = ClimateApplyGate.isDrivingRejection(raw)
                    ? getString(R.string.climate_unavailable_driving)
                    : raw;
            Log.w(TAG, "cloud result FAILED: " + applyError);
        }
        refreshMetadata();
        finishRun(run);
    }

    private void finishRun(long run) {
        if (!applyGuard.complete(run)) {
            Log.i(TAG, "stale completion ignored (run=" + run + ")");
            return;
        }
        finishForegroundRun();
    }

    private void finishForegroundRun() {
        Log.i(TAG, "stopping foreground service");
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    /** Foreground start refused: send the same command through an expedited worker. */
    private void enqueueWorkFallback() {
        try {
            ClimateCommand command = ClimateCommand.forApply(draft, repository.getCachedStatus(),
                    configStore);
            String json = command.toJson("media_" + System.currentTimeMillis()).toString();
            ClimateApplyWork.enqueue(this, json);
            Log.i(TAG, "foreground refused; expedited work enqueued");
        } catch (JSONException | RuntimeException e) {
            Log.e(TAG, "work fallback failed", e);
            applyError = getString(R.string.car_climate_error_fallback);
            refreshMetadata();
        }
    }

    private String realErrorText(@Nullable WatchResponse response) {
        if (response != null && !response.msg.trim().isEmpty()) return response.msg;
        String detail = repository.getLastErrorDetail();
        if (detail != null && !detail.trim().isEmpty()) return detail;
        return getString(R.string.car_climate_error_fallback);
    }

    /** A fixed paused transport row: the centre play pill plus the two skips. */
    private void publishPlaybackState() {
        session.setPlaybackState(buildPlaybackState());
    }

    static PlaybackStateCompat buildPlaybackState() {
        return new PlaybackStateCompat.Builder()
                .setActions(PlaybackStateCompat.ACTION_PLAY
                        | PlaybackStateCompat.ACTION_SKIP_TO_NEXT
                        | PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS)
                .setState(PlaybackStateCompat.STATE_PAUSED,
                        PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build();
    }

    private void refreshMetadata() {
        if (session == null || draft == null) return;
        String title = getString(R.string.car_media_title, draft.fanLevel());
        String subtitle = subtitle(repository != null ? repository.getCachedStatus() : null);
        if (applyError != null) {
            subtitle = subtitle + " · " + applyError;
        }
        MediaMetadataCompat.Builder metadata = new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitle)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, subtitle);
        if (artwork != null) {
            metadata.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, artwork);
            metadata.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, artwork);
        }
        session.setMetadata(metadata.build());
    }

    private String subtitle(@Nullable VehicleStatus status) {
        String temp = ClimateDisplay.temperature(this, status, configStore);
        boolean acOn = status != null && status.acOn;
        String ac = getString(acOn ? R.string.car_climate_ac_on : R.string.car_climate_ac_off);
        return getString(R.string.car_climate_header, temp, ac);
    }

    /** The existing fan vector, drawn on the panel's accent so it reads on any artwork slot. */
    @Nullable
    private Bitmap renderArtwork() {
        Drawable fan = AppCompatResources.getDrawable(this, R.drawable.ic_car_fan);
        if (fan == null) return null;
        Bitmap bitmap = Bitmap.createBitmap(ARTWORK_PX, ARTWORK_PX, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(ARTWORK_ACCENT);
        canvas.drawRect(0f, 0f, ARTWORK_PX, ARTWORK_PX, paint);
        fan.setBounds(0, 0, ARTWORK_PX, ARTWORK_PX);
        fan.draw(canvas);
        return bitmap;
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                getString(R.string.notif_climate_channel), NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(getString(R.string.notif_climate_channel_desc));
        channel.setShowBadge(false);
        manager.createNotificationChannel(channel);
    }

    /**
     * A service cannot show the POST_NOTIFICATIONS dialog; the phone app requests it on launch. Log
     * the state so a hidden foreground notification is never a mystery.
     */
    private void checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "POST_NOTIFICATIONS not granted; the foreground notification may be hidden");
        }
    }

    private Notification buildNotification() {
        Intent content = new Intent(this, MainActivity.class);
        PendingIntent open = PendingIntent.getActivity(this, 0, content,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_byd_fan)
                .setContentTitle(getString(R.string.notif_climate_title))
                .setContentText(getString(R.string.notif_climate_text, draft.fanLevel()))
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                        .setMediaSession(session.getSessionToken()))
                .build();
    }

    @Nullable
    private static WatchResponse parseResponse(@Nullable String responseJson) {
        if (responseJson == null) return null;
        try {
            return WatchResponse.fromJson(new JSONObject(responseJson));
        } catch (JSONException e) {
            return null;
        }
    }
}
