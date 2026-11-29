package com.bydwatch.companion.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.LocationStore;
import com.bydwatch.companion.data.Ping;
import com.bydwatch.companion.model.JourneyTimeline;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * The index the player was missing: one row per drive, newest first, tapping opens that trip.
 *
 * <p>A row is a leg of the timeline, i.e. a run of breadcrumbs no more than 30 minutes apart — the
 * same rule the player uses, so what you tap is exactly what plays.
 */
public class JourneyListActivity extends AppCompatActivity {

    private static final long LOOKBACK_SECONDS = 30L * 24L * 3600L;
    private static final double MIN_TRIP_METERS = 300d;

    private LinearLayout container;
    private View empty;
    private View banner;
    private boolean sessionDismissed;
    private final SimpleDateFormat time = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat day = new SimpleDateFormat("EEE d MMM", Locale.getDefault());

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_journeys);

        container = findViewById(R.id.journeyContainer);
        empty = findViewById(R.id.tvJourneyEmpty);
        banner = findViewById(R.id.bannerJourneyTracking);
        findViewById(R.id.btnJourneyBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnJourneyTimeline).setOnClickListener(v -> openTimelineRangePicker());
        findViewById(R.id.btnJourneyTrackingAllow).setOnClickListener(v -> allowJourneyTracking());
        findViewById(R.id.btnJourneyTrackingDismiss).setOnClickListener(v -> {
            sessionDismissed = true;
            updateTrackingBanner();
        });
        findViewById(R.id.btnJourneyTrackingNever).setOnClickListener(v -> {
            ConfigStore cfg = configStore();
            if (cfg != null) {
                cfg.setJourneyTrackingPromptDismissed(true);
            }
            updateTrackingBanner();
        });
        updateTrackingBanner();

        loadTrips();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateTrackingBanner();
    }

    @Nullable
    private ConfigStore configStore() {
        try {
            BydWatchApp app = BydWatchApp.getInstance();
            return app != null ? app.getConfigStore() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean shouldShowTrackingPrompt(@Nullable ConfigStore cfg, boolean sessionDismissed) {
        return !sessionDismissed
                && cfg != null
                && !cfg.isDriveTrackingEnabled()
                && !cfg.isJourneyTrackingPromptDismissed();
    }

    private void updateTrackingBanner() {
        if (banner == null) return;
        boolean show = shouldShowTrackingPrompt(configStore(), sessionDismissed);
        banner.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void allowJourneyTracking() {
        ConfigStore cfg = configStore();
        if (cfg != null) {
            cfg.setDriveTrackingEnabled(true);
            cfg.setDriveIntervalMinutes(3);
        }
        WidgetSyncJobService.rescheduleIfIntervalChanged(this);
        updateTrackingBanner();
        Toast.makeText(this, R.string.journey_tracking_enabled_toast, Toast.LENGTH_SHORT).show();
    }

    private void openTimelineRangePicker() {
        long now = System.currentTimeMillis() / 1000L;
        TimelineRangeHelper.showRangePickerDialog(this, now - 7L * 24L * 3600L, now,
                (sinceSec, untilSec) -> startActivity(new Intent(this, TimelapseActivity.class)
                        .putExtra(TimelapseActivity.EXTRA_SINCE_TS, sinceSec)
                        .putExtra(TimelapseActivity.EXTRA_UNTIL_TS, untilSec)));
    }

    private void loadTrips() {
        String vin = null;
        try {
            BydWatchApp app = BydWatchApp.getInstance();
            ConfigStore cfg = app != null ? app.getConfigStore() : null;
            vin = cfg != null ? cfg.getVin() : null;
        } catch (Throwable ignored) {
            // No keystore on this launch: show the empty state instead of crashing.
        }
        final String vehicle = vin;
        final LocationStore store = LocationStore.get(this);

        new Thread(() -> {
            long now = System.currentTimeMillis() / 1000L;
            long since = now - LOOKBACK_SECONDS;
            List<Ping> pings = store != null
                    ? store.pingsFor(vehicle, since, now)
                    : new ArrayList<>();
            JourneyTimeline timeline = JourneyTimeline.fromPings(
                    pings, since, now, JourneyTimeline.DEFAULT_GAP_SECONDS);
            runOnUiThread(() -> render(timeline));
        }, "byd-journeys").start();
    }

    private void render(JourneyTimeline timeline) {
        if (isFinishing() || isDestroyed()) return;
        container.removeAllViews();

        int rows = 0;
        String lastDay = null;
        for (int leg = 0; leg < timeline.legCount(); leg++) {
            int start = timeline.legStart(leg);
            int end = leg + 1 < timeline.legCount() ? timeline.legStart(leg + 1) - 1 : timeline.size() - 1;
            if (end <= start) continue;

            double meters = 0d;
            for (int i = start + 1; i <= end; i++) {
                meters += com.bydwatch.companion.model.LocationMath.distanceMeters(
                        timeline.get(i - 1).lat, timeline.get(i - 1).lng,
                        timeline.get(i).lat, timeline.get(i).lng);
            }
            if (meters < MIN_TRIP_METERS) continue;

            long from = timeline.get(start).ts;
            long to = timeline.get(end).ts;

            String header = day.format(new Date(from * 1000L));
            if (!header.equals(lastDay)) {
                lastDay = header;
                container.addView(dayHeader(header));
            }
            container.addView(tripRow(timeline, start, end, from, to, meters));
            rows++;
        }

        boolean nothing = rows == 0;
        empty.setVisibility(nothing ? View.VISIBLE : View.GONE);
        container.setVisibility(nothing ? View.GONE : View.VISIBLE);
    }

    private View dayHeader(String text) {
        TextView header = new TextView(this);
        header.setText(text);
        header.setTextColor(getColor(R.color.text_muted));
        header.setTextSize(10f);
        header.setAllCaps(true);
        header.setLetterSpacing(0.08f);
        header.setPadding(dp(4), dp(14), dp(4), dp(6));
        return header;
    }

    private View tripRow(JourneyTimeline timeline, int start, int end,
                         long from, long to, double meters) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackgroundResource(R.drawable.bg_action_secondary);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(8);
        row.setLayoutParams(params);
        row.setClickable(true);
        row.setFocusable(true);

        TextView title = new TextView(this);
        title.setText(titleFor(timeline, start, end, from, to));
        title.setTextColor(getColor(R.color.text_primary));
        title.setTextSize(14f);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        row.addView(title);

        TextView stats = new TextView(this);
        int minutes = Math.max(1, Math.round((to - from) / 60f));
        stats.setText(getString(R.string.journeys_row_stats,
                Math.round(meters / 1000d), minutes, end - start + 1));
        stats.setTextColor(getColor(R.color.text_muted));
        stats.setTextSize(10f);
        row.addView(stats);

        row.setOnClickListener(v -> {
            Intent intent = new Intent(this, TimelapseActivity.class)
                    .putExtra(TimelapseActivity.EXTRA_SINCE_TS, from - 60L)
                    .putExtra(TimelapseActivity.EXTRA_UNTIL_TS, to + 60L);
            startActivity(intent);
        });
        return row;
    }

    /** "Jl. A → Jl. B" when both ends were geocoded before, otherwise the clock range. */
    private String titleFor(JourneyTimeline timeline, int start, int end, long from, long to) {
        String a = VehicleLocationHelper.getCachedStreetName(
                timeline.get(start).lat, timeline.get(start).lng);
        String b = VehicleLocationHelper.getCachedStreetName(
                timeline.get(end).lat, timeline.get(end).lng);
        if (a != null && b != null && !a.equals(b)) {
            return getString(R.string.journeys_row_names_fmt, a, b);
        }
        return getString(R.string.journeys_row_time_fmt,
                time.format(new Date(from * 1000L)), time.format(new Date(to * 1000L)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
