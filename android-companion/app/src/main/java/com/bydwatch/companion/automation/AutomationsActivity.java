package com.bydwatch.companion.automation;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.UnitPreferences;
import com.bydwatch.companion.model.VehicleMeta;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.model.VehicleSummary;
import com.bydwatch.companion.protocol.WatchProtocol;
import com.bydwatch.companion.ui.MapLibreMapSurface;
import com.bydwatch.companion.ui.V2BottomNav;
import com.bydwatch.companion.ui.WidgetSyncJobService;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.slider.Slider;
import com.google.android.material.switchmaterial.SwitchMaterial;

import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.geometry.LatLngBounds;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.layers.CircleLayer;
import org.maplibre.android.style.layers.FillLayer;
import org.maplibre.android.style.layers.LineLayer;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.geojson.Feature;
import org.maplibre.geojson.FeatureCollection;
import org.maplibre.geojson.Point;
import org.maplibre.geojson.Polygon;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Per-vehicle Routines hub organized into three clear tabs:
 * <b>Schedules</b> (climate schedules + history), <b>Zones</b> (map-first geofence search,
 * live preview map, and saved zones), and <b>Alerts</b> (smart vehicle alerts).
 */
public class AutomationsActivity extends AppCompatActivity {

    public static final String EXTRA_VIN = "automation_vin";
    private static final int REQ_POST_NOTIF = 5299;

    private static final int SUBTAB_SCHEDULES = 0;
    private static final int SUBTAB_ZONES = 1;
    private static final int SUBTAB_ALERTS = 2;

    private static final String STYLE_URL = "https://tiles.openfreemap.org/styles/bright";
    private static final String PREVIEW_ZONES_SOURCE = "byd-preview-zones-source";
    private static final String PREVIEW_ZONES_FILL = "byd-preview-zones-fill";
    private static final String PREVIEW_ZONES_LINE = "byd-preview-zones-line";
    private static final String PREVIEW_PINS_SOURCE = "byd-preview-pins-source";
    private static final String PREVIEW_PINS_LAYER = "byd-preview-pins-layer";
    private static final String PREVIEW_CAR_SOURCE = "byd-preview-car-source";
    private static final String PREVIEW_CAR_LAYER = "byd-preview-car-layer";

    private String boundVin = "";
    private ConfigStore configStore;
    private BydRepository repository;
    private int activeSubTab = SUBTAB_ZONES;

    private TextView tvSubtitle;
    private MaterialButton btnTopAction;
    private TextView tabSchedules;
    private TextView tabZones;
    private TextView tabAlerts;
    private View sectionSchedules;
    private View sectionZones;
    private View sectionAlerts;

    private TextView tvNextRunTitle;
    private TextView tvNextRunDetail;
    private LinearLayout containerSchedules;
    private TextView tvSchedulesEmpty;
    private TextView tvLogs;

    private MapView previewMapView;
    @Nullable
    private MapLibreMap previewMap;
    private boolean previewStyleLoaded;
    @Nullable
    private GeoJsonSource previewZonesSource;
    @Nullable
    private GeoJsonSource previewPinsSource;
    @Nullable
    private GeoJsonSource previewCarSource;
    private LinearLayout containerZones;
    private TextView tvZonesEmpty;

    private SwitchMaterial switchUnlocked;
    private TextView tvUnlockedSubtitle;
    private View layoutUnlockedControls;
    private MaterialButton btnUnlocked5;
    private MaterialButton btnUnlocked10;
    private MaterialButton btnUnlocked30;
    private int selectedUnlockedMin = SmartAlertSettings.DEFAULT_UNLOCKED_MINUTES;

    private SwitchMaterial switchLowSoc;
    private View layoutLowSocControls;
    private Slider sliderLowSoc;
    private TextView tvLowSocValue;
    private View chipLowSoc;
    private TextView tvLowSocBadge;

    private SwitchMaterial switchChargeTarget;
    private View layoutChargeTargetControls;
    private Slider sliderChargeTarget;
    private TextView tvChargeTargetValue;
    private View chipChargeTarget;
    private TextView tvChargeTargetBadge;

    private SwitchMaterial switchTpms;
    private View layoutTpmsControls;
    private Slider sliderTpms;
    private TextView tvTpmsSubtitle;
    private View chipTpms;
    private TextView tvTpmsBadge;

    private SwitchMaterial switchOpenings;
    private boolean binding;

    private final ActivityResultLauncher<Intent> zonePickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK) {
                    if (AutomationStore.anyZonesEnabled(this)) {
                        ensureNotificationPermission();
                    }
                    renderAll();
                }
            });

    public static Intent intent(Context context, String vin) {
        Intent intent = new Intent(context, AutomationsActivity.class);
        if (vin != null && !vin.trim().isEmpty()) {
            intent.putExtra(EXTRA_VIN, ClimateSchedule.normalizeVin(vin));
        }
        return intent;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        MapLibreMapSurface.initialize(this);
        setContentView(R.layout.activity_automations);

        BydWatchApp app = BydWatchApp.getInstance();
        configStore = app != null ? app.getConfigStore() : null;
        repository = app != null ? app.getRepository() : null;
        String extraVin = ClimateSchedule.normalizeVin(getIntent().getStringExtra(EXTRA_VIN));
        boundVin = !extraVin.isEmpty()
                ? extraVin
                : (configStore != null ? ClimateSchedule.normalizeVin(configStore.getVin()) : "");

        ImageButton back = findViewById(R.id.btnAutoBack);
        if (back != null) back.setOnClickListener(v -> finish());
        btnTopAction = findViewById(R.id.btnAutoNewSchedule);
        if (btnTopAction != null) {
            btnTopAction.setOnClickListener(v -> {
                if (activeSubTab == SUBTAB_ZONES) {
                    launchZonePicker(false, null);
                } else {
                    openScheduleEditor(null);
                }
            });
        }

        tabSchedules = findViewById(R.id.tabAutoSchedules);
        tabZones = findViewById(R.id.tabAutoZones);
        tabAlerts = findViewById(R.id.tabAutoAlerts);
        sectionSchedules = findViewById(R.id.sectionAutoSchedules);
        sectionZones = findViewById(R.id.sectionAutoZones);
        sectionAlerts = findViewById(R.id.sectionAutoAlerts);

        tabSchedules.setOnClickListener(v -> selectSubTab(SUBTAB_SCHEDULES));
        tabZones.setOnClickListener(v -> selectSubTab(SUBTAB_ZONES));
        tabAlerts.setOnClickListener(v -> selectSubTab(SUBTAB_ALERTS));

        tvSubtitle = findViewById(R.id.tvAutoSubtitle);
        tvNextRunTitle = findViewById(R.id.tvAutoNextRunTitle);
        tvNextRunDetail = findViewById(R.id.tvAutoNextRunDetail);
        containerSchedules = findViewById(R.id.containerAutoSchedules);
        tvSchedulesEmpty = findViewById(R.id.tvAutoSchedulesEmpty);
        tvLogs = findViewById(R.id.tvAutoLogs);

        View searchTrigger = findViewById(R.id.cardZonesSearchTrigger);
        if (searchTrigger != null) {
            searchTrigger.setOnClickListener(v -> launchZonePicker(true, null));
        }
        View mapTapOverlay = findViewById(R.id.zonesPreviewMapTapOverlay);
        if (mapTapOverlay != null) {
            mapTapOverlay.setOnClickListener(v -> launchZonePicker(false, null));
        }
        containerZones = findViewById(R.id.containerAutoZones);
        tvZonesEmpty = findViewById(R.id.tvAutoZonesEmpty);

        previewMapView = findViewById(R.id.zonesPreviewMapView);
        if (previewMapView != null) {
            previewMapView.onCreate(savedInstanceState);
            previewMapView.getMapAsync(this::onPreviewMapReady);
        }

        switchUnlocked = findViewById(R.id.switchAlertUnlocked);
        tvUnlockedSubtitle = findViewById(R.id.tvAlertUnlockedSubtitle);
        layoutUnlockedControls = findViewById(R.id.layoutAlertUnlockedControls);
        btnUnlocked5 = findViewById(R.id.btnUnlocked5);
        btnUnlocked10 = findViewById(R.id.btnUnlocked10);
        btnUnlocked30 = findViewById(R.id.btnUnlocked30);

        switchLowSoc = findViewById(R.id.switchAlertLowSoc);
        layoutLowSocControls = findViewById(R.id.layoutAlertLowSocControls);
        sliderLowSoc = findViewById(R.id.sliderAlertLowSoc);
        tvLowSocValue = findViewById(R.id.tvAlertLowSocValue);
        chipLowSoc = findViewById(R.id.chipAlertLowSoc);
        tvLowSocBadge = findViewById(R.id.tvAlertLowSocBadge);

        switchChargeTarget = findViewById(R.id.switchAlertChargeTarget);
        layoutChargeTargetControls = findViewById(R.id.layoutAlertChargeTargetControls);
        sliderChargeTarget = findViewById(R.id.sliderAlertChargeTarget);
        tvChargeTargetValue = findViewById(R.id.tvAlertChargeTargetValue);
        chipChargeTarget = findViewById(R.id.chipAlertChargeTarget);
        tvChargeTargetBadge = findViewById(R.id.tvAlertChargeTargetBadge);

        switchTpms = findViewById(R.id.switchAlertTpms);
        layoutTpmsControls = findViewById(R.id.layoutAlertTpmsControls);
        sliderTpms = findViewById(R.id.sliderAlertTpms);
        tvTpmsSubtitle = findViewById(R.id.tvAlertTpmsSubtitle);
        chipTpms = findViewById(R.id.chipAlertTpms);
        tvTpmsBadge = findViewById(R.id.tvAlertTpmsBadge);

        switchOpenings = findViewById(R.id.switchAlertOpenings);

        bindAlertListeners();
        V2BottomNav.bind(this, V2BottomNav.TAB_AUTO, boundVin);
        selectSubTab(SUBTAB_ZONES);
        renderAll();
    }

    private void selectSubTab(int tab) {
        activeSubTab = tab;
        sectionSchedules.setVisibility(tab == SUBTAB_SCHEDULES ? View.VISIBLE : View.GONE);
        sectionZones.setVisibility(tab == SUBTAB_ZONES ? View.VISIBLE : View.GONE);
        sectionAlerts.setVisibility(tab == SUBTAB_ALERTS ? View.VISIBLE : View.GONE);

        styleSubTab(tabSchedules, tab == SUBTAB_SCHEDULES);
        styleSubTab(tabZones, tab == SUBTAB_ZONES);
        styleSubTab(tabAlerts, tab == SUBTAB_ALERTS);

        if (btnTopAction != null) {
            if (tab == SUBTAB_ALERTS) {
                btnTopAction.setVisibility(View.GONE);
            } else if (tab == SUBTAB_ZONES) {
                btnTopAction.setVisibility(View.VISIBLE);
                btnTopAction.setText(R.string.auto_new_zone_short);
            } else {
                btnTopAction.setVisibility(View.VISIBLE);
                btnTopAction.setText(R.string.auto_new_schedule);
            }
        }
        if (tab == SUBTAB_ZONES) {
            refreshPreviewMap();
        }
    }

    private void styleSubTab(TextView tab, boolean selected) {
        if (tab == null) return;
        int bgColor = selected
                ? MaterialColors.getColor(tab, com.google.android.material.R.attr.colorSecondaryContainer)
                : Color.TRANSPARENT;
        int fgColor = selected
                ? MaterialColors.getColor(tab, com.google.android.material.R.attr.colorOnSecondaryContainer)
                : MaterialColors.getColor(tab, com.google.android.material.R.attr.colorOnSurfaceVariant);
        tab.setBackgroundTintList(ColorStateList.valueOf(bgColor));
        tab.setTextColor(fgColor);
    }

    private void launchZonePicker(boolean focusSearch, @Nullable String editZoneId) {
        VehicleStatus cur = resolveStatus(boundVin);
        Double carLat = (cur != null && cur.hasLocation()) ? cur.latitude : null;
        Double carLng = (cur != null && cur.hasLocation()) ? cur.longitude : null;
        Intent intent = editZoneId != null
                ? GeofencePickerActivity.intentForEdit(this, editZoneId, carLat, carLng)
                : GeofencePickerActivity.intentForNew(this, focusSearch, carLat, carLng);
        zonePickerLauncher.launch(intent);
    }

    private void onPreviewMapReady(MapLibreMap ready) {
        previewMap = ready;
        ready.getUiSettings().setAllGesturesEnabled(false);
        ready.getUiSettings().setCompassEnabled(false);
        ready.getUiSettings().setLogoEnabled(false);
        ready.getUiSettings().setAttributionEnabled(false);
        ready.setStyle(new Style.Builder().fromUri(STYLE_URL), style -> {
            previewZonesSource = new GeoJsonSource(PREVIEW_ZONES_SOURCE);
            previewPinsSource = new GeoJsonSource(PREVIEW_PINS_SOURCE);
            previewCarSource = new GeoJsonSource(PREVIEW_CAR_SOURCE);
            style.addSource(previewZonesSource);
            style.addSource(previewPinsSource);
            style.addSource(previewCarSource);

            style.addLayer(new FillLayer(PREVIEW_ZONES_FILL, PREVIEW_ZONES_SOURCE)
                    .withProperties(
                            PropertyFactory.fillColor(Color.parseColor("#00A876")),
                            PropertyFactory.fillOpacity(0.18f)));
            style.addLayer(new LineLayer(PREVIEW_ZONES_LINE, PREVIEW_ZONES_SOURCE)
                    .withProperties(
                            PropertyFactory.lineColor(Color.parseColor("#008962")),
                            PropertyFactory.lineWidth(2.0f)));
            style.addLayer(new CircleLayer(PREVIEW_PINS_LAYER, PREVIEW_PINS_SOURCE)
                    .withProperties(
                            PropertyFactory.circleRadius(6.5f),
                            PropertyFactory.circleColor(Color.parseColor("#00A876")),
                            PropertyFactory.circleStrokeWidth(2.0f),
                            PropertyFactory.circleStrokeColor(Color.WHITE)));
            style.addLayer(new CircleLayer(PREVIEW_CAR_LAYER, PREVIEW_CAR_SOURCE)
                    .withProperties(
                            PropertyFactory.circleRadius(6.0f),
                            PropertyFactory.circleColor(Color.parseColor("#38BDF8")),
                            PropertyFactory.circleStrokeWidth(2.2f),
                            PropertyFactory.circleStrokeColor(Color.WHITE)));

            previewStyleLoaded = true;
            refreshPreviewMap();
        });
    }

    private void refreshPreviewMap() {
        if (previewMap == null || !previewStyleLoaded
                || previewZonesSource == null || previewPinsSource == null
                || previewCarSource == null) {
            return;
        }
        List<GeofenceZone> zones = AutomationStore.getZones(this);
        List<Feature> zoneFeatures = new ArrayList<>();
        List<Feature> pinFeatures = new ArrayList<>();
        LatLngBounds.Builder bounds = new LatLngBounds.Builder();
        int pointCount = 0;

        for (GeofenceZone z : zones) {
            double[][] ring = GeofenceGeocoder.circleLngLatRing(z.latitude, z.longitude, z.radiusMeters, 48);
            List<Point> pts = new ArrayList<>(ring.length);
            for (double[] p : ring) {
                pts.add(Point.fromLngLat(p[0], p[1]));
            }
            zoneFeatures.add(Feature.fromGeometry(Polygon.fromLngLats(Collections.singletonList(pts))));
            pinFeatures.add(Feature.fromGeometry(Point.fromLngLat(z.longitude, z.latitude)));
            bounds.include(new LatLng(z.latitude, z.longitude));
            pointCount++;
        }

        List<Feature> carFeatures = new ArrayList<>();
        VehicleStatus status = resolveStatus(boundVin);
        if (status != null && status.hasLocation()) {
            carFeatures.add(Feature.fromGeometry(Point.fromLngLat(status.longitude, status.latitude)));
            bounds.include(new LatLng(status.latitude, status.longitude));
            pointCount++;
        }

        previewZonesSource.setGeoJson(FeatureCollection.fromFeatures(zoneFeatures));
        previewPinsSource.setGeoJson(FeatureCollection.fromFeatures(pinFeatures));
        previewCarSource.setGeoJson(FeatureCollection.fromFeatures(carFeatures));

        if (pointCount == 1) {
            LatLng only = !zones.isEmpty()
                    ? new LatLng(zones.get(0).latitude, zones.get(0).longitude)
                    : new LatLng(status.latitude, status.longitude);
            previewMap.moveCamera(CameraUpdateFactory.newCameraPosition(
                    new CameraPosition.Builder().target(only).zoom(14.8).bearing(0).tilt(0).build()));
        } else if (pointCount >= 2) {
            int pad = Math.round(44 * getResources().getDisplayMetrics().density);
            try {
                previewMap.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), pad));
            } catch (Exception ignored) {
                // View may not be laid out yet.
            }
        } else {
            previewMap.moveCamera(CameraUpdateFactory.newCameraPosition(
                    new CameraPosition.Builder()
                            .target(new LatLng(-6.2000, 106.8167)).zoom(11.5).bearing(0).tilt(0).build()));
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (previewMapView != null) previewMapView.onStart();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (previewMapView != null) previewMapView.onResume();
        renderAll();
    }

    @Override
    protected void onPause() {
        if (previewMapView != null) previewMapView.onPause();
        super.onPause();
    }

    @Override
    protected void onStop() {
        if (previewMapView != null) previewMapView.onStop();
        super.onStop();
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        if (previewMapView != null) previewMapView.onLowMemory();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (previewMapView != null) previewMapView.onSaveInstanceState(outState);
    }

    @Override
    protected void onDestroy() {
        if (previewMapView != null) previewMapView.onDestroy();
        super.onDestroy();
    }

    private void renderAll() {
        renderVehicleSubtitle();
        renderNextRun();
        renderSchedules();
        renderZones();
        refreshPreviewMap();
        renderAlertSettings();
        renderLogs();
    }

    private String activeTempUnit() {
        if (configStore != null) {
            return UnitPreferences.normalizeTempUnit(configStore.getTempUnit());
        }
        VehicleStatus status = resolveStatus(boundVin);
        return status != null
                ? UnitPreferences.normalizeTempUnit(status.tempUnit)
                : UnitPreferences.TEMP_C;
    }

    private String activePressureUnit() {
        if (configStore != null) {
            return UnitPreferences.normalizePressureUnit(configStore.getPressureUnit());
        }
        VehicleStatus status = resolveStatus(boundVin);
        return status != null
                ? UnitPreferences.normalizePressureUnit(status.pressureUnit)
                : UnitPreferences.PRES_KPA;
    }

    private VehicleStatus resolveStatus(String vin) {
        if (repository == null || vin == null || vin.isEmpty()) return null;
        String active = configStore != null ? ClimateSchedule.normalizeVin(configStore.getVin()) : "";
        if (vin.equals(active) && repository.getCachedStatus() != null) {
            return repository.getCachedStatus();
        }
        return repository.getStatusForVin(vin);
    }

    private boolean isManualAcForVin(String vin) {
        if (configStore != null && configStore.getManualAcOverride() != null) {
            return configStore.getManualAcOverride().booleanValue();
        }
        VehicleStatus status = resolveStatus(vin);
        if (status != null) {
            return status.manualAc;
        }
        return configStore != null && configStore.isManualAcModeForVin(vin);
    }

    private String formatScheduleClimate(ClimateSchedule schedule) {
        if (schedule.manualAc || isManualAcForVin(schedule.vin)) {
            return getString(R.string.auto_sched_manual_summary_fmt,
                    schedule.tempGear, schedule.fanLevel);
        }
        return UnitPreferences.formatTemp(schedule.tempC, activeTempUnit());
    }

    private List<VehicleSummary> loadVehicles() {
        List<VehicleSummary> list = new ArrayList<>();
        if (configStore != null) {
            List<VehicleSummary> stored = configStore.getVehicles();
            if (stored != null) list.addAll(stored);
        }
        return list;
    }

    private String vehicleDisplayName(String vin) {
        String norm = ClimateSchedule.normalizeVin(vin);
        if (configStore != null) {
            return configStore.resolveVehicleDisplayName(norm, null);
        }
        return "Vehicle";
    }

    private void renderVehicleSubtitle() {
        if (tvSubtitle == null) return;
        List<VehicleSummary> vehicles = loadVehicles();
        if (boundVin.isEmpty()) {
            tvSubtitle.setText(R.string.auto_no_vehicle);
            tvSubtitle.setOnClickListener(null);
            return;
        }
        String label = vehicleDisplayName(boundVin) + " · " + VehicleMeta.maskVin(boundVin);
        if (vehicles.size() > 1) {
            tvSubtitle.setText(label + " ▾");
            tvSubtitle.setClickable(true);
            tvSubtitle.setOnClickListener(v -> showVehiclePicker(vehicles));
        } else {
            tvSubtitle.setText(label);
            tvSubtitle.setClickable(false);
            tvSubtitle.setOnClickListener(null);
        }
    }

    private void showVehiclePicker(List<VehicleSummary> vehicles) {
        String[] labels = new String[vehicles.size()];
        int checked = 0;
        for (int i = 0; i < vehicles.size(); i++) {
            String vin = ClimateSchedule.normalizeVin(vehicles.get(i).vin);
            labels[i] = vehicleDisplayName(vin) + " · " + VehicleMeta.maskVin(vin);
            if (vin.equals(boundVin)) checked = i;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.auto_pick_vehicle_title)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    boundVin = ClimateSchedule.normalizeVin(vehicles.get(which).vin);
                    V2BottomNav.bind(this, V2BottomNav.TAB_AUTO, boundVin);
                    renderAll();
                    dialog.dismiss();
                })
                .setNegativeButton(R.string.auto_cancel, null)
                .show();
    }

    private void renderNextRun() {
        if (tvNextRunTitle == null || tvNextRunDetail == null) return;
        AutomationScheduler.NextRun next = AutomationScheduler.findNextRunForVin(this, boundVin);
        if (next == null) {
            tvNextRunTitle.setText(R.string.auto_next_run_none);
            tvNextRunDetail.setText(R.string.auto_next_run_empty_hint);
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("EEE, HH:mm", Locale.getDefault());
        tvNextRunTitle.setText(next.schedule.name + " · " + next.schedule.formattedTime());
        String guard = next.schedule.minSocPercent > 0
                ? " · SoC > " + next.schedule.minSocPercent + "%" : "";
        String zonePart = zoneLabelSuffix(next.schedule.zoneId);
        tvNextRunDetail.setText(fmt.format(new Date(next.triggerMs))
                + " · " + formatScheduleClimate(next.schedule) + " · "
                + next.schedule.durationMinutes + " min" + zonePart + guard);
    }

    private String zoneLabelSuffix(String zoneId) {
        if (zoneId == null || zoneId.isEmpty()) return "";
        GeofenceZone zone = AutomationStore.getZoneById(this, zoneId);
        return " · " + (zone != null ? zone.name : getString(R.string.auto_zone_missing));
    }

    private void renderSchedules() {
        if (containerSchedules == null || tvSchedulesEmpty == null) return;
        containerSchedules.removeAllViews();
        List<ClimateSchedule> list = AutomationStore.getSchedulesForVin(this, boundVin);
        tvSchedulesEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        LayoutInflater inflater = LayoutInflater.from(this);
        for (ClimateSchedule schedule : list) {
            View row = inflater.inflate(R.layout.item_climate_schedule, containerSchedules, false);
            TextView tvName = row.findViewById(R.id.tvScheduleName);
            TextView tvSummary = row.findViewById(R.id.tvScheduleSummary);
            View btnEdit = row.findViewById(R.id.btnScheduleEdit);
            SwitchMaterial sw = row.findViewById(R.id.switchScheduleEnabled);
            tvName.setText(schedule.name);
            tvSummary.setText(schedule.formattedTime() + " · " + schedule.daysSummary()
                    + " · " + formatScheduleClimate(schedule) + zoneLabelSuffix(schedule.zoneId));
            sw.setChecked(schedule.enabled);
            sw.setOnCheckedChangeListener((btn, checked) -> {
                AutomationStore.saveSchedule(this, schedule.withEnabled(checked));
                AutomationScheduler.reschedule(this);
                renderNextRun();
            });
            View.OnClickListener editClick = v -> openScheduleEditor(schedule);
            row.setOnClickListener(editClick);
            if (btnEdit != null) btnEdit.setOnClickListener(editClick);
            containerSchedules.addView(row);
        }
    }

    private void renderZones() {
        if (containerZones == null || tvZonesEmpty == null) return;
        containerZones.removeAllViews();
        List<GeofenceZone> zones = AutomationStore.getZones(this);
        tvZonesEmpty.setVisibility(zones.isEmpty() ? View.VISIBLE : View.GONE);
        LayoutInflater inflater = LayoutInflater.from(this);
        for (GeofenceZone zone : zones) {
            View row = inflater.inflate(R.layout.item_geofence_zone, containerZones, false);
            TextView tvName = row.findViewById(R.id.tvZoneName);
            TextView tvSummary = row.findViewById(R.id.tvZoneSummary);
            View btnEdit = row.findViewById(R.id.btnZoneEdit);
            tvName.setText(zone.name);
            StringBuilder summary = new StringBuilder();
            summary.append(zone.radiusMeters).append(" m");
            if (zone.notifyOnArrive && zone.notifyOnLeave) {
                summary.append(" · ").append(getString(R.string.auto_zone_summary_arrive_leave));
            } else if (zone.notifyOnArrive) {
                summary.append(" · ").append(getString(R.string.auto_zone_summary_arrive));
            } else if (zone.notifyOnLeave) {
                summary.append(" · ").append(getString(R.string.auto_zone_summary_leave));
            }
            if (zone.plugInReminderEnabled) {
                summary.append(" · ").append(getString(R.string.auto_zone_summary_plugin_fmt, zone.plugInMinSocPercent));
            }
            tvSummary.setText(summary.toString());
            View.OnClickListener editClick = v -> launchZonePicker(false, zone.id);
            row.setOnClickListener(editClick);
            if (btnEdit != null) btnEdit.setOnClickListener(editClick);
            containerZones.addView(row);
        }
    }

    private void renderAlertSettings() {
        binding = true;
        SmartAlertSettings s = AutomationStore.getAlertSettings(this, boundVin);
        String presUnit = activePressureUnit();

        if (switchUnlocked != null) switchUnlocked.setChecked(s.unlockedEnabled);
        selectedUnlockedMin = SmartAlertSettings.normalizeUnlockedMinutes(s.unlockedMinutes);
        updateUnlockedUi(s.unlockedEnabled);

        if (switchLowSoc != null) switchLowSoc.setChecked(s.lowSocEnabled);
        int lowSoc = clampInt(s.lowSocThreshold, 10, 50);
        if (sliderLowSoc != null) sliderLowSoc.setValue(lowSoc);
        updateLowSocUi(s.lowSocEnabled, lowSoc);

        if (switchChargeTarget != null) switchChargeTarget.setChecked(s.chargeTargetEnabled);
        int target = clampInt(s.chargeTargetPercent, 50, 100);
        if (sliderChargeTarget != null) sliderChargeTarget.setValue(target);
        updateChargeTargetUi(s.chargeTargetEnabled, target);

        if (switchTpms != null) switchTpms.setChecked(s.tpmsEnabled);
        int tpmsKpa = clampInt(s.lowTpmsKpa,
                SmartAlertSettings.MIN_LOW_TPMS_KPA, SmartAlertSettings.MAX_LOW_TPMS_KPA);
        if (sliderTpms != null) sliderTpms.setValue(tpmsKpa);
        updateTpmsUi(s.tpmsEnabled, tpmsKpa, presUnit);

        if (switchOpenings != null) switchOpenings.setChecked(s.openingsEnabled);
        binding = false;
    }

    private void updateUnlockedUi(boolean enabled) {
        if (layoutUnlockedControls != null) {
            layoutUnlockedControls.setVisibility(enabled ? View.VISIBLE : View.GONE);
        }
        if (tvUnlockedSubtitle != null) {
            tvUnlockedSubtitle.setText(getString(R.string.auto_alert_unlocked_fmt, selectedUnlockedMin));
        }
        styleChip(btnUnlocked5, selectedUnlockedMin == 5);
        styleChip(btnUnlocked10, selectedUnlockedMin == 10);
        styleChip(btnUnlocked30, selectedUnlockedMin == 30);
    }

    private void updateLowSocUi(boolean enabled, int pct) {
        if (layoutLowSocControls != null) {
            layoutLowSocControls.setVisibility(enabled ? View.VISIBLE : View.GONE);
        }
        if (tvLowSocValue != null) {
            tvLowSocValue.setText(getString(R.string.auto_alert_low_soc_fmt, pct));
        }
        if (tvLowSocBadge != null) {
            tvLowSocBadge.setText(pct + "%");
        }
    }

    private void updateChargeTargetUi(boolean enabled, int pct) {
        if (layoutChargeTargetControls != null) {
            layoutChargeTargetControls.setVisibility(enabled ? View.VISIBLE : View.GONE);
        }
        if (tvChargeTargetValue != null) {
            tvChargeTargetValue.setText(getString(R.string.auto_alert_charge_target_fmt, pct));
        }
        if (tvChargeTargetBadge != null) {
            tvChargeTargetBadge.setText(pct + "%");
        }
    }

    private void updateTpmsUi(boolean enabled, int kpa, String presUnit) {
        if (layoutTpmsControls != null) {
            layoutTpmsControls.setVisibility(enabled ? View.VISIBLE : View.GONE);
        }
        String formatted = UnitPreferences.formatPressure(kpa, presUnit);
        if (tvTpmsSubtitle != null) {
            tvTpmsSubtitle.setText(getString(R.string.auto_alert_tpms_fmt, formatted));
        }
        if (tvTpmsBadge != null) {
            tvTpmsBadge.setText(formatted);
        }
    }

    private void bindAlertListeners() {
        if (switchUnlocked != null) {
            switchUnlocked.setOnClickListener(v -> {
                updateUnlockedUi(switchUnlocked.isChecked());
                persistAlertSettings(true);
            });
        }
        View.OnClickListener minClick = v -> {
            if (v == btnUnlocked5) selectedUnlockedMin = 5;
            else if (v == btnUnlocked30) selectedUnlockedMin = 30;
            else selectedUnlockedMin = 10;
            updateUnlockedUi(switchUnlocked != null && switchUnlocked.isChecked());
            persistAlertSettings(false);
        };
        if (btnUnlocked5 != null) btnUnlocked5.setOnClickListener(minClick);
        if (btnUnlocked10 != null) btnUnlocked10.setOnClickListener(minClick);
        if (btnUnlocked30 != null) btnUnlocked30.setOnClickListener(minClick);

        if (switchLowSoc != null) {
            switchLowSoc.setOnClickListener(v -> {
                int pct = sliderLowSoc != null ? Math.round(sliderLowSoc.getValue())
                        : SmartAlertSettings.DEFAULT_LOW_SOC_THRESHOLD;
                updateLowSocUi(switchLowSoc.isChecked(), pct);
                persistAlertSettings(true);
            });
        }
        if (sliderLowSoc != null) {
            sliderLowSoc.addOnChangeListener((slider, value, fromUser) -> {
                if (!binding) {
                    updateLowSocUi(switchLowSoc != null && switchLowSoc.isChecked(), Math.round(value));
                }
            });
            sliderLowSoc.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
                @Override public void onStartTrackingTouch(@NonNull Slider slider) {}
                @Override public void onStopTrackingTouch(@NonNull Slider slider) {
                    persistAlertSettings(false);
                }
            });
        }

        if (switchChargeTarget != null) {
            switchChargeTarget.setOnClickListener(v -> {
                int pct = sliderChargeTarget != null ? Math.round(sliderChargeTarget.getValue())
                        : SmartAlertSettings.DEFAULT_CHARGE_TARGET;
                updateChargeTargetUi(switchChargeTarget.isChecked(), pct);
                persistAlertSettings(true);
            });
        }
        if (sliderChargeTarget != null) {
            sliderChargeTarget.addOnChangeListener((slider, value, fromUser) -> {
                if (!binding) {
                    updateChargeTargetUi(
                            switchChargeTarget != null && switchChargeTarget.isChecked(),
                            Math.round(value));
                }
            });
            sliderChargeTarget.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
                @Override public void onStartTrackingTouch(@NonNull Slider slider) {}
                @Override public void onStopTrackingTouch(@NonNull Slider slider) {
                    persistAlertSettings(false);
                }
            });
        }

        if (switchTpms != null) {
            switchTpms.setOnClickListener(v -> {
                int kpa = sliderTpms != null ? Math.round(sliderTpms.getValue())
                        : SmartAlertSettings.DEFAULT_LOW_TPMS_KPA;
                updateTpmsUi(switchTpms.isChecked(), kpa, activePressureUnit());
                persistAlertSettings(true);
            });
        }
        if (sliderTpms != null) {
            sliderTpms.addOnChangeListener((slider, value, fromUser) -> {
                if (!binding) {
                    updateTpmsUi(
                            switchTpms != null && switchTpms.isChecked(),
                            Math.round(value),
                            activePressureUnit());
                }
            });
            sliderTpms.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
                @Override public void onStartTrackingTouch(@NonNull Slider slider) {}
                @Override public void onStopTrackingTouch(@NonNull Slider slider) {
                    persistAlertSettings(false);
                }
            });
        }

        if (switchOpenings != null) {
            switchOpenings.setOnClickListener(v -> persistAlertSettings(true));
        }

        if (chipLowSoc != null) {
            chipLowSoc.setOnClickListener(v -> showPercentInputDialog(
                    getString(R.string.auto_alert_low_soc_title),
                    sliderLowSoc != null ? Math.round(sliderLowSoc.getValue())
                            : SmartAlertSettings.DEFAULT_LOW_SOC_THRESHOLD,
                    10, 50,
                    value -> {
                        if (sliderLowSoc != null) sliderLowSoc.setValue(value);
                        updateLowSocUi(switchLowSoc != null && switchLowSoc.isChecked(), value);
                        persistAlertSettings(false);
                    }));
        }
        if (chipChargeTarget != null) {
            chipChargeTarget.setOnClickListener(v -> showPercentInputDialog(
                    getString(R.string.auto_alert_charge_target_title),
                    sliderChargeTarget != null ? Math.round(sliderChargeTarget.getValue())
                            : SmartAlertSettings.DEFAULT_CHARGE_TARGET,
                    50, 100,
                    value -> {
                        if (sliderChargeTarget != null) sliderChargeTarget.setValue(value);
                        updateChargeTargetUi(
                                switchChargeTarget != null && switchChargeTarget.isChecked(), value);
                        persistAlertSettings(false);
                    }));
        }
        if (chipTpms != null) {
            chipTpms.setOnClickListener(v -> showTpmsInputDialog());
        }
    }

    private interface IntConsumer {
        void accept(int value);
    }

    private void showNumberInputDialog(String title, int current, int min, int max,
                                       String unitSuffix, IntConsumer onSaved) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(current));
        input.setSelection(input.getText().length());
        String rangeMsg = getString(R.string.auto_input_range_hint,
                min + unitSuffix, max + unitSuffix);
        input.setHint(rangeMsg);
        LinearLayout container = wrapDialogInput(input);
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(rangeMsg)
                .setView(container)
                .setNegativeButton(R.string.auto_cancel, null)
                .setPositiveButton(R.string.auto_save, (d, w) -> {
                    String raw = input.getText() != null ? input.getText().toString().trim() : "";
                    try {
                        int parsed = Integer.parseInt(raw);
                        onSaved.accept(clampInt(parsed, min, max));
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, R.string.auto_input_invalid, Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private void showPercentInputDialog(String title, int current, int min, int max,
                                        IntConsumer onSaved) {
        showNumberInputDialog(title, current, min, max, "%", onSaved);
    }

    private void showTpmsInputDialog() {
        String unit = activePressureUnit();
        int currentKpa = sliderTpms != null ? Math.round(sliderTpms.getValue())
                : SmartAlertSettings.DEFAULT_LOW_TPMS_KPA;
        String minLabel = UnitPreferences.formatPressure(SmartAlertSettings.MIN_LOW_TPMS_KPA, unit);
        String maxLabel = UnitPreferences.formatPressure(SmartAlertSettings.MAX_LOW_TPMS_KPA, unit);

        EditText input = new EditText(this);
        String currentText;
        if (UnitPreferences.PRES_PSI.equals(unit)) {
            input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            currentText = String.format(Locale.US, "%.1f", currentKpa * 0.1450377);
        } else if (UnitPreferences.PRES_BAR.equals(unit)) {
            input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            currentText = String.format(Locale.US, "%.2f", currentKpa / 100.0);
        } else {
            input.setInputType(InputType.TYPE_CLASS_NUMBER);
            currentText = String.valueOf(currentKpa);
        }
        input.setText(currentText);
        input.setSelection(input.getText().length());
        LinearLayout container = wrapDialogInput(input);

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.auto_alert_tpms_title)
                .setMessage(getString(R.string.auto_input_range_hint, minLabel, maxLabel))
                .setView(container)
                .setNegativeButton(R.string.auto_cancel, null)
                .setPositiveButton(R.string.auto_save, (d, w) -> {
                    String raw = input.getText() != null
                            ? input.getText().toString().trim().replace(',', '.') : "";
                    try {
                        double val = Double.parseDouble(raw);
                        int kpa;
                        if (UnitPreferences.PRES_PSI.equals(unit)) {
                            kpa = (int) Math.round(val * 6.894757);
                        } else if (UnitPreferences.PRES_BAR.equals(unit)) {
                            kpa = (int) Math.round(val * 100.0);
                        } else {
                            kpa = (int) Math.round(val);
                        }
                        int clamped = clampInt(kpa,
                                SmartAlertSettings.MIN_LOW_TPMS_KPA,
                                SmartAlertSettings.MAX_LOW_TPMS_KPA);
                        if (sliderTpms != null) sliderTpms.setValue(clamped);
                        updateTpmsUi(switchTpms != null && switchTpms.isChecked(), clamped, unit);
                        persistAlertSettings(false);
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, R.string.auto_input_invalid, Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private LinearLayout wrapDialogInput(EditText input) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        int padH = Math.round(24 * getResources().getDisplayMetrics().density);
        int padV = Math.round(8 * getResources().getDisplayMetrics().density);
        wrap.setPadding(padH, padV, padH, 0);
        wrap.addView(input, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    private void persistAlertSettings(boolean requestNotifPerm) {
        if (binding || boundVin.isEmpty()) return;
        int lowSoc = sliderLowSoc != null ? Math.round(sliderLowSoc.getValue())
                : SmartAlertSettings.DEFAULT_LOW_SOC_THRESHOLD;
        int target = sliderChargeTarget != null ? Math.round(sliderChargeTarget.getValue())
                : SmartAlertSettings.DEFAULT_CHARGE_TARGET;
        int tpmsKpa = sliderTpms != null ? Math.round(sliderTpms.getValue())
                : SmartAlertSettings.DEFAULT_LOW_TPMS_KPA;

        SmartAlertSettings updated = new SmartAlertSettings(
                switchUnlocked != null && switchUnlocked.isChecked(),
                selectedUnlockedMin,
                switchLowSoc != null && switchLowSoc.isChecked(),
                lowSoc,
                switchChargeTarget != null && switchChargeTarget.isChecked(),
                target,
                switchOpenings != null && switchOpenings.isChecked(),
                switchTpms != null && switchTpms.isChecked(),
                tpmsKpa);
        AutomationStore.saveAlertSettings(this, boundVin, updated);
        if (updated.anyEnabled()) {
            if (requestNotifPerm) ensureNotificationPermission();
            WidgetSyncJobService.ensurePeriodicSyncScheduled(this);
        }
    }

    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIF);
        }
    }

    private void renderLogs() {
        if (tvLogs == null) return;
        List<AutomationLogEntry> logs = AutomationStore.getLogs(this, boundVin);
        if (logs.isEmpty()) {
            tvLogs.setText(R.string.auto_logs_empty);
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("d MMM HH:mm", Locale.getDefault());
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(8, logs.size());
        for (int i = 0; i < limit; i++) {
            AutomationLogEntry e = logs.get(i);
            if (sb.length() > 0) sb.append('\n');
            sb.append(fmt.format(new Date(e.timestampMs)))
                    .append(" · ").append(e.scheduleName)
                    .append(" [").append(e.outcome).append("] ")
                    .append(e.detail);
        }
        tvLogs.setText(sb.toString());
    }

    private void openScheduleEditor(ClimateSchedule existing) {
        if (boundVin.isEmpty()) {
            Toast.makeText(this, R.string.auto_no_vehicle, Toast.LENGTH_SHORT).show();
            return;
        }
        boolean manualAc = existing != null
                ? (existing.manualAc || isManualAcForVin(boundVin))
                : isManualAcForVin(boundVin);
        ClimateSchedule base;
        if (existing != null) {
            base = existing;
        } else {
            int defTempC = configStore != null ? configStore.getDefaultTempC() : ClimateSchedule.DEFAULT_TEMP_C;
            int defGear = configStore != null ? configStore.getDefaultTempGear() : ConfigStore.DEFAULT_TEMP_GEAR;
            int defFan = configStore != null ? configStore.getDefaultFanLevel() : ConfigStore.DEFAULT_FAN_LEVEL;
            int defWind = configStore != null ? configStore.getDefaultWindMode() : ConfigStore.DEFAULT_WIND_MODE;
            int defDur = configStore != null
                    ? configStore.getDefaultAcDurationMinutes()
                    : ClimateSchedule.DEFAULT_DURATION_MIN;
            base = ClimateSchedule.createDefault(boundVin, manualAc, defTempC, defGear, defFan, defWind, defDur);
        }
        String tempUnit = activeTempUnit();

        View content = LayoutInflater.from(this).inflate(R.layout.dialog_climate_schedule, null);
        EditText etName = content.findViewById(R.id.etSchedName);
        TimePicker tp = content.findViewById(R.id.tpSchedTime);

        MaterialButton[] dayBtns = {
                content.findViewById(R.id.btnDayMon),
                content.findViewById(R.id.btnDayTue),
                content.findViewById(R.id.btnDayWed),
                content.findViewById(R.id.btnDayThu),
                content.findViewById(R.id.btnDayFri),
                content.findViewById(R.id.btnDaySat),
                content.findViewById(R.id.btnDaySun)
        };
        MaterialButton btnWeekdays = content.findViewById(R.id.btnPresetWeekdays);
        MaterialButton btnEveryDay = content.findViewById(R.id.btnPresetEveryDay);
        MaterialButton btnOnce = content.findViewById(R.id.btnPresetOnce);

        View layoutAutoTemp = content.findViewById(R.id.layoutSchedAutoTemp);
        TextView tvTemp = content.findViewById(R.id.tvSchedTemp);
        MaterialButton btnMinus = content.findViewById(R.id.btnSchedTempMinus);
        MaterialButton btnPlus = content.findViewById(R.id.btnSchedTempPlus);

        View layoutManualAc = content.findViewById(R.id.layoutSchedManualAc);
        TextView tvGear = content.findViewById(R.id.tvSchedGear);
        MaterialButton btnGearMinus = content.findViewById(R.id.btnSchedGearMinus);
        MaterialButton btnGearPlus = content.findViewById(R.id.btnSchedGearPlus);
        TextView tvFan = content.findViewById(R.id.tvSchedFan);
        MaterialButton btnFanMinus = content.findViewById(R.id.btnSchedFanMinus);
        MaterialButton btnFanPlus = content.findViewById(R.id.btnSchedFanPlus);
        MaterialButton btnVentBody = content.findViewById(R.id.btnSchedVentBody);
        MaterialButton btnVentBodyFeet = content.findViewById(R.id.btnSchedVentBodyFeet);
        MaterialButton btnVentFeet = content.findViewById(R.id.btnSchedVentFeet);

        LinearLayout containerZoneChips = content.findViewById(R.id.containerSchedZoneChips);
        TextView tvZoneHint = content.findViewById(R.id.tvSchedZoneHint);
        CheckBox cbSoc = content.findViewById(R.id.cbSchedSocGuard);
        CheckBox cbPlugged = content.findViewById(R.id.cbSchedPluggedOnly);
        CheckBox cbNotify = content.findViewById(R.id.cbSchedNotify);

        etName.setText(base.name);
        tp.setIs24HourView(true);
        tp.setHour(base.hour);
        tp.setMinute(base.minute);

        final int[] maskHolder = {base.daysMask};
        Runnable refreshDays = () -> {
            for (int i = 0; i < 7; i++) {
                styleDayChip(dayBtns[i], (maskHolder[0] & (1 << i)) != 0);
            }
            styleChip(btnWeekdays, maskHolder[0] == ClimateSchedule.MASK_WEEKDAYS);
            styleChip(btnEveryDay, maskHolder[0] == ClimateSchedule.MASK_ALL_DAYS);
            styleChip(btnOnce, maskHolder[0] == 0);
        };
        for (int i = 0; i < 7; i++) {
            final int bit = 1 << i;
            dayBtns[i].setOnClickListener(v -> {
                maskHolder[0] ^= bit;
                refreshDays.run();
            });
        }
        btnWeekdays.setOnClickListener(v -> {
            maskHolder[0] = ClimateSchedule.MASK_WEEKDAYS;
            refreshDays.run();
        });
        btnEveryDay.setOnClickListener(v -> {
            maskHolder[0] = ClimateSchedule.MASK_ALL_DAYS;
            refreshDays.run();
        });
        btnOnce.setOnClickListener(v -> {
            maskHolder[0] = 0;
            refreshDays.run();
        });
        refreshDays.run();

        layoutAutoTemp.setVisibility(manualAc ? View.GONE : View.VISIBLE);
        layoutManualAc.setVisibility(manualAc ? View.VISIBLE : View.GONE);

        final int[] tempHolder = {base.tempC};
        tvTemp.setText(UnitPreferences.formatTemp(tempHolder[0], tempUnit));
        btnMinus.setOnClickListener(v -> {
            tempHolder[0] = Math.max(WatchProtocol.MIN_TEMP_C, tempHolder[0] - 1);
            tvTemp.setText(UnitPreferences.formatTemp(tempHolder[0], tempUnit));
        });
        btnPlus.setOnClickListener(v -> {
            tempHolder[0] = Math.min(WatchProtocol.MAX_TEMP_C, tempHolder[0] + 1);
            tvTemp.setText(UnitPreferences.formatTemp(tempHolder[0], tempUnit));
        });

        final int[] gearHolder = {base.tempGear};
        tvGear.setText(getString(R.string.climate_level_fmt, gearHolder[0]));
        btnGearMinus.setOnClickListener(v -> {
            gearHolder[0] = Math.max(ConfigStore.MIN_TEMP_GEAR, gearHolder[0] - 1);
            tvGear.setText(getString(R.string.climate_level_fmt, gearHolder[0]));
        });
        btnGearPlus.setOnClickListener(v -> {
            gearHolder[0] = Math.min(ConfigStore.MAX_TEMP_GEAR, gearHolder[0] + 1);
            tvGear.setText(getString(R.string.climate_level_fmt, gearHolder[0]));
        });

        final int[] fanHolder = {base.fanLevel};
        tvFan.setText(getString(R.string.climate_level_fmt, fanHolder[0]));
        btnFanMinus.setOnClickListener(v -> {
            fanHolder[0] = Math.max(ConfigStore.MIN_FAN_LEVEL, fanHolder[0] - 1);
            tvFan.setText(getString(R.string.climate_level_fmt, fanHolder[0]));
        });
        btnFanPlus.setOnClickListener(v -> {
            fanHolder[0] = Math.min(ConfigStore.MAX_FAN_LEVEL, fanHolder[0] + 1);
            tvFan.setText(getString(R.string.climate_level_fmt, fanHolder[0]));
        });

        final int[] windHolder = {ClimateSchedule.normalizeWindMode(base.windMode)};
        Runnable refreshWind = () -> {
            styleChip(btnVentBody, windHolder[0] == ConfigStore.WIND_MODE_BODY);
            styleChip(btnVentBodyFeet, windHolder[0] == ConfigStore.WIND_MODE_BODY_FEET);
            styleChip(btnVentFeet, windHolder[0] == ConfigStore.WIND_MODE_FEET);
        };
        btnVentBody.setOnClickListener(v -> {
            windHolder[0] = ConfigStore.WIND_MODE_BODY;
            refreshWind.run();
        });
        btnVentBodyFeet.setOnClickListener(v -> {
            windHolder[0] = ConfigStore.WIND_MODE_BODY_FEET;
            refreshWind.run();
        });
        btnVentFeet.setOnClickListener(v -> {
            windHolder[0] = ConfigStore.WIND_MODE_FEET;
            refreshWind.run();
        });
        refreshWind.run();

        // Direct zone chips (Everywhere · Home · Office · ...)
        final List<GeofenceZone> savedZones = AutomationStore.getZones(this);
        final String[] zoneIdHolder = {base.zoneId != null ? base.zoneId : ""};
        final List<MaterialButton> chipButtons = new ArrayList<>();
        final List<String> chipIds = new ArrayList<>();
        final List<String> chipNames = new ArrayList<>();

        chipIds.add("");
        chipNames.add(getString(R.string.auto_sched_zone_everywhere));
        boolean foundSelected = zoneIdHolder[0].isEmpty();
        for (GeofenceZone z : savedZones) {
            chipIds.add(z.id);
            chipNames.add(z.name);
            if (z.id.equals(zoneIdHolder[0])) foundSelected = true;
        }
        if (!foundSelected) {
            chipIds.add(zoneIdHolder[0]);
            chipNames.add(getString(R.string.auto_zone_missing));
        }

        Runnable refreshZoneChips = () -> {
            for (int i = 0; i < chipButtons.size(); i++) {
                styleChip(chipButtons.get(i), chipIds.get(i).equals(zoneIdHolder[0]));
            }
            if (zoneIdHolder[0].isEmpty()) {
                tvZoneHint.setVisibility(View.GONE);
            } else {
                String zName = getString(R.string.auto_zone_missing);
                for (int i = 0; i < chipIds.size(); i++) {
                    if (chipIds.get(i).equals(zoneIdHolder[0])) {
                        zName = chipNames.get(i);
                        break;
                    }
                }
                tvZoneHint.setText(getString(R.string.auto_sched_zone_hint_fmt, zName));
                tvZoneHint.setVisibility(View.VISIBLE);
            }
        };

        int chipH = Math.round(34 * getResources().getDisplayMetrics().density);
        int chipGap = Math.round(6 * getResources().getDisplayMetrics().density);
        int chipPadH = Math.round(12 * getResources().getDisplayMetrics().density);
        for (int i = 0; i < chipIds.size(); i++) {
            final String id = chipIds.get(i);
            MaterialButton chip = new MaterialButton(
                    this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
            chip.setText(chipNames.get(i));
            chip.setAllCaps(false);
            chip.setTextSize(12f);
            chip.setCornerRadius(Math.round(999 * getResources().getDisplayMetrics().density));
            chip.setInsetTop(0);
            chip.setInsetBottom(0);
            chip.setMinimumWidth(0);
            chip.setMinWidth(0);
            chip.setPadding(chipPadH, 0, chipPadH, 0);
            chip.setStrokeWidth(Math.round(1 * getResources().getDisplayMetrics().density));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, chipH);
            if (i < chipIds.size() - 1) lp.setMarginEnd(chipGap);
            chip.setOnClickListener(v -> {
                zoneIdHolder[0] = id;
                refreshZoneChips.run();
            });
            chipButtons.add(chip);
            containerZoneChips.addView(chip, lp);
        }
        refreshZoneChips.run();

        cbSoc.setChecked(base.minSocPercent > 0);
        cbPlugged.setChecked(base.pluggedInOnly);
        cbNotify.setChecked(base.notifyOnRun);

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(existing != null ? R.string.auto_edit_schedule : R.string.auto_new_schedule_title)
                .setView(content)
                .setNegativeButton(R.string.auto_cancel, null)
                .setPositiveButton(R.string.auto_save, (d, w) -> {
                    ClimateSchedule saved = new ClimateSchedule(
                            base.id,
                            boundVin,
                            etName.getText().toString(),
                            tp.getHour(),
                            tp.getMinute(),
                            maskHolder[0],
                            tempHolder[0],
                            base.durationMinutes,
                            cbSoc.isChecked() ? ClimateSchedule.DEFAULT_MIN_SOC : 0,
                            cbPlugged.isChecked(),
                            cbNotify.isChecked(),
                            true,
                            manualAc,
                            gearHolder[0],
                            fanHolder[0],
                            windHolder[0],
                            zoneIdHolder[0]);
                    AutomationStore.saveSchedule(this, saved);
                    AutomationScheduler.reschedule(this);
                    ensureNotificationPermission();
                    renderAll();
                });

        if (existing != null) {
            builder.setNeutralButton(R.string.auto_delete, (d, w) -> {
                AutomationStore.deleteSchedule(this, existing.id);
                AutomationScheduler.reschedule(this);
                renderAll();
            });
        }
        builder.show();
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void styleChip(MaterialButton btn, boolean selected) {
        if (btn == null) return;
        int bgColor = MaterialColors.getColor(btn,
                selected ? com.google.android.material.R.attr.colorPrimaryContainer
                        : com.google.android.material.R.attr.colorSurfaceContainer);
        int textColor = MaterialColors.getColor(btn,
                selected ? com.google.android.material.R.attr.colorOnPrimaryContainer
                        : com.google.android.material.R.attr.colorOnSurfaceVariant);
        int strokeColor = MaterialColors.getColor(btn,
                selected ? com.google.android.material.R.attr.colorPrimary
                        : com.google.android.material.R.attr.colorOutlineVariant);
        btn.setBackgroundTintList(ColorStateList.valueOf(bgColor));
        btn.setTextColor(textColor);
        btn.setStrokeColor(ColorStateList.valueOf(strokeColor));
        btn.setTypeface(btn.getTypeface(), selected ? Typeface.BOLD : Typeface.NORMAL);
    }

    private static void styleDayChip(MaterialButton btn, boolean selected) {
        if (btn == null) return;
        int bgColor = MaterialColors.getColor(btn,
                selected ? com.google.android.material.R.attr.colorPrimary
                        : com.google.android.material.R.attr.colorSurfaceContainer);
        int textColor = MaterialColors.getColor(btn,
                selected ? com.google.android.material.R.attr.colorOnPrimary
                        : com.google.android.material.R.attr.colorOnSurfaceVariant);
        int strokeColor = MaterialColors.getColor(btn,
                selected ? com.google.android.material.R.attr.colorPrimary
                        : com.google.android.material.R.attr.colorOutlineVariant);
        btn.setBackgroundTintList(ColorStateList.valueOf(bgColor));
        btn.setTextColor(textColor);
        btn.setStrokeColor(ColorStateList.valueOf(strokeColor));
        btn.setTypeface(btn.getTypeface(), selected ? Typeface.BOLD : Typeface.NORMAL);
    }
}
