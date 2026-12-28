package com.bydwatch.companion.ui;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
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
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.VehicleSummary;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * The index the player was missing: one row per drive across every recorded car, newest first,
 * tapping opens that trip.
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
    private View scrollFilters;
    private LinearLayout rowFilters;
    private boolean sessionDismissed;
    private String activeVin;
    private String selectedVin;
    private List<VehicleSummary> vehicles = Collections.emptyList();
    private List<TripEntry> allTrips = new ArrayList<>();
    private List<String> distinctTripVins = new ArrayList<>();
    private final SimpleDateFormat time = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat day = new SimpleDateFormat("EEE d MMM", Locale.getDefault());

    /** One drive leg of one car, with enough geometry to label it on the UI thread. */
    static final class TripEntry {
        final String vin;
        final String carLabel;
        final long from;
        final long to;
        final double meters;
        final int points;
        final double startLat;
        final double startLng;
        final double endLat;
        final double endLng;

        TripEntry(String vin, String carLabel, long from, long to, double meters, int points,
                  double startLat, double startLng, double endLat, double endLng) {
            this.vin = vin;
            this.carLabel = carLabel;
            this.from = from;
            this.to = to;
            this.meters = meters;
            this.points = points;
            this.startLat = startLat;
            this.startLng = startLng;
            this.endLat = endLat;
            this.endLng = endLng;
        }

        TripEntry relabel(String label) {
            return new TripEntry(vin, label, from, to, meters, points,
                    startLat, startLng, endLat, endLng);
        }
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_journeys);

        container = findViewById(R.id.journeyContainer);
        empty = findViewById(R.id.tvJourneyEmpty);
        banner = findViewById(R.id.bannerJourneyTracking);
        scrollFilters = findViewById(R.id.scrollJourneyFilters);
        rowFilters = findViewById(R.id.rowJourneyFilters);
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
                (sinceSec, untilSec) -> {
                    String vin = selectedVin != null ? selectedVin : activeVin;
                    Intent intent = new Intent(this, TimelapseActivity.class)
                            .putExtra(TimelapseActivity.EXTRA_SINCE_TS, sinceSec)
                            .putExtra(TimelapseActivity.EXTRA_UNTIL_TS, untilSec);
                    if (vin != null && !vin.trim().isEmpty()) {
                        intent.putExtra(TimelapseActivity.EXTRA_VIN, vin);
                    }
                    startActivity(intent);
                });
    }

    /** "BYD Atto 3" from the account's vehicle list, optionally disambiguated by its VIN tail. */
    static String formatCarBadgeLabel(@Nullable String vin, @Nullable List<VehicleSummary> vehicles,
                                      boolean includeVinSuffix) {
        return formatCarBadgeLabel(vin, vehicles, null, includeVinSuffix);
    }

    static String formatCarBadgeLabel(@Nullable String vin, @Nullable List<VehicleSummary> vehicles,
                                      @Nullable ConfigStore configStore,
                                      boolean includeVinSuffix) {
        String label = null;
        if (configStore != null && vin != null && !vin.trim().isEmpty()) {
            String custom = configStore.resolveVehicleCustomName(vin);
            if (custom != null && !custom.trim().isEmpty()) {
                label = custom.trim();
            }
        }
        if (label == null) {
            String modelName = null;
            if (vin != null && vehicles != null) {
                for (VehicleSummary car : vehicles) {
                    if (car == null || car.vin == null) continue;
                    if (car.vin.equalsIgnoreCase(vin)) {
                        modelName = car.modelName;
                        break;
                    }
                }
            }
            if (modelName == null || modelName.trim().isEmpty()
                    || VehicleSummary.isGenericModelName(modelName)) {
                modelName = "BYD";
            }
            label = modelName.trim();
        }
        if (includeVinSuffix && vin != null && vin.length() >= 4) {
            label = label + " \u00B7 " + vin.substring(vin.length() - 4);
        }
        return label;
    }

    private void loadTrips() {
        ConfigStore cfg = configStore();
        final List<VehicleSummary> knownVehicles =
                cfg != null && cfg.getVehicles() != null ? cfg.getVehicles() : Collections.emptyList();
        final String currentVin = cfg != null ? cfg.getVin() : null;
        activeVin = currentVin;
        vehicles = knownVehicles;
        final LocationStore store = LocationStore.get(this);

        new Thread(() -> {
            long now = System.currentTimeMillis() / 1000L;
            long since = now - LOOKBACK_SECONDS;

            LinkedHashSet<String> vins = new LinkedHashSet<>();
            if (store != null) {
                vins.addAll(store.vinsWithPings(since, now));
            }

            List<TripEntry> entries = new ArrayList<>();
            for (String vin : vins) {
                List<Ping> pings = store != null
                        ? store.pingsFor(vin, since, now)
                        : new ArrayList<>();
                JourneyTimeline timeline = JourneyTimeline.fromPings(
                        pings, since, now, JourneyTimeline.DEFAULT_GAP_SECONDS);
                for (int leg = 0; leg < timeline.legCount(); leg++) {
                    int start = timeline.legStart(leg);
                    int end = leg + 1 < timeline.legCount()
                            ? timeline.legStart(leg + 1) - 1
                            : timeline.size() - 1;
                    if (end <= start) continue;

                    double meters = 0d;
                    for (int i = start + 1; i <= end; i++) {
                        meters += LocationMath.distanceMeters(
                                timeline.get(i - 1).lat, timeline.get(i - 1).lng,
                                timeline.get(i).lat, timeline.get(i).lng);
                    }
                    if (meters < MIN_TRIP_METERS) continue;

                    JourneyTimeline.Point a = timeline.get(start);
                    JourneyTimeline.Point b = timeline.get(end);
                    entries.add(new TripEntry(
                            vin,
                            formatCarBadgeLabel(vin, knownVehicles, cfg, false),
                            a.ts, b.ts, meters, end - start + 1,
                            a.lat, a.lng, b.lat, b.lng));
                }
            }

            entries.sort((a, b) -> Long.compare(b.from, a.from));

            LinkedHashSet<String> tripVins = new LinkedHashSet<>();
            for (TripEntry entry : entries) {
                tripVins.add(entry.vin);
            }
            boolean includeVinSuffix = tripVins.size() >= 2;
            if (includeVinSuffix) {
                for (int i = 0; i < entries.size(); i++) {
                    TripEntry entry = entries.get(i);
                    entries.set(i, entry.relabel(
                            formatCarBadgeLabel(entry.vin, knownVehicles, cfg, true)));
                }
            }

            final List<TripEntry> loaded = entries;
            final List<String> distinct = new ArrayList<>(tripVins);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                allTrips = loaded;
                distinctTripVins = distinct;
                if (distinct.size() >= 2) {
                    scrollFilters.setVisibility(View.VISIBLE);
                    buildFilterChips();
                } else {
                    scrollFilters.setVisibility(View.GONE);
                    selectedVin = null;
                }
                renderTrips();
            });
        }, "byd-journeys").start();
    }

    private void buildFilterChips() {
        if (rowFilters == null) return;
        rowFilters.removeAllViews();
        if (distinctTripVins.size() < 2) return;
        rowFilters.addView(filterChip(getString(R.string.journeys_filter_all), null));
        for (String vin : distinctTripVins) {
            rowFilters.addView(filterChip(formatCarBadgeLabel(vin, vehicles, configStore(), false), vin));
        }
    }

    private View filterChip(String label, @Nullable String vin) {
        boolean active = vin == null ? selectedVin == null : vin.equals(selectedVin);
        TextView chip = new TextView(this);
        chip.setText(label);
        chip.setTextSize(11f);
        chip.setTypeface(null, Typeface.BOLD);
        chip.setIncludeFontPadding(false);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(14), dp(7), dp(14), dp(7));
        chip.setBackgroundResource(active ? R.drawable.bg_action_primary : R.drawable.bg_map_pill);
        chip.setTextColor(getColor(active ? R.color.text_primary : R.color.text_muted));
        chip.setClickable(true);
        chip.setFocusable(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMarginEnd(dp(8));
        chip.setLayoutParams(params);
        chip.setOnClickListener(v -> {
            selectedVin = vin;
            buildFilterChips();
            renderTrips();
        });
        return chip;
    }

    private void renderTrips() {
        if (isFinishing() || isDestroyed()) return;
        container.removeAllViews();

        int rows = 0;
        String lastDay = null;
        for (TripEntry entry : allTrips) {
            if (selectedVin != null && !selectedVin.equals(entry.vin)) continue;

            String header = day.format(new Date(entry.from * 1000L));
            if (!header.equals(lastDay)) {
                lastDay = header;
                container.addView(dayHeader(header));
            }
            container.addView(tripRow(entry));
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

    private View tripRow(TripEntry entry) {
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

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(titleFor(entry));
        title.setTextColor(getColor(R.color.text_primary));
        title.setTextSize(14f);
        title.setTypeface(null, Typeface.BOLD);
        top.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(this);
        badge.setText(entry.carLabel);
        badge.setTextColor(carBadgeColor(entry.vin));
        badge.setTextSize(10.5f);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setIncludeFontPadding(false);
        badge.setGravity(Gravity.CENTER);
        badge.setPadding(dp(8), dp(3), dp(8), dp(3));
        badge.setBackgroundResource(R.drawable.bg_map_pill);
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        badgeParams.setMarginStart(dp(8));
        top.addView(badge, badgeParams);

        row.addView(top);

        TextView stats = new TextView(this);
        int minutes = Math.max(1, Math.round((entry.to - entry.from) / 60f));
        stats.setText(getString(R.string.journeys_row_stats,
                Math.round(entry.meters / 1000d), minutes, entry.points));
        stats.setTextColor(getColor(R.color.text_muted));
        stats.setTextSize(10f);
        row.addView(stats);

        row.setOnClickListener(v -> {
            Intent intent = new Intent(this, TimelapseActivity.class)
                    .putExtra(TimelapseActivity.EXTRA_SINCE_TS, entry.from - 60L)
                    .putExtra(TimelapseActivity.EXTRA_UNTIL_TS, entry.to + 60L)
                    .putExtra(TimelapseActivity.EXTRA_VIN, entry.vin);
            startActivity(intent);
        });
        return row;
    }

    /** Green for the first car, blue for the second, amber for any further car. */
    private int carBadgeColor(String vin) {
        int index = distinctTripVins.indexOf(vin);
        if (index == 1) return Color.parseColor("#7EC8FF");
        if (index >= 2) return Color.parseColor("#F5C77E");
        return Color.parseColor("#6DDBAC");
    }

    /** "Jl. A → Jl. B" when both ends were geocoded before, otherwise the clock range. */
    private String titleFor(TripEntry entry) {
        String a = VehicleLocationHelper.getCachedStreetName(entry.startLat, entry.startLng);
        String b = VehicleLocationHelper.getCachedStreetName(entry.endLat, entry.endLng);
        if (a != null && b != null && !a.equals(b)) {
            return getString(R.string.journeys_row_names_fmt, a, b);
        }
        return getString(R.string.journeys_row_time_fmt,
                time.format(new Date(entry.from * 1000L)),
                time.format(new Date(entry.to * 1000L)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
