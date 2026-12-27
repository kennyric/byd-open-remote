package com.bydwatch.companion.ui;

import android.Manifest;
import android.app.Dialog;
import android.content.ContentValues;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.FileProvider;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.LocationStore;
import com.bydwatch.companion.data.Ping;
import com.bydwatch.companion.data.OsrmRouteResolver;
import com.bydwatch.companion.data.RouteResolver;
import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.RoutedJourney;
import com.bydwatch.companion.model.UnitPreferences;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.maplibre.android.maps.MapView;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * Plays the recorded breadcrumbs back and renders them to an MP4.
 *
 * <p>The video is a map snapshot with the trail and the car drawn on top, so it costs one map render
 * instead of a screen recording, and it needs no media permission.
 */
public class TimelapseActivity extends AppCompatActivity {

    private static final long LOOKBACK_SECONDS = 3L * 3600L;
    private static final int REQ_SAVE_VIDEO = 42;
    /** An export snapshot that has not landed by now is abandoned for the live-view fallback. */
    private static final long EXPORT_SNAPSHOT_TIMEOUT_MS = 10000L;

    /** Optional window from the journey list; absent means "the last three hours". */
    public static final String EXTRA_SINCE_TS = "extra_since_ts";
    public static final String EXTRA_UNTIL_TS = "extra_until_ts";
    /** Optional car to play; absent means "the active vehicle". */
    public static final String EXTRA_VIN = "extra_vin";
    /** Preview playback durations in seconds; the sheet shows one chip per entry. */
    static final int[] PREVIEW_DURATIONS_SEC = {5, 10, 15, 30};
    /** What the sheet opens on until the driver picks a different chip. */
    static final int DEFAULT_PREVIEW_DURATION_SEC = 15;

    static FollowCamera.Mode cameraModeForChip(View chip) {
        Object tag = chip != null ? chip.getTag() : null;
        return FollowCamera.normalizeMode(tag != null ? String.valueOf(tag) : null);
    }

    static void applyCameraModeSelection(ViewGroup row, FollowCamera.Mode selected) {
        if (row == null) return;
        Context context = row.getContext();
        FollowCamera.Mode active = selected != null ? selected : FollowCamera.Mode.OVERVIEW;
        for (int i = 0; i < row.getChildCount(); i++) {
            View chip = row.getChildAt(i);
            if (chip == null) continue;
            FollowCamera.Mode mode = cameraModeForChip(chip);
            String label = context.getString(mode == FollowCamera.Mode.FOLLOW
                    ? R.string.timelapse_camera_follow
                    : R.string.timelapse_camera_overview);
            if (chip instanceof TextView) {
                ((TextView) chip).setText(label);
            }
            chip.setSelected(mode == active);
            chip.setContentDescription(context.getString(R.string.timelapse_camera_mode_desc, label));
        }
    }

    static void setCameraModeRowEnabled(ViewGroup row, boolean enabled) {
        if (row == null) return;
        row.setAlpha(enabled ? 1f : 0.4f);
        for (int i = 0; i < row.getChildCount(); i++) {
            row.getChildAt(i).setEnabled(enabled);
        }
    }

    /** Keeps a remembered speed inside the offered list, so a stale preference cannot strand the sheet. */
    static int normalizePreviewDurationSeconds(int seconds) {
        for (int offered : PREVIEW_DURATIONS_SEC) {
            if (offered == seconds) return offered;
        }
        return DEFAULT_PREVIEW_DURATION_SEC;
    }

    /** Reads the seconds a speed chip stands for, straight off its tag. */
    static int previewSecondsForChip(View chip) {
        Object tag = chip.getTag();
        try {
            return Integer.parseInt(String.valueOf(tag));
        } catch (NumberFormatException e) {
            return DEFAULT_PREVIEW_DURATION_SEC;
        }
    }

    /** Paints labels, selection and TalkBack text for the whole row in one pass. */
    static void applyPreviewSpeedSelection(ViewGroup row, int selectedSeconds) {
        if (row == null) return;
        Context context = row.getContext();
        for (int i = 0; i < row.getChildCount(); i++) {
            View chip = row.getChildAt(i);
            if (chip == null) continue;
            int seconds = previewSecondsForChip(chip);
            if (chip instanceof TextView) {
                ((TextView) chip).setText(
                        context.getString(R.string.timelapse_preview_duration_fmt, seconds));
            }
            chip.setSelected(seconds == selectedSeconds);
            chip.setContentDescription(
                    context.getString(R.string.timelapse_preview_speed_desc, seconds));
        }
    }

    /** Lengths offered for the exported video, in seconds. */
    static final int[] EXPORT_DURATIONS_SEC = {15, 30, 60, 90, 120};
    static final int DEFAULT_EXPORT_DURATION_INDEX = 0;

    static final int RECOMMENDED_TARGET_SPEED_X = 40;
    // A 10,333-second drive played comfortably in 13 seconds of Follow travel.
    private static final int FOLLOW_TARGET_SPEED_X = 800;
    static final int RECOMMENDED_STEP_SECONDS = 15;
    static final int RECOMMENDED_MIN_SECONDS = 15;

    static final class ExportDurationRecommendation {
        final long activeDurationSeconds;
        final long uncappedSeconds;
        final int recommendedSeconds;
        final int effectiveSpeedX;
        final boolean tooLongForSocialClip;

        ExportDurationRecommendation(long activeDurationSeconds, long uncappedSeconds,
                                     int recommendedSeconds, int effectiveSpeedX,
                                     boolean tooLongForSocialClip) {
            this.activeDurationSeconds = activeDurationSeconds;
            this.uncappedSeconds = uncappedSeconds;
            this.recommendedSeconds = recommendedSeconds;
            this.effectiveSpeedX = effectiveSpeedX;
            this.tooLongForSocialClip = tooLongForSocialClip;
        }
    }

    static ExportDurationRecommendation recommendExportDuration(@Nullable RoutedJourney journey) {
        long active = journey != null ? journey.activeDurationSeconds() : 0L;
        return recommendExportDuration(active);
    }

    static ExportDurationRecommendation recommendExportDuration(long activeDurationSeconds) {
        return recommendExportDuration(activeDurationSeconds, false);
    }

    private static ExportDurationRecommendation recommendExportDuration(long activeDurationSeconds,
                                                                       boolean follow) {
        long safeActive = Math.max(0L, activeDurationSeconds);
        int speed = follow ? FOLLOW_TARGET_SPEED_X : RECOMMENDED_TARGET_SPEED_X;
        int hold = follow ? Math.round(TimelapseExporter.HOLD_SECONDS) : 0;
        long bucketSeconds = (long) speed * RECOMMENDED_STEP_SECONDS;
        long uncapped = safeActive <= 0L
                ? RECOMMENDED_MIN_SECONDS
                : (1L + (safeActive - 1L + (long) hold * speed) / bucketSeconds)
                        * RECOMMENDED_STEP_SECONDS;
        int recommended = (int) Math.max(
                RECOMMENDED_MIN_SECONDS,
                Math.min(ConfigStore.MAX_TIMELAPSE_EXPORT_SECONDS, uncapped));
        boolean tooLong = uncapped > ConfigStore.MAX_TIMELAPSE_EXPORT_SECONDS;
        int speedX = safeActive <= 0L
                ? 0
                : (int) Math.round(safeActive / (double) (recommended - hold));
        return new ExportDurationRecommendation(safeActive, uncapped, recommended, speedX, tooLong);
    }

    private static String formatExportDriveDuration(Context context, long activeSeconds) {
        if (activeSeconds < 60L) {
            return context.getString(R.string.timelapse_export_summary_sec, activeSeconds);
        }
        long minutes = Math.round(activeSeconds / 60d);
        if (minutes < 60L) {
            return context.getString(R.string.timelapse_export_summary_min, minutes);
        }
        long hours = minutes / 60L;
        long remainingMinutes = minutes % 60L;
        return remainingMinutes == 0L
                ? context.getString(R.string.timelapse_export_summary_hours, hours)
                : context.getString(R.string.timelapse_export_summary_hours_min, hours, remainingMinutes);
    }

    private static void bindExportRecommendation(View content, ExportDurationRecommendation rec,
                                                 String driveDuration) {
        Context context = content.getContext();
        View card = content.findViewById(R.id.cardExportRecommendation);
        TextView label = content.findViewById(R.id.tvExportRecommendationLabel);
        TextView seconds = content.findViewById(R.id.tvExportRecommendationSeconds);
        TextView detail = content.findViewById(R.id.tvExportRecommendationDetail);
        TextView warning = content.findViewById(R.id.tvExportRecommendationWarning);
        boolean capped = rec.tooLongForSocialClip;
        card.setBackgroundResource(capped ? R.drawable.bg_notice_amber : R.drawable.bg_panel_inner);
        label.setVisibility(capped ? View.GONE : View.VISIBLE);
        seconds.setText(context.getString(capped ? R.string.timelapse_export_max_sec
                : R.string.timelapse_export_recommend_sec, rec.recommendedSeconds));
        warning.setVisibility(capped ? View.VISIBLE : View.GONE);
        if (capped) {
            warning.setText(context.getString(R.string.timelapse_export_too_long_fmt, rec.effectiveSpeedX));
        }
        boolean showDetail = !capped && rec.effectiveSpeedX > 0;
        detail.setVisibility(showDetail ? View.VISIBLE : View.GONE);
        if (showDetail) {
            long minutes = Math.round(rec.activeDurationSeconds / 60d);
            String drive = rec.activeDurationSeconds >= 60L && minutes < 60L
                    ? context.getString(R.string.timelapse_export_recommend_min_drive, minutes)
                    : context.getString(R.string.timelapse_export_recommend_drive, driveDuration);
            detail.setText(context.getString(R.string.timelapse_export_recommend_detail,
                    rec.effectiveSpeedX, drive));
        }
    }

    static int exportSecondsForPresetChip(View chip) {
        Object tag = chip != null ? chip.getTag() : null;
        try {
            return Integer.parseInt(String.valueOf(tag));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static void applyExportPresetSelection(@Nullable ViewGroup row,
                                           @Nullable Integer selectedSeconds) {
        if (row == null) return;
        for (int i = 0; i < row.getChildCount(); i++) {
            View chip = row.getChildAt(i);
            if (chip == null) continue;
            int chipSeconds = exportSecondsForPresetChip(chip);
            chip.setSelected(selectedSeconds != null && chipSeconds == selectedSeconds);
        }
    }

    static ExportDurationRecommendation bindExportDialog(View content,
                                                         @Nullable RoutedJourney journey,
                                                         @Nullable FollowCamera.Mode mode,
                                                         boolean showBranding) {
        Context context = content.getContext();
        TextView summary = content.findViewById(R.id.tvExportRouteSummary);
        ViewGroup presetRow = content.findViewById(R.id.rowExportPresets);
        EditText durationInput = content.findViewById(R.id.etExportDurationSeconds);
        SwitchCompat brandingSwitch = content.findViewById(R.id.switchExportBranding);

        boolean isFollow = mode == FollowCamera.Mode.FOLLOW;
        ExportDurationRecommendation rec = recommendExportDuration(
                journey == null ? 0L : journey.activeDurationSeconds(), isFollow);
        String driveDuration = formatExportDriveDuration(context, rec.activeDurationSeconds);
        long kilometers = journey == null ? 0L : Math.round(journey.distanceMeters() / 1000d);
        summary.setText(context.getString(R.string.timelapse_export_route_summary,
                context.getString(isFollow ? R.string.timelapse_camera_follow
                        : R.string.timelapse_camera_overview), kilometers, driveDuration));
        bindExportRecommendation(content, rec, driveDuration);

        if (durationInput != null) {
            durationInput.setText(String.valueOf(rec.recommendedSeconds));
            durationInput.setSelection(durationInput.getText().length());
            durationInput.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                }

                @Override
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                }

                @Override
                public void afterTextChanged(Editable s) {
                    applyExportPresetSelection(presetRow,
                            parseCustomExportSeconds(s != null ? s.toString() : null));
                }
            });
        }
        applyExportPresetSelection(presetRow, rec.recommendedSeconds);

        if (presetRow != null) {
            for (int i = 0; i < presetRow.getChildCount(); i++) {
                View chip = presetRow.getChildAt(i);
                if (chip == null) continue;
                int seconds = exportSecondsForPresetChip(chip);
                if (seconds <= 0) continue;
                ((TextView) chip).setText(context.getString(R.string.timelapse_export_preset_sec, seconds));
                chip.setOnClickListener(v -> {
                    if (durationInput != null) {
                        durationInput.setText(String.valueOf(seconds));
                        durationInput.setSelection(durationInput.getText().length());
                    }
                    applyExportPresetSelection(presetRow, seconds);
                });
            }
        }

        if (brandingSwitch != null) {
            brandingSwitch.setChecked(showBranding);
        }
        return rec;
    }

    static int resolveExportDurationSeconds(int index) {
        if (index < 0 || index >= EXPORT_DURATIONS_SEC.length) {
            return EXPORT_DURATIONS_SEC[DEFAULT_EXPORT_DURATION_INDEX];
        }
        return EXPORT_DURATIONS_SEC[index];
    }

    /**
     * Snapshot padding that trims the live view down to the exported 9:16 frame, so routes fitted
     * for the screen stay inside the video instead of being clipped.
     */
    static int[] exportViewportPadding(int viewWidth, int viewHeight, int baseMarginPx) {
        if (viewWidth <= 0 || viewHeight <= 0) {
            return new int[]{baseMarginPx, baseMarginPx, baseMarginPx, baseMarginPx};
        }
        if (viewHeight * 9L > viewWidth * 16L) {
            int extraY = Math.max(0, Math.round((viewHeight - viewWidth * 16f / 9f) / 2f));
            return new int[]{baseMarginPx, baseMarginPx + extraY,
                    baseMarginPx, baseMarginPx + extraY};
        }
        int extraX = Math.max(0, Math.round((viewWidth - viewHeight * 9f / 16f) / 2f));
        return new int[]{baseMarginPx + extraX, baseMarginPx,
                baseMarginPx + extraX, baseMarginPx};
    }

    /** Preview bottom inset: the control sheet plus a small margin. No card term. */
    static int previewBottomPadding(int sheetHeightPx, int marginPx) {
        return Math.max(0, sheetHeightPx) + Math.max(0, marginPx);
    }

    private MapSurface surface;
    private MapView mapView;
    @Nullable
    private FollowTrailTipView followTrailTipView;
    private JourneyTimeline timeline;
    private RoutedJourney journey;
    @Nullable
    private RoutedJourney previewJourney;
    @Nullable
    private FollowCamera.RouteBounds cachedRouteBounds;
    @Nullable
    private RoutedJourney cachedRouteBoundsJourney;
    private List<MapSurface.Point> routePoints;

    private long sinceTs;
    private long untilTs;
    private String vin;
    private final AtomicInteger loadGeneration = new AtomicInteger();
    private volatile JourneyDiagnostics.Session diagnosticsSession = new JourneyDiagnostics.Session();
    private long exportStartedElapsedMs = -1L;

    private RouteResolver routeResolver;

    private int previewDurationSeconds = DEFAULT_PREVIEW_DURATION_SEC;
    private FollowCamera.Mode cameraMode = FollowCamera.Mode.OVERVIEW;
    private int lastPadLeft;
    private int lastPadTop;
    private int lastPadRight;
    private int lastPadBottom;
    private boolean exporting;
    @Nullable
    private AtomicBoolean activeFollowCancel;
    @Nullable
    private Runnable activeFollowTimeout;
    /** True while OSRM is still filling in roads, so export cannot capture a half-drawn route. */
    private boolean resolvingRoads;
    private File exportFile;
    private Bitmap exportThumb;
    private int exportSeconds = 15;
    private boolean updatingSeekBar;
    private int lastSeekProgress = -1;
    private long lastClockEpochMinute = Long.MIN_VALUE;
    @Nullable
    private String lastClockPattern;
    @Nullable
    private Locale lastClockLocale;
    @Nullable
    private SimpleDateFormat clockFormat;
    @Nullable
    private File pendingGallerySaveFile;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Choreographer choreographer;
    @Nullable
    private Choreographer.FrameCallback pendingVsyncCallback;
    @Nullable
    private Runnable pendingTimerCallback;
    private TimelapsePreviewController previewController;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        MapLibreMapSurface.initialize(this);
        setContentView(R.layout.activity_timelapse);

        MapView mapView = findViewById(R.id.mapView);
        this.mapView = mapView;
        followTrailTipView = findViewById(R.id.followTrailTipView);
        surface = new MapLibreMapSurface(mapView);
        surface.onCreate(savedInstanceState);
        surface.init();
        mapView.setOnTouchListener(new MapGestures(mapView, surface));
        View sheet = findViewById(R.id.timelapseSheet);
        if (sheet != null) {
            sheet.addOnLayoutChangeListener((v, left, top, right, bottom,
                                             oldLeft, oldTop, oldRight, oldBottom) ->
                    applyViewportPadding());
        }
        mapView.addOnLayoutChangeListener((v, left, top, right, bottom,
                                           oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                applyViewportPadding();
            }
        });

        findViewById(R.id.btnTimelapseBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnTimelapsePlay).setOnClickListener(v -> togglePlay());
        findViewById(R.id.btnTimelapseExport).setOnClickListener(v -> export());
        findViewById(R.id.btnTimelapseMenu).setOnClickListener(this::showTimelapseMenu);
        choreographer = Choreographer.getInstance();
        previewController = createPreviewController();
        bindCameraModeRow();
        bindPreviewSpeedRow();

        long now = System.currentTimeMillis() / 1000L;
        sinceTs = getIntent().getLongExtra(EXTRA_SINCE_TS, now - LOOKBACK_SECONDS);
        untilTs = getIntent().getLongExtra(EXTRA_UNTIL_TS, now);
        findViewById(R.id.btnTimelapseRange).setOnClickListener(v ->
                TimelineRangeHelper.showRangePickerDialog(this, sinceTs, untilTs,
                        (since, until) -> reloadRange(since, until)));

        SeekBar seek = findViewById(R.id.seekTimelapse);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser || updatingSeekBar) return;
                lastSeekProgress = value;
                previewController.scrubTo(value / 1000f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
            }
        });

        setControlsEnabled(false);
        routeResolver = new OsrmRouteResolver(this);
        loadPings();
        applyViewportPadding();
    }

    /** Keeps the camera inside the visible strip between the header and the sheet. */
    private void applyViewportPadding() {
        View sheet = findViewById(R.id.timelapseSheet);
        View topBar = findViewById(R.id.timelapseTopBar);
        if (sheet == null || topBar == null) return;
        sheet.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            int left = dp(20);
            int top = topBar.getHeight() + dp(26);
            int right = dp(20);
            int bottom = previewBottomPadding(sheet.getHeight(), dp(12));
            lastPadLeft = left;
            lastPadTop = top;
            lastPadRight = right;
            lastPadBottom = bottom;
            surface.setViewportPadding(left, top, right, bottom);
            if (exporting) return;
            if (cameraMode == FollowCamera.Mode.FOLLOW) {
                previewController.renderNow(false, false);
            } else if (routePoints != null) {
                surface.fit(routePoints);
            }
        });
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void loadPings() {
        String vin = getIntent().getStringExtra(EXTRA_VIN);
        try {
            if (vin == null || vin.trim().isEmpty()) {
                BydWatchApp app = BydWatchApp.getInstance();
                vin = app != null ? app.getConfigStore().getVin() : null;
            }
        } catch (Throwable ignored) {
            // No keystore yet: nothing to play.
        }
        this.vin = vin;
        final String vehicle = vin;
        final LocationStore store = LocationStore.get(this);
        final long since = sinceTs;
        final long until = untilTs;
        final int generation = loadGeneration.incrementAndGet();
        final JourneyDiagnostics.Session session = new JourneyDiagnostics.Session();
        diagnosticsSession = session;
        new Thread(() -> {
            long loadStartedNs = BuildConfig.DEBUG && generation == loadGeneration.get()
                    ? System.nanoTime() : 0L;
            List<Ping> pings = store != null
                    ? store.pingsFor(vehicle, since, until)
                    : new ArrayList<>();
            JourneyTimeline built = JourneyTimeline.fromPings(
                    pings, since, until, JourneyTimeline.DEFAULT_GAP_SECONDS);
            if (BuildConfig.DEBUG && generation == loadGeneration.get()) {
                session.recordLoadMetrics((System.nanoTime() - loadStartedNs) / 1_000_000L,
                        pings.size(), built.size(), built.legCount());
            }
            runOnUiThread(() -> {
                if (generation != loadGeneration.get() || isFinishing() || isDestroyed()) return;
                bindTimeline(built, generation);
            });
        }, "byd-timelapse-load").start();
    }

    /** Replaces the window being played, cancelling anything still in flight from the old one. */
    private void reloadRange(long since, long until) {
        sinceTs = since;
        untilTs = until;
        resetPreviewForLoad();
        loadPings();
    }

    private void resetPreviewForLoad() {
        diagnosticsSession = new JourneyDiagnostics.Session();
        previewController.resetForReload();
        lastSeekProgress = -1;
        lastClockEpochMinute = Long.MIN_VALUE;
        journey = null;
        previewJourney = null;
        cachedRouteBounds = null;
        cachedRouteBoundsJourney = null;
        routePoints = null;
        surface.setRoute(Collections.emptyList(), -1);
        surface.setFadingTrail(Collections.emptyList(), Collections.emptyList());
        if (followTrailTipView != null) followTrailTipView.reset();
        resolvingRoads = false;
        setControlsEnabled(false);
        ((TextView) findViewById(R.id.btnTimelapsePlay)).setText(R.string.timelapse_play);
    }

    private void showRange(JourneyTimeline built) {
        SimpleDateFormat format = new SimpleDateFormat("d MMM HH:mm", Locale.getDefault());
        ((TextView) findViewById(R.id.tvTimelapseRange)).setText(getString(
                R.string.timelapse_range_fmt,
                format.format(new Date(built.startTs() * 1000L)),
                format.format(new Date(built.endTs() * 1000L))));
    }

    private void bindTimeline(@Nullable JourneyTimeline built, int generation) {
        timeline = built;
        if (built == null || built.size() < 2 || built.activeDurationSeconds() <= 0L) {
            if (followTrailTipView != null) followTrailTipView.reset();
            previewController.setTimeline(built, null, false);
            resolvingRoads = false;
            ((TextView) findViewById(R.id.tvTimelapseRange)).setText(R.string.timelapse_empty_title);
            ((TextView) findViewById(R.id.tvTimelapseStats)).setText(R.string.timelapse_empty_hint);
            setControlsEnabled(false);
            return;
        }

        List<MapSurface.Point> route = new ArrayList<>(built.size());
        for (int i = 0; i < built.size(); i++) {
            JourneyTimeline.Point point = built.get(i);
            route.add(new MapSurface.Point(point.lat, point.lng));
        }
        routePoints = route;
        previewJourney = RoutedJourney.of(built, null);
        cachedRouteBounds = FollowCamera.RouteBounds.fromJourney(previewJourney);
        cachedRouteBoundsJourney = previewJourney;
        if (cameraMode == FollowCamera.Mode.OVERVIEW) {
            surface.fit(route);
        }

        showRange(built);
        showStats(built);

        setControlsEnabled(true);
        if (followTrailTipView != null) followTrailTipView.reset();
        previewController.resetForNewTimeline();
        previewController.setTimeline(built, previewJourney, true);
        resolveRoads(built, generation);
    }

    /**
     * Fills the gaps with the road OSRM thinks the car took, heading-constrained where the car
     * reported one. Runs once per screen, on a background thread; a failure leaves the straight line.
     */
    private void resolveRoads(JourneyTimeline built, int generation) {
        final JourneyDiagnostics.Session session = diagnosticsSession;
        long routeStartedNs = BuildConfig.DEBUG && generation == loadGeneration.get()
                ? System.nanoTime() : 0L;
        int joinable = 0;
        for (int i = 1; i < built.size(); i++) {
            if (!built.connected(i)) continue;
            JourneyTimeline.Point a = built.get(i - 1);
            JourneyTimeline.Point b = built.get(i);
            if (LocationMath.distanceMeters(a.lat, a.lng, b.lat, b.lng) >= 5d) joinable++;
        }
        if (joinable == 0) {
            // Every pair is more than 30 minutes apart: there is no continuous drive to draw a road
            // through, and leaving the "resolving" label up would be a lie.
            resolvingRoads = false;
            if (BuildConfig.DEBUG && generation == loadGeneration.get()) {
                RoutedJourney unrouted = RoutedJourney.of(built, null);
                int routeVertices = 0;
                for (RoutedJourney.LegInfo leg : unrouted.legs()) routeVertices += leg.vertexCount;
                session.recordRouteMetrics((System.nanoTime() - routeStartedNs) / 1_000_000L,
                        joinable, routeVertices);
            }
            setEnabled(R.id.btnTimelapseExport, !exporting);
            showStats(built);
            return;
        }

        resolvingRoads = true;
        setEnabled(R.id.btnTimelapseExport, false);
        final int joinableCount = joinable;
        ((TextView) findViewById(R.id.tvTimelapseStats))
                .setText(getString(R.string.timelapse_resolving_count, 0, joinableCount));

        new Thread(() -> {
            List<List<double[]>> routes = resolveRouteLegs(built, routeResolver,
                    () -> generation != loadGeneration.get() || isFinishing() || isDestroyed(),
                    shown -> runOnUiThread(() -> {
                        if (generation != loadGeneration.get() || isFinishing() || isDestroyed()) {
                            return;
                        }
                        ((TextView) findViewById(R.id.tvTimelapseStats))
                                .setText(getString(R.string.timelapse_resolving_count,
                                        shown, joinableCount));
                    }));
            RoutedJourney routed = RoutedJourney.of(built, routes);
            if (BuildConfig.DEBUG && generation == loadGeneration.get()) {
                long routeDurationMs = (System.nanoTime() - routeStartedNs) / 1_000_000L;
                int routeVertices = 0;
                for (RoutedJourney.LegInfo leg : routed.legs()) routeVertices += leg.vertexCount;
                session.recordRouteMetrics(routeDurationMs, joinableCount, routeVertices);
            }
            runOnUiThread(() -> {
                if (generation != loadGeneration.get() || isFinishing() || isDestroyed()) return;
                resolvingRoads = false;
                setEnabled(R.id.btnTimelapseExport, !exporting && built.size() >= 2);
                bindJourney(built, routed);
            });
        }, "byd-timelapse-route").start();
    }

    /**
     * Resolves every joinable leg, chunking each contiguous drive into multi-waypoint chains so a
     * seven-day timeline does not stop at an arbitrary leg count. Disconnected and stationary legs
     * keep a {@code null} slot, which callers draw as a straight line or a parked stop.
     */
    static List<List<double[]>> resolveRouteLegs(JourneyTimeline built, RouteResolver resolver,
                                                 @Nullable BooleanSupplier isCancelled,
                                                 @Nullable IntConsumer onLegResolved) {
        if (built == null || built.size() < 2 || resolver == null) {
            return Collections.emptyList();
        }
        int legCount = built.size() - 1;
        List<List<double[]>> routes = new ArrayList<>(Collections.nCopies(legCount, null));
        int resolvedCount = 0;
        int i = 1;
        while (i < built.size()) {
            if (!built.connected(i)
                    || LocationMath.distanceMeters(built.get(i - 1).lat, built.get(i - 1).lng,
                    built.get(i).lat, built.get(i).lng) < 5d) {
                i++;
                continue;
            }

            int runStartIdx = i - 1;
            int j = i;
            while (j < built.size() && built.connected(j)
                    && LocationMath.distanceMeters(built.get(j - 1).lat, built.get(j - 1).lng,
                    built.get(j).lat, built.get(j).lng) >= 5d) {
                j++;
            }
            int runEndIdx = j - 1;

            int chunkStart = runStartIdx;
            while (chunkStart < runEndIdx) {
                if (isCancelled != null && isCancelled.getAsBoolean()) return routes;
                int chunkEnd = Math.min(runEndIdx,
                        chunkStart + OsrmRouteResolver.MAX_BATCH_WAYPOINTS - 1);
                List<RouteResolver.Waypoint> waypoints =
                        new ArrayList<>(chunkEnd - chunkStart + 1);
                for (int idx = chunkStart; idx <= chunkEnd; idx++) {
                    JourneyTimeline.Point p = built.get(idx);
                    // A parking fix reports whatever direction the car was left facing, so an
                    // endpoint bearing on a trip boundary would route out of a dead-end alley.
                    @Nullable Double hdg = (idx == 0 || !built.connected(idx)
                            || idx == built.size() - 1 || !built.connected(idx + 1))
                            ? null : p.heading;
                    waypoints.add(new RouteResolver.Waypoint(p.lat, p.lng, hdg));
                }
                List<List<double[]>> chunkRoutes = resolver.routeChain(waypoints);
                int chunkLegs = chunkEnd - chunkStart;
                for (int k = 0; k < chunkLegs; k++) {
                    List<double[]> poly = chunkRoutes != null && k < chunkRoutes.size()
                            ? chunkRoutes.get(k) : null;
                    routes.set(chunkStart + k, poly);
                }
                resolvedCount += chunkLegs;
                if (onLegResolved != null) onLegResolved.accept(resolvedCount);
                chunkStart = chunkEnd;
            }
            i = j;
        }
        return routes;
    }

    private void showStats(JourneyTimeline built) {
        ((TextView) findViewById(R.id.tvTimelapseStats)).setText(formatStats(this,
                Math.round(built.distanceMeters() / 1000d),
                Math.round(built.activeDurationSeconds() / 60d),
                built.legCount()));
    }

    static String formatStats(Context context, long km, long minutes, int legs) {
        String legText = context.getResources().getQuantityString(
                R.plurals.timelapse_legs, legs, legs);
        return context.getString(R.string.timelapse_stats_fmt, km, minutes, legText);
    }

    private void bindJourney(JourneyTimeline built, RoutedJourney routed) {
        if (isFinishing()) return;
        if (routed.isEmpty()) {
            // Routing produced nothing usable: keep the straight trail and put the stats back.
            showStats(built);
            return;
        }
        journey = routed;
        previewJourney = routed;
        cachedRouteBounds = FollowCamera.RouteBounds.fromJourney(routed);
        cachedRouteBoundsJourney = routed;

        List<MapSurface.Point> polyline = new ArrayList<>();
        for (List<RoutedJourney.Vertex> leg : routed.partialLegsAt(routed.endTs())) {
            for (RoutedJourney.Vertex vertex : leg) {
                polyline.add(new MapSurface.Point(vertex.lat, vertex.lng));
            }
        }
        routePoints = polyline;
        if (cameraMode == FollowCamera.Mode.OVERVIEW) {
            surface.fit(polyline);
        }

        ((TextView) findViewById(R.id.tvTimelapseStats)).setText(formatStats(this,
                Math.round(routed.distanceMeters() / 1000d),
                Math.round(routed.activeDurationSeconds() / 60d),
                built.legCount()));
        previewController.updateJourney(routed, true);
    }

    /** A disabled container does not disable its children, so each chip is turned off explicitly. */
    static void setSpeedRowEnabled(ViewGroup row, boolean enabled) {
        if (row == null) return;
        row.setAlpha(enabled ? 1f : 0.4f);
        for (int i = 0; i < row.getChildCount(); i++) {
            row.getChildAt(i).setEnabled(enabled);
        }
    }

    private void setControlsEnabled(boolean enabled) {
        setEnabled(R.id.btnTimelapsePlay, enabled);
        setEnabled(R.id.btnTimelapseExport, enabled && !resolvingRoads);
        setEnabled(R.id.seekTimelapse, enabled);
        setSpeedRowEnabled(findViewById(R.id.rowTimelapseSpeed), enabled);
        setCameraModeRowEnabled(findViewById(R.id.rowTimelapseCameraMode), enabled);
    }

    private void setEnabled(int id, boolean enabled) {
        View view = findViewById(id);
        if (view == null) return;
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : 0.4f);
    }

    private TimelapsePreviewController createPreviewController() {
        TimelapsePreviewController.Scheduler scheduler = new TimelapsePreviewController.Scheduler() {
            @Override
            public long nowNanos() {
                return System.nanoTime();
            }

            @Override
            public void scheduleVsync(FrameCallback callback) {
                cancelVsync();
                pendingVsyncCallback = frameTimeNanos -> {
                    pendingVsyncCallback = null;
                    callback.onFrame(frameTimeNanos);
                };
                choreographer.postFrameCallback(pendingVsyncCallback);
            }

            @Override
            public void cancelVsync() {
                if (pendingVsyncCallback != null) {
                    choreographer.removeFrameCallback(pendingVsyncCallback);
                    pendingVsyncCallback = null;
                }
            }

            @Override
            public void scheduleTimer(long delayMs, Runnable callback) {
                cancelTimer();
                pendingTimerCallback = () -> {
                    pendingTimerCallback = null;
                    callback.run();
                };
                ui.postDelayed(pendingTimerCallback, delayMs);
            }

            @Override
            public void cancelTimer() {
                if (pendingTimerCallback != null) {
                    ui.removeCallbacks(pendingTimerCallback);
                    pendingTimerCallback = null;
                }
            }
        };

        TimelapsePreviewController.Sink sink = new TimelapsePreviewController.Sink() {
            @Override
            public void renderPose(double lat, double lng, @Nullable Double headingDeg,
                                   boolean followMode, float progress) {
                renderPose(lat, lng, headingDeg, followMode, progress, 0d);
            }

            @Override
            public void renderPose(double lat, double lng, @Nullable Double headingDeg,
                                   boolean followMode, float progress, double endingEased) {
                renderPose(lat, lng, headingDeg, followMode, progress, endingEased,
                        Double.NaN, progress);
            }

            @Override
            public void renderPose(double lat, double lng, @Nullable Double headingDeg,
                                   boolean followMode, float progress, double endingEased,
                                   double momentSec, float travelProgress) {
                RoutedJourney active = journey != null ? journey : previewJourney;
                double travelSeconds = previewDurationSeconds
                        * (1d - FollowCamera.previewTailFraction(previewDurationSeconds));
                FollowCamera.GapPan pan = followMode && active != null && Double.isFinite(momentSec)
                        ? FollowCamera.gapPan(active, travelProgress, travelSeconds, lat, lng) : null;
                surface.setCar(lat, lng, headingDeg, pan == null ? 1f : pan.opacity);
                if (followMode && !exporting && mapView != null
                        && mapView.getWidth() > 0 && mapView.getHeight() > 0) {
                    int[] clamped = MapLibreMapSurface.clampPadding(
                            lastPadLeft, lastPadTop, lastPadRight, lastPadBottom,
                            mapView.getWidth(), mapView.getHeight(), Math.round(dp(64f)));
                    float density = getResources().getDisplayMetrics().density;
                    FollowCamera.Viewport startVp = FollowCamera.resolvePreviewViewport(
                            pan == null ? lat : pan.lat, pan == null ? lng : pan.lng,
                            mapView.getWidth(), mapView.getHeight(),
                            clamped[0], clamped[1], clamped[2], clamped[3],
                            density);
                    FollowCamera.Viewport vp = startVp;
                    if (endingEased > 0d) {
                        FollowCamera.RouteBounds bounds = currentPreviewRouteBounds();
                        FollowCamera.Viewport endVp = FollowCamera.resolvePreviewEndingViewport(
                                bounds, lat, lng, mapView.getWidth(), mapView.getHeight(),
                                clamped[0], clamped[1], clamped[2], clamped[3],
                                density);
                        if (endVp != null) {
                            vp = FollowCamera.interpolateViewport(startVp, endVp, endingEased);
                        }
                    }
                    surface.setFollowCamera(vp.targetLat, vp.targetLng, vp.zoom);
                    if (followTrailTipView != null) {
                        if (pan != null || endingEased > 0d || travelProgress >= 1f
                                || !Double.isFinite(momentSec)) {
                            followTrailTipView.clearTip();
                        } else {
                            boolean fits = followTrailTipView.updateTip(
                                    active, momentSec, lat, lng, vp,
                                    clamped[0], clamped[1], density);
                            if (!fits) {
                                // Stall jumped > MAX_TIP_POINTS vertices: flush base trail now
                                // so no corners are dropped and the handoff anchor catches up.
                                renderTrailAndHud(progress, momentSec,
                                        previewController.isPlaying(), false);
                            }
                        }
                    }
                } else if (followTrailTipView != null) {
                    followTrailTipView.clearTip();
                }
            }

            @Override
            public void onMissingPose() {
                if (followTrailTipView != null) followTrailTipView.clearTip();
            }

            @Override
            public void onPreviewRender(long durationMs) {
                diagnosticsSession.recordPreviewRender(durationMs);
            }

            @Override
            public void renderHeavy(float progress, double momentSec, boolean playing,
                                    boolean forceHud) {
                renderTrailAndHud(progress, momentSec, playing, forceHud);
            }

            @Override
            public void onPlaybackStateChanged(boolean playing) {
                TextView playButton = findViewById(R.id.btnTimelapsePlay);
                if (playButton != null) {
                    playButton.setText(playing ? R.string.timelapse_pause : R.string.timelapse_play);
                }
            }
        };

        return new TimelapsePreviewController(scheduler, sink);
    }

    private void togglePlay() {
        if (timeline == null) return;
        previewController.togglePlay();
    }

    /** Wires the Overview / Follow car selector and restores the last mode (default Overview). */
    private void bindCameraModeRow() {
        ConfigStore store = configStoreOrNull();
        String saved = store != null
                ? store.getTimelapseCameraMode()
                : ConfigStore.DEFAULT_TIMELAPSE_CAMERA_MODE;
        cameraMode = FollowCamera.normalizeMode(saved);
        previewController.setCameraMode(cameraMode, false);

        ViewGroup row = findViewById(R.id.rowTimelapseCameraMode);
        if (row == null) return;
        for (int i = 0; i < row.getChildCount(); i++) {
            View chip = row.getChildAt(i);
            chip.setOnClickListener(v -> selectCameraMode(cameraModeForChip(v)));
        }
        applyCameraModeSelection(row, cameraMode);
    }

    private void selectCameraMode(FollowCamera.Mode mode) {
        FollowCamera.Mode chosen = mode != null ? mode : FollowCamera.Mode.OVERVIEW;
        if (chosen == cameraMode) return;
        cameraMode = chosen;
        applyCameraModeSelection(findViewById(R.id.rowTimelapseCameraMode), chosen);
        ConfigStore store = configStoreOrNull();
        if (store != null) store.setTimelapseCameraMode(chosen.key);
        if (chosen == FollowCamera.Mode.OVERVIEW) {
            if (followTrailTipView != null) followTrailTipView.clearTip();
            applyViewportPadding();
        }
        previewController.setCameraMode(chosen, true);
    }

    /** Wires the four always-visible speed chips and restores the speed last used. */
    private void bindPreviewSpeedRow() {
        ConfigStore store = configStoreOrNull();
        int saved = store != null
                ? store.getTimelapsePreviewSeconds()
                : ConfigStore.DEFAULT_TIMELAPSE_PREVIEW_SECONDS;
        previewDurationSeconds = normalizePreviewDurationSeconds(saved);
        previewController.setPreviewDurationSeconds(previewDurationSeconds);

        ViewGroup row = findViewById(R.id.rowTimelapseSpeed);
        if (row == null) return;
        for (int i = 0; i < row.getChildCount(); i++) {
            View chip = row.getChildAt(i);
            chip.setOnClickListener(v -> selectPreviewDuration(previewSecondsForChip(v)));
        }
        applyPreviewSpeedSelection(row, previewDurationSeconds);
    }

    /** One tap picks the speed; there is no next/previous to overshoot. */
    private void selectPreviewDuration(int seconds) {
        int chosen = normalizePreviewDurationSeconds(seconds);
        if (chosen == previewDurationSeconds) return;
        previewDurationSeconds = chosen;
        previewController.setPreviewDurationSeconds(chosen);
        applyPreviewSpeedSelection(findViewById(R.id.rowTimelapseSpeed), chosen);
        ConfigStore store = configStoreOrNull();
        if (store != null) store.setTimelapsePreviewSeconds(chosen);
    }

    @Nullable
    private ConfigStore configStoreOrNull() {
        try {
            BydWatchApp app = BydWatchApp.getInstance();
            return app != null ? app.getConfigStore() : null;
        } catch (Throwable ignored) {
            // No keystore yet: fall back to built-in defaults.
            return null;
        }
    }

    @Nullable
    private FollowCamera.RouteBounds currentPreviewRouteBounds() {
        RoutedJourney active = journey != null ? journey : previewJourney;
        if (active == null) return null;
        if (active != cachedRouteBoundsJourney || cachedRouteBounds == null) {
            cachedRouteBounds = FollowCamera.RouteBounds.fromJourney(active);
            cachedRouteBoundsJourney = active;
        }
        return cachedRouteBounds;
    }

    private void renderTrailAndHud(float progress, double momentSec, boolean playing,
                                   boolean forceHud) {
        if (timeline == null) return;
        RoutedJourney active = journey != null ? journey : previewJourney;
        long start = active != null ? active.startTs() : timeline.startTs();
        long end = active != null ? active.endTs() : timeline.endTs();

        float trailProgress;
        double trailMoment;
        if (progress <= 0f && !playing) {
            // A clean overview of the whole window: ghost history plus parked stops, not one dot.
            trailProgress = 1f;
            trailMoment = active != null ? active.endTs() : momentSec;
        } else {
            // Playing or scrubbed: Follow maps normalized progress onto travel before the ending tail.
            trailProgress = cameraMode == FollowCamera.Mode.FOLLOW
                    ? FollowCamera.previewTravelProgress(progress, previewDurationSeconds)
                    : progress;
            trailMoment = momentSec;
        }
        surface.setFadingTrail(
                TimelapseExporter.previewTrailSegments(active, trailProgress, trailMoment),
                TimelapseExporter.previewStopPoints(active, trailMoment));
        if (followTrailTipView != null) {
            if (cameraMode == FollowCamera.Mode.FOLLOW && !exporting) {
                followTrailTipView.onBaseTrailCommitted(active, trailMoment);
            } else {
                followTrailTipView.reset();
            }
        }

        String pattern = (end - start) >= 86400L ? "d MMM HH:mm" : "HH:mm";
        Locale locale = Locale.getDefault();
        long epochMinute = (long) Math.floor(momentSec / 60d);
        if (forceHud || epochMinute != lastClockEpochMinute
                || !pattern.equals(lastClockPattern)
                || !locale.equals(lastClockLocale)) {
            if (clockFormat == null || !pattern.equals(lastClockPattern)
                    || !locale.equals(lastClockLocale)) {
                clockFormat = new SimpleDateFormat(pattern, locale);
                lastClockPattern = pattern;
                lastClockLocale = locale;
            }
            lastClockEpochMinute = epochMinute;
            ((TextView) findViewById(R.id.tvTimelapseClock)).setText(
                    clockFormat.format(new Date((long) (momentSec * 1000d))));
        }

        int seekValue = Math.round(progress * 1000f);
        if (forceHud || seekValue != lastSeekProgress) {
            lastSeekProgress = seekValue;
            SeekBar seek = findViewById(R.id.seekTimelapse);
            updatingSeekBar = true;
            try {
                seek.setProgress(seekValue);
            } finally {
                updatingSeekBar = false;
            }
        }
    }

    private void export() {
        if (timeline == null || exporting) return;
        RoutedJourney forVideo = journey != null ? journey : RoutedJourney.of(timeline, null);
        if (forVideo.isEmpty()) {
            Toast.makeText(this, R.string.timelapse_empty_title, Toast.LENGTH_SHORT).show();
            return;
        }

        final ConfigStore store = configStoreOrNull();

        View content = getLayoutInflater().inflate(R.layout.dialog_timelapse_export, null);
        EditText durationInput = content.findViewById(R.id.etExportDurationSeconds);
        SwitchCompat brandingSwitch = content.findViewById(R.id.switchExportBranding);

        bindExportDialog(content, forVideo, cameraMode,
                store != null && store.isTimelapseBrandingEnabled());

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.timelapse_export_duration_title)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.timelapse_export_confirm, null)
                .show();

        // Overriding the positive button keeps the dialog open while the typed value is invalid.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            Integer seconds = parseCustomExportSeconds(durationInput.getText().toString());
            if (seconds == null) {
                Toast.makeText(this, R.string.timelapse_export_duration_invalid,
                        Toast.LENGTH_SHORT).show();
                return;
            }
            boolean showBranding = brandingSwitch.isChecked();
            if (store != null) {
                store.setTimelapseExportSeconds(seconds);
                store.setTimelapseBrandingEnabled(showBranding);
            }
            dialog.dismiss();
            startExport(seconds, showBranding, cameraMode);
        });
    }

    private void showTimelapseMenu(View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        android.view.MenuItem tripItem =
                popup.getMenu().add(R.string.timelapse_export_trip_data);
        android.view.MenuItem offsetsItem = BuildConfig.DEBUG
                ? popup.getMenu().add(R.string.timelapse_overlay_offsets)
                : null;
        android.view.MenuItem diagnosticsItem = BuildConfig.DEBUG
                ? popup.getMenu().add(R.string.timelapse_share_diagnostics)
                : null;
        popup.setOnMenuItemClickListener(item -> {
            if (offsetsItem != null && item == offsetsItem) {
                showOverlayOffsetsDialog();
            } else if (diagnosticsItem != null && item == diagnosticsItem) {
                shareJourneyDiagnostics();
            } else {
                exportTripData();
            }
            return true;
        });
        popup.show();
    }

    private void shareJourneyDiagnostics() {
        if (!BuildConfig.DEBUG || isFinishing() || isDestroyed()) return;
        JourneyDiagnostics.Session session = diagnosticsSession;
        long rangeDays = Math.max(0L, (untilTs - sinceTs) / 86400L);
        new Thread(() -> {
            try {
                Map<String, Object> reportMetrics = session.snapshot();
                String apkSha256 = JourneyDiagnostics.sha256File(new File(getApplicationInfo().sourceDir));
                reportMetrics.put("app_version", BuildConfig.VERSION_NAME);
                reportMetrics.put("app_version_code", BuildConfig.VERSION_CODE);
                reportMetrics.put("app_build_type", BuildConfig.BUILD_TYPE);
                reportMetrics.put("installed_apk_sha256", apkSha256);
                reportMetrics.put("device_model", Build.MODEL);
                reportMetrics.put("android_api", Build.VERSION.SDK_INT);
                reportMetrics.put("range_days", rangeDays);
                String contents = JourneyDiagnostics.formatReport(reportMetrics);
                File directory = new File(getCacheDir(), "journey-diagnostics");
                if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
                    throw new IOException("cache unavailable");
                }
                File report = File.createTempFile("journey-diagnostics-", ".txt", directory);
                try (FileOutputStream output = new FileOutputStream(report)) {
                    output.write(contents.getBytes(StandardCharsets.UTF_8));
                }
                Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", report);
                Intent send = new Intent(Intent.ACTION_SEND);
                send.setType("text/plain");
                send.putExtra(Intent.EXTRA_STREAM, uri);
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    try {
                        startActivity(Intent.createChooser(send,
                                getString(R.string.timelapse_share_diagnostics)));
                    } catch (ActivityNotFoundException | SecurityException failure) {
                        showDiagnosticsShareFailure();
                    }
                });
            } catch (Exception failure) {
                runOnUiThread(this::showDiagnosticsShareFailure);
            }
        }, "byd-journey-diagnostics").start();
    }

    private void showDiagnosticsShareFailure() {
        if (isFinishing() || isDestroyed()) return;
        Toast.makeText(this, R.string.timelapse_diagnostics_share_failed, Toast.LENGTH_SHORT).show();
    }

    /** Debug-only measuring sheet for the video overlay offsets. */
    private void showOverlayOffsetsDialog() {
        ConfigStore store = configStoreOrNull();
        if (store == null) return;

        Dialog dialog = new Dialog(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText(R.string.overlay_offsets_title);
        title.setTextSize(20f);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(title);

        final int[] values = {
                store.getOverlayOffsetTop(),
                store.getOverlayOffsetBottom(),
                store.getOverlayOffsetRight()};
        final TextView[] valueViews = new TextView[3];

        HorizontalScrollView scroller = new HorizontalScrollView(this);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        String[] presets = {
                ConfigStore.OVERLAY_PRESET_NONE, ConfigStore.OVERLAY_PRESET_STORY,
                ConfigStore.OVERLAY_PRESET_REELS, ConfigStore.OVERLAY_PRESET_TIKTOK,
                ConfigStore.OVERLAY_PRESET_SHORTS, ConfigStore.OVERLAY_PRESET_CUSTOM};
        int[] chipLabels = {
                R.string.overlay_offsets_none, R.string.overlay_offsets_story,
                R.string.overlay_offsets_reels, R.string.overlay_offsets_tiktok,
                R.string.overlay_offsets_shorts, R.string.overlay_offsets_custom};
        for (int i = 0; i < presets.length; i++) {
            final String preset = presets[i];
            Button chip = new Button(this);
            chip.setText(chipLabels[i]);
            chip.setAllCaps(false);
            chip.setOnClickListener(v -> {
                if (ConfigStore.OVERLAY_PRESET_CUSTOM.equals(preset)) {
                    store.setOverlayOffsetPreset(ConfigStore.OVERLAY_PRESET_CUSTOM);
                } else {
                    TimelapseExporter.applyOverlayPreset(store, preset);
                }
                syncOffsetViews(store, values, valueViews);
            });
            chips.addView(chip);
        }
        scroller.addView(chips);
        root.addView(scroller);

        addOffsetStepper(root, R.string.overlay_offsets_lift, 1, store, values, valueViews,
                0);
        if (BuildConfig.DEBUG) {
            addOffsetStepper(root, R.string.overlay_offsets_nudge_up, 0, store, values,
                    valueViews, R.string.overlay_offsets_debug_only);
            addOffsetStepper(root, R.string.overlay_offsets_pull_in_right, 2, store, values,
                    valueViews, R.string.overlay_offsets_debug_only);
        }

        Button reset = new Button(this);
        reset.setText(R.string.overlay_offsets_reset);
        reset.setOnClickListener(v -> {
            String preset = store.getOverlayOffsetPreset();
            if (ConfigStore.OVERLAY_PRESET_CUSTOM.equals(preset)) {
                preset = ConfigStore.OVERLAY_PRESET_NONE;
            }
            TimelapseExporter.applyOverlayPreset(store, preset);
            syncOffsetViews(store, values, valueViews);
        });
        root.addView(reset);

        dialog.setContentView(root);
        dialog.show();
    }

    private void addOffsetStepper(LinearLayout parent, int labelRes, int index,
                                  ConfigStore store, int[] values, TextView[] valueViews,
                                  int captionRes) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, dp(8));

        TextView label = new TextView(this);
        label.setText(labelRes);
        label.setTextSize(14f);
        label.setTypeface(null, android.graphics.Typeface.BOLD);
        label.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(label);

        Button minus = new Button(this);
        minus.setText("−");
        minus.setOnClickListener(v -> stepOffset(store, values, valueViews, index, -4));
        row.addView(minus);

        TextView value = new TextView(this);
        value.setText(String.valueOf(values[index]));
        value.setTextSize(18f);
        value.setPadding(dp(12), 0, dp(12), 0);
        valueViews[index] = value;
        row.addView(value);

        Button plus = new Button(this);
        plus.setText("+");
        plus.setOnClickListener(v -> stepOffset(store, values, valueViews, index, 4));
        row.addView(plus);

        parent.addView(row);
        if (captionRes != 0) {
            TextView caption = new TextView(this);
            caption.setText(captionRes);
            caption.setTextSize(11f);
            caption.setPadding(dp(2), 0, 0, dp(4));
            parent.addView(caption);
        }
    }

    private void stepOffset(ConfigStore store, int[] values, TextView[] valueViews,
                            int index, int delta) {
        values[index] = ConfigStore.stepOverlayOffset(values[index], delta);
        if (index == 0) {
            store.setOverlayOffsetTop(values[0]);
            store.setOverlayOffsetPreset(ConfigStore.OVERLAY_PRESET_CUSTOM);
        } else if (index == 2) {
            store.setOverlayOffsetRight(values[2]);
            store.setOverlayOffsetPreset(ConfigStore.OVERLAY_PRESET_CUSTOM);
        } else {
            TimelapseExporter.setOverlayBottomOffset(store, values[1]);
        }
        if (valueViews[index] != null) {
            valueViews[index].setText(String.valueOf(values[index]));
        }
    }

    private void syncOffsetViews(ConfigStore store, int[] values, TextView[] valueViews) {
        values[0] = store.getOverlayOffsetTop();
        values[1] = store.getOverlayOffsetBottom();
        values[2] = store.getOverlayOffsetRight();
        for (int i = 0; i < valueViews.length; i++) {
            if (valueViews[i] != null) valueViews[i].setText(String.valueOf(values[i]));
        }
    }

    /** Diagnostic JSON for the current trip: raw rows, derived points/legs, HUD SOC samples. */
    private void exportTripData() {
        if (timeline == null || timeline.size() < 2) {
            Toast.makeText(this, R.string.timelapse_empty_title, Toast.LENGTH_SHORT).show();
            return;
        }
        RoutedJourney routed = journey != null ? journey : RoutedJourney.of(timeline, null);
        if (routed.isEmpty()) {
            Toast.makeText(this, R.string.timelapse_empty_title, Toast.LENGTH_SHORT).show();
            return;
        }
        final JourneyTimeline exportTimeline = timeline;
        final RoutedJourney exportJourney = routed;
        final String exportVin = vin;
        final long since = sinceTs;
        final long until = untilTs;
        final int duration = exportSeconds;
        new Thread(() -> {
            try {
                LocationStore store = LocationStore.get(this);
                JSONArray raw = store != null
                        ? store.exportTripPingsJson(exportVin, since, until)
                        : new JSONArray();
                JSONObject json = TripDataExporter.build(exportVin, since, until, duration,
                        exportTimeline, exportJourney, raw);
                File file = TripDataExporter.write(this, json, exportJourney.startTs());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    shareTripFile(file);
                });
            } catch (Throwable failure) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    Toast.makeText(this, R.string.timelapse_export_trip_failed,
                            Toast.LENGTH_SHORT).show();
                });
            }
        }, "byd-trip-export").start();
    }

    private void shareTripFile(File file) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("application/json")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send,
                    getString(R.string.timelapse_export_trip_data)));
        } catch (Throwable failure) {
            Toast.makeText(this, R.string.timelapse_export_trip_failed, Toast.LENGTH_SHORT).show();
        }
    }

    /** Typed export length, or null when it is blank, unparsable, or outside 5..120 seconds. */
    @Nullable
    static Integer parseCustomExportSeconds(@Nullable String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        int seconds;
        try {
            seconds = Integer.parseInt(trimmed);
        } catch (NumberFormatException invalid) {
            return null;
        }
        if (seconds < ConfigStore.MIN_TIMELAPSE_EXPORT_SECONDS
                || seconds > ConfigStore.MAX_TIMELAPSE_EXPORT_SECONDS) {
            return null;
        }
        return seconds;
    }

    /** Encoder callbacks arrive on the render thread; everything UI-facing is posted. */
    private final TimelapseExporter.Progress exportProgress = new TimelapseExporter.Progress() {
        @Override
        public void onProgress(int percent, int secondsLeft) {
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                ((TextView) findViewById(R.id.tvExportPercent)).setText(percent + "%");
                ((TextView) findViewById(R.id.tvExportRemaining))
                        .setText(getString(R.string.timelapse_remaining, secondsLeft));
                ((ProgressBar) findViewById(R.id.barExport)).setProgress(percent);
            });
        }

        @Override
        public void onFirstFrame(Bitmap frame) {
            runOnUiThread(() -> exportThumb = frame);
        }

        @Override
        public void onFrameStart(int index) {
            diagnosticsSession.frameStarted(index, SystemClock.elapsedRealtime());
        }

        @Override
        public void onFrameDrainComplete() {
            diagnosticsSession.frameDrained(SystemClock.elapsedRealtime());
        }

        @Override
        public void onLoopEnd() {
            diagnosticsSession.loopEnded(SystemClock.elapsedRealtime());
        }

        @Override
        public void onFrameRendered(long durationMs) {
            if (BuildConfig.DEBUG) diagnosticsSession.recordExportFrame(durationMs);
        }

        @Override
        public void onFrameRendered(long durationMs, int frameIndex, float progress,
                                    java.util.Map<String, Long> stages) {
            if (BuildConfig.DEBUG) {
                diagnosticsSession.recordExportFrame(durationMs, frameIndex, progress, stages);
            }
        }
    };

    private void startExport(int durationSeconds, boolean showBranding) {
        startExport(durationSeconds, showBranding, cameraMode);
    }

    private void startExport(int durationSeconds, boolean showBranding,
                             FollowCamera.Mode exportMode) {
        if (timeline == null || exporting) return;
        final RoutedJourney forVideo = journey != null ? journey : RoutedJourney.of(timeline, null);
        if (BuildConfig.DEBUG) {
            diagnosticsSession.resetExportMetrics();
            exportStartedElapsedMs = SystemClock.elapsedRealtime();
            diagnosticsSession.beginTiming(exportStartedElapsedMs, SystemClock.uptimeMillis());
            List<RoutedJourney.LegInfo> legs = forVideo.legs();
            int vertexCount = 0;
            for (RoutedJourney.LegInfo leg : legs) {
                vertexCount += leg.vertexCount;
            }
            String routeFingerprint = RoutedJourney.routeFingerprint(forVideo.resolvedLegs());
            diagnosticsSession.recordExportContext(
                    exportMode == FollowCamera.Mode.FOLLOW ? "follow" : "overview",
                    TimelapseExporter.FPS, durationSeconds, forVideo.activeDurationSeconds(),
                    legs.size(), vertexCount, routeFingerprint);
        }
        exporting = true;
        exportSeconds = durationSeconds;
        exportThumb = null;
        // The live preview callback would keep moving the camera under the snapshot: stop it first.
        if (followTrailTipView != null) followTrailTipView.reset();
        previewController.setExporting(true);
        ((TextView) findViewById(R.id.btnTimelapsePlay)).setText(R.string.timelapse_play);

        setControlsEnabled(false);
        findViewById(R.id.panelExportResult).setVisibility(View.GONE);
        findViewById(R.id.panelExportProgress).setVisibility(View.VISIBLE);
        View cancelBtn = findViewById(R.id.btnExportCancel);
        if (cancelBtn != null) cancelBtn.setVisibility(View.GONE);
        ((TextView) findViewById(R.id.tvExportPercent)).setText("0%");
        ((TextView) findViewById(R.id.tvExportRemaining)).setText("");
        ((ProgressBar) findViewById(R.id.barExport)).setProgress(0);
        findViewById(R.id.btnTimelapseExport).setVisibility(View.GONE);
        ((TextView) findViewById(R.id.btnTimelapseExport)).setText(R.string.timelapse_exporting);

        if (exportMode == FollowCamera.Mode.FOLLOW) {
            startFollowExport(durationSeconds, showBranding, forVideo,
                    FollowCamera.DEFAULT_CONFIG.withCalmerFollow(true), false);
            return;
        }

        List<MapSurface.Point> points = routePoints;
        if (points == null || points.isEmpty()) {
            // Nothing to frame: fall back to the live view the same way the old exporter did.
            captureLiveSnapshot(durationSeconds, showBranding, forVideo);
            return;
        }

        ConfigStore overlayStore = configStoreOrNull();
        double[] region = TimelapseExporter.exportRegionBounds(points,
                overlayStore != null ? overlayStore.getOverlayOffsetTop() : 0,
                overlayStore != null ? overlayStore.getOverlayOffsetBottom() : 0,
                overlayStore != null ? overlayStore.getOverlayOffsetRight() : 0);
        surface.setOverlaysVisible(false);

        // Exactly one of the snapshot callback and the timeout may win.
        final AtomicBoolean captured = new AtomicBoolean(false);
        final Runnable[] timeout = new Runnable[1];
        timeout[0] = () -> {
            if (captured.compareAndSet(false, true)) {
                captureLiveSnapshot(durationSeconds, showBranding, forVideo);
            }
        };
        ui.postDelayed(timeout[0], EXPORT_SNAPSHOT_TIMEOUT_MS);

        surface.captureExportSnapshot(region[0], region[1], region[2], region[3],
                TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT, 2.0f, (bitmap, bounds) -> {
                    if (!captured.compareAndSet(false, true)) return;
                    ui.removeCallbacks(timeout[0]);
                    if (isFinishing() || isDestroyed()) return;
                    if (bitmap == null || bounds == null) {
                        captureLiveSnapshot(durationSeconds, showBranding, forVideo);
                        return;
                    }
                    surface.setOverlaysVisible(true);
                    renderVideo(bitmap, bounds, durationSeconds, showBranding, forVideo);
                });
    }

    static boolean shouldAutoRetryFollowOverride(@Nullable FollowCamera.FailureReason reason,
                                                 boolean budgetFailure,
                                                 boolean alreadyUsingOverride) {
        return !alreadyUsingOverride && budgetFailure && FollowCamera.isBudgetFailure(reason);
    }

    static int followUnavailableMessageRes(@Nullable FollowCamera.FailureReason reason) {
        if (reason == FollowCamera.FailureReason.EXTENT_TOO_LARGE
                || reason == FollowCamera.FailureReason.MEMORY_LIMIT) {
            return R.string.timelapse_follow_reason_extent;
        } else if (reason == FollowCamera.FailureReason.UNSUPPORTED_LATITUDE) {
            return R.string.timelapse_follow_reason_latitude;
        } else if (reason == FollowCamera.FailureReason.UNSUPPORTED_ANTIMERIDIAN) {
            return R.string.timelapse_follow_reason_antimeridian;
        } else if (reason == FollowCamera.FailureReason.TIMEOUT) {
            return R.string.timelapse_follow_reason_timeout;
        }
        return R.string.timelapse_follow_reason_snapshot;
    }

    static AlertDialog showFollowUnavailableDialog(Context context,
                                                   @Nullable FollowCamera.FailureReason reason,
                                                   Runnable onExportOverview) {
        return new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.timelapse_follow_export_unavailable_title)
                .setMessage(followUnavailableMessageRes(reason))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.timelapse_follow_export_fallback_overview,
                        (dialog, which) -> onExportOverview.run())
                .show();
    }

    static final class FollowPlanResolution {
        final FollowCamera.PlanResult result;
        final boolean usedOverrideBudget;
        final int attemptCount;

        FollowPlanResolution(FollowCamera.PlanResult result, boolean usedOverrideBudget,
                             int attemptCount) {
            this.result = result;
            this.usedOverrideBudget = usedOverrideBudget;
            this.attemptCount = attemptCount;
        }
    }

    static FollowPlanResolution planFollowWithAutoOverride(
            @Nullable RoutedJourney forVideo,
            int totalFrames, int fps,
            @Nullable FollowCamera.PlannerConfig initialBudget,
            boolean alreadyUsingOverride,
            @Nullable TimelapseExporter.ChromeLayout chrome) {
        FollowCamera.PlannerConfig activeBudget =
                initialBudget != null ? initialBudget : FollowCamera.DEFAULT_CONFIG;
        FollowCamera.PlanResult first = planFollowAttempt(
                forVideo, totalFrames, fps, activeBudget, chrome);
        if (first.isSuccess() || !shouldAutoRetryFollowOverride(
                first.failureReason, first.budgetFailure, alreadyUsingOverride)) {
            return new FollowPlanResolution(first, alreadyUsingOverride, 1);
        }
        FollowCamera.PlanResult retry = planFollowAttempt(
                forVideo, totalFrames, fps,
                FollowCamera.OVERRIDE_CONFIG.withCalmerFollow(activeBudget.calmerFollow), chrome);
        return new FollowPlanResolution(retry, true, 2);
    }

    private static FollowCamera.PlanResult validatePlanGeometry(
            FollowCamera.PlanResult planResult) {
        if (!planResult.isSuccess()) return planResult;
        FollowCamera.Plan plan = planResult.plan;
        for (FollowCamera.PatchSpec spec : plan.patches) {
            FollowCamera.FailureReason geomFailure = FollowCamera.validateCaptureGeometry(spec);
            if (geomFailure != null) {
                return FollowCamera.PlanResult.failNonBudget(
                        geomFailure, "unsupported capture geometry");
            }
        }
        if (plan.endingPatch != null) {
            FollowCamera.FailureReason endingGeomFailure =
                    FollowCamera.validateCaptureGeometry(plan.endingPatch);
            if (endingGeomFailure != null) {
                return FollowCamera.PlanResult.failNonBudget(
                        endingGeomFailure, "unsupported capture geometry");
            }
        }
        return planResult;
    }

    static FollowCamera.PlanResult planFollowAttempt(@Nullable RoutedJourney forVideo,
                                                     int totalFrames, int fps,
                                                     @Nullable FollowCamera.PlannerConfig budget,
                                                     @Nullable TimelapseExporter.ChromeLayout chrome) {
        FollowCamera.PlannerConfig activeBudget =
                budget != null ? budget : FollowCamera.DEFAULT_CONFIG;
        FollowCamera.PlanResult planResult = FollowCamera.planExport(
                forVideo, totalFrames, fps, activeBudget, chrome);
        if (planResult.isSuccess() && planResult.plan.singleAtlas) {
            FollowCamera.PatchSpec atlas = planResult.plan.patches.get(0);
            int maxDim = Math.max(atlas.snapshotWidthPx, atlas.snapshotHeightPx);
            if (maxDim > FollowCamera.SAFE_LEGACY_ATLAS_DIM_PX
                    && !FollowCamera.hasRuntimeMemoryHeadroom(planResult.plan.totalEstimatedBytes)) {
                FollowCamera.PlanResult fallback = FollowCamera.planExport(
                        forVideo, totalFrames, fps, activeBudget.withoutSingleAtlas(), chrome);
                if (fallback.isSuccess()) {
                    planResult = fallback;
                }
            }
        }
        return validatePlanGeometry(planResult);
    }

    static FollowCamera.PlanResult planFollowMultiPatchFallback(
            @Nullable RoutedJourney forVideo,
            int totalFrames, int fps,
            @Nullable FollowCamera.PlannerConfig budget,
            @Nullable TimelapseExporter.ChromeLayout chrome) {
        FollowCamera.PlannerConfig activeBudget =
                (budget != null ? budget : FollowCamera.DEFAULT_CONFIG).withoutSingleAtlas();
        FollowCamera.PlanResult fallback = FollowCamera.planExport(
                forVideo, totalFrames, fps, activeBudget, chrome);
        return validatePlanGeometry(fallback);
    }

    /**
     * Strict bounded Follow car export: plans atlas/patches, validates geometry before issuing any
     * network request, captures patches serially with bounded timeouts and ownership cleanup, and
     * never silently falls back to Overview or a live map crop.
     */
    private void startFollowExport(int durationSeconds, boolean showBranding,
                                   RoutedJourney forVideo,
                                   @Nullable FollowCamera.PlannerConfig followBudget,
                                   boolean usingOverrideBudget) {
        final int totalFrames = Math.max(1, durationSeconds * TimelapseExporter.FPS);
        final TimelapseExporter.ChromeLayout chrome = TimelapseExporter.chromeLayoutForExport(
                configStoreOrNull(), TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT);
        FollowPlanResolution resolution = planFollowWithAutoOverride(
                forVideo, totalFrames, TimelapseExporter.FPS, followBudget,
                usingOverrideBudget, chrome);
        if (!resolution.result.isSuccess()) {
            abortFollowExport(resolution.result.failureReason, durationSeconds, showBranding);
            return;
        }
        final FollowCamera.Plan plan = resolution.result.plan;
        final boolean effectiveUsingOverride = resolution.usedOverrideBudget;
        final boolean usedMultiPatchFallback = !plan.config.allowSingleAtlas;

        final AtomicBoolean cancelled = new AtomicBoolean(false);
        activeFollowCancel = cancelled;
        final FollowCamera.PatchSet ownedPatches = new FollowCamera.PatchSet();
        final long deadlineMs = System.currentTimeMillis()
                + FollowCamera.captureTimeoutMs(plan.config);

        View cancelBtn = findViewById(R.id.btnExportCancel);
        if (cancelBtn != null) {
            cancelBtn.setVisibility(View.VISIBLE);
            cancelBtn.setOnClickListener(v -> {
                if (cancelled.compareAndSet(false, true)) {
                    clearFollowTimeout();
                    if (activeFollowCancel == cancelled) {
                        activeFollowCancel = null;
                        surface.cancelExportSnapshot();
                    }
                    ownedPatches.recycleAll();
                    finishExportCancelled();
                }
            });
        }

        surface.setOverlaysVisible(false);
        captureNextFollowPatch(plan, 0, ownedPatches, forVideo, durationSeconds, showBranding,
                chrome, cancelled, deadlineMs, usedMultiPatchFallback, effectiveUsingOverride);
    }

    private void clearFollowTimeout() {
        Runnable pending = activeFollowTimeout;
        activeFollowTimeout = null;
        if (pending != null) ui.removeCallbacks(pending);
    }

    private void captureNextFollowPatch(FollowCamera.Plan plan, int index,
                                        FollowCamera.PatchSet ownedPatches,
                                        RoutedJourney forVideo, int durationSeconds,
                                        boolean showBranding,
                                        TimelapseExporter.ChromeLayout chrome,
                                        AtomicBoolean cancelled,
                                        long deadlineMs, boolean triedMultiPatchFallback,
                                        boolean usingOverrideBudget) {
        if (cancelled.get() || isFinishing() || isDestroyed()) {
            clearFollowTimeout();
            ownedPatches.recycleAll();
            if (activeFollowCancel == cancelled) activeFollowCancel = null;
            return;
        }
        final int total = plan.captureCount();
        if (index >= total) {
            clearFollowTimeout();
            View cancelBtn = findViewById(R.id.btnExportCancel);
            if (cancelBtn != null) cancelBtn.setVisibility(View.GONE);
            surface.setOverlaysVisible(true);
            if (activeFollowCancel == cancelled) activeFollowCancel = null;
            renderFollowVideo(plan, ownedPatches, forVideo, durationSeconds, showBranding);
            return;
        }
        long remainingMs = deadlineMs - System.currentTimeMillis();
        if (remainingMs <= 0L) {
            failFollowCapture(cancelled, ownedPatches, forVideo, FollowCamera.FailureReason.TIMEOUT,
                    false, usingOverrideBudget, plan.config.calmerFollow,
                    durationSeconds, showBranding);
            return;
        }

        ((TextView) findViewById(R.id.tvExportRemaining))
                .setText(getString(R.string.timelapse_preparing_map, index + 1, total));
        ((ProgressBar) findViewById(R.id.barExport))
                .setProgress(Math.round(15f * index / Math.max(1, total)));

        final boolean capturingEnding = index >= plan.patches.size();
        final FollowCamera.PatchSpec spec = capturingEnding
                ? plan.endingPatch
                : plan.patches.get(index);
        final List<FollowCamera.Viewport> assignedViewports = capturingEnding
                ? plan.viewportsForEnding()
                : plan.viewportsForPatch(spec.index);
        final AtomicBoolean settled = new AtomicBoolean(false);
        final long timeoutMs = Math.min(FollowCamera.PATCH_TIMEOUT_MS, remainingMs);
        clearFollowTimeout();
        final Runnable timeoutTask = () -> {
            if (cancelled.get() || isFinishing() || isDestroyed()) return;
            if (!settled.compareAndSet(false, true)) return;
            activeFollowTimeout = null;
            failFollowCapture(cancelled, ownedPatches, forVideo, FollowCamera.FailureReason.TIMEOUT,
                    false, usingOverrideBudget, plan.config.calmerFollow,
                    durationSeconds, showBranding);
        };
        activeFollowTimeout = timeoutTask;
        ui.postDelayed(timeoutTask, timeoutMs);

        surface.captureStrictExportSnapshot(
                spec.south, spec.west, spec.north, spec.east,
                spec.pixelWidth, spec.pixelHeight, spec.pixelRatio, false,
                new MapSurface.StrictExportSnapshotCallback() {
                    @Override
                    public void onSnapshot(Bitmap bitmap, double[] bounds) {
                        if (!settled.compareAndSet(false, true)) {
                            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
                            return;
                        }
                        if (activeFollowTimeout == timeoutTask) activeFollowTimeout = null;
                        ui.removeCallbacks(timeoutTask);
                        if (cancelled.get() || isFinishing() || isDestroyed()) {
                            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
                            ownedPatches.recycleAll();
                            if (activeFollowCancel == cancelled) activeFollowCancel = null;
                            return;
                        }
                        FollowCamera.FailureReason invalid = FollowCamera.validateCapturedPatch(
                                spec, bitmap, bounds, assignedViewports, plan.config);
                        if (invalid != null) {
                            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
                            if (!capturingEnding && plan.singleAtlas && !triedMultiPatchFallback
                                    && (invalid == FollowCamera.FailureReason.EXTENT_TOO_LARGE
                                    || invalid == FollowCamera.FailureReason.MEMORY_LIMIT)) {
                                if (tryMultiPatchFallback(forVideo, ownedPatches, durationSeconds,
                                        showBranding, chrome, cancelled, deadlineMs,
                                        plan.config, usingOverrideBudget)) {
                                    return;
                                }
                            }
                            boolean budgetFailure = FollowCamera.isBudgetFailure(invalid)
                                    && !capturingEnding && plan.singleAtlas;
                            failFollowCapture(cancelled, ownedPatches, forVideo, invalid, budgetFailure,
                                    usingOverrideBudget, plan.config.calmerFollow,
                                    durationSeconds, showBranding);
                            return;
                        }
                        long bmpBytes = (long) bitmap.getWidth() * (long) bitmap.getHeight()
                                * FollowCamera.BYTES_PER_PIXEL;
                        FollowCamera.FailureReason budgetError =
                                FollowCamera.validateCaptureBudget(
                                        ownedPatches.count(), ownedPatches.totalBytes(),
                                        bmpBytes, plan.config);
                        if (budgetError != null) {
                            if (!bitmap.isRecycled()) bitmap.recycle();
                            failFollowCapture(cancelled, ownedPatches, forVideo, budgetError, true,
                                    usingOverrideBudget, plan.config.calmerFollow,
                                    durationSeconds, showBranding);
                            return;
                        }
                        ownedPatches.add(new FollowCamera.CapturedPatch(spec, bitmap, bounds));
                        captureNextFollowPatch(plan, index + 1, ownedPatches, forVideo,
                                durationSeconds, showBranding, chrome, cancelled, deadlineMs,
                                triedMultiPatchFallback, usingOverrideBudget);
                    }

                    @Override
                    public void onError(String reason) {
                        if (!settled.compareAndSet(false, true)) return;
                        if (activeFollowTimeout == timeoutTask) activeFollowTimeout = null;
                        ui.removeCallbacks(timeoutTask);
                        if (cancelled.get() || isFinishing() || isDestroyed()) {
                            ownedPatches.recycleAll();
                            if (activeFollowCancel == cancelled) activeFollowCancel = null;
                            return;
                        }
                        if (!capturingEnding && plan.singleAtlas && !triedMultiPatchFallback
                                && ("snapshot_too_large".equals(reason)
                                || "memory_limit".equals(reason))) {
                            if (tryMultiPatchFallback(forVideo, ownedPatches, durationSeconds,
                                    showBranding, chrome, cancelled, deadlineMs,
                                    plan.config, usingOverrideBudget)) {
                                return;
                            }
                        }
                        FollowCamera.FailureReason mapped = "antimeridian".equals(reason)
                                ? FollowCamera.FailureReason.UNSUPPORTED_ANTIMERIDIAN
                                : "unsupported_latitude".equals(reason)
                                ? FollowCamera.FailureReason.UNSUPPORTED_LATITUDE
                                : "snapshot_too_large".equals(reason)
                                ? FollowCamera.FailureReason.EXTENT_TOO_LARGE
                                : "memory_limit".equals(reason)
                                ? FollowCamera.FailureReason.MEMORY_LIMIT
                                : FollowCamera.FailureReason.SNAPSHOT_FAILED;
                        boolean budgetFailure = FollowCamera.isBudgetFailure(mapped)
                                && !capturingEnding && plan.singleAtlas;
                        failFollowCapture(cancelled, ownedPatches, forVideo, mapped, budgetFailure,
                                usingOverrideBudget, plan.config.calmerFollow,
                                durationSeconds, showBranding);
                    }
                });
    }

    private boolean tryMultiPatchFallback(RoutedJourney forVideo,
                                          FollowCamera.PatchSet ownedPatches,
                                          int durationSeconds, boolean showBranding,
                                          TimelapseExporter.ChromeLayout chrome,
                                          AtomicBoolean cancelled, long deadlineMs,
                                          FollowCamera.PlannerConfig budget,
                                          boolean usingOverrideBudget) {
        int totalFrames = Math.max(1, durationSeconds * TimelapseExporter.FPS);
        FollowCamera.PlanResult fallback = planFollowMultiPatchFallback(
                forVideo, totalFrames, TimelapseExporter.FPS, budget, chrome);
        if (!fallback.isSuccess()) return false;
        captureNextFollowPatch(fallback.plan, 0, ownedPatches, forVideo, durationSeconds,
                showBranding, chrome, cancelled, deadlineMs, true, usingOverrideBudget);
        return true;
    }

    static boolean handleFollowCaptureFailure(AtomicBoolean cancelled,
                                              FollowCamera.PatchSet ownedPatches,
                                              @Nullable FollowCamera.FailureReason reason,
                                              boolean budgetFailure,
                                              boolean usingOverrideBudget,
                                              Runnable onCancelActiveCapture,
                                              Runnable onRetryWithOverride,
                                              Runnable onAbort) {
        if (!cancelled.compareAndSet(false, true)) return false;
        onCancelActiveCapture.run();
        ownedPatches.recycleAll();
        if (shouldAutoRetryFollowOverride(reason, budgetFailure, usingOverrideBudget)) {
            onRetryWithOverride.run();
            return true;
        }
        onAbort.run();
        return false;
    }

    private void failFollowCapture(AtomicBoolean cancelled, FollowCamera.PatchSet ownedPatches,
                                   RoutedJourney forVideo, FollowCamera.FailureReason reason,
                                   boolean budgetFailure,
                                   boolean usingOverrideBudget, boolean calmerFollow,
                                   int durationSeconds, boolean showBranding) {
        handleFollowCaptureFailure(
                cancelled,
                ownedPatches,
                reason,
                budgetFailure,
                usingOverrideBudget,
                () -> {
                    clearFollowTimeout();
                    if (activeFollowCancel == cancelled) {
                        activeFollowCancel = null;
                        surface.cancelExportSnapshot();
                    }
                },
                () -> {
                    if (isFinishing() || isDestroyed()) {
                        finishExportCancelled();
                        return;
                    }
                    startFollowExport(durationSeconds, showBranding, forVideo,
                            FollowCamera.OVERRIDE_CONFIG.withCalmerFollow(calmerFollow), true);
                },
                () -> abortFollowExport(reason, durationSeconds, showBranding));
    }

    private void recordExportWallTime() {
        if (exportStartedElapsedMs < 0L) return;
        diagnosticsSession.finishTiming(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis());
        diagnosticsSession.recordExportWallMs(SystemClock.elapsedRealtime() - exportStartedElapsedMs);
        exportStartedElapsedMs = -1L;
    }

    private void abortFollowExport(@Nullable FollowCamera.FailureReason reason,
                                   int durationSeconds, boolean showBranding) {
        recordExportWallTime();
        exporting = false;
        previewController.setExporting(false);
        surface.setOverlaysVisible(true);
        View cancelBtn = findViewById(R.id.btnExportCancel);
        if (cancelBtn != null) cancelBtn.setVisibility(View.GONE);
        findViewById(R.id.panelExportProgress).setVisibility(View.GONE);
        findViewById(R.id.btnTimelapseExport).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.btnTimelapseExport)).setText(R.string.timelapse_export);
        setControlsEnabled(timeline != null && timeline.size() >= 2);
        applyViewportPadding();
        if (isFinishing() || isDestroyed()) return;

        showFollowUnavailableDialog(
                this,
                reason,
                () -> startExport(durationSeconds, showBranding, FollowCamera.Mode.OVERVIEW));
    }

    private void finishExportCancelled() {
        recordExportWallTime();
        exporting = false;
        previewController.setExporting(false);
        surface.setOverlaysVisible(true);
        View cancelBtn = findViewById(R.id.btnExportCancel);
        if (cancelBtn != null) cancelBtn.setVisibility(View.GONE);
        findViewById(R.id.panelExportProgress).setVisibility(View.GONE);
        findViewById(R.id.btnTimelapseExport).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.btnTimelapseExport)).setText(R.string.timelapse_export);
        setControlsEnabled(timeline != null && timeline.size() >= 2);
        applyViewportPadding();
    }

    private void renderFollowVideo(FollowCamera.Plan plan, FollowCamera.PatchSet ownedPatches,
                                   RoutedJourney forVideo, int durationSeconds,
                                   boolean showBranding) {
        new Thread(() -> {
            try {
                File dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES);
                if (dir != null && !dir.exists()) dir.mkdirs();
                String name = "byd-timelapse-"
                        + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date())
                        + ".mp4";
                File out = new File(dir, name);
                ConfigStore store = configStoreOrNull();
                String distanceUnit = store != null
                        ? store.getDistanceUnit()
                        : UnitPreferences.DIST_KM;
                List<FollowCamera.CapturedPatch> allCaptured = ownedPatches.snapshotList();
                int drivingCount = plan.patches.size();
                List<FollowCamera.CapturedPatch> drivingPatches =
                        allCaptured.subList(0, Math.min(drivingCount, allCaptured.size()));
                FollowCamera.CapturedPatch endingPatch =
                        plan.endingPatch != null && allCaptured.size() > drivingCount
                                ? allCaptured.get(drivingCount)
                                : null;
                if (BuildConfig.DEBUG && diagnosticsSession != null) {
                    double[] travelZooms = new double[plan.frameViewports.length];
                    int travelCount = 0;
                    Double endingStartZoom = null;
                    Double endingEndZoom = null;
                    for (int i = 0; i < plan.frameViewports.length; i++) {
                        double zoom = plan.frameViewports[i].zoom;
                        if (plan.frameEndingProgress[i] > 0d) {
                            if (endingStartZoom == null) endingStartZoom = zoom;
                            endingEndZoom = zoom;
                        } else {
                            travelZooms[travelCount++] = zoom;
                        }
                    }
                    diagnosticsSession.recordFollowZoomStats(
                            java.util.Arrays.copyOf(travelZooms, travelCount), endingStartZoom, endingEndZoom);
                }
                if (BuildConfig.DEBUG) diagnosticsSession.encoderEntered(SystemClock.elapsedRealtime());
                TimelapseExporter.exportFollow(this, plan, drivingPatches, endingPatch, forVideo,
                        durationSeconds, out, showBranding, distanceUnit, store, exportProgress);
                if (BuildConfig.DEBUG) diagnosticsSession.encoderReturned(SystemClock.elapsedRealtime());
                runOnUiThread(() -> {
                    finishExport(true);
                    showExportResult(out);
                });
            } catch (Throwable failure) {
                runOnUiThread(() -> finishExport(false));
            } finally {
                ownedPatches.recycleAll();
            }
        }, "byd-timelapse-follow-export").start();
    }

    /**
     * The pre-snapshotter path: fit the whole route into the export frame on the live map and take a
     * view snapshot. Also the timeout fallback, so an export can never hang forever.
     */
    private void captureLiveSnapshot(int durationSeconds, boolean showBranding,
                                     RoutedJourney forVideo) {
        if (isFinishing() || isDestroyed()) return;
        surface.setOverlaysVisible(false);
        // The video has no sheets, so frame it against the whole map, not the visible strip.
        int[] padding = exportViewportPadding(mapView.getWidth(), mapView.getHeight(), dp(96));
        surface.setViewportPadding(padding[0], padding[1], padding[2], padding[3]);
        if (routePoints != null) surface.fit(routePoints);
        ui.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            double[] bounds = surface.visibleBounds();
            surface.snapshot(bitmap -> {
                if (isFinishing() || isDestroyed()) return;
                surface.setOverlaysVisible(true);
                if (bitmap == null || bounds == null) {
                    finishExport(false);
                    return;
                }
                renderVideo(bitmap, bounds, durationSeconds, showBranding, forVideo);
            });
        }, 1600L);
    }

    private void renderVideo(Bitmap bitmap, double[] bounds, int durationSeconds,
                             boolean showBranding, RoutedJourney forVideo) {
        new Thread(() -> {
            try {
                File dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES);
                if (dir != null && !dir.exists()) dir.mkdirs();
                String name = "byd-timelapse-"
                        + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date())
                        + ".mp4";
                File out = new File(dir, name);
                ConfigStore store = configStoreOrNull();
                String distanceUnit = store != null
                        ? store.getDistanceUnit()
                        : UnitPreferences.DIST_KM;
                if (BuildConfig.DEBUG) diagnosticsSession.encoderEntered(SystemClock.elapsedRealtime());
                TimelapseExporter.export(this, bitmap, bounds, forVideo, durationSeconds, out,
                        showBranding, distanceUnit, store, exportProgress);
                if (BuildConfig.DEBUG) diagnosticsSession.encoderReturned(SystemClock.elapsedRealtime());
                runOnUiThread(() -> {
                    finishExport(true);
                    showExportResult(out);
                });
            } catch (Throwable failure) {
                runOnUiThread(() -> finishExport(false));
            }
        }, "byd-timelapse-export").start();
    }

    private void finishExport(boolean ok) {
        recordExportWallTime();
        exporting = false;
        previewController.setExporting(false);
        View cancelBtn = findViewById(R.id.btnExportCancel);
        if (cancelBtn != null) cancelBtn.setVisibility(View.GONE);
        surface.setOverlaysVisible(true);
        applyViewportPadding();
        setControlsEnabled(timeline != null && timeline.size() >= 2);
        findViewById(R.id.panelExportProgress).setVisibility(View.GONE);
        ((TextView) findViewById(R.id.btnTimelapseExport)).setText(R.string.timelapse_export);
        if (!ok) {
            findViewById(R.id.btnTimelapseExport).setVisibility(View.VISIBLE);
            Toast.makeText(this, R.string.timelapse_export_failed, Toast.LENGTH_LONG).show();
        }
    }

    /** A + B: the finished video becomes a sheet with a face, a size, and the actions people want. */
    private void showExportResult(File out) {
        exportFile = out;
        findViewById(R.id.panelExportResult).setVisibility(View.VISIBLE);
        findViewById(R.id.btnTimelapseExport).setVisibility(View.VISIBLE);

        ImageView thumb = findViewById(R.id.imgExportThumb);
        if (exportThumb != null) {
            thumb.setImageBitmap(exportThumb);
        }
        thumb.setOnClickListener(v -> previewVideo(out));

        String size = android.text.format.Formatter.formatShortFileSize(this, out.length());
        ((TextView) findViewById(R.id.tvExportMeta))
                .setText(getString(R.string.timelapse_meta, exportSeconds, size));

        findViewById(R.id.btnExportShare).setOnClickListener(v -> share(out));
        findViewById(R.id.btnExportSave).setOnClickListener(v -> saveToGallery(out));
        buildShareChips(out);
    }

    /** Direct targets first; the system chooser stays one tap away via the Share button. */
    private void buildShareChips(File out) {
        LinearLayout row = findViewById(R.id.rowExportApps);
        row.removeAllViews();
        String[][] apps = {
                {"com.whatsapp", "WhatsApp"},
                {"com.instagram.android", "Instagram"},
                {"org.telegram.messenger", "Telegram"}
        };
        for (String[] app : apps) {
            if (!isInstalled(app[0])) continue;
            row.addView(shareChip(app[1], () -> shareTo(out, app[0])));
        }
        row.setVisibility(row.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    private View shareChip(String label, Runnable action) {
        TextView chip = new TextView(this);
        chip.setText(label);
        chip.setTextSize(9.5f);
        chip.setGravity(android.view.Gravity.CENTER);
        chip.setTextColor(getColor(R.color.text_primary));
        chip.setBackgroundResource(R.drawable.bg_action_secondary);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(34), 1f);
        params.setMarginStart(dp(3));
        params.setMarginEnd(dp(3));
        chip.setLayoutParams(params);
        chip.setOnClickListener(v -> action.run());
        return chip;
    }

    private boolean isInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Exception absent) {
            return false;
        }
    }

    private void shareTo(File file, String pkg) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("video/mp4")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .setPackage(pkg);
            startActivity(send);
        } catch (ActivityNotFoundException | IllegalArgumentException unavailable) {
            share(file);
        }
    }

    private void previewVideo(File file) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
            Intent view = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "video/mp4")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(view);
        } catch (Exception e) {
            Toast.makeText(this, R.string.timelapse_no_player, Toast.LENGTH_LONG).show();
        }
    }

    private void saveToGallery(File file) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            pendingGallerySaveFile = file;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    REQ_SAVE_VIDEO);
            return;
        }
        new Thread(() -> {
            boolean ok = copyToGallery(file);
            runOnUiThread(() -> Toast.makeText(this,
                    ok ? R.string.timelapse_saved_gallery : R.string.timelapse_save_failed,
                    Toast.LENGTH_LONG).show());
        }, "byd-timelapse-gallery").start();
    }

    /** Copies {@code file} into the shared Movies folder. Runs off the main thread. */
    private boolean copyToGallery(File file) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, file.getName());
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Video.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_MOVIES + "/BYD Open Remote");
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) return false;
            try {
                try (InputStream in = new FileInputStream(file);
                     OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new java.io.IOException("no output stream");
                    copyStream(in, out);
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Video.Media.IS_PENDING, 0);
                getContentResolver().update(uri, done, null, null);
                return true;
            } catch (Exception e) {
                getContentResolver().delete(uri, null, null);
                return false;
            }
        }

        File destDir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_MOVIES), "BYD Open Remote");
        if (!destDir.exists() && !destDir.mkdirs()) return false;
        File dest = new File(destDir, file.getName());
        try (InputStream in = new FileInputStream(file);
             OutputStream out = new FileOutputStream(dest)) {
            copyStream(in, out);
        } catch (Exception e) {
            return false;
        }
        MediaScannerConnection.scanFile(this,
                new String[]{dest.getAbsolutePath()}, new String[]{"video/mp4"}, null);
        return true;
    }

    private static void copyStream(InputStream in, OutputStream out) throws java.io.IOException {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
        out.flush();
    }

    private void share(File file) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("video/mp4")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, getString(R.string.timelapse_share)));
        } catch (Exception e) {
            Toast.makeText(this, R.string.timelapse_export_done, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (surface != null) surface.onStart();
    }

    @Override
    protected void onResume() {
        super.onResume();
        clockFormat = null;
        lastClockEpochMinute = Long.MIN_VALUE;
        if (previewController != null) previewController.setVisible(true);
        if (surface != null) surface.onResume();
    }

    @Override
    protected void onPause() {
        if (followTrailTipView != null) followTrailTipView.clearTip();
        if (previewController != null) previewController.setVisible(false);
        if (surface != null) surface.onPause();
        super.onPause();
    }

    @Override
    protected void onStop() {
        if (followTrailTipView != null) followTrailTipView.clearTip();
        if (previewController != null) previewController.setVisible(false);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (followTrailTipView != null) followTrailTipView.reset();
        if (previewController != null) previewController.destroy();
        clearFollowTimeout();
        AtomicBoolean followCancel = activeFollowCancel;
        activeFollowCancel = null;
        if (followCancel != null) followCancel.set(true);
        if (surface != null) {
            surface.cancelExportSnapshot();
            surface.onDestroy();
        }
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_SAVE_VIDEO) {
            File toSave = pendingGallerySaveFile;
            pendingGallerySaveFile = null;
            if (toSave != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                saveToGallery(toSave);
            } else if (toSave != null) {
                Toast.makeText(this, R.string.timelapse_save_failed, Toast.LENGTH_LONG).show();
            }
        }
    }
}
