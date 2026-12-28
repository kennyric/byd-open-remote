package com.bydwatch.companion.battery;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.LocationStore;
import com.bydwatch.companion.model.VehicleStatus;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.textfield.TextInputEditText;

import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Battery dashboard: state of charge, trend, stats, charging sessions and export. */
public final class BatteryActivity extends AppCompatActivity {

    private static final long HOUR = 3600L;
    private static final String RANGE_24H = "24h";
    private static final String RANGE_7D = "7d";
    private static final String RANGE_30D = "30d";
    private static final String RANGE_ALL = "all";

    private ConfigStore configStore;
    private BydRepository repository;
    private LocationStore store;
    private SocChartView chart;
    private BatteryIconView batteryIcon;
    private TextView heroSoc;
    private TextView heroRange;
    private TextView heroSynced;
    private TextView chartRange;
    private TextView empty;
    private TextView healthValue;
    private TextView healthCaption;
    private TextView consumptionValue;
    private TextView consumptionCaption;
    private TextView cyclesValue;
    private TextView cyclesCaption;
    private TextView lastFullValue;
    private TextView lastFullCaption;
    private TextView noActivity;
    private LinearLayout activityContainer;

    private long rangeSeconds = 24 * HOUR;
    private String rangeKey = RANGE_24H;
    private boolean allRange;
    private float ratedCapacityKwh;
    private List<BatteryPoint> points = new ArrayList<>();
    private List<BatteryStats.ChargeSession> sessions = new ArrayList<>();

    private ActivityResultLauncher<String> saveCsvLauncher;
    private String pendingSaveContent;

    public static Intent intent(Context context) {
        return new Intent(context, BatteryActivity.class);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_battery);

        BydWatchApp app = getApplication() instanceof BydWatchApp ? (BydWatchApp) getApplication() : null;
        configStore = app != null ? app.getConfigStore() : null;
        repository = app != null ? app.getRepository() : null;
        store = LocationStore.get(this);

        chart = findViewById(R.id.socChart);
        batteryIcon = findViewById(R.id.batteryIcon);
        heroSoc = findViewById(R.id.tvBatteryHeroSoc);
        heroRange = findViewById(R.id.tvBatteryHeroRange);
        heroSynced = findViewById(R.id.tvBatteryHeroSynced);
        chartRange = findViewById(R.id.tvBatteryChartRange);
        empty = findViewById(R.id.tvBatteryEmpty);
        healthValue = findViewById(R.id.tvBatteryHealthValue);
        healthCaption = findViewById(R.id.tvBatteryHealthCaption);
        consumptionValue = findViewById(R.id.tvBatteryConsumptionValue);
        consumptionCaption = findViewById(R.id.tvBatteryConsumptionCaption);
        cyclesValue = findViewById(R.id.tvBatteryCyclesValue);
        cyclesCaption = findViewById(R.id.tvBatteryCyclesCaption);
        lastFullValue = findViewById(R.id.tvBatteryLastFullValue);
        lastFullCaption = findViewById(R.id.tvBatteryLastFullCaption);
        noActivity = findViewById(R.id.tvBatteryNoActivity);
        activityContainer = findViewById(R.id.containerBatteryActivity);

        View back = findViewById(R.id.btnBatteryBack);
        if (back != null) back.setOnClickListener(v -> finish());
        View settings = findViewById(R.id.btnBatterySettings);
        if (settings != null) settings.setOnClickListener(v -> showSettingsDialog());

        com.google.android.material.button.MaterialButtonToggleGroup group =
                findViewById(R.id.groupBatteryRange);
        if (group != null) {
            group.check(R.id.btnRange24h);
            group.addOnButtonCheckedListener((g, checkedId, isChecked) -> {
                if (!isChecked) return;
                selectRange(checkedId);
                load();
            });
        }

        saveCsvLauncher = registerForActivityResult(
                new ActivityResultContracts.CreateDocument("text/csv"), this::writePendingSave);

        View shareCsv = findViewById(R.id.btnShareCsv);
        if (shareCsv != null) shareCsv.setOnClickListener(v -> shareCsv());
        View saveCsv = findViewById(R.id.btnSaveCsv);
        if (saveCsv != null) saveCsv.setOnClickListener(v -> saveCsv());
        View shareJson = findViewById(R.id.btnShareJson);
        if (shareJson != null) shareJson.setOnClickListener(v -> shareJson());

        load();
        com.bydwatch.companion.ui.V2BottomNav.bind(
                this, com.bydwatch.companion.ui.V2BottomNav.TAB_BATTERY,
                configStore != null ? configStore.getVin() : "");
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
        com.bydwatch.companion.ui.V2BottomNav.bind(
                this, com.bydwatch.companion.ui.V2BottomNav.TAB_BATTERY,
                configStore != null ? configStore.getVin() : "");
    }

    private void selectRange(int checkedId) {
        allRange = false;
        if (checkedId == R.id.btnRange7d) {
            rangeSeconds = 7 * 24 * HOUR;
            rangeKey = RANGE_7D;
        } else if (checkedId == R.id.btnRange30d) {
            rangeSeconds = 30 * 24 * HOUR;
            rangeKey = RANGE_30D;
        } else if (checkedId == R.id.btnRangeAll) {
            allRange = true;
            rangeKey = RANGE_ALL;
        } else {
            rangeSeconds = 24 * HOUR;
            rangeKey = RANGE_24H;
        }
    }

    private void load() {
        if (chart == null) return;
        String vin = configStore != null ? configStore.getVin() : "";
        long now = System.currentTimeMillis() / 1000L;
        long since = allRange ? 0L : now - rangeSeconds;
        points = store != null ? store.batteryPoints(vin, since, now) : new ArrayList<>();

        float capacity = configStore != null ? configStore.getBatteryCapacityKwh() : 0f;
        ratedCapacityKwh = capacity;
        float acTariff = configStore != null
                ? configStore.getAcTariffPerKwh() : ConfigStore.DEFAULT_AC_TARIFF_PER_KWH;
        float dcTariff = configStore != null
                ? configStore.getDcTariffPerKwh() : ConfigStore.DEFAULT_DC_TARIFF_PER_KWH;

        BatteryStats.Summary summary = BatteryStats.summary(points, capacity, acTariff, dcTariff);
        sessions = summary.sessions;
        chart.setData(points, sessions);

        updateHero(summary, capacity);
        updateChartLabel();
        updateTiles(summary, capacity);
        updateActivity(summary.sessions, summary.discharges);

        if (empty != null) {
            empty.setVisibility(hasValidSoc(points) ? View.GONE : View.VISIBLE);
        }
    }

    private void updateHero(BatteryStats.Summary summary, float capacity) {
        BatteryPoint latest = points.isEmpty() ? null : points.get(points.size() - 1);
        Integer soc = latest != null && latest.soc != null
                && latest.soc > 0 && latest.soc <= 100 ? latest.soc : null;
        heroSoc.setText(soc != null
                ? getString(R.string.battery_percent, soc)
                : getString(R.string.battery_no_value));
        batteryIcon.setSoc(soc);

        Double range = soc != null
                ? BatteryStats.estimatedRangeKm(soc, summary.consumption, capacity)
                : null;
        heroRange.setText(range != null
                ? getString(R.string.battery_estimated_range_fmt, formatWhole(range))
                : getString(R.string.battery_no_value));

        if (latest != null) {
            String time = new SimpleDateFormat("HH:mm", Locale.getDefault())
                    .format(new Date(latest.ts * 1000L));
            boolean charging = latest.charging != null
                    && latest.charging == VehicleStatus.CHARGING_ACTIVE;
            String state = getString(charging
                    ? R.string.battery_state_charging : R.string.battery_state_parked);
            heroSynced.setText(getString(R.string.battery_synced_state_fmt, time, state));
        } else {
            heroSynced.setText(R.string.battery_no_value);
        }
    }

    private void updateChartLabel() {
        if (chartRange == null) return;
        chartRange.setText(chartRangeRes());
    }

    private int chartRangeRes() {
        if (RANGE_7D.equals(rangeKey)) return R.string.battery_chart_range_7d;
        if (RANGE_30D.equals(rangeKey)) return R.string.battery_chart_range_30d;
        if (RANGE_ALL.equals(rangeKey)) return R.string.battery_chart_range_all;
        return R.string.battery_chart_range_24h;
    }

    private int rangeCaptionRes() {
        if (RANGE_7D.equals(rangeKey)) return R.string.battery_range_caption_7d;
        if (RANGE_30D.equals(rangeKey)) return R.string.battery_range_caption_30d;
        if (RANGE_ALL.equals(rangeKey)) return R.string.battery_range_caption_all;
        return R.string.battery_range_caption_24h;
    }

    private void updateTiles(BatteryStats.Summary summary, float capacity) {
        String dash = getString(R.string.battery_no_value);
        boolean hasSessions = summary.sessions != null && !summary.sessions.isEmpty();

        if (hasSessions) {
            healthValue.setText(formatEnergyValue(summary.totalKwh));
            healthCaption.setText(formatEnergyCaption(this, summary));
        } else {
            healthValue.setText(dash);
            healthCaption.setText(R.string.battery_no_charges_in_range);
        }

        if (capacity <= 0f) {
            consumptionValue.setText(dash);
            consumptionCaption.setText(R.string.battery_set_capacity_caption);
        } else {
            consumptionValue.setText(summary.consumption != null
                    ? formatOne(summary.consumption) : dash);
            consumptionCaption.setText(getString(R.string.battery_consumption_caption_fmt,
                    getString(rangeCaptionRes())));
        }

        cyclesValue.setText(formatLastChargeValue(this, summary));
        cyclesCaption.setText(formatLastChargeCaption(this, summary));
        lastFullValue.setText(formatLastFullValue(this, summary.lastFullChargeTs));
        lastFullCaption.setText(formatLastFullCaption(this, summary.lastFullChargeTs));
    }

    static String formatEnergyValue(double totalKwh) {
        return formatOne(totalKwh);
    }

    static String formatEnergyCaption(Context context, BatteryStats.Summary summary) {
        if (summary.sessions == null || summary.sessions.isEmpty()) {
            return context.getString(R.string.battery_no_charges_in_range);
        }
        double cost = 0.0;
        for (BatteryStats.ChargeSession session : summary.sessions) {
            if (session != null) cost += session.costRp;
        }
        int count = summary.sessions.size();
        String countText = context.getResources().getQuantityString(
                R.plurals.battery_charge_count, count, count);
        if (cost > 0.0) {
            return context.getString(R.string.battery_energy_caption_fmt,
                    countText, formatRupiahText(context, cost));
        }
        return context.getString(R.string.battery_energy_caption_no_cost_fmt, countText);
    }

    static String formatLastChargeValue(Context context, BatteryStats.Summary summary) {
        if (summary.sessions == null || summary.sessions.isEmpty()) {
            return context.getString(R.string.battery_no_value);
        }
        BatteryStats.ChargeSession session = summary.sessions.get(0);
        String duration = formatDurationText(context, session.durationMin);
        return session.inferred
                ? context.getString(R.string.battery_chip_estimated_fmt, duration)
                : duration;
    }

    static String formatLastChargeCaption(Context context, BatteryStats.Summary summary) {
        if (summary.sessions == null || summary.sessions.isEmpty()) {
            return context.getString(R.string.battery_no_charges_in_range);
        }
        BatteryStats.ChargeSession session = summary.sessions.get(0);
        String type = context.getString(session.dc
                ? R.string.battery_dc_fast
                : (session.inferred
                        ? R.string.battery_charge_type_estimated
                        : R.string.battery_charge_type_ac));
        return context.getString(R.string.battery_last_charge_caption_fmt,
                type, session.startSoc, session.endSoc, formatOne(session.kwh));
    }

    static String formatLastFullValue(Context context, Long lastFullTs) {
        if (lastFullTs == null) {
            return context.getString(R.string.battery_no_value);
        }
        return new SimpleDateFormat("d MMM", Locale.getDefault())
                .format(new Date(lastFullTs * 1000L));
    }

    static String formatLastFullCaption(Context context, Long lastFullTs) {
        if (lastFullTs == null) {
            return context.getString(R.string.battery_last_full_none);
        }
        return new SimpleDateFormat("HH:mm", Locale.getDefault())
                .format(new Date(lastFullTs * 1000L));
    }

    private void updateActivity(List<BatteryStats.ChargeSession> chargeSessions,
                                List<BatteryStats.DischargeSession> dischargeSessions) {
        if (activityContainer == null) return;
        activityContainer.removeAllViews();
        List<BatteryHistoryList.Row> rows =
                BatteryHistoryList.merge(chargeSessions, dischargeSessions);
        boolean isEmpty = rows.isEmpty();
        if (noActivity != null) {
            noActivity.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
        }
        if (isEmpty) return;

        Locale locale = Locale.getDefault();
        List<BatteryHistoryList.DaySection> sections = BatteryHistoryList.groupByDay(
                rows, System.currentTimeMillis(), locale,
                getString(R.string.battery_day_today_fmt),
                getString(R.string.battery_day_yesterday_fmt));
        LayoutInflater inflater = LayoutInflater.from(this);
        for (BatteryHistoryList.DaySection section : sections) {
            TextView header = (TextView) inflater.inflate(
                    R.layout.item_battery_day_header, activityContainer, false);
            header.setText(section.label);
            activityContainer.addView(header);
            for (BatteryHistoryList.Row item : section.rows) {
                View row = inflater.inflate(
                        R.layout.item_battery_session, activityContainer, false);
                bindActivityRow(row, item);
                activityContainer.addView(row);
            }
        }
    }

    private void bindActivityRow(View row, BatteryHistoryList.Row item) {
        ImageView icon = row.findViewById(R.id.ivSessionIcon);
        TextView title = row.findViewById(R.id.tvSessionTitle);
        TextView sub = row.findViewById(R.id.tvSessionSub);
        TextView soc = row.findViewById(R.id.tvSessionSoc);
        TextView meta = row.findViewById(R.id.tvSessionMeta);
        TextView delta = row.findViewById(R.id.tvSessionDelta);
        TextView kwh = row.findViewById(R.id.tvSessionKwh);
        TextView cost = row.findViewById(R.id.tvSessionCost);

        if (item.isCharge()) {
            BatteryStats.ChargeSession session = item.charge;
            if (session.inferred && !session.dc) {
                title.setText(R.string.battery_charge_estimated_title);
            } else if (session.inferred) {
                title.setText(getString(R.string.battery_dc_fast_title_fmt,
                        getString(R.string.battery_chip_estimated_fmt,
                                formatDuration(session.durationMin))));
            } else {
                title.setText(getString(session.dc
                                ? R.string.battery_dc_fast_title_fmt
                                : R.string.battery_ac_charge_title_fmt,
                        formatDuration(session.durationMin)));
            }
            sub.setText(formatRowTimeRange(session.startTs, session.endTs, session.endEstimated));
            soc.setText(getString(R.string.battery_row_soc_fmt,
                    session.startSoc, session.endSoc));
            int change = session.endSoc - session.startSoc;
            delta.setText(change >= 0
                    ? getString(R.string.battery_row_delta_pos_fmt, change)
                    : getString(R.string.battery_discharge_soc_fmt, -change));
            kwh.setText(getString(R.string.battery_session_kwh_fmt, formatOne(session.kwh)));
            cost.setVisibility(View.VISIBLE);
            cost.setText(session.inferred && !session.dc
                    ? getString(R.string.battery_chip_estimated_fmt, formatRupiah(session.costRp))
                    : formatRupiah(session.costRp));
            if (meta != null) {
                meta.setVisibility(View.GONE);
                meta.setText("");
            }

            int accent = ContextCompat.getColor(this, R.color.accent_emerald);
            icon.setImageResource(R.drawable.ic_slot_bolt);
            icon.setImageTintList(ColorStateList.valueOf(accent));
            icon.setBackgroundTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.surface_inner)));
            delta.setTextColor(accent);
            kwh.setTextColor(accent);
            row.setOnClickListener(v -> showSessionDialog(session));
        } else {
            BatteryStats.DischargeSession session = item.discharge;
            title.setText(getString(R.string.battery_discharge_title_fmt,
                    formatDuration(session.durationMin)));
            sub.setText(formatRowTimeRange(session.startTs, session.endTs, false));
            soc.setText(getString(R.string.battery_row_soc_fmt,
                    session.startSoc, session.endSoc));
            delta.setText(getString(R.string.battery_discharge_soc_fmt, session.socDrop));
            if (ratedCapacityKwh > 0f && session.kwh > 0.0) {
                kwh.setText(getString(R.string.battery_discharge_kwh_fmt, formatOne(session.kwh)));
            } else {
                kwh.setText(R.string.battery_no_value);
            }
            cost.setVisibility(View.GONE);
            cost.setText("");
            if (meta != null) {
                String metaText = formatDischargeRowMeta(session);
                if (metaText != null) {
                    meta.setText(metaText);
                    meta.setVisibility(View.VISIBLE);
                } else {
                    meta.setVisibility(View.GONE);
                    meta.setText("");
                }
            }

            int amber = ContextCompat.getColor(this, R.color.accent_amber);
            icon.setImageResource(R.drawable.ic_trending_down);
            icon.setImageTintList(ColorStateList.valueOf(amber));
            icon.setBackgroundTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(this, R.color.accent_amber_bg)));
            delta.setTextColor(amber);
            kwh.setTextColor(amber);
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> showDischargeDialog(session));
        }
    }

    private String formatRowTimeRange(long startTs, long endTs, boolean estimated) {
        return BatteryHistoryList.formatTimeRange(startTs, endTs, estimated,
                Locale.getDefault(),
                getString(R.string.battery_row_time_same_fmt),
                getString(R.string.battery_row_time_same_estimated_fmt),
                getString(R.string.battery_row_time_cross_fmt),
                getString(R.string.battery_row_time_cross_estimated_fmt));
    }

    private String formatSessionSub(BatteryStats.ChargeSession session) {
        Date start = new Date(session.startTs * 1000L);
        Date end = new Date(session.endTs * 1000L);
        String day = new SimpleDateFormat("EEE", Locale.getDefault()).format(start);
        String startTime = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(start);
        String endTime = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(end);
        if (session.endEstimated) {
            String endDay = new SimpleDateFormat("EEE", Locale.getDefault()).format(end);
            return getString(R.string.battery_session_time_estimated_fmt, day, startTime,
                    endDay, endTime, session.startSoc, session.endSoc);
        }
        return getString(R.string.battery_session_time_fmt, day, startTime, endTime,
                session.startSoc, session.endSoc);
    }

    private void showSessionDialog(BatteryStats.ChargeSession session) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_battery_session, null);
        TextView title = view.findViewById(R.id.tvSessionDialogTitle);
        TextView sub = view.findViewById(R.id.tvSessionDialogSub);
        SocChartView dialogChart = view.findViewById(R.id.dialogSocChart);
        ChipGroup chips = view.findViewById(R.id.chipGroupSession);

        title.setText(session.dc
                ? R.string.battery_dc_fast
                : (session.inferred
                        ? R.string.battery_charge_estimated
                        : R.string.battery_ac_charge));
        sub.setText(formatSessionSub(session));

        dialogChart.setData(pointsInRange(session.startTs, session.endTs), Collections.emptyList());

        chips.removeAllViews();
        String duration = formatDuration(session.durationMin);
        if (session.inferred && !session.dc) {
            addChip(chips, getString(R.string.battery_chip_window_fmt, duration));
            addChip(chips, getString(R.string.battery_chip_estimated_fmt,
                    formatRupiah(session.costRp)));
        } else {
            String avgKw = getString(R.string.battery_chip_avg_kw_fmt, formatOne(session.avgKw));
            if (session.endEstimated) {
                addChip(chips, getString(R.string.battery_chip_estimated_fmt, duration));
                addChip(chips, getString(R.string.battery_chip_estimated_fmt, avgKw));
            } else {
                addChip(chips, duration);
                addChip(chips, avgKw);
            }
            addChip(chips, formatRupiah(session.costRp));
            if (session.impliedCapacityKwh != null) {
                addChip(chips, getString(R.string.battery_chip_implied_fmt,
                        formatOne(session.impliedCapacityKwh)));
            }
        }

        new AlertDialog.Builder(this)
                .setView(view)
                .setPositiveButton(R.string.btn_done, null)
                .show();
    }

    private String formatDischargeSub(BatteryStats.DischargeSession session) {
        Locale locale = Locale.getDefault();
        Calendar start = Calendar.getInstance(locale);
        start.setTimeInMillis(session.startTs * 1000L);
        Calendar end = Calendar.getInstance(locale);
        end.setTimeInMillis(session.endTs * 1000L);
        SimpleDateFormat dayFormat = new SimpleDateFormat("EEE", locale);
        SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", locale);
        String startDay = dayFormat.format(start.getTime());
        String endDay = dayFormat.format(end.getTime());
        String startTime = timeFormat.format(start.getTime());
        String endTime = timeFormat.format(end.getTime());
        if (start.get(Calendar.YEAR) == end.get(Calendar.YEAR)
                && start.get(Calendar.DAY_OF_YEAR) == end.get(Calendar.DAY_OF_YEAR)) {
            return getString(R.string.battery_session_time_fmt, startDay, startTime, endTime,
                    session.startSoc, session.endSoc);
        }
        return getString(R.string.battery_session_time_cross_fmt, startDay, startTime,
                endDay, endTime, session.startSoc, session.endSoc);
    }

    private String formatDischargeRowMeta(BatteryStats.DischargeSession session) {
        if (session.distanceKm == null) {
            return null;
        }
        String distanceText = getString(R.string.battery_discharge_distance_fmt, session.distanceKm);
        if (ratedCapacityKwh > 0f && session.estimatedKwhPer100Km != null) {
            String estText = getString(R.string.battery_discharge_consumption_est_fmt,
                    formatOne(session.estimatedKwhPer100Km));
            return getString(R.string.battery_discharge_row_metrics_fmt, distanceText, estText);
        }
        return distanceText;
    }

    private void showDischargeDialog(BatteryStats.DischargeSession session) {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_battery_session, null);
        TextView title = view.findViewById(R.id.tvSessionDialogTitle);
        TextView sub = view.findViewById(R.id.tvSessionDialogSub);
        SocChartView dialogChart = view.findViewById(R.id.dialogSocChart);
        ChipGroup chips = view.findViewById(R.id.chipGroupSession);

        title.setText(R.string.battery_discharge);
        sub.setText(formatDischargeSub(session));
        dialogChart.setData(pointsInRange(session.startTs, session.endTs), Collections.emptyList());

        chips.removeAllViews();
        addChip(chips, formatDuration(session.durationMin));
        addChip(chips, getString(R.string.battery_discharge_soc_fmt, session.socDrop));
        if (ratedCapacityKwh > 0f && session.kwh > 0.0) {
            addChip(chips, getString(R.string.battery_discharge_kwh_fmt, formatOne(session.kwh)));
        } else {
            addChip(chips, getString(R.string.battery_chip_energy_set_capacity));
        }
        if (session.distanceKm != null) {
            addChip(chips, getString(R.string.battery_discharge_distance_fmt, session.distanceKm));
        }
        if (ratedCapacityKwh > 0f && session.estimatedKwhPer100Km != null) {
            addChip(chips, getString(R.string.battery_discharge_consumption_est_fmt,
                    formatOne(session.estimatedKwhPer100Km)));
        }

        new AlertDialog.Builder(this)
                .setView(view)
                .setPositiveButton(R.string.btn_done, null)
                .show();
    }

    private List<BatteryPoint> pointsInRange(long startTs, long endTs) {
        List<BatteryPoint> sessionPoints = new ArrayList<>();
        for (BatteryPoint point : points) {
            if (point != null && point.ts >= startTs && point.ts <= endTs) {
                sessionPoints.add(point);
            }
        }
        return sessionPoints;
    }

    private void addChip(ChipGroup group, String text) {
        Chip chip = new Chip(this);
        chip.setText(text);
        chip.setCheckable(false);
        chip.setClickable(false);
        chip.setEnsureMinTouchTargetSize(false);
        group.addView(chip);
    }

    private String formatDuration(double minutes) {
        return formatDurationText(this, minutes);
    }

    static String formatDurationText(Context context, double minutes) {
        int total = Math.max(0, (int) Math.round(minutes));
        if (total >= 60) {
            return context.getString(R.string.battery_chip_duration_hm_fmt,
                    total / 60, total % 60);
        }
        return context.getString(R.string.battery_chip_duration_min_fmt, total);
    }

    private void showSettingsDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_battery_settings, null);
        TextInputEditText capacityInput = view.findViewById(R.id.etBatteryCapacity);
        TextInputEditText acInput = view.findViewById(R.id.etAcTariff);
        TextInputEditText dcInput = view.findViewById(R.id.etDcTariff);

        if (configStore != null) {
            float capacity = configStore.getBatteryCapacityKwh();
            if (capacity > 0f) capacityInput.setText(trimNumber(capacity));
            acInput.setText(trimNumber(configStore.getAcTariffPerKwh()));
            dcInput.setText(trimNumber(configStore.getDcTariffPerKwh()));
        }

        new AlertDialog.Builder(this)
                .setTitle(R.string.battery_settings_title)
                .setView(view)
                .setNegativeButton(R.string.btn_cancel, null)
                .setPositiveButton(R.string.btn_save, (dialog, which) -> {
                    if (configStore == null) return;
                    Double capacity = parseDecimal(capacityInput.getText());
                    if (capacity == null || capacity <= 0.0) {
                        configStore.setBatteryCapacityKwh(0f);
                    } else {
                        configStore.setBatteryCapacityKwh(capacity.floatValue());
                    }
                    Double ac = parseDecimal(acInput.getText());
                    if (ac != null && ac >= 0.0) {
                        configStore.setAcTariffPerKwh(ac.floatValue());
                    }
                    Double dc = parseDecimal(dcInput.getText());
                    if (dc != null && dc >= 0.0) {
                        configStore.setDcTariffPerKwh(dc.floatValue());
                    }
                    load();
                })
                .show();
    }

    private static Double parseDecimal(CharSequence text) {
        if (text == null) return null;
        String raw = text.toString().trim().replace(',', '.');
        if (raw.isEmpty()) return null;
        try {
            double value = Double.parseDouble(raw);
            return Double.isFinite(value) ? value : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static String trimNumber(float value) {
        if (!Float.isFinite(value)) return "";
        return new BigDecimal(Float.toString(value)).stripTrailingZeros().toPlainString();
    }

    private static boolean hasValidSoc(List<BatteryPoint> points) {
        if (points == null) return false;
        for (BatteryPoint point : points) {
            if (point != null && point.soc != null
                    && point.soc > 0 && point.soc <= 100) {
                return true;
            }
        }
        return false;
    }

    private static String formatWhole(double value) {
        return String.format(Locale.US, "%.0f", value);
    }

    private static String formatOne(double value) {
        return String.format(Locale.US, "%.1f", value);
    }

    private static String formatThousands(double value) {
        return String.format(Locale.US, "%,.0f", value);
    }

    private String formatRupiah(double value) {
        return formatRupiahText(this, value);
    }

    static String formatRupiahText(Context context, double value) {
        NumberFormat format = NumberFormat.getNumberInstance(new Locale("id", "ID"));
        format.setMinimumFractionDigits(0);
        format.setMaximumFractionDigits(0);
        return context.getString(R.string.battery_rp_fmt, format.format(value));
    }

    private void shareCsv() {
        try {
            File file = exportFile(".csv", BatteryCsv.csvPoints(points));
            shareFile(file, "text/csv");
        } catch (IOException e) {
            toast(R.string.battery_export_failed);
        }
    }

    private void shareJson() {
        try {
            String vin = configStore != null ? configStore.getVin() : "";
            File file = exportFile(".json", BatteryCsv.jsonPoints(vin, rangeKey, points));
            shareFile(file, "application/json");
        } catch (IOException | JSONException e) {
            toast(R.string.battery_export_failed);
        }
    }

    private File exportFile(String extension, String content) throws IOException {
        File dir = new File(getCacheDir(), "battery-exports");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Cannot create " + dir);
        }
        File file = new File(dir, "battery-" + rangeKey + "-" + System.currentTimeMillis() + extension);
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return file;
    }

    private void shareFile(File file, String type) {
        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType(type)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, getString(R.string.battery_share_title)));
    }

    private void saveCsv() {
        pendingSaveContent = BatteryCsv.csvPoints(points);
        saveCsvLauncher.launch("battery-" + rangeKey + ".csv");
    }

    private void writePendingSave(Uri uri) {
        if (uri == null || pendingSaveContent == null) return;
        try (OutputStream out = getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new IOException("No stream for " + uri);
            out.write(pendingSaveContent.getBytes(StandardCharsets.UTF_8));
            toast(R.string.battery_saved);
        } catch (IOException e) {
            toast(R.string.battery_export_failed);
        } finally {
            pendingSaveContent = null;
        }
    }

    private void toast(int messageRes) {
        Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show();
    }
}
