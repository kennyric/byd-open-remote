package com.bydwatch.companion.lab;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.BydWatchApp;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.VehicleStatusBroadcaster;
import com.bydwatch.companion.model.VehicleMeta;
import com.bydwatch.companion.model.VehicleSummary;
import com.bydwatch.companion.ui.VehicleCarouselView;
import com.bydwatch.companion.ui.VehicleIconStore;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.switchmaterial.SwitchMaterial;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * OverDrive setup & advanced settings.
 *
 * <p>Per-vehicle OverDrive endpoint, device binding, access code, and JWT are scoped strictly
 * to the locally selected vehicle on the carousel. Swiping the carousel does NOT change the
 * global active vehicle or home-screen widgets.
 */
public class AdvancedActivity extends AppCompatActivity {

    public static final String EXTRA_VIN = "overdrive_vin";

    private VehicleCarouselView carousel;
    private TextView tvSelectedVehicle;
    private View cardLegacyImport;
    private TextView tvLegacySummary;
    private View btnLegacyImport;
    private View btnLegacyDismiss;

    private SwitchMaterial switchHideUrl;
    private SwitchMaterial switchMicrogMaps;
    private SwitchMaterial switchShowWatchBridgeMenu;
    private SwitchMaterial switchShowOverdriveMenu;
    private RadioGroup rgControlsVisibility;
    private EditText etBase;
    private RadioGroup rgTop;
    private RadioGroup rgMore;
    private RadioGroup rgLiveViewMode;
    private View layoutMore;
    private MaterialButton btnLoadAll;
    private EditText etManual;
    private TextView tvPreview;
    private TextView tvOverdriveStatus;
    private View btnOverdriveLogin;
    private View btnOverdriveRetry;
    private TextView tvAccessDetail;
    private EditText etAccessCode;
    private MaterialButton btnAccessConnect;
    private MaterialButton btnAccessDisconnect;
    private View btnAccessUnlink;
    private EditText etSessionTtl;
    private EditText etBatteryCapacity;
    private ConfigStore configStore;
    private int statusGeneration;

    private final List<VehicleSummary> vehicles = new ArrayList<>();
    private String selectedVin = "";
    private final Map<Integer, String> morePaths = new HashMap<>();
    private boolean binding;

    public static Intent intent(Context context, String vin) {
        Intent intent = new Intent(context, AdvancedActivity.class);
        if (vin != null && !vin.trim().isEmpty()) {
            intent.putExtra(EXTRA_VIN, OverdriveSession.normalizeVin(vin));
        }
        return intent;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        if (BuildConfig.DEMO_BUILD) {
            super.onCreate(savedInstanceState);
            finish();
            return;
        }
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_advanced);

        configStore = resolveConfigStore();
        carousel = findViewById(R.id.layoutAdvCarCarousel);
        tvSelectedVehicle = findViewById(R.id.tvAdvSelectedVehicle);
        cardLegacyImport = findViewById(R.id.cardAdvLegacyImport);
        tvLegacySummary = findViewById(R.id.tvAdvLegacySummary);
        btnLegacyImport = findViewById(R.id.btnAdvLegacyImport);
        btnLegacyDismiss = findViewById(R.id.btnAdvLegacyDismiss);

        switchHideUrl = findViewById(R.id.switchAdvHideUrlBar);
        switchMicrogMaps = findViewById(R.id.switchAdvMicrogMaps);
        switchShowWatchBridgeMenu = findViewById(R.id.switchAdvShowWatchBridgeMenu);
        switchShowOverdriveMenu = findViewById(R.id.switchAdvShowOverdriveMenu);
        rgControlsVisibility = findViewById(R.id.rgAdvControlsVisibility);
        etBase = findViewById(R.id.etAdvBaseUrl);
        rgTop = findViewById(R.id.rgAdvTopPages);
        rgMore = findViewById(R.id.rgAdvMorePages);
        rgLiveViewMode = findViewById(R.id.rgAdvLiveViewMode);
        layoutMore = findViewById(R.id.layoutAdvMorePages);
        btnLoadAll = findViewById(R.id.btnAdvLoadAll);
        etManual = findViewById(R.id.etAdvManualUrl);
        tvPreview = findViewById(R.id.tvAdvPreview);
        tvOverdriveStatus = findViewById(R.id.tvAdvOverdriveStatus);
        btnOverdriveLogin = findViewById(R.id.btnAdvOverdriveLogin);
        btnOverdriveRetry = findViewById(R.id.btnAdvOverdriveRetry);
        if (btnOverdriveRetry != null) {
            btnOverdriveRetry.setOnClickListener(v -> refreshOverdriveStatus());
        }
        View guide = findViewById(R.id.btnAdvOverdriveGuide);
        if (guide != null) {
            guide.setOnClickListener(v -> openOverdriveGuide());
        }

        ImageButton back = findViewById(R.id.btnAdvBack);
        if (back != null) back.setOnClickListener(v -> finish());
        View reset = findViewById(R.id.btnAdvReset);
        if (reset != null) reset.setOnClickListener(v -> resetForm());
        View save = findViewById(R.id.btnAdvSave);
        if (save != null) save.setOnClickListener(v -> save());
        if (btnOverdriveLogin != null) {
            btnOverdriveLogin.setOnClickListener(v -> {
                if (!selectedVin.isEmpty()) {
                    startActivity(CarWebActivity.intent(this, selectedVin, "/", null));
                }
            });
        }
        tvAccessDetail = findViewById(R.id.tvAdvAccessDetail);
        etAccessCode = findViewById(R.id.etAdvAccessCode);
        btnAccessConnect = findViewById(R.id.btnAdvAccessConnect);
        btnAccessDisconnect = findViewById(R.id.btnAdvAccessDisconnect);
        btnAccessUnlink = findViewById(R.id.btnAdvAccessUnlink);
        if (btnAccessConnect != null) {
            btnAccessConnect.setOnClickListener(v -> connectAccess());
        }
        if (btnAccessDisconnect != null) {
            btnAccessDisconnect.setOnClickListener(v -> disconnectAccess());
        }
        if (btnAccessUnlink != null) {
            btnAccessUnlink.setOnClickListener(v -> unlinkAccess());
        }
        if (btnLegacyImport != null) {
            btnLegacyImport.setOnClickListener(v -> confirmLegacyImport());
        }
        if (btnLegacyDismiss != null) {
            btnLegacyDismiss.setOnClickListener(v -> {
                OverdriveLegacy.dismiss(this);
                renderLegacyCard();
            });
        }

        etSessionTtl = findViewById(R.id.etAdvSessionTtl);
        etBatteryCapacity = findViewById(R.id.etAdvBatteryCapacity);

        initVehicles();
        setupCarousel();
        populateMorePages();
        bindListeners();
        loadFromPrefs();
        renderLegacyCard();
        updatePreview();
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderLegacyCard();
        refreshOverdriveStatus();
    }

    private void initVehicles() {
        vehicles.clear();
        if (configStore != null) {
            List<VehicleSummary> stored = configStore.getVehicles();
            if (stored != null) vehicles.addAll(stored);
            if (vehicles.isEmpty() && configStore.getVin() != null
                    && !configStore.getVin().trim().isEmpty()) {
                vehicles.add(new VehicleSummary(
                        OverdriveSession.normalizeVin(configStore.getVin()),
                        configStore.getVehicleName(), "", ""));
            }
        }
        String extraVin = OverdriveSession.normalizeVin(getIntent().getStringExtra(EXTRA_VIN));
        String activeVin = configStore != null
                ? OverdriveSession.normalizeVin(configStore.getVin()) : "";
        if (!extraVin.isEmpty() && containsVin(extraVin)) {
            selectedVin = extraVin;
        } else if (!activeVin.isEmpty() && containsVin(activeVin)) {
            selectedVin = activeVin;
        } else if (!vehicles.isEmpty() && vehicles.get(0) != null) {
            selectedVin = OverdriveSession.normalizeVin(vehicles.get(0).vin);
        } else {
            selectedVin = !extraVin.isEmpty() ? extraVin : activeVin;
        }
    }

    private boolean containsVin(String vin) {
        for (VehicleSummary car : vehicles) {
            if (car != null && OverdriveSession.normalizeVin(car.vin).equals(vin)) return true;
        }
        return false;
    }

    private void setupCarousel() {
        if (carousel == null) return;
        carousel.setShowSwitchButton(false);
        carousel.setSelectOnCardClick(true);
        carousel.setSwipeHintDismissed(
                configStore != null && configStore.isVehicleSwipeHintDismissed());
        carousel.setOnVehicleSelectedListener(vin -> {
            String next = OverdriveSession.normalizeVin(vin);
            if (next.isEmpty() || next.equals(selectedVin)) return false;
            // Local selection ONLY: never change global active VIN or widgets.
            selectedVin = next;
            statusGeneration++;
            loadVehicleFields();
            renderLegacyCard();
            updatePreview();
            refreshOverdriveStatus();
            return true;
        });
        carousel.setCardBinder((car, photo, emoji, name, meta) -> {
            name.setText(displayNameFor(car.vin));
            meta.setText(getString(R.string.charging_car_meta_fmt, VehicleMeta.maskVin(car.vin)));
            String path = configStore != null ? configStore.getVehicleIconPhoto(car.vin) : "";
            Bitmap iconBitmap = path != null && !path.isEmpty()
                    ? VehicleIconStore.loadPhoto(path) : null;
            if (iconBitmap != null) {
                photo.setImageBitmap(iconBitmap);
                photo.setVisibility(View.VISIBLE);
                emoji.setVisibility(View.GONE);
            } else {
                photo.setVisibility(View.GONE);
                String stored = configStore != null
                        ? configStore.getVehicleIconEmoji(car.vin) : "";
                emoji.setText(VehicleIconStore.emojiOrDefault(stored));
                emoji.setVisibility(View.VISIBLE);
            }
        });
        renderCarousel();
    }

    private void renderCarousel() {
        if (carousel != null) {
            carousel.setCars(vehicles, selectedVin);
            carousel.setVisibility(VehicleCarouselView.showCarousel(vehicles.size())
                    ? View.VISIBLE : View.GONE);
        }
        if (tvSelectedVehicle != null) {
            if (selectedVin.isEmpty()) {
                tvSelectedVehicle.setText(R.string.advanced_overdrive_no_vehicle);
                tvSelectedVehicle.setVisibility(View.VISIBLE);
            } else if (!VehicleCarouselView.showCarousel(vehicles.size())) {
                tvSelectedVehicle.setText(getString(R.string.advanced_overdrive_vehicle_label)
                        + ": " + displayNameFor(selectedVin)
                        + " (" + VehicleMeta.maskVin(selectedVin) + ")");
                tvSelectedVehicle.setVisibility(View.VISIBLE);
            } else {
                tvSelectedVehicle.setVisibility(View.GONE);
            }
        }
    }

    private String displayNameFor(String vin) {
        String key = OverdriveSession.normalizeVin(vin);
        if (configStore != null) {
            String custom = configStore.getVehicleCustomName(key);
            if (custom != null && !custom.trim().isEmpty()) return custom.trim();
            for (VehicleSummary car : vehicles) {
                if (car != null && OverdriveSession.normalizeVin(car.vin).equals(key)) {
                    return VehicleSummary.formatDisplayModel(car.watchShortLabel());
                }
            }
        }
        return VehicleMeta.maskVin(key);
    }

    private void renderLegacyCard() {
        if (cardLegacyImport == null) return;
        OverdriveLegacy.LegacySnapshot snapshot = OverdriveLegacy.inspect(this, configStore);
        if (snapshot == null || !OverdriveLegacy.hasRecoverable(this, configStore)) {
            cardLegacyImport.setVisibility(View.GONE);
            return;
        }
        cardLegacyImport.setVisibility(View.VISIBLE);
        if (tvLegacySummary != null) {
            String unknown = getString(R.string.advanced_legacy_unknown);
            tvLegacySummary.setText(getString(R.string.advanced_legacy_summary,
                    snapshot.origin.isEmpty() ? unknown : snapshot.origin,
                    snapshot.deviceId.isEmpty() ? unknown : snapshot.deviceId,
                    getString(snapshot.hasAccessCode
                            ? R.string.advanced_legacy_yes : R.string.advanced_legacy_no),
                    getString(snapshot.hasJwt
                            ? R.string.advanced_legacy_yes : R.string.advanced_legacy_no)));
        }
        if (btnLegacyImport != null) {
            btnLegacyImport.setEnabled(!selectedVin.isEmpty());
        }
    }

    private void confirmLegacyImport() {
        if (selectedVin.isEmpty()) {
            Toast.makeText(this, R.string.advanced_overdrive_no_vehicle, Toast.LENGTH_SHORT).show();
            return;
        }
        OverdriveLegacy.LegacySnapshot snapshot = OverdriveLegacy.inspect(this, configStore);
        if (snapshot == null) {
            renderLegacyCard();
            return;
        }
        String unknown = getString(R.string.advanced_legacy_unknown);
        final String targetVin = selectedVin;
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.advanced_legacy_confirm_title)
                .setMessage(getString(R.string.advanced_legacy_confirm_message,
                        displayNameFor(targetVin),
                        VehicleMeta.maskVin(targetVin),
                        snapshot.origin.isEmpty() ? unknown : snapshot.origin,
                        snapshot.deviceId.isEmpty() ? unknown : snapshot.deviceId))
                .setNegativeButton(R.string.charging_cancel, null)
                .setPositiveButton(R.string.advanced_confirm_action, (dialog, which) -> {
                    OverdriveSession.BindResult result =
                            OverdriveLegacy.importToVin(this, configStore, targetVin);
                    if (!result.ok()) {
                        showBindError(result);
                        return;
                    }
                    Toast.makeText(this, R.string.advanced_legacy_imported, Toast.LENGTH_SHORT).show();
                    loadVehicleFields();
                    renderLegacyCard();
                    updatePreview();
                    refreshOverdriveStatus();
                })
                .show();
    }

    private void refreshOverdriveStatus() {
        final String targetVin = selectedVin;
        final String base = OverdriveSession.baseUrl(this, targetVin);
        final long revision = OverdriveSession.revision(targetVin);
        final int generation = ++statusGeneration;

        if (tvOverdriveStatus != null) {
            if (targetVin.isEmpty()) {
                tvOverdriveStatus.setText(R.string.advanced_overdrive_no_vehicle);
                tvOverdriveStatus.setTextColor(ContextCompat.getColor(this, R.color.text_muted));
            } else if (OverdriveSession.isBindingAmbiguous(this, targetVin)) {
                tvOverdriveStatus.setText(R.string.advanced_overdrive_ambiguous);
                tvOverdriveStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_rose));
            } else if (!OverdriveSession.isAccountValid(this, targetVin)) {
                tvOverdriveStatus.setText(R.string.advanced_overdrive_account_changed);
                tvOverdriveStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_amber));
            } else {
                tvOverdriveStatus.setText(R.string.advanced_overdrive_checking);
                tvOverdriveStatus.setTextColor(ContextCompat.getColor(this, R.color.text_muted));
            }
        }
        if (btnOverdriveLogin != null) btnOverdriveLogin.setVisibility(View.GONE);
        if (btnOverdriveRetry != null) btnOverdriveRetry.setVisibility(View.GONE);
        renderAccessDetail();

        if (targetVin.isEmpty()
                || OverdriveSession.isBindingAmbiguous(this, targetVin)
                || !OverdriveSession.isAccountValid(this, targetVin)) {
            return;
        }

        final Context app = getApplicationContext();
        OverdriveWork.run(() -> {
            String liveDeviceId = !base.trim().isEmpty() ? OverdriveClient.deviceId(base) : null;
            boolean reachable = liveDeviceId != null;
            String boundDevice = OverdriveSession.deviceId(app, targetVin);
            boolean deviceMatches = boundDevice == null || liveDeviceId == null
                    || boundDevice.equalsIgnoreCase(liveDeviceId);
            boolean hasSession = reachable && deviceMatches
                    && OverdriveSession.hasJwt(app, targetVin, System.currentTimeMillis());
            runOnUiThread(() -> {
                if (generation != statusGeneration
                        || !targetVin.equals(selectedVin)
                        || revision != OverdriveSession.revision(targetVin)) {
                    return;
                }
                renderOverdriveStatus(reachable, hasSession, deviceMatches);
            });
        });
    }

    private void renderOverdriveStatus(boolean reachable, boolean hasSession, boolean deviceMatches) {
        if (tvOverdriveStatus == null) return;
        if (!reachable) {
            tvOverdriveStatus.setText(R.string.advanced_overdrive_unreachable);
            tvOverdriveStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_rose));
            if (btnOverdriveLogin != null) btnOverdriveLogin.setVisibility(View.GONE);
            if (btnOverdriveRetry != null) btnOverdriveRetry.setVisibility(View.VISIBLE);
            return;
        }
        if (!deviceMatches) {
            tvOverdriveStatus.setText(R.string.charging_od_device_mismatch);
            tvOverdriveStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_rose));
            if (btnOverdriveLogin != null) btnOverdriveLogin.setVisibility(View.GONE);
            if (btnOverdriveRetry != null) btnOverdriveRetry.setVisibility(View.VISIBLE);
            return;
        }
        if (hasSession) {
            tvOverdriveStatus.setText(R.string.advanced_overdrive_connected);
            tvOverdriveStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald));
            if (btnOverdriveLogin != null) btnOverdriveLogin.setVisibility(View.GONE);
            if (btnOverdriveRetry != null) btnOverdriveRetry.setVisibility(View.GONE);
            return;
        }
        tvOverdriveStatus.setText(R.string.advanced_overdrive_login_needed);
        tvOverdriveStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_amber));
        if (btnOverdriveLogin != null) btnOverdriveLogin.setVisibility(View.VISIBLE);
        if (btnOverdriveRetry != null) btnOverdriveRetry.setVisibility(View.VISIBLE);
    }

    private void renderAccessDetail() {
        if (tvAccessDetail == null) return;
        if (selectedVin.isEmpty()) {
            tvAccessDetail.setText(R.string.advanced_overdrive_no_vehicle);
            if (btnAccessConnect != null) btnAccessConnect.setEnabled(false);
            if (btnAccessDisconnect != null) btnAccessDisconnect.setEnabled(false);
            if (btnAccessUnlink != null) btnAccessUnlink.setEnabled(false);
            return;
        }
        if (btnAccessConnect != null) btnAccessConnect.setEnabled(true);
        OverdriveSession.Record rec = OverdriveSession.record(this, selectedVin);
        String device = rec != null ? rec.deviceId : "";
        boolean hasOrigin = rec != null && !rec.origin.isEmpty();
        boolean hasCreds = OverdriveSession.hasAccessCode(this, selectedVin)
                || OverdriveSession.hasJwt(this, selectedVin, System.currentTimeMillis());

        if (OverdriveSession.isBindingAmbiguous(this, selectedVin)) {
            tvAccessDetail.setText(R.string.advanced_overdrive_ambiguous);
        } else if (device == null || device.isEmpty()) {
            tvAccessDetail.setText(R.string.advanced_access_detail_none);
        } else if (rec.ownerAttested) {
            tvAccessDetail.setText(getString(R.string.advanced_overdrive_owner_attested, device));
        } else {
            tvAccessDetail.setText(getString(R.string.overdrive_access_device, device));
        }
        if (etAccessCode != null && etAccessCode.getText().length() == 0) {
            etAccessCode.setHint(OverdriveSession.hasAccessCode(this, selectedVin)
                    ? R.string.advanced_access_code_saved : R.string.advanced_access_code_label);
        }
        if (btnAccessDisconnect != null) {
            btnAccessDisconnect.setEnabled(hasCreds || !device.isEmpty());
        }
        if (btnAccessUnlink != null) {
            btnAccessUnlink.setEnabled(hasOrigin || hasCreds || !device.isEmpty());
        }
        if (btnAccessConnect != null) {
            btnAccessConnect.setText(
                    OverdriveSession.hasJwt(this, selectedVin, System.currentTimeMillis())
                            ? R.string.advanced_access_reconnect : R.string.advanced_access_connect);
        }
    }

    /** Probe the configured address, confirm owner-attested device link, and exchange code for JWT. */
    private void connectAccess() {
        if (selectedVin.isEmpty()) {
            Toast.makeText(this, R.string.advanced_overdrive_no_vehicle, Toast.LENGTH_SHORT).show();
            return;
        }
        String code = etAccessCode != null ? etAccessCode.getText().toString().trim() : "";
        if (code.isEmpty()) {
            String saved = OverdriveSession.accessCode(this, selectedVin);
            if (saved != null) code = saved;
        }
        if (!OverdriveSession.isPlausibleAccessCode(code)) {
            Toast.makeText(this, R.string.advanced_access_code_invalid, Toast.LENGTH_SHORT).show();
            return;
        }
        final String rawBase = etBase != null ? etBase.getText().toString().trim() : "";
        final String nextOrigin = CarWebUrl.origin(rawBase);
        if (nextOrigin.isEmpty()) {
            Toast.makeText(this, R.string.advanced_invalid_address, Toast.LENGTH_SHORT).show();
            return;
        }
        String originConflict = OverdriveSession.conflictingVinForOrigin(
                this, selectedVin, nextOrigin);
        if (originConflict != null) {
            Toast.makeText(this, getString(R.string.advanced_overdrive_conflict_origin,
                    VehicleMeta.maskVin(originConflict)), Toast.LENGTH_LONG).show();
            return;
        }

        final String targetVin = selectedVin;
        final String existingOrigin = OverdriveSession.origin(this, targetVin);
        final String existingDevice = OverdriveSession.deviceId(this, targetVin);
        final String finalCode = code;
        final String selectedPage = selectedPage();

        if (!existingOrigin.isEmpty() && !existingOrigin.equalsIgnoreCase(nextOrigin)) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.advanced_confirm_origin_title)
                    .setMessage(getString(R.string.advanced_confirm_origin_message,
                            displayNameFor(targetVin), VehicleMeta.maskVin(targetVin),
                            existingOrigin, nextOrigin))
                    .setNegativeButton(R.string.charging_cancel, null)
                    .setPositiveButton(R.string.advanced_confirm_action, (d, w) ->
                            probeAndConnect(targetVin, rawBase, nextOrigin, selectedPage,
                                    finalCode, ""))
                    .show();
            return;
        }
        probeAndConnect(targetVin, rawBase, nextOrigin, selectedPage, finalCode,
                existingDevice != null ? existingDevice : "");
    }

    private void probeAndConnect(String targetVin, String rawBase, String nextOrigin,
                                 String defaultPage, String accessCode, String existingDevice) {
        if (btnAccessConnect != null) btnAccessConnect.setEnabled(false);
        if (tvAccessDetail != null) tvAccessDetail.setText(R.string.advanced_access_connecting);
        final int generation = ++statusGeneration;

        OverdriveWork.run(() -> {
            String liveDeviceId = OverdriveClient.deviceId(nextOrigin);
            runOnUiThread(() -> {
                if (generation != statusGeneration || !targetVin.equals(selectedVin)) return;
                if (btnAccessConnect != null) btnAccessConnect.setEnabled(true);
                if (liveDeviceId == null) {
                    renderAccessDetail();
                    Toast.makeText(this, R.string.advanced_overdrive_unreachable,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                String conflict = OverdriveSession.conflictingVinForDevice(
                        this, targetVin, liveDeviceId);
                if (conflict != null) {
                    renderAccessDetail();
                    Toast.makeText(this, getString(R.string.advanced_overdrive_conflict_device,
                            VehicleMeta.maskVin(conflict)), Toast.LENGTH_LONG).show();
                    return;
                }
                boolean deviceChanged = !existingDevice.isEmpty()
                        && !existingDevice.equalsIgnoreCase(liveDeviceId);
                int titleRes = deviceChanged
                        ? R.string.advanced_confirm_device_title
                        : R.string.advanced_confirm_connect_title;
                String msg = deviceChanged
                        ? getString(R.string.advanced_confirm_device_message,
                                displayNameFor(targetVin), VehicleMeta.maskVin(targetVin),
                                existingDevice, nextOrigin, liveDeviceId)
                        : getString(R.string.advanced_confirm_connect_message,
                                displayNameFor(targetVin), VehicleMeta.maskVin(targetVin),
                                nextOrigin, liveDeviceId);

                new MaterialAlertDialogBuilder(this)
                        .setTitle(titleRes)
                        .setMessage(msg)
                        .setNegativeButton(R.string.charging_cancel, (d, w) -> renderAccessDetail())
                        .setPositiveButton(R.string.advanced_confirm_action, (d, w) ->
                                finishLogin(targetVin, rawBase, nextOrigin, defaultPage,
                                        liveDeviceId, accessCode))
                        .show();
            });
        });
    }

    private void finishLogin(String targetVin, String rawBase, String nextOrigin,
                             String defaultPage, String liveDeviceId, String accessCode) {
        if (!targetVin.equals(selectedVin)) return;
        OverdriveSession.BindResult endpointResult =
                OverdriveSession.saveEndpoint(this, targetVin, rawBase, defaultPage);
        if (!endpointResult.ok()) {
            showBindError(endpointResult);
            return;
        }
        final long revision = OverdriveSession.revision(targetVin);
        final int generation = ++statusGeneration;
        if (btnAccessConnect != null) btnAccessConnect.setEnabled(false);
        if (tvAccessDetail != null) tvAccessDetail.setText(R.string.advanced_access_connecting);

        final Context app = getApplicationContext();
        OverdriveWork.run(() -> {
            OverdriveClient.Outcome<String> outcome =
                    OverdriveClient.login(nextOrigin, liveDeviceId, accessCode);
            runOnUiThread(() -> {
                if (generation != statusGeneration
                        || !targetVin.equals(selectedVin)
                        || revision != OverdriveSession.revision(targetVin)) {
                    return;
                }
                if (btnAccessConnect != null) btnAccessConnect.setEnabled(true);
                if (!outcome.ok() || outcome.value == null) {
                    renderAccessDetail();
                    Toast.makeText(app, outcome.error != null ? outcome.error
                                    : getString(R.string.overdrive_controls_error_generic),
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                OverdriveSession.BindResult saved = OverdriveSession.saveCredentials(
                        app, targetVin, liveDeviceId, accessCode,
                        outcome.value, 30L * 24 * 60 * 60, System.currentTimeMillis());
                if (!saved.ok()) {
                    showBindError(saved);
                    renderAccessDetail();
                    return;
                }
                if (etAccessCode != null) etAccessCode.setText("");
                renderAccessDetail();
                Toast.makeText(this, R.string.overdrive_access_connected, Toast.LENGTH_SHORT).show();
                refreshOverdriveStatus();
            });
        });
    }

    private void disconnectAccess() {
        if (selectedVin.isEmpty()) return;
        OverdriveSession.disconnect(this, selectedVin);
        if (etAccessCode != null) {
            etAccessCode.setText("");
            etAccessCode.setHint(R.string.advanced_access_code_label);
        }
        Toast.makeText(this, R.string.overdrive_access_disconnected, Toast.LENGTH_SHORT).show();
        refreshOverdriveStatus();
    }

    private void unlinkAccess() {
        if (selectedVin.isEmpty()) return;
        OverdriveSession.unlink(this, selectedVin);
        if (etAccessCode != null) {
            etAccessCode.setText("");
            etAccessCode.setHint(R.string.advanced_access_code_label);
        }
        loadVehicleFields();
        updatePreview();
        Toast.makeText(this, R.string.advanced_overdrive_unlinked, Toast.LENGTH_SHORT).show();
        refreshOverdriveStatus();
    }

    private void showBindError(OverdriveSession.BindResult result) {
        if (result.error == OverdriveSession.BindError.DUPLICATE_ORIGIN) {
            Toast.makeText(this, getString(R.string.advanced_overdrive_conflict_origin,
                    VehicleMeta.maskVin(result.conflictingVin)), Toast.LENGTH_LONG).show();
        } else if (result.error == OverdriveSession.BindError.DUPLICATE_DEVICE) {
            Toast.makeText(this, getString(R.string.advanced_overdrive_conflict_device,
                    VehicleMeta.maskVin(result.conflictingVin)), Toast.LENGTH_LONG).show();
        } else if (result.error == OverdriveSession.BindError.INVALID_VIN) {
            Toast.makeText(this, R.string.advanced_overdrive_no_vehicle, Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, R.string.advanced_invalid_address, Toast.LENGTH_SHORT).show();
        }
    }

    private void populateMorePages() {
        for (OverdrivePages.Page page : OverdrivePages.morePages()) {
            RadioButton button = new RadioButton(this);
            button.setId(View.generateViewId());
            button.setText(page.label);
            button.setTextColor(MaterialColors.getColor(button,
                    com.google.android.material.R.attr.colorOnSurface,
                    ContextCompat.getColor(this, R.color.text_primary)));
            rgMore.addView(button);
            morePaths.put(button.getId(), page.path);
        }
    }

    private void bindListeners() {
        if (btnLoadAll != null) {
            btnLoadAll.setOnClickListener(v -> {
                boolean show = layoutMore.getVisibility() != View.VISIBLE;
                layoutMore.setVisibility(show ? View.VISIBLE : View.GONE);
                btnLoadAll.setText(show ? R.string.advanced_show_top5 : R.string.advanced_load_all);
            });
        }

        rgTop.setOnCheckedChangeListener((group, checkedId) -> {
            if (binding || checkedId == -1) return;
            binding = true;
            rgMore.clearCheck();
            etManual.setText("");
            binding = false;
            updatePreview();
        });

        rgMore.setOnCheckedChangeListener((group, checkedId) -> {
            if (binding || checkedId == -1) return;
            binding = true;
            rgTop.clearCheck();
            etManual.setText("");
            binding = false;
            updatePreview();
        });

        etManual.addTextChangedListener(new SimpleTextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                if (binding) return;
                if (s != null && s.toString().trim().length() > 0) {
                    binding = true;
                    rgTop.clearCheck();
                    rgMore.clearCheck();
                    binding = false;
                }
                updatePreview();
            }
        });

        etBase.addTextChangedListener(new SimpleTextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                updatePreview();
            }
        });
    }

    private void loadFromPrefs() {
        binding = true;
        switchHideUrl.setChecked(CarWebPrefs.hideUrlBar(this));
        if (switchShowWatchBridgeMenu != null) {
            switchShowWatchBridgeMenu.setChecked(configStore != null
                    && configStore.isShowWatchBridgeMenu());
        }
        if (switchShowOverdriveMenu != null) {
            switchShowOverdriveMenu.setChecked(configStore != null
                    && configStore.isShowOverdriveMenu());
        }
        if (switchMicrogMaps != null) {
            switchMicrogMaps.setChecked(configStore != null
                    && VehicleStatusBroadcaster.MICROG_TARGET_PACKAGE.equals(
                            configStore.getVehicleStatusTargetPackage()));
        }
        checkControlsVisibility(CarWebPrefs.overdriveControlsVisibility(this));
        checkDefaultLiveView(CarWebPrefs.defaultLiveView(this));
        if (etSessionTtl != null) {
            etSessionTtl.setText(String.valueOf(configStore != null
                    ? configStore.getSessionTtlMinutes()
                    : ConfigStore.DEFAULT_SESSION_TTL_MINUTES));
        }
        if (etBatteryCapacity != null) {
            etBatteryCapacity.setText(formatBatteryCapacity(
                    configStore != null ? configStore.getBatteryCapacityKwh() : 0f));
        }
        binding = false;
        loadVehicleFields();
    }

    private void loadVehicleFields() {
        binding = true;
        etBase.setText(OverdriveSession.entryUrl(this, selectedVin));
        if (etAccessCode != null) etAccessCode.setText("");
        rgTop.clearCheck();
        rgMore.clearCheck();
        etManual.setText("");

        String page = OverdriveSession.defaultPage(this, selectedVin);
        int topId = topIdForPath(page);
        if (topId != 0) {
            rgTop.check(topId);
        } else if (!"/".equals(page)) {
            Integer moreId = null;
            for (Map.Entry<Integer, String> entry : morePaths.entrySet()) {
                if (entry.getValue().equals(page)) {
                    moreId = entry.getKey();
                    break;
                }
            }
            if (moreId != null) {
                layoutMore.setVisibility(View.VISIBLE);
                btnLoadAll.setText(R.string.advanced_show_top5);
                rgMore.check(moreId);
            } else if (page != null && !page.isEmpty()) {
                etManual.setText(page);
            }
        }
        binding = false;
        renderAccessDetail();
    }

    private void resetForm() {
        binding = true;
        switchHideUrl.setChecked(true);
        if (switchMicrogMaps != null) switchMicrogMaps.setChecked(false);
        if (switchShowWatchBridgeMenu != null) switchShowWatchBridgeMenu.setChecked(false);
        if (switchShowOverdriveMenu != null) switchShowOverdriveMenu.setChecked(false);
        checkControlsVisibility(CarWebPrefs.CONTROLS_HIDDEN);
        checkDefaultLiveView(CarWebPrefs.LIVE_VIEW_GRID);
        if (etSessionTtl != null) {
            etSessionTtl.setText(String.valueOf(ConfigStore.DEFAULT_SESSION_TTL_MINUTES));
        }
        if (etBatteryCapacity != null) etBatteryCapacity.setText("");
        etBase.setText("");
        rgTop.clearCheck();
        rgMore.clearCheck();
        etManual.setText("");
        rgTop.check(R.id.rbAdvVehicleControl);
        binding = false;
        updatePreview();
    }

    private void save() {
        String rawBase = etBase.getText().toString().trim();
        String nextOrigin = CarWebUrl.origin(rawBase);
        if (!rawBase.isEmpty() && nextOrigin.isEmpty()) {
            Toast.makeText(this, R.string.advanced_invalid_address, Toast.LENGTH_SHORT).show();
            return;
        }
        String page = selectedPage();
        int ttlMinutes;
        try {
            ttlMinutes = Integer.parseInt(etSessionTtl != null
                    ? etSessionTtl.getText().toString().trim() : "");
        } catch (NumberFormatException invalid) {
            ttlMinutes = -1;
        }
        if (ttlMinutes < ConfigStore.MIN_SESSION_TTL_MINUTES
                || ttlMinutes > ConfigStore.MAX_SESSION_TTL_MINUTES) {
            Toast.makeText(this, R.string.advanced_session_ttl_invalid, Toast.LENGTH_SHORT).show();
            return;
        }
        float capacityKwh = 0f;
        if (etBatteryCapacity != null) {
            capacityKwh = parseBatteryCapacity(etBatteryCapacity.getText().toString());
            if (capacityKwh < 0f) {
                Toast.makeText(this, R.string.advanced_battery_capacity_invalid,
                        Toast.LENGTH_SHORT).show();
                return;
            }
        }

        if (!selectedVin.isEmpty() && !nextOrigin.isEmpty()) {
            String conflict = OverdriveSession.conflictingVinForOrigin(
                    this, selectedVin, nextOrigin);
            if (conflict != null) {
                Toast.makeText(this, getString(R.string.advanced_overdrive_conflict_origin,
                        VehicleMeta.maskVin(conflict)), Toast.LENGTH_LONG).show();
                return;
            }
        }

        final float finalCapacity = capacityKwh;
        final int finalTtl = ttlMinutes;
        String oldOrigin = !selectedVin.isEmpty() ? OverdriveSession.origin(this, selectedVin) : "";
        if (!selectedVin.isEmpty() && !oldOrigin.isEmpty()
                && !oldOrigin.equalsIgnoreCase(nextOrigin)) {
            final String targetVin = selectedVin;
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.advanced_confirm_origin_title)
                    .setMessage(getString(R.string.advanced_confirm_origin_message,
                            displayNameFor(targetVin), VehicleMeta.maskVin(targetVin),
                            oldOrigin, nextOrigin.isEmpty() ? "—" : nextOrigin))
                    .setNegativeButton(R.string.charging_cancel, null)
                    .setPositiveButton(R.string.advanced_confirm_action, (d, w) ->
                            persistAndFinish(finalTtl, finalCapacity, targetVin, rawBase, page))
                    .show();
            return;
        }
        persistAndFinish(finalTtl, finalCapacity, selectedVin, rawBase, page);
    }

    private void persistAndFinish(int ttlMinutes, float capacityKwh,
                                  String targetVin, String rawBase, String page) {
        CarWebPrefs.setHideUrlBar(this, switchHideUrl.isChecked());
        CarWebPrefs.setOverdriveControlsVisibility(this, selectedControlsVisibility());
        CarWebPrefs.setDefaultLiveView(this, selectedDefaultLiveView());
        if (configStore != null) {
            configStore.setSessionTtlMinutes(ttlMinutes);
            configStore.setBatteryCapacityKwh(capacityKwh);
            configStore.setShowWatchBridgeMenu(switchShowWatchBridgeMenu != null
                    && switchShowWatchBridgeMenu.isChecked());
            configStore.setShowOverdriveMenu(switchShowOverdriveMenu != null
                    && switchShowOverdriveMenu.isChecked());
            configStore.setVehicleStatusTargetPackage(switchMicrogMaps != null
                    && switchMicrogMaps.isChecked()
                    ? VehicleStatusBroadcaster.MICROG_TARGET_PACKAGE
                    : VehicleStatusBroadcaster.DEFAULT_TARGET_PACKAGE);
        }
        if (targetVin != null && !targetVin.isEmpty()) {
            OverdriveSession.BindResult result =
                    OverdriveSession.saveEndpoint(this, targetVin, rawBase, page);
            if (!result.ok()) {
                showBindError(result);
                return;
            }
        }
        finish();
    }

    private void openOverdriveGuide() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse(getString(R.string.overdrive_guide_url))));
        } catch (RuntimeException unavailable) {
            Toast.makeText(this, R.string.advanced_overdrive_guide_failed,
                    Toast.LENGTH_SHORT).show();
        }
    }

    private ConfigStore resolveConfigStore() {
        try {
            BydWatchApp app = BydWatchApp.getInstance();
            return app != null ? app.getConfigStore() : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private void checkControlsVisibility(String visibility) {
        if (rgControlsVisibility == null) return;
        int id;
        if (CarWebPrefs.CONTROLS_ALWAYS.equals(visibility)) {
            id = R.id.rbAdvControlsAlways;
        } else if (CarWebPrefs.CONTROLS_CONNECTED.equals(visibility)) {
            id = R.id.rbAdvControlsConnected;
        } else {
            id = R.id.rbAdvControlsHidden;
        }
        rgControlsVisibility.check(id);
    }

    private String selectedControlsVisibility() {
        if (rgControlsVisibility == null) return CarWebPrefs.CONTROLS_HIDDEN;
        int id = rgControlsVisibility.getCheckedRadioButtonId();
        if (id == R.id.rbAdvControlsAlways) return CarWebPrefs.CONTROLS_ALWAYS;
        if (id == R.id.rbAdvControlsConnected) return CarWebPrefs.CONTROLS_CONNECTED;
        return CarWebPrefs.CONTROLS_HIDDEN;
    }

    private void checkDefaultLiveView(String mode) {
        if (rgLiveViewMode == null) return;
        rgLiveViewMode.check(CarWebPrefs.LIVE_VIEW_FULL.equals(mode)
                ? R.id.rbAdvLiveViewFull : R.id.rbAdvLiveViewGrid);
    }

    private String selectedDefaultLiveView() {
        if (rgLiveViewMode == null) return CarWebPrefs.LIVE_VIEW_GRID;
        return rgLiveViewMode.getCheckedRadioButtonId() == R.id.rbAdvLiveViewFull
                ? CarWebPrefs.LIVE_VIEW_FULL : CarWebPrefs.LIVE_VIEW_GRID;
    }

    private String selectedPage() {
        String manual = etManual.getText().toString().trim();
        if (!manual.isEmpty()) return manual;
        int topId = rgTop.getCheckedRadioButtonId();
        if (topId != 0) {
            String path = pathForTopId(topId);
            if (path != null) return path;
        }
        int moreId = rgMore.getCheckedRadioButtonId();
        if (moreId != 0) {
            String path = morePaths.get(moreId);
            if (path != null) return path;
        }
        return OverdriveSession.DEFAULT_PAGE;
    }

    private void updatePreview() {
        if (tvPreview == null) return;
        String base = CarWebUrl.normalize(etBase.getText().toString());
        String resolved = CarWebUrl.entry(base, selectedPage());
        tvPreview.setText(resolved.isEmpty()
                ? getString(R.string.advanced_preview_empty) : resolved);
    }

    private int topIdForPath(String path) {
        if ("/vehicle-control.html".equals(path)) return R.id.rbAdvVehicleControl;
        if ("/events.html".equals(path)) return R.id.rbAdvEvents;
        if ("/charging.html".equals(path)) return R.id.rbAdvCharging;
        if ("/trips.html".equals(path)) return R.id.rbAdvTrips;
        if ("/live-view.html".equals(path)) return R.id.rbAdvLiveView;
        return 0;
    }

    private String pathForTopId(int id) {
        if (id == R.id.rbAdvVehicleControl) return "/vehicle-control.html";
        if (id == R.id.rbAdvEvents) return "/events.html";
        if (id == R.id.rbAdvCharging) return "/charging.html";
        if (id == R.id.rbAdvTrips) return "/trips.html";
        if (id == R.id.rbAdvLiveView) return "/live-view.html";
        return null;
    }

    /** 0 for blank (unset), -1 for a value outside the plausible pack range. */
    private static float parseBatteryCapacity(String raw) {
        String clean = raw == null ? "" : raw.trim().replace(',', '.');
        if (clean.isEmpty()) return 0f;
        try {
            float kwh = Float.parseFloat(clean);
            return Float.isFinite(kwh) && kwh >= 1f && kwh <= 200f ? kwh : -1f;
        } catch (NumberFormatException invalid) {
            return -1f;
        }
    }

    private static String formatBatteryCapacity(float kwh) {
        if (kwh <= 0f) return "";
        if (Math.abs(kwh - Math.round(kwh)) < 0.005f) {
            return String.valueOf(Math.round(kwh));
        }
        return String.format(java.util.Locale.US, "%.2f", kwh)
                .replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private abstract static class SimpleTextWatcher implements TextWatcher {
        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {}
    }
}
