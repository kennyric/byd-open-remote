package com.bydwatch.companion.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.BydRepository;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.LocationStore;
import com.bydwatch.companion.model.Freshness;
import com.bydwatch.companion.model.VehicleStatus;

import org.maplibre.android.maps.MapView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The in-app map screen: the default destination of a GPS tap.
 *
 * <p>Google Maps is never removed — it is the second button. All map drawing goes through
 * {@link MapSurface}, so the engine can be swapped without touching this screen's logic.
 */
public class LocationMapActivity extends AppCompatActivity {

    public static final String EXTRA_LAT = "extra_lat";
    public static final String EXTRA_LNG = "extra_lng";
    public static final String EXTRA_LABEL = "extra_label";

    private static final int REQ_MY_LOCATION = 41;
    /** A refresh that never answers must not leave the button dead forever. */
    private static final long REFRESH_WATCHDOG_MS = 25_000L;

    static final float FIT_SIDE_MARGIN_DP = 64f;
    static final float FIT_TOP_MARGIN_DP = 52f;
    static final float FIT_BOTTOM_MARGIN_DP = 52f;

    private MapSurface surface;
    private BydRepository repository;
    private ConfigStore configStore;
    private View debugMapZoomStrip;
    private TextView tvDebugMapZoomLabel;

    private double lat;
    private double lng;
    private String label;
    private Double heading;
    private Long gpsTs;
    private int soc = -1;
    private int rangeKm = -1;
    private boolean charging;

    @Nullable
    private Double myLat;
    @Nullable
    private Double myLng;

    private boolean carLocationFitted;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable refreshWatchdog = this::stopRefreshing;

    private final BydRepository.StatusListener statusListener =
            status -> runOnUiThread(() -> applyStatus(status, false));

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Engine initialisation has to precede inflation: MapView's constructor needs it.
        MapLibreMapSurface.initialize(this);
        setContentView(R.layout.activity_location_map);

        MapView mapView = findViewById(R.id.mapView);
        surface = new MapLibreMapSurface(mapView);
        surface.onCreate(savedInstanceState);
        surface.init();
        mapView.setOnTouchListener(new MapGestures(mapView, surface));

        repository = safeRepository();
        configStore = safeConfigStore();
        debugMapZoomStrip = findViewById(R.id.debugMapZoomStrip);
        tvDebugMapZoomLabel = findViewById(R.id.tvDebugMapZoomLabel);
        if (repository != null) {
            repository.addStatusListener(statusListener);
        }

        resolveLocation(getIntent());
        bindSheet();
        findViewById(R.id.btnMapBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnMapMyLocation).setOnClickListener(v -> showMyLocation());
        View btnRefresh = findViewById(R.id.btnMapRefresh);
        if (btnRefresh != null) btnRefresh.setOnClickListener(v -> refreshFromMap());

        if (hasCarCoordinates(lat, lng)) {
            surface.setCar(lat, lng, heading);
            fitSinglePoint(surface, lat, lng);
            carLocationFitted = true;
        }
        applyViewportPadding();
        if (MapSurface.debugZoomControlsEnabled(BuildConfig.DEBUG)) {
            bindDebugMapZoom();
        } else if (debugMapZoomStrip != null) {
            debugMapZoomStrip.setVisibility(View.GONE);
        }
    }

    /**
     * Frames the camera into the part of the map the user can see, leaving extra margin beyond the
     * top bar, bottom sheet, and screen edges so markers never clip or touch the borders.
     */
    private void applyViewportPadding() {
        updateViewportPadding(true);
    }

    private void updateViewportPadding(boolean refit) {
        View sheet = findViewById(R.id.mapSheet);
        View topBar = findViewById(R.id.mapTopBar);
        if (sheet == null || topBar == null) return;
        sheet.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            int[] padding = computeViewportPadding(
                    topBar.getHeight(), sheet.getHeight(), getResources().getDisplayMetrics().density);
            surface.setViewportPadding(padding[0], padding[1], padding[2], padding[3]);
            if (!refit) return;
            if (myLat != null && myLng != null) {
                fitCarAndMe();
            } else if (hasCarCoordinates(lat, lng)) {
                fitSinglePoint(surface, lat, lng);
            }
        });
    }

    static int[] computeViewportPadding(int topBarHeightPx, int sheetHeightPx, float density) {
        int side = Math.round(FIT_SIDE_MARGIN_DP * density);
        int topExtra = Math.round(FIT_TOP_MARGIN_DP * density);
        int bottomExtra = Math.round(FIT_BOTTOM_MARGIN_DP * density);
        return new int[]{
                side,
                Math.max(0, topBarHeightPx) + topExtra,
                side,
                Math.max(0, sheetHeightPx) + bottomExtra
        };
    }

    @Nullable
    private BydRepository safeRepository() {
        try {
            BydWatchApp app = BydWatchApp.getInstance();
            return app != null ? app.getRepository() : null;
        } catch (Throwable unavailable) {
            // No keystore, no session, or a cold process: the extras are enough to show the map.
            return null;
        }
    }

    @Nullable
    private ConfigStore safeConfigStore() {
        try {
            BydWatchApp app = BydWatchApp.getInstance();
            return app != null ? app.getConfigStore() : null;
        } catch (Throwable unavailable) {
            return null;
        }
    }

    static boolean hasCarCoordinates(double lat, double lng) {
        return VehicleStatus.isValidCoordinates(lat, lng);
    }

    private void resolveLocation(@Nullable Intent intent) {
        lat = intent != null ? intent.getDoubleExtra(EXTRA_LAT, Double.NaN) : Double.NaN;
        lng = intent != null ? intent.getDoubleExtra(EXTRA_LNG, Double.NaN) : Double.NaN;
        label = intent != null ? intent.getStringExtra(EXTRA_LABEL) : null;

        VehicleStatus status = repository != null ? repository.getCachedStatus() : null;
        if (status == null) return;
        if (status.hasLocation()) {
            if (!hasCarCoordinates(lat, lng)) {
                lat = status.latitude;
                lng = status.longitude;
            }
            heading = status.gpsHeading;
            gpsTs = status.gpsTs;
            soc = status.soc;
            rangeKm = status.rangeKm;
            charging = status.isCharging();
            if (label == null || label.trim().isEmpty()) {
                label = configStore != null
                        ? configStore.resolveVehicleDisplayName(
                                status.vin != null && !status.vin.isEmpty() ? status.vin : configStore.getVin(),
                                status.modelName)
                        : status.modelName;
            }
        }
    }

    private void bindSheet() {
        TextView address = findViewById(R.id.tvMapAddress);
        TextView subtitle = findViewById(R.id.tvMapSubtitle);
        TextView battery = findViewById(R.id.tvMapBattery);
        TextView range = findViewById(R.id.tvMapRange);
        TextView rangeLabel = findViewById(R.id.tvMapRangeLabel);
        View btnNavigate = findViewById(R.id.btnMapNavigate);
        View btnGoogle = findViewById(R.id.btnMapGoogle);

        String displayLabel = label != null && !label.trim().isEmpty() ? label.trim() : "BYD";
        boolean hasCoords = hasCarCoordinates(lat, lng);
        if (hasCoords) {
            String cachedStreet = VehicleLocationHelper.getCachedStreetName(lat, lng);
            address.setText(cachedStreet != null
                    ? cachedStreet
                    : VehicleLocationHelper.formatCoordinates(lat, lng));
            subtitle.setText(getString(R.string.map_coordinates_fmt,
                    displayLabel,
                    VehicleLocationHelper.formatCoordinates(lat, lng)));

            if (cachedStreet == null) {
                VehicleLocationHelper.resolveStreetName(this, lat, lng, street ->
                        runOnUiThread(() -> {
                            if (street != null && !street.isEmpty() && !isFinishing() && !isDestroyed()) {
                                address.setText(street);
                                updateViewportPadding(false);
                            }
                        }));
            }
        } else {
            address.setText(R.string.map_no_location);
            subtitle.setText(displayLabel);
        }

        battery.setText(soc >= 0 ? soc + "%" : "—");
        range.setText(rangeKm >= 0 ? rangeKm + " km" : "—");
        rangeLabel.setText(charging ? R.string.map_range_charging : R.string.map_range_label);
        bindFreshness();

        btnNavigate.setEnabled(hasCoords);
        btnNavigate.setAlpha(hasCoords ? 1f : 0.4f);
        btnNavigate.setOnClickListener(hasCoords ? v -> openNavigation() : null);

        btnGoogle.setEnabled(hasCoords);
        btnGoogle.setAlpha(hasCoords ? 1f : 0.4f);
        btnGoogle.setOnClickListener(hasCoords ? v -> {
            if (!hasCarCoordinates(lat, lng)) return;
            startActivity(VehicleLocationHelper.buildWebMapsFallbackIntent(lat, lng));
        } : null);

        findViewById(R.id.btnMapJourneys).setOnClickListener(v ->
                startActivity(new Intent(this, JourneyListActivity.class)));
    }

    /**
     * The newer of the car's GPS fix and the last successful sync. A manual sync keeps the
     * freshness label honest even when the car reports an older (or missing) GPS timestamp.
     */
    static long effectiveSyncSeconds(@Nullable Long gpsTs, long widgetLastSyncMs) {
        long gpsSec = gpsTs != null ? gpsTs : 0L;
        if (gpsSec > 1_000_000_000_000L) gpsSec /= 1000L;
        long syncSec = widgetLastSyncMs / 1000L;
        long effective = Math.max(gpsSec, syncSec);
        return Math.max(0L, effective);
    }

    /** Relative age plus a colour: green under five minutes, amber under an hour, grey after. */
    private void bindFreshness() {
        TextView freshness = findViewById(R.id.tvMapFreshness);
        View dot = findViewById(R.id.dotFreshness);
        long syncMs = 0L;
        try {
            BydWatchApp app = BydWatchApp.getInstance();
            if (app != null && app.getConfigStore() != null) {
                syncMs = app.getConfigStore().getWidgetLastSyncMs();
            }
        } catch (Exception ignored) {
            // No config store yet: the GPS timestamp is still enough to render.
        }
        long displaySec = effectiveSyncSeconds(gpsTs, syncMs);
        int color;
        if (displaySec <= 0L) {
            freshness.setText(R.string.map_synced_unknown);
            color = ContextCompat.getColor(this, R.color.text_muted);
        } else {
            long ageSeconds = Math.max(0L, System.currentTimeMillis() / 1000L - displaySec);
            Freshness age = Freshness.of(ageSeconds);
            switch (age.unit) {
                case NOW:
                    freshness.setText(R.string.map_synced_now);
                    break;
                case MINUTES:
                    freshness.setText(getString(R.string.map_synced_minutes, age.value));
                    break;
                case HOURS:
                    freshness.setText(getString(R.string.map_synced_hours, age.value));
                    break;
                default:
                    freshness.setText(getString(R.string.map_synced_days, age.value));
                    break;
            }
            if (age.isFresh()) {
                color = ContextCompat.getColor(this, R.color.accent_emerald);
            } else if (ageSeconds < 3600L) {
                color = ContextCompat.getColor(this, R.color.accent_amber);
            } else {
                color = ContextCompat.getColor(this, R.color.text_muted);
            }
        }
        if (dot != null && dot.getBackground() != null) {
            dot.getBackground().mutate().setTint(color);
        }
    }

    /** A status arrived from the refresh button or an overall sync elsewhere in the app. */
    private void applyStatus(@Nullable VehicleStatus status, boolean recenterOnCar) {
        if (status == null || !status.hasLocation() || isFinishing() || isDestroyed()) return;
        boolean firstLocation = !carLocationFitted;
        lat = status.latitude;
        lng = status.longitude;
        heading = status.gpsHeading;
        gpsTs = status.gpsTs;
        soc = status.soc;
        rangeKm = status.rangeKm;
        charging = status.isCharging();
        bindSheet();
        try {
            surface.setCar(lat, lng, heading);
            if (firstLocation) {
                if (myLat != null && myLng != null) {
                    fitCarAndMe();
                } else {
                    fitSinglePoint(surface, lat, lng);
                }
                carLocationFitted = true;
            } else if (recenterOnCar) {
                surface.animateTo(lat, lng);
            }
        } catch (RuntimeException mapHiccup) {
            LocationStore.diag("[map] status update failed: " + mapHiccup);
        }
    }

    private void refreshFromMap() {
        if (repository == null) {
            Toast.makeText(this, R.string.map_refresh_no_session, Toast.LENGTH_SHORT).show();
            return;
        }
        startRefreshing();
        repository.refreshFromUi(new BydRepository.RefreshCallback() {
            @Override
            public void onSuccess(VehicleStatus status) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (status != null && status.hasLocation()) {
                        applyStatus(status, true);
                    } else {
                        if (status != null) {
                            soc = status.soc;
                            rangeKm = status.rangeKm;
                            charging = status.isCharging();
                            bindSheet();
                        } else {
                            bindFreshness();
                        }
                    }
                    stopRefreshing();
                });
            }

            @Override
            public void onError(String message) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    stopRefreshing();
                    String text = (message != null && !message.trim().isEmpty())
                            ? message
                            : getString(R.string.map_refresh_no_session);
                    Toast.makeText(LocationMapActivity.this, text, Toast.LENGTH_SHORT).show();
                });
            }
        });
    }

    private void startRefreshing() {
        View button = findViewById(R.id.btnMapRefresh);
        if (button != null) {
            button.setEnabled(false);
            button.setAlpha(0.35f);
        }
        Toast.makeText(this, R.string.map_refresh_running, Toast.LENGTH_SHORT).show();
        ui.removeCallbacks(refreshWatchdog);
        ui.postDelayed(refreshWatchdog, REFRESH_WATCHDOG_MS);
    }

    private void stopRefreshing() {
        ui.removeCallbacks(refreshWatchdog);
        if (isFinishing() || isDestroyed()) return;
        View button = findViewById(R.id.btnMapRefresh);
        if (button != null) {
            button.setEnabled(true);
            button.setAlpha(1f);
        }
    }

    private void showMyLocation() {
        if (!hasLocationPermission()) {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_MY_LOCATION);
            return;
        }
        loadMyLocation(true);
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void loadMyLocation(boolean recenter) {
        LocationManager manager = (LocationManager) getSystemService(LOCATION_SERVICE);
        if (manager == null) return;
        Location best = null;
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            try {
                Location candidate = manager.getLastKnownLocation(provider);
                if (candidate != null && (best == null || candidate.getTime() > best.getTime())) {
                    best = candidate;
                }
            } catch (SecurityException | IllegalArgumentException ignored) {
                // Provider missing or permission revoked between checks.
            }
        }
        if (best == null) {
            Toast.makeText(this, R.string.map_location_waiting, Toast.LENGTH_SHORT).show();
            return;
        }
        myLat = best.getLatitude();
        myLng = best.getLongitude();
        surface.setUserLocation(myLat, myLng);
        if (recenter) fitCarAndMe();
    }

    /**
     * The single-point "where am I" framing: wide enough to identify the area. Route/multi-point
     * framing still goes through {@link MapSurface#fit(List)} and keeps its street-zoom cap.
     */
    static void fitSinglePoint(MapSurface surface, double lat, double lng) {
        fitSinglePoint(surface, lat, lng, MapSurface.LOCATE_ZOOM);
    }

    static void fitSinglePoint(MapSurface surface, double lat, double lng, double zoom) {
        if (surface == null) return;
        surface.fitFocus(Collections.singletonList(new MapSurface.Point(lat, lng)), zoom);
    }

    private void fitCarAndMe() {
        List<MapSurface.Point> points = new ArrayList<>(2);
        if (hasCarCoordinates(lat, lng)) {
            points.add(new MapSurface.Point(lat, lng));
        }
        if (myLat != null && myLng != null) {
            points.add(new MapSurface.Point(myLat, myLng));
        }
        if (!points.isEmpty()) surface.fit(points);
    }

    private void bindDebugMapZoom() {
        if (debugMapZoomStrip == null || configStore == null) return;
        debugMapZoomStrip.setVisibility(View.VISIBLE);
        updateDebugMapZoomLabel();
        View minus = findViewById(R.id.btnDebugMapZoomMinus);
        View plus = findViewById(R.id.btnDebugMapZoomPlus);
        if (minus != null) {
            minus.setOnClickListener(v -> nudgeDebugContextZoom(-MapSurface.DEBUG_ZOOM_STEP));
        }
        if (plus != null) {
            plus.setOnClickListener(v -> nudgeDebugContextZoom(MapSurface.DEBUG_ZOOM_STEP));
        }
    }

    private void updateDebugMapZoomLabel() {
        if (tvDebugMapZoomLabel == null) return;
        tvDebugMapZoomLabel.setText(getString(R.string.debug_zoom_format,
                MapSurface.effectiveContextZoom(configStore)));
    }

    private void nudgeDebugContextZoom(float delta) {
        if (!MapSurface.debugZoomControlsEnabled(BuildConfig.DEBUG) || configStore == null) return;
        float next = MapSurface.clampDebugZoom(
                MapSurface.effectiveContextZoom(configStore) + delta);
        configStore.setDebugContextZoom(next);
        updateDebugMapZoomLabel();
        if (surface != null && (myLat == null || myLng == null)
                && hasCarCoordinates(lat, lng)) {
            fitSinglePoint(surface, lat, lng, next);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_MY_LOCATION) return;
        boolean granted = false;
        for (int result : grantResults) {
            if (result == PackageManager.PERMISSION_GRANTED) granted = true;
        }
        if (granted) {
            loadMyLocation(true);
        } else {
            Toast.makeText(this, R.string.map_my_location_denied, Toast.LENGTH_SHORT).show();
        }
    }

    private void openNavigation() {
        if (!hasCarCoordinates(lat, lng)) return;
        try {
            startActivity(VehicleLocationHelper.buildNavigationChooserIntent(this, lat, lng, label));
        } catch (Exception e) {
            Toast.makeText(this, R.string.nav_no_app_error, Toast.LENGTH_SHORT).show();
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
        bindFreshness();
    }

    @Override
    protected void onPause() {
        if (surface != null) surface.onPause();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(refreshWatchdog);
        if (repository != null) repository.removeStatusListener(statusListener);
        if (surface != null) surface.onDestroy();
        super.onDestroy();
    }
}
