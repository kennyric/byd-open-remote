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
import android.provider.MediaStore;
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
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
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

    private static final long LOOKBACK_SECONDS = 7L * 24L * 3600L;
    private static final int REQ_SAVE_VIDEO = 42;
    /** An export snapshot that has not landed by now is abandoned for the live-view fallback. */
    private static final long EXPORT_SNAPSHOT_TIMEOUT_MS = 10000L;

    /** Optional window from the journey list; absent means "the last seven days". */
    public static final String EXTRA_SINCE_TS = "extra_since_ts";
    public static final String EXTRA_UNTIL_TS = "extra_until_ts";
    /** Optional car to play; absent means "the active vehicle". */
    public static final String EXTRA_VIN = "extra_vin";
    /** Preview playback durations in seconds; the sheet shows one chip per entry. */
    static final int[] PREVIEW_DURATIONS_SEC = {5, 10, 15, 30};
    /** What the sheet opens on until the driver picks a different chip. */
    static final int DEFAULT_PREVIEW_DURATION_SEC = 15;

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
    static final int[] EXPORT_DURATIONS_SEC = {10, 15, 30, 60};
    static final int DEFAULT_EXPORT_DURATION_INDEX = 1;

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
    private JourneyTimeline timeline;
    private RoutedJourney journey;
    @Nullable
    private RoutedJourney previewJourney;
    private List<MapSurface.Point> routePoints;

    private long sinceTs;
    private long untilTs;
    private String vin;
    private final AtomicInteger loadGeneration = new AtomicInteger();

    private RouteResolver routeResolver;

    private float progress;
    private boolean playing;
    private int previewDurationSeconds = DEFAULT_PREVIEW_DURATION_SEC;
    private long lastTickMs;
    private boolean exporting;
    /** True while OSRM is still filling in roads, so export cannot capture a half-drawn route. */
    private boolean resolvingRoads;
    private File exportFile;
    private Bitmap exportThumb;
    private int exportSeconds = 15;
    /** Smoothed heading, degrees clockwise from north, so the car pin never whips around. */
    private double liveBearing;
    private int liveBearingTrip = Integer.MIN_VALUE;
    private boolean hasLiveBearing;
    private boolean scrubPending;
    @Nullable
    private File pendingGallerySaveFile;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable ticker = this::onTick;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        MapLibreMapSurface.initialize(this);
        setContentView(R.layout.activity_timelapse);

        MapView mapView = findViewById(R.id.mapView);
        this.mapView = mapView;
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
                if (!fromUser) return;
                playing = false;
                progress = value / 1000f;
                scrubPending = true;
                render();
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
            int bottom = previewBottomPadding(sheet.getHeight(), dp(12));
            surface.setViewportPadding(dp(20), topBar.getHeight() + dp(26), dp(20), bottom);
            if (routePoints != null) surface.fit(routePoints);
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
        new Thread(() -> {
            List<Ping> pings = store != null
                    ? store.pingsFor(vehicle, since, until)
                    : new ArrayList<>();
            JourneyTimeline built = JourneyTimeline.fromPings(
                    pings, since, until, JourneyTimeline.DEFAULT_GAP_SECONDS);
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
        playing = false;
        ui.removeCallbacks(ticker);
        progress = 0f;
        journey = null;
        previewJourney = null;
        routePoints = null;
        surface.setRoute(Collections.emptyList(), -1);
        surface.setFadingTrail(Collections.emptyList(), Collections.emptyList());
        resolvingRoads = false;
        setControlsEnabled(false);
        ((TextView) findViewById(R.id.btnTimelapsePlay)).setText(R.string.timelapse_play);
        loadPings();
    }

    private void bindTimeline(@Nullable JourneyTimeline built, int generation) {
        timeline = built;
        if (built == null || built.size() < 2 || built.activeDurationSeconds() <= 0L) {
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
        surface.fit(route);

        SimpleDateFormat format = new SimpleDateFormat("d MMM HH:mm", Locale.getDefault());
        ((TextView) findViewById(R.id.tvTimelapseRange)).setText(getString(
                R.string.timelapse_range_fmt,
                format.format(new Date(built.startTs() * 1000L)),
                format.format(new Date(built.endTs() * 1000L))));
        showStats(built);

        setControlsEnabled(true);
        progress = 0f;
        render();
        resolveRoads(built, generation);
    }

    /**
     * Fills the gaps with the road OSRM thinks the car took, heading-constrained where the car
     * reported one. Runs once per screen, on a background thread; a failure leaves the straight line.
     */
    private void resolveRoads(JourneyTimeline built, int generation) {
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

        List<MapSurface.Point> polyline = new ArrayList<>();
        for (List<RoutedJourney.Vertex> leg : routed.partialLegsAt(routed.endTs())) {
            for (RoutedJourney.Vertex vertex : leg) {
                polyline.add(new MapSurface.Point(vertex.lat, vertex.lng));
            }
        }
        routePoints = polyline;
        surface.fit(polyline);

        ((TextView) findViewById(R.id.tvTimelapseStats)).setText(formatStats(this,
                Math.round(routed.distanceMeters() / 1000d),
                Math.round(routed.activeDurationSeconds() / 60d),
                built.legCount()));
        render();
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
    }

    private void setEnabled(int id, boolean enabled) {
        View view = findViewById(id);
        if (view == null) return;
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : 0.4f);
    }

    private void togglePlay() {
        if (timeline == null) return;
        if (progress >= 1f) progress = 0f;
        playing = !playing;
        ((TextView) findViewById(R.id.btnTimelapsePlay)).setText(
                playing ? R.string.timelapse_pause : R.string.timelapse_play);
        if (playing) {
            lastTickMs = System.currentTimeMillis();
            render();
            ui.post(ticker);
        } else {
            ui.removeCallbacks(ticker);
            render();
        }
    }

    private void onTick() {
        if (!playing || timeline == null) return;
        long now = System.currentTimeMillis();
        float deltaSeconds = (now - lastTickMs) / 1000f;
        lastTickMs = now;
        int durationSec = previewDurationSeconds;
        progress += deltaSeconds / (float) durationSec;
        if (progress >= 1f) {
            progress = 1f;
            playing = false;
            ((TextView) findViewById(R.id.btnTimelapsePlay)).setText(R.string.timelapse_play);
        }
        render();
        if (playing) ui.postDelayed(ticker, 50L);
    }

    /** Wires the four always-visible speed chips and restores the speed last used. */
    private void bindPreviewSpeedRow() {
        ConfigStore store = configStoreOrNull();
        int saved = store != null
                ? store.getTimelapsePreviewSeconds()
                : ConfigStore.DEFAULT_TIMELAPSE_PREVIEW_SECONDS;
        previewDurationSeconds = normalizePreviewDurationSeconds(saved);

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

    private void render() {
        if (timeline == null) return;
        RoutedJourney active = journey != null ? journey : previewJourney;
        long start = active != null ? active.startTs() : timeline.startTs();
        long end = active != null ? active.endTs() : timeline.endTs();
        double momentSec = active != null
                ? active.timestampAtPlaybackProgress(progress)
                : timeline.timestampAtPlaybackProgress(progress);
        double[] at = active != null ? active.positionAt(momentSec) : timeline.positionAt(momentSec);
        if (at != null) {
            double targetBearing = 0d;
            if (active != null) {
                targetBearing = active.bearingAt(momentSec, liveBearing);
                int trip = active.tripIndexAt(momentSec);
                boolean snap = !hasLiveBearing || scrubPending || !playing
                        || trip != liveBearingTrip;
                if (snap) {
                    // A fresh render, a new drive, or a scrub: start from the truth, not the history.
                    liveBearing = LocationMath.normalizeHeading(targetBearing);
                    liveBearingTrip = trip;
                    hasLiveBearing = true;
                    scrubPending = false;
                } else {
                    liveBearing = LocationMath.smoothHeading(liveBearing, targetBearing, 0.25d, 14d);
                }
            }
            surface.setCar(at[0], at[1], active != null ? liveBearing : null);
        }

        float trailProgress;
        double trailMoment;
        if (progress <= 0f && !playing) {
            // A clean overview of the whole window: ghost history plus parked stops, not one dot.
            trailProgress = 1f;
            trailMoment = active != null ? active.endTs() : momentSec;
        } else {
            // Playing or scrubbed: the comet head tracks the car and older loops fade away.
            trailProgress = progress;
            trailMoment = momentSec;
        }
        surface.setFadingTrail(
                TimelapseExporter.previewTrailSegments(active, trailProgress, trailMoment),
                TimelapseExporter.previewStopPoints(active, trailMoment));

        String pattern = (end - start) >= 86400L ? "d MMM HH:mm" : "HH:mm";
        ((TextView) findViewById(R.id.tvTimelapseClock)).setText(
                new SimpleDateFormat(pattern, Locale.getDefault())
                        .format(new Date((long) (momentSec * 1000d))));
        SeekBar seek = findViewById(R.id.seekTimelapse);
        seek.setProgress(Math.round(progress * 1000f));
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

        int savedSeconds = ConfigStore.normalizeTimelapseExportSeconds(store != null
                ? store.getTimelapseExportSeconds()
                : ConfigStore.DEFAULT_TIMELAPSE_EXPORT_SECONDS);
        durationInput.setText(String.valueOf(savedSeconds));
        brandingSwitch.setChecked(store != null && store.isTimelapseBrandingEnabled());

        content.findViewById(R.id.btnPreset10s)
                .setOnClickListener(v -> durationInput.setText(String.valueOf(10)));
        content.findViewById(R.id.btnPreset15s)
                .setOnClickListener(v -> durationInput.setText(String.valueOf(15)));
        content.findViewById(R.id.btnPreset30s)
                .setOnClickListener(v -> durationInput.setText(String.valueOf(30)));
        content.findViewById(R.id.btnPreset60s)
                .setOnClickListener(v -> durationInput.setText(String.valueOf(60)));

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.timelapse_export_duration_title)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.timelapse_export, null)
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
            startExport(seconds, showBranding);
        });
    }

    private void showTimelapseMenu(View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor);
        android.view.MenuItem tripItem =
                popup.getMenu().add(R.string.timelapse_export_trip_data);
        android.view.MenuItem offsetsItem = BuildConfig.DEBUG
                ? popup.getMenu().add(R.string.timelapse_overlay_offsets)
                : null;
        popup.setOnMenuItemClickListener(item -> {
            if (offsetsItem != null && item == offsetsItem) {
                showOverlayOffsetsDialog();
            } else {
                exportTripData();
            }
            return true;
        });
        popup.show();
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
    };

    private void startExport(int durationSeconds, boolean showBranding) {
        if (timeline == null || exporting) return;
        exporting = true;
        exportSeconds = durationSeconds;
        exportThumb = null;
        // The live ticker would keep moving the camera under the snapshot: stop it first.
        playing = false;
        ui.removeCallbacks(ticker);
        ((TextView) findViewById(R.id.btnTimelapsePlay)).setText(R.string.timelapse_play);

        setControlsEnabled(false);
        findViewById(R.id.panelExportResult).setVisibility(View.GONE);
        findViewById(R.id.panelExportProgress).setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.tvExportPercent)).setText("0%");
        ((TextView) findViewById(R.id.tvExportRemaining)).setText("");
        ((ProgressBar) findViewById(R.id.barExport)).setProgress(0);
        findViewById(R.id.btnTimelapseExport).setVisibility(View.GONE);
        ((TextView) findViewById(R.id.btnTimelapseExport)).setText(R.string.timelapse_exporting);

        List<MapSurface.Point> points = routePoints;
        if (points == null || points.isEmpty()) {
            // Nothing to frame: fall back to the live view the same way the old exporter did.
            captureLiveSnapshot(durationSeconds, showBranding);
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
                captureLiveSnapshot(durationSeconds, showBranding);
            }
        };
        ui.postDelayed(timeout[0], EXPORT_SNAPSHOT_TIMEOUT_MS);

        surface.captureExportSnapshot(region[0], region[1], region[2], region[3],
                TimelapseExporter.WIDTH, TimelapseExporter.HEIGHT, 2.0f, (bitmap, bounds) -> {
                    if (!captured.compareAndSet(false, true)) return;
                    ui.removeCallbacks(timeout[0]);
                    if (isFinishing() || isDestroyed()) return;
                    if (bitmap == null || bounds == null) {
                        captureLiveSnapshot(durationSeconds, showBranding);
                        return;
                    }
                    surface.setOverlaysVisible(true);
                    renderVideo(bitmap, bounds, durationSeconds, showBranding);
                });
    }

    /**
     * The pre-snapshotter path: fit the whole route into the export frame on the live map and take a
     * view snapshot. Also the timeout fallback, so an export can never hang forever.
     */
    private void captureLiveSnapshot(int durationSeconds, boolean showBranding) {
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
                renderVideo(bitmap, bounds, durationSeconds, showBranding);
            });
        }, 1600L);
    }

    private void renderVideo(Bitmap bitmap, double[] bounds, int durationSeconds,
                             boolean showBranding) {
        new Thread(() -> {
            try {
                File dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES);
                if (dir != null && !dir.exists()) dir.mkdirs();
                String name = "byd-timelapse-"
                        + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date())
                        + ".mp4";
                File out = new File(dir, name);
                RoutedJourney forVideo = journey != null
                        ? journey
                        : RoutedJourney.of(timeline, null);
                ConfigStore store = configStoreOrNull();
                String distanceUnit = store != null
                        ? store.getDistanceUnit()
                        : UnitPreferences.DIST_KM;
                TimelapseExporter.export(this, bitmap, bounds, forVideo, durationSeconds, out,
                        showBranding, distanceUnit, store, exportProgress);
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
        exporting = false;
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
        if (surface != null) surface.onResume();
    }

    @Override
    protected void onPause() {
        playing = false;
        ui.removeCallbacks(ticker);
        if (surface != null) surface.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(ticker);
        if (surface != null) surface.onDestroy();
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
