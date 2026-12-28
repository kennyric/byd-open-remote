package com.bydwatch.companion.automation;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PointF;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.bydwatch.companion.R;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.ui.MapLibreMapSurface;
import com.bydwatch.companion.ui.VehicleLocationHelper;
import com.bydwatch.companion.ui.WidgetSyncJobService;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.slider.Slider;
import com.google.android.material.switchmaterial.SwitchMaterial;

import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapView;
import org.maplibre.android.maps.Style;
import org.maplibre.android.style.layers.CircleLayer;
import org.maplibre.android.style.layers.FillLayer;
import org.maplibre.android.style.layers.LineLayer;
import org.maplibre.android.style.layers.Property;
import org.maplibre.android.style.layers.PropertyFactory;
import org.maplibre.android.style.sources.GeoJsonSource;
import org.maplibre.geojson.Point;
import org.maplibre.geojson.Polygon;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Interactive 2-step MapLibre geofence editor:
 * <ol>
 *   <li>Search a place or pan the map under the drop pin with a live radius ring.</li>
 *   <li>Name the zone (Home / Office / Charger presets) and configure Arrival, Leave, and
 *       Plug-in reminders while the map stays visible above the sheet.</li>
 * </ol>
 */
public class GeofencePickerActivity extends AppCompatActivity {

    public static final String EXTRA_ZONE_ID = "picker_zone_id";
    public static final String EXTRA_FOCUS_SEARCH = "picker_focus_search";
    public static final String EXTRA_CAR_LAT = "picker_car_lat";
    public static final String EXTRA_CAR_LNG = "picker_car_lng";

    private static final String STYLE_URL = "https://tiles.openfreemap.org/styles/bright";
    private static final String ZONE_SOURCE_ID = "byd-geofence-preview-source";
    private static final String ZONE_FILL_LAYER_ID = "byd-geofence-preview-fill";
    private static final String ZONE_LINE_LAYER_ID = "byd-geofence-preview-line";
    private static final String ZONE_PIN_SOURCE_ID = "byd-geofence-pin-source";
    private static final String ZONE_PIN_LAYER_ID = "byd-geofence-pin-layer";
    private static final int REQ_MY_LOCATION = 4301;
    private static final int REQ_POST_NOTIF = 4302;
    private static final long SEARCH_DEBOUNCE_MS = 600L;
    private static final double DEFAULT_LAT = -6.2000;
    private static final double DEFAULT_LNG = 106.8167;

    private MapView mapView;
    @Nullable
    private MapLibreMap map;
    private boolean styleLoaded;
    @Nullable
    private GeoJsonSource zoneSource;
    @Nullable
    private GeoJsonSource zonePinSource;
    @Nullable
    private FillLayer zoneFillLayer;
    @Nullable
    private LineLayer zoneLineLayer;
    @Nullable
    private CircleLayer zonePinLayer;

    private View pinOverlay;
    private View overlayCircle;
    private View overlayDot;
    private int lastCircleDiameterPx = -1;
    private View topContainer;
    private View chipMovePin;
    private View fabsContainer;
    private View bottomSheet;
    private View sheetLocation;
    private View sheetRules;

    private EditText etSearch;
    private ProgressBar pbSearch;
    private View btnClearSearch;
    private View cardResults;
    private LinearLayout containerResults;
    private TextView tvAddress;
    private Slider sliderRadius;
    private View chipRadius;
    private TextView tvRadiusValue;

    private TextView tvRulesHeader;
    private EditText etZoneName;
    private SwitchMaterial swArrive;
    private SwitchMaterial swLeave;
    private SwitchMaterial swPlugIn;
    private View layoutPlugIn;
    private TextView tvPlugInHint;
    private Slider sliderPlugInSoc;
    private View chipPlugInSoc;
    private TextView tvPlugInSocVal;
    private View btnDelete;

    @Nullable
    private GeofenceZone editingZone;
    private double selectedLat = DEFAULT_LAT;
    private double selectedLng = DEFAULT_LNG;
    private int selectedRadius = GeofenceZone.DEFAULT_RADIUS_METERS;
    private String suggestedPlaceName = "";
    private boolean hasCarLocation;
    private double carLat;
    private double carLng;
    private boolean ignoreNextSearchChange;
    private boolean onRulesStep;
    private boolean focusSearchOnStart;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService searchExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "byd-geofence-search");
        t.setDaemon(true);
        return t;
    });
    private final AtomicInteger searchSeq = new AtomicInteger(0);
    private final AtomicInteger geocodeSeq = new AtomicInteger(0);
    private final Runnable pendingSearch = this::runSearchNow;
    private final Runnable pendingReverseGeocode = this::resolveCenterAddress;

    public static Intent intentForNew(Context context,
                                      boolean focusSearch,
                                      @Nullable Double carLat,
                                      @Nullable Double carLng) {
        Intent intent = new Intent(context, GeofencePickerActivity.class);
        intent.putExtra(EXTRA_FOCUS_SEARCH, focusSearch);
        if (VehicleStatus.isValidCoordinates(carLat, carLng)) {
            intent.putExtra(EXTRA_CAR_LAT, carLat);
            intent.putExtra(EXTRA_CAR_LNG, carLng);
        }
        return intent;
    }

    public static Intent intentForEdit(Context context,
                                       String zoneId,
                                       @Nullable Double carLat,
                                       @Nullable Double carLng) {
        Intent intent = new Intent(context, GeofencePickerActivity.class);
        if (zoneId != null && !zoneId.trim().isEmpty()) {
            intent.putExtra(EXTRA_ZONE_ID, zoneId.trim());
        }
        if (VehicleStatus.isValidCoordinates(carLat, carLng)) {
            intent.putExtra(EXTRA_CAR_LAT, carLat);
            intent.putExtra(EXTRA_CAR_LNG, carLng);
        }
        return intent;
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        MapLibreMapSurface.initialize(this);
        setContentView(R.layout.activity_geofence_picker);

        Intent data = getIntent();
        if (data != null) {
            focusSearchOnStart = data.getBooleanExtra(EXTRA_FOCUS_SEARCH, false);
            if (data.hasExtra(EXTRA_CAR_LAT) && data.hasExtra(EXTRA_CAR_LNG)) {
                double cLat = data.getDoubleExtra(EXTRA_CAR_LAT, Double.NaN);
                double cLng = data.getDoubleExtra(EXTRA_CAR_LNG, Double.NaN);
                if (VehicleStatus.isValidCoordinates(cLat, cLng)) {
                    hasCarLocation = true;
                    carLat = cLat;
                    carLng = cLng;
                }
            }
            String zoneId = data.getStringExtra(EXTRA_ZONE_ID);
            if (zoneId != null && !zoneId.trim().isEmpty()) {
                editingZone = AutomationStore.getZoneById(this, zoneId.trim());
            }
        }

        if (editingZone != null) {
            selectedLat = editingZone.latitude;
            selectedLng = editingZone.longitude;
            selectedRadius = editingZone.radiusMeters;
        } else if (hasCarLocation) {
            selectedLat = carLat;
            selectedLng = carLng;
        }

        mapView = findViewById(R.id.pickerMapView);
        pinOverlay = findViewById(R.id.pickerPinOverlay);
        overlayCircle = findViewById(R.id.pickerOverlayCircle);
        overlayDot = findViewById(R.id.pickerOverlayDot);
        topContainer = findViewById(R.id.pickerTopContainer);
        chipMovePin = findViewById(R.id.chipPickerMovePin);
        fabsContainer = findViewById(R.id.pickerFabs);
        bottomSheet = findViewById(R.id.pickerBottomSheet);
        sheetLocation = findViewById(R.id.pickerSheetLocation);
        sheetRules = findViewById(R.id.pickerSheetRules);

        etSearch = findViewById(R.id.etPickerSearch);
        pbSearch = findViewById(R.id.pbPickerSearch);
        btnClearSearch = findViewById(R.id.btnPickerClearSearch);
        cardResults = findViewById(R.id.cardPickerResults);
        containerResults = findViewById(R.id.containerPickerResults);
        tvAddress = findViewById(R.id.tvPickerAddress);
        sliderRadius = findViewById(R.id.sliderPickerRadius);
        chipRadius = findViewById(R.id.chipPickerRadius);
        tvRadiusValue = findViewById(R.id.tvPickerRadiusValue);

        tvRulesHeader = findViewById(R.id.tvPickerRulesHeader);
        etZoneName = findViewById(R.id.etPickerZoneName);
        swArrive = findViewById(R.id.switchPickerArrive);
        swLeave = findViewById(R.id.switchPickerLeave);
        swPlugIn = findViewById(R.id.switchPickerPlugIn);
        layoutPlugIn = findViewById(R.id.layoutPickerPlugInControls);
        tvPlugInHint = findViewById(R.id.tvPickerPlugInHint);
        sliderPlugInSoc = findViewById(R.id.sliderPickerPlugInSoc);
        chipPlugInSoc = findViewById(R.id.chipPickerPlugInSoc);
        tvPlugInSocVal = findViewById(R.id.tvPickerPlugInSocValue);
        btnDelete = findViewById(R.id.btnPickerDelete);

        findViewById(R.id.btnPickerBack).setOnClickListener(v -> finish());
        chipMovePin.setOnClickListener(v -> setStep(false));
        View cardCarLoc = findViewById(R.id.cardPickerCarLoc);
        cardCarLoc.setVisibility(hasCarLocation ? View.VISIBLE : View.GONE);
        findViewById(R.id.btnPickerCarLoc).setOnClickListener(v -> {
            if (hasCarLocation) flyTo(carLat, carLng, zoomForRadius(selectedRadius));
        });
        findViewById(R.id.btnPickerMyLoc).setOnClickListener(v -> requestAndCenterOnMyLocation());
        findViewById(R.id.btnPickerNext).setOnClickListener(v -> {
            capturePinCoordinates();
            hideResults();
            hideKeyboard();
            if (etZoneName.getText().toString().trim().isEmpty() && !suggestedPlaceName.isEmpty()) {
                etZoneName.setText(suggestedPlaceName);
            }
            setStep(true);
        });
        findViewById(R.id.btnPickerSave).setOnClickListener(v -> saveZoneAndFinish());
        btnDelete.setOnClickListener(v -> deleteZoneAndFinish());

        findViewById(R.id.btnPresetHome).setOnClickListener(v ->
                etZoneName.setText(R.string.auto_zone_preset_home));
        findViewById(R.id.btnPresetOffice).setOnClickListener(v ->
                etZoneName.setText(R.string.auto_zone_preset_office));
        findViewById(R.id.btnPresetCharger).setOnClickListener(v ->
                etZoneName.setText(R.string.auto_zone_preset_charger));

        sliderRadius.setValue(selectedRadius);
        tvRadiusValue.setText(selectedRadius + " m");
        sliderRadius.addOnChangeListener((s, value, fromUser) -> {
            selectedRadius = Math.round(value);
            tvRadiusValue.setText(selectedRadius + " m");
            updateOverlayCircleSize();
        });
        chipRadius.setOnClickListener(v -> showNumberDialog(
                getString(R.string.auto_zone_radius_label),
                selectedRadius,
                GeofenceZone.MIN_RADIUS_METERS,
                GeofenceZone.MAX_RADIUS_METERS,
                " m",
                val -> {
                    selectedRadius = val;
                    sliderRadius.setValue(val);
                    tvRadiusValue.setText(val + " m");
                    updateOverlayCircleSize();
                }));

        boolean initArrive = editingZone == null || editingZone.notifyOnArrive;
        boolean initLeave = editingZone == null || editingZone.notifyOnLeave;
        boolean initPlugIn = editingZone != null && editingZone.plugInReminderEnabled;
        int initSoc = editingZone != null
                ? editingZone.plugInMinSocPercent : GeofenceZone.DEFAULT_PLUGIN_SOC;

        tvRulesHeader.setText(editingZone != null
                ? R.string.auto_zone_edit_title : R.string.auto_zone_new_title);
        if (editingZone != null) {
            etZoneName.setText(editingZone.name);
        }
        btnDelete.setVisibility(editingZone != null ? View.VISIBLE : View.GONE);
        swArrive.setChecked(initArrive);
        swLeave.setChecked(initLeave);
        swPlugIn.setChecked(initPlugIn);
        sliderPlugInSoc.setValue(GeofenceZone.clampPlugInSoc(initSoc));
        tvPlugInSocVal.setText(initSoc + "%");
        tvPlugInHint.setText(getString(R.string.auto_zone_plugin_hint_fmt, initSoc));
        layoutPlugIn.setVisibility(initPlugIn ? View.VISIBLE : View.GONE);

        swPlugIn.setOnCheckedChangeListener((b, checked) ->
                layoutPlugIn.setVisibility(checked ? View.VISIBLE : View.GONE));
        sliderPlugInSoc.addOnChangeListener((s, value, fromUser) -> {
            int pct = Math.round(value);
            tvPlugInSocVal.setText(pct + "%");
            tvPlugInHint.setText(getString(R.string.auto_zone_plugin_hint_fmt, pct));
        });
        chipPlugInSoc.setOnClickListener(v -> showNumberDialog(
                getString(R.string.auto_zone_plug_in_reminder),
                Math.round(sliderPlugInSoc.getValue()),
                GeofenceZone.MIN_PLUGIN_SOC,
                GeofenceZone.MAX_PLUGIN_SOC,
                "%",
                val -> {
                    sliderPlugInSoc.setValue(val);
                    tvPlugInSocVal.setText(val + "%");
                    tvPlugInHint.setText(getString(R.string.auto_zone_plugin_hint_fmt, val));
                }));

        setupSearch();
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (onRulesStep) {
                    setStep(false);
                } else {
                    finish();
                }
            }
        });

        setStep(false);

        mapView.onCreate(savedInstanceState);
        mapView.getMapAsync(this::onMapReady);
        mapView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncOverlayPadding());
        bottomSheet.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> syncOverlayPadding());

        if (focusSearchOnStart) {
            handler.postDelayed(() -> {
                if (isFinishing() || isDestroyed()) return;
                etSearch.requestFocus();
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(etSearch, InputMethodManager.SHOW_IMPLICIT);
            }, 250L);
        }
    }

    private void setStep(boolean rulesStep) {
        onRulesStep = rulesStep;
        sheetLocation.setVisibility(rulesStep ? View.GONE : View.VISIBLE);
        sheetRules.setVisibility(rulesStep ? View.VISIBLE : View.GONE);
        topContainer.setVisibility(rulesStep ? View.GONE : View.VISIBLE);
        chipMovePin.setVisibility(rulesStep ? View.VISIBLE : View.GONE);
        fabsContainer.setVisibility(rulesStep ? View.GONE : View.VISIBLE);
        pinOverlay.setVisibility(rulesStep ? View.GONE : View.VISIBLE);
        setMapZoneLayersVisible(rulesStep);

        bottomSheet.post(() -> {
            syncOverlayPadding();
            if (rulesStep) {
                redrawStaticMapZone();
                if (map != null && styleLoaded) {
                    map.animateCamera(CameraUpdateFactory.newCameraPosition(
                            new CameraPosition.Builder()
                                    .target(new LatLng(selectedLat, selectedLng))
                                    .zoom(zoomForRadius(selectedRadius))
                                    .bearing(0)
                                    .tilt(0)
                                    .build()), 350);
                }
            } else {
                if (map != null && styleLoaded) {
                    map.moveCamera(CameraUpdateFactory.newCameraPosition(
                            new CameraPosition.Builder()
                                    .target(new LatLng(selectedLat, selectedLng))
                                    .zoom(zoomForRadius(selectedRadius))
                                    .bearing(0)
                                    .tilt(0)
                                    .build()));
                }
                updateOverlayCircleSize();
            }
        });
    }

    private void onMapReady(MapLibreMap ready) {
        map = ready;
        ready.getUiSettings().setCompassEnabled(false);
        ready.getUiSettings().setLogoEnabled(false);
        ready.getUiSettings().setAttributionEnabled(true);
        syncOverlayPadding();

        ready.setStyle(new Style.Builder().fromUri(STYLE_URL), style -> {
            zoneSource = new GeoJsonSource(ZONE_SOURCE_ID);
            zonePinSource = new GeoJsonSource(ZONE_PIN_SOURCE_ID);
            style.addSource(zoneSource);
            style.addSource(zonePinSource);
            zoneFillLayer = new FillLayer(ZONE_FILL_LAYER_ID, ZONE_SOURCE_ID)
                    .withProperties(
                            PropertyFactory.fillColor(Color.parseColor("#00A876")),
                            PropertyFactory.fillOpacity(0.18f));
            zoneLineLayer = new LineLayer(ZONE_LINE_LAYER_ID, ZONE_SOURCE_ID)
                    .withProperties(
                            PropertyFactory.lineColor(Color.parseColor("#008962")),
                            PropertyFactory.lineWidth(2.2f),
                            PropertyFactory.lineOpacity(0.85f));
            zonePinLayer = new CircleLayer(ZONE_PIN_LAYER_ID, ZONE_PIN_SOURCE_ID)
                    .withProperties(
                            PropertyFactory.circleRadius(7f),
                            PropertyFactory.circleColor(Color.parseColor("#00A876")),
                            PropertyFactory.circleStrokeWidth(2.5f),
                            PropertyFactory.circleStrokeColor(Color.WHITE));
            style.addLayer(zoneFillLayer);
            style.addLayer(zoneLineLayer);
            style.addLayer(zonePinLayer);
            setMapZoneLayersVisible(onRulesStep);
            styleLoaded = true;

            ready.moveCamera(CameraUpdateFactory.newCameraPosition(
                    new CameraPosition.Builder()
                            .target(new LatLng(selectedLat, selectedLng))
                            .zoom(zoomForRadius(selectedRadius))
                            .bearing(0)
                            .tilt(0)
                            .build()));
            updateOverlayCircleSize();
            scheduleReverseGeocode();
        });

        ready.addOnCameraMoveListener(() -> {
            if (map == null || !styleLoaded || onRulesStep) return;
            updateOverlayCircleSize();
        });
        ready.addOnCameraIdleListener(() -> {
            if (map == null || !styleLoaded || onRulesStep) return;
            capturePinCoordinates();
            updateOverlayCircleSize();
            scheduleReverseGeocode();
        });
        ready.addOnMapClickListener(point -> {
            if (onRulesStep) return false;
            hideResults();
            hideKeyboard();
            if (VehicleStatus.isValidCoordinates(point.getLatitude(), point.getLongitude())) {
                flyTo(point.getLatitude(), point.getLongitude(),
                        Math.max(ready.getCameraPosition().zoom, zoomForRadius(selectedRadius)));
            }
            return true;
        });
    }

    private void syncOverlayPadding() {
        int topPx = Math.round((onRulesStep ? 52 : 62) * getResources().getDisplayMetrics().density);
        int bottomPx = bottomSheet != null ? bottomSheet.getHeight() : 0;
        if (pinOverlay != null) {
            pinOverlay.setPadding(0, topPx, 0, bottomPx);
        }
        if (map != null && bottomPx > 0) {
            map.setPadding(0, topPx, 0, bottomPx);
        }
    }

    private void capturePinCoordinates() {
        if (map == null || !styleLoaded || overlayDot == null || mapView == null) return;
        int[] mapLoc = new int[2];
        int[] dotLoc = new int[2];
        mapView.getLocationOnScreen(mapLoc);
        overlayDot.getLocationOnScreen(dotLoc);
        float px = (dotLoc[0] - mapLoc[0]) + overlayDot.getWidth() / 2f;
        float py = (dotLoc[1] - mapLoc[1]) + overlayDot.getHeight() / 2f;
        if (px <= 0f && py <= 0f) return;
        LatLng exact = map.getProjection().fromScreenLocation(new PointF(px, py));
        if (exact != null && VehicleStatus.isValidCoordinates(exact.getLatitude(), exact.getLongitude())) {
            selectedLat = exact.getLatitude();
            selectedLng = exact.getLongitude();
        }
    }

    private void updateOverlayCircleSize() {
        if (overlayCircle == null || map == null || !styleLoaded) return;
        CameraPosition pos = map.getCameraPosition();
        if (pos == null) return;
        LatLng center = pos.target != null ? pos.target : new LatLng(selectedLat, selectedLng);
        double degLat = selectedRadius / 111_320d;
        PointF pCenter = map.getProjection().toScreenLocation(center);
        PointF pEdge = map.getProjection().toScreenLocation(
                new LatLng(center.getLatitude() + degLat, center.getLongitude()));
        int diameterPx = (int) Math.round(Math.hypot(pEdge.x - pCenter.x, pEdge.y - pCenter.y) * 2d);
        if (diameterPx <= 0 || !Double.isFinite(diameterPx)) return;
        int clamped = Math.max(24, Math.min(2000, diameterPx));
        if (Math.abs(clamped - lastCircleDiameterPx) < 1) return;
        lastCircleDiameterPx = clamped;
        android.view.ViewGroup.LayoutParams lp = overlayCircle.getLayoutParams();
        lp.width = clamped;
        lp.height = clamped;
        overlayCircle.setLayoutParams(lp);
    }

    private void setMapZoneLayersVisible(boolean visible) {
        String vis = visible ? Property.VISIBLE : Property.NONE;
        if (zoneFillLayer != null) zoneFillLayer.setProperties(PropertyFactory.visibility(vis));
        if (zoneLineLayer != null) zoneLineLayer.setProperties(PropertyFactory.visibility(vis));
        if (zonePinLayer != null) zonePinLayer.setProperties(PropertyFactory.visibility(vis));
    }

    private void redrawStaticMapZone() {
        if (!styleLoaded || zoneSource == null || zonePinSource == null) return;
        double[][] ring = GeofenceGeocoder.circleLngLatRing(selectedLat, selectedLng, selectedRadius, 64);
        List<Point> points = new ArrayList<>(ring.length);
        for (double[] pair : ring) {
            points.add(Point.fromLngLat(pair[0], pair[1]));
        }
        zoneSource.setGeoJson(Polygon.fromLngLats(Collections.singletonList(points)));
        zonePinSource.setGeoJson(Point.fromLngLat(selectedLng, selectedLat));
    }

    private void flyTo(double lat, double lng, double zoom) {
        selectedLat = lat;
        selectedLng = lng;
        if (map != null && styleLoaded) {
            map.animateCamera(CameraUpdateFactory.newCameraPosition(
                    new CameraPosition.Builder()
                            .target(new LatLng(lat, lng))
                            .zoom(zoom)
                            .bearing(0)
                            .tilt(0)
                            .build()), 550);
        }
        updateOverlayCircleSize();
    }

    private static double zoomForRadius(int radiusMeters) {
        if (radiusMeters <= 120) return 16.5;
        if (radiusMeters <= 250) return 15.6;
        if (radiusMeters <= 500) return 14.6;
        if (radiusMeters <= 1000) return 13.6;
        return 12.6;
    }

    private void scheduleReverseGeocode() {
        handler.removeCallbacks(pendingReverseGeocode);
        handler.postDelayed(pendingReverseGeocode, 350L);
    }

    private void resolveCenterAddress() {
        final int seq = geocodeSeq.incrementAndGet();
        final double lat = selectedLat;
        final double lng = selectedLng;
        VehicleLocationHelper.resolveStreetName(this, lat, lng, street -> runOnUiThread(() -> {
            if (seq != geocodeSeq.get() || isFinishing() || isDestroyed()) return;
            if (street != null && !street.trim().isEmpty()) {
                tvAddress.setText(street.trim());
            } else {
                tvAddress.setText(String.format(Locale.US, "%.5f, %.5f", lat, lng));
            }
        }));
    }

    private void setupSearch() {
        btnClearSearch.setOnClickListener(v -> {
            etSearch.setText("");
            hideResults();
        });
        etSearch.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                handler.removeCallbacks(pendingSearch);
                runSearchNow();
                hideKeyboard();
                return true;
            }
            return false;
        });
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (ignoreNextSearchChange) return;
                String q = s != null ? s.toString().trim() : "";
                btnClearSearch.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                handler.removeCallbacks(pendingSearch);
                if (q.length() < 3) {
                    hideResults();
                    pbSearch.setVisibility(View.GONE);
                    return;
                }
                handler.postDelayed(pendingSearch, SEARCH_DEBOUNCE_MS);
            }
        });
    }

    private void runSearchNow() {
        String query = etSearch.getText() != null ? etSearch.getText().toString().trim() : "";
        if (query.length() < 2) {
            hideResults();
            return;
        }
        final int seq = searchSeq.incrementAndGet();
        pbSearch.setVisibility(View.VISIBLE);
        String lang = getResources().getConfiguration().getLocales().get(0).getLanguage();
        searchExecutor.execute(() -> {
            List<GeofenceGeocoder.PlaceResult> results = GeofenceGeocoder.search(query, lang);
            runOnUiThread(() -> {
                if (seq != searchSeq.get() || isFinishing() || isDestroyed()) return;
                pbSearch.setVisibility(View.GONE);
                renderSearchResults(results);
            });
        });
    }

    private void renderSearchResults(List<GeofenceGeocoder.PlaceResult> results) {
        containerResults.removeAllViews();
        if (results == null || results.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.auto_picker_no_results);
            empty.setTextColor(ContextCompat.getColor(this, R.color.text_muted));
            empty.setTextSize(12.5f);
            int p = Math.round(14 * getResources().getDisplayMetrics().density);
            empty.setPadding(p, p, p, p);
            containerResults.addView(empty);
            cardResults.setVisibility(View.VISIBLE);
            return;
        }
        for (GeofenceGeocoder.PlaceResult place : results) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackgroundResource(resolveSelectableBg());
            int pH = Math.round(14 * getResources().getDisplayMetrics().density);
            int pV = Math.round(10 * getResources().getDisplayMetrics().density);
            row.setPadding(pH, pV, pH, pV);

            TextView title = new TextView(this);
            title.setText(place.title);
            title.setTextColor(resolveThemeColor(com.google.android.material.R.attr.colorOnSurface));
            title.setTextSize(13.5f);
            title.setTypeface(null, android.graphics.Typeface.BOLD);
            title.setMaxLines(1);
            row.addView(title);

            if (!place.subtitle.isEmpty()) {
                TextView sub = new TextView(this);
                sub.setText(place.subtitle);
                sub.setTextColor(resolveThemeColor(com.google.android.material.R.attr.colorOnSurfaceVariant));
                sub.setTextSize(11.5f);
                sub.setMaxLines(1);
                row.addView(sub);
            }

            row.setOnClickListener(v -> {
                suggestedPlaceName = place.title;
                tvAddress.setText(place.title);
                ignoreNextSearchChange = true;
                etSearch.setText(place.title);
                etSearch.setSelection(place.title.length());
                ignoreNextSearchChange = false;
                btnClearSearch.setVisibility(View.VISIBLE);
                hideResults();
                hideKeyboard();
                flyTo(place.latitude, place.longitude, zoomForRadius(selectedRadius));
            });
            containerResults.addView(row);
        }
        cardResults.setVisibility(View.VISIBLE);
    }

    private void hideResults() {
        cardResults.setVisibility(View.GONE);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && etSearch != null) {
            imm.hideSoftInputFromWindow(etSearch.getWindowToken(), 0);
        }
    }

    private interface IntConsumer {
        void accept(int value);
    }

    private void showNumberDialog(String title, int current, int min, int max,
                                  String unitSuffix, IntConsumer onSaved) {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(current));
        input.setSelection(input.getText().length());
        LinearLayout wrap = new LinearLayout(this);
        int pH = Math.round(24 * getResources().getDisplayMetrics().density);
        int pV = Math.round(8 * getResources().getDisplayMetrics().density);
        wrap.setPadding(pH, pV, pH, 0);
        wrap.addView(input, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        String rangeMsg = getString(R.string.auto_input_range_hint,
                min + unitSuffix, max + unitSuffix);
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(rangeMsg)
                .setView(wrap)
                .setNegativeButton(R.string.auto_cancel, null)
                .setPositiveButton(R.string.auto_save, (d, w) -> {
                    try {
                        int val = Integer.parseInt(input.getText().toString().trim());
                        onSaved.accept(Math.max(min, Math.min(max, val)));
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, R.string.auto_input_invalid, Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private void saveZoneAndFinish() {
        String name = etZoneName.getText().toString().trim();
        if (name.isEmpty()) {
            Toast.makeText(this, R.string.auto_zone_name_required, Toast.LENGTH_SHORT).show();
            etZoneName.requestFocus();
            return;
        }
        GeofenceZone saved = new GeofenceZone(
                editingZone != null ? editingZone.id : null,
                name,
                selectedLat,
                selectedLng,
                selectedRadius,
                swArrive.isChecked(),
                swLeave.isChecked(),
                swPlugIn.isChecked(),
                Math.round(sliderPlugInSoc.getValue()));
        AutomationStore.saveZone(this, saved);
        if (saved.anyAlertEnabled()) {
            WidgetSyncJobService.ensurePeriodicSyncScheduled(this);
        }
        setResult(RESULT_OK);
        finish();
    }

    private void deleteZoneAndFinish() {
        if (editingZone == null) return;
        AutomationStore.deleteZone(this, editingZone.id);
        setResult(RESULT_OK);
        finish();
    }

    private void requestAndCenterOnMyLocation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION},
                    REQ_MY_LOCATION);
            return;
        }
        centerOnMyLocation();
    }

    @SuppressLint("MissingPermission")
    private void centerOnMyLocation() {
        LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (lm == null) return;
        Location best = null;
        for (String provider : new String[]{LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER}) {
            try {
                Location loc = lm.getLastKnownLocation(provider);
                if (loc != null && (best == null || loc.getTime() > best.getTime())) {
                    best = loc;
                }
            } catch (SecurityException ignored) {
            }
        }
        if (best != null && VehicleStatus.isValidCoordinates(best.getLatitude(), best.getLongitude())) {
            flyTo(best.getLatitude(), best.getLongitude(), zoomForRadius(selectedRadius));
        } else {
            Toast.makeText(this, R.string.auto_picker_my_loc_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_MY_LOCATION) return;
        for (int res : grantResults) {
            if (res == PackageManager.PERMISSION_GRANTED) {
                centerOnMyLocation();
                return;
            }
        }
        Toast.makeText(this, R.string.map_my_location_denied, Toast.LENGTH_SHORT).show();
    }

    private int resolveSelectableBg() {
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        return tv.resourceId;
    }

    private int resolveThemeColor(int attr) {
        android.util.TypedValue tv = new android.util.TypedValue();
        return getTheme().resolveAttribute(attr, tv, true) ? tv.data : Color.WHITE;
    }

    @Override protected void onStart() { super.onStart(); if (mapView != null) mapView.onStart(); }
    @Override protected void onResume() { super.onResume(); if (mapView != null) mapView.onResume(); }
    @Override protected void onPause() { if (mapView != null) mapView.onPause(); super.onPause(); }
    @Override protected void onStop() { if (mapView != null) mapView.onStop(); super.onStop(); }
    @Override public void onLowMemory() { super.onLowMemory(); if (mapView != null) mapView.onLowMemory(); }
    @Override protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (mapView != null) mapView.onSaveInstanceState(outState);
    }
    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        searchExecutor.shutdownNow();
        if (mapView != null) mapView.onDestroy();
        super.onDestroy();
    }
}
