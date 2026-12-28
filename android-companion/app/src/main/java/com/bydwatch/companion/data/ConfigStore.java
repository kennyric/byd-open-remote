package com.bydwatch.companion.data;

import com.bydwatch.companion.model.CustomActionCombo;
import com.bydwatch.companion.model.HomeButtonConfig;
import com.bydwatch.companion.model.UnitPreferences;
import com.bydwatch.companion.model.VehicleSummary;
import com.bydwatch.companion.model.WidgetSlotConfig;

import java.util.Collections;
import java.util.List;

/**
 * Storage interface for BYD user credentials and app configuration.
 */
public interface ConfigStore {

    String getUsername();
    void setUsername(String username);

    String getPassword();
    void setPassword(String password);

    String getPin();
    void setPin(String pin);

    String getVin();
    void setVin(String vin);

    String getRegion();
    void setRegion(String region);

    int getDefaultTempC();
    void setDefaultTempC(int tempC);

    int DEFAULT_TEMP_GEAR = 3;
    int MIN_TEMP_GEAR = 1;
    int MAX_TEMP_GEAR = 9;
    int DEFAULT_FAN_LEVEL = 4;
    int MIN_FAN_LEVEL = 1;
    int MAX_FAN_LEVEL = 7;
    int WIND_MODE_BODY = 1;
    int WIND_MODE_BODY_FEET = 2;
    int WIND_MODE_FEET = 3;
    int DEFAULT_WIND_MODE = WIND_MODE_BODY;
    int DEFAULT_AC_DURATION_MINUTES = 20;
    int[] AC_DURATION_OPTIONS = {10, 15, 20, 25, 30};

    default int getDefaultTempGear() { return DEFAULT_TEMP_GEAR; }
    default void setDefaultTempGear(int gear) {}

    default int getDefaultFanLevel() { return DEFAULT_FAN_LEVEL; }
    default void setDefaultFanLevel(int level) {}

    default int getDefaultWindMode() { return DEFAULT_WIND_MODE; }
    default void setDefaultWindMode(int windMode) {}

    default int getDefaultAcDurationMinutes() { return DEFAULT_AC_DURATION_MINUTES; }
    default void setDefaultAcDurationMinutes(int minutes) {}

    static int normalizeAcDurationMinutes(int minutes) {
        for (int opt : AC_DURATION_OPTIONS) {
            if (opt == minutes) {
                return opt;
            }
        }
        return DEFAULT_AC_DURATION_MINUTES;
    }

    default boolean isManualAcMode() { return false; }
    default void setManualAcMode(boolean manual) {}
    default Boolean getManualAcOverride() { return null; }
    default boolean isDetectedManualAc() { return false; }
    default void setDetectedManualAc(boolean detected) {}

    default Boolean getDetectedManualAcForVin(String vin) { return null; }
    default void setDetectedManualAcForVin(String vin, boolean detected) {}
    default boolean isManualAcModeForVin(String vin) {
        Boolean override = getManualAcOverride();
        if (override != null) return override.booleanValue();
        String clean = vin != null ? vin.trim() : "";
        if (!clean.isEmpty()) {
            Boolean perVin = getDetectedManualAcForVin(clean);
            if (perVin != null) return perVin.booleanValue();
            String active = getVin();
            if (active != null && !active.trim().isEmpty() && !clean.equals(active.trim())) {
                return false;
            }
        }
        return isDetectedManualAc();
    }

    default String getCountryCode() { return ""; }
    default void setCountryCode(String countryCode) {}

    default String getVehicleName() { return VehicleSummary.DEFAULT_MODEL_NAME; }
    default void setVehicleName(String vehicleName) {}

    default String getCustomVehicleName() { return ""; }
    default void setCustomVehicleName(String customVehicleName) {}
    /** Per-vehicle icon override: either an emoji or a saved photo path (empty = default). */
    default String getVehicleIconEmoji(String vin) { return ""; }
    default void setVehicleIconEmoji(String vin, String emoji) {}
    default String getVehicleIconPhoto(String vin) { return ""; }
    default void setVehicleIconPhoto(String vin, String path) {}
    /** Per-car choice between the masked VIN and the fetched plate number under the car name. */
    default boolean isVehicleShowPlate(String vin) { return false; }
    default void setVehicleShowPlate(String vin, boolean showPlate) {}

    /** Manual plate number typed by the user for a car (empty means no override). */
    default String getVehiclePlate(String vin) { return ""; }
    default void setVehiclePlate(String vin, String plate) {}

    /** True once the user has swiped the Controls carousel at least once. */
    default boolean isVehicleSwipeHintDismissed() { return false; }
    default void setVehicleSwipeHintDismissed(boolean dismissed) {}

    /** Vehicle a widget instance is pinned to; empty means "follow the active car". */
    default String getWidgetVehicle(int appWidgetId) { return ""; }
    default void setWidgetVehicle(int appWidgetId, String vin) {}

    /** Per-vehicle display-name override, keyed by VIN (empty means auto-detected). */
    default String getVehicleCustomName(String vin) { return ""; }
    default void setVehicleCustomName(String vin, String customName) {}

    /**
     * Name to show for a car: its own override first, then the legacy global override written by
     * older versions, then empty so the caller can fall back to the detected model.
     */
    default String resolveVehicleCustomName(String vin) {
        String perVin = getVehicleCustomName(vin);
        if (perVin != null && !perVin.trim().isEmpty()) return perVin.trim();
        String legacy = getCustomVehicleName();
        return legacy != null ? legacy.trim() : "";
    }

    /**
     * Best user-facing display name for a vehicle: per-VIN custom name, legacy global custom name,
     * model from the stored vehicle list, {@code fallbackModel}, stored vehicle name, or
     * {@code "Vehicle"}.
     */
    default String resolveVehicleDisplayName(String vin, String fallbackModel) {
        String custom = resolveVehicleCustomName(vin);
        if (custom != null && !custom.trim().isEmpty()) return custom.trim();
        String cleanVin = vin != null ? vin.trim() : "";
        if (!cleanVin.isEmpty()) {
            List<VehicleSummary> cars = getVehicles();
            if (cars != null) {
                for (VehicleSummary car : cars) {
                    if (car != null && car.vin != null
                            && car.vin.trim().equalsIgnoreCase(cleanVin)) {
                        String model = VehicleSummary.formatDisplayModel(car.watchShortLabel());
                        if (!model.trim().isEmpty()) return model.trim();
                    }
                }
            }
        }
        if (fallbackModel != null && !fallbackModel.trim().isEmpty()) {
            return VehicleSummary.formatDisplayModel(fallbackModel.trim());
        }
        String stored = getVehicleName();
        if (stored != null && !stored.trim().isEmpty()) {
            return VehicleSummary.formatDisplayModel(stored.trim());
        }
        return "Vehicle";
    }

    /** Package that receives the vehicle-status nudge; the patched Maps, renamed or not. */
    String getVehicleStatusTargetPackage();

    void setVehicleStatusTargetPackage(String targetPackage);

    /** Optional usable battery capacity in kWh (<= 0 means unset; falls back to car's estimated range). */
    float getBatteryCapacityKwh();

    void setBatteryCapacityKwh(float kwh);

    float DEFAULT_AC_TARIFF_PER_KWH = 2050f;
    float DEFAULT_DC_TARIFF_PER_KWH = 2466f;

    default float getAcTariffPerKwh() { return DEFAULT_AC_TARIFF_PER_KWH; }
    default void setAcTariffPerKwh(float tariff) {}
    default float getDcTariffPerKwh() { return DEFAULT_DC_TARIFF_PER_KWH; }
    default void setDcTariffPerKwh(float tariff) {}

    default List<VehicleSummary> getVehicles() { return Collections.emptyList(); }
    default void setVehicles(List<VehicleSummary> vehicles) {}
    /** Epoch millis of the last successful vehicle-list fetch (0 when never fetched). */
    default long getVehiclesFetchedAt() { return 0L; }
    default void setVehiclesFetchedAt(long epochMillis) {}

    default String getDistanceUnit() { return UnitPreferences.DIST_KM; }
    default void setDistanceUnit(String unit) {}

    default String getTempUnit() { return UnitPreferences.TEMP_C; }
    default void setTempUnit(String unit) {}

    default String getPressureUnit() { return UnitPreferences.PRES_KPA; }
    default void setPressureUnit(String unit) {}

    // Journey-video overlay offsets, in 720x1280 base pixels.
    int MAX_OVERLAY_OFFSET = 400;
    int DEFAULT_OVERLAY_OFFSET_TOP = 0;
    int OVERLAY_OFFSET_STEP = 4;
    String OVERLAY_PRESET_NONE = "none";
    String OVERLAY_PRESET_STORY = "story";
    String OVERLAY_PRESET_REELS = "reels";
    String OVERLAY_PRESET_TIKTOK = "tiktok";
    String OVERLAY_PRESET_SHORTS = "shorts";
    String OVERLAY_PRESET_CUSTOM = "custom";

    default int getOverlayOffsetTop() { return DEFAULT_OVERLAY_OFFSET_TOP; }
    default void setOverlayOffsetTop(int px) {}
    default int getOverlayOffsetBottom() { return 0; }
    default void setOverlayOffsetBottom(int px) {}
    default int getOverlayOffsetRight() { return 0; }
    default void setOverlayOffsetRight(int px) {}
    default String getOverlayOffsetPreset() { return OVERLAY_PRESET_NONE; }
    default void setOverlayOffsetPreset(String preset) {}

    static int clampOverlayOffset(int px) {
        return Math.max(0, Math.min(MAX_OVERLAY_OFFSET, px));
    }

    static int stepOverlayOffset(int current, int delta) {
        return clampOverlayOffset(current + delta);
    }

    static String normalizeOverlayPreset(String preset) {
        if (preset == null) return OVERLAY_PRESET_NONE;
        String clean = preset.trim();
        if (OVERLAY_PRESET_STORY.equals(clean)
                || OVERLAY_PRESET_REELS.equals(clean)
                || OVERLAY_PRESET_TIKTOK.equals(clean)
                || OVERLAY_PRESET_SHORTS.equals(clean)
                || OVERLAY_PRESET_CUSTOM.equals(clean)
                || OVERLAY_PRESET_NONE.equals(clean)) {
            return clean;
        }
        return OVERLAY_PRESET_CUSTOM;
    }

    default String getWatchTarget() { return "dev"; }
    default void setWatchTarget(String target) {}

    /** Overdrive device secret and session, stored encrypted rather than in plain preferences. */
    default String getOverdriveAccessCode() { return ""; }
    default void setOverdriveAccessCode(String code) {}
    default String getOverdriveJwt() { return ""; }
    default void setOverdriveJwt(String jwt) {}
    default long getOverdriveJwtExpiry() { return 0L; }
    default void setOverdriveJwtExpiry(long epochMillis) {}
    default String getOverdriveDeviceId() { return ""; }
    default void setOverdriveDeviceId(String deviceId) {}
    /** Origin the session was minted for; changing the address must invalidate it. */
    default String getOverdriveOrigin() { return ""; }
    default void setOverdriveOrigin(String origin) {}
    default void clearOverdriveSession() {}

    /** Per-VIN OverDrive configurations and encrypted credentials (never included in backups). */
    default String getOverdriveVehiclesJson() { return ""; }
    default void setOverdriveVehiclesJson(String json) {}

    default boolean isAlertsEnabled() { return false; }
    default void setAlertsEnabled(boolean enabled) {}

    default boolean isDisclaimerAccepted() { return false; }
    default void setDisclaimerAccepted(boolean accepted) {}

    int DEFAULT_WIDGET_SYNC_MINUTES = 30;
    /** Only used while the car is moving and drive tracking is on. */
    int DEFAULT_DRIVE_INTERVAL_MINUTES = 3;
    int MIN_DRIVE_INTERVAL_MINUTES = 1;
    int MAX_DRIVE_INTERVAL_MINUTES = 60;
    int MIN_WIDGET_SYNC_MINUTES = 1;
    int MAX_WIDGET_SYNC_MINUTES = 1440;

    /** How long a BYD Cloud login is reused before fresh tokens are fetched. */
    int DEFAULT_SESSION_TTL_MINUTES = 120;
    int MIN_SESSION_TTL_MINUTES = 5;
    int MAX_SESSION_TTL_MINUTES = 1440;

    default int getSessionTtlMinutes() { return DEFAULT_SESSION_TTL_MINUTES; }
    default void setSessionTtlMinutes(int minutes) {}

    static int normalizeSessionTtlMinutes(int minutes) {
        return Math.max(MIN_SESSION_TTL_MINUTES, Math.min(MAX_SESSION_TTL_MINUTES, minutes));
    }

    int WIDGET_STYLE_CAPSULE = 1;
    int WIDGET_STYLE_RING = 2;
    int WIDGET_STYLE_BENTO = 3;
    int WIDGET_STYLE_TANK = 4;
    int DEFAULT_WIDGET_STYLE = WIDGET_STYLE_CAPSULE;

    default int getWidgetSyncIntervalMinutes() { return DEFAULT_WIDGET_SYNC_MINUTES; }
    default void setWidgetSyncIntervalMinutes(int minutes) {}

    default int getWidgetStyle() { return DEFAULT_WIDGET_STYLE; }
    default void setWidgetStyle(int style) {}

    static int normalizeWidgetStyle(int style) {
        if (style >= WIDGET_STYLE_CAPSULE && style <= WIDGET_STYLE_TANK) {
            return style;
        }
        return DEFAULT_WIDGET_STYLE;
    }

    default boolean isHideExtraControls() { return false; }
    default void setHideExtraControls(boolean hide) {}

    default boolean isHideSeatVentilation() { return false; }
    default void setHideSeatVentilation(boolean hide) {}

    default boolean isVerboseLogsEnabled() { return false; }

    /** Mini map preview on the Controls page; on by default. */
    default boolean isMiniMapEnabled() { return true; }
    default void setMiniMapEnabled(boolean enabled) {}

    /** Drawer shortcuts are hidden by default so the menu stays short. */
    default boolean isShowWatchBridgeMenu() { return false; }
    default void setShowWatchBridgeMenu(boolean show) {}
    default boolean isShowOverdriveMenu() { return false; }
    default void setShowOverdriveMenu(boolean show) {}

    /** Debug-only preview zoom override; 0 means use the shipped constant. Inert in release. */
    default float getDebugPreviewZoom() { return 0f; }
    default void setDebugPreviewZoom(float zoom) {}

    /** Debug-only full-map context zoom override; 0 means use the shipped constant. Inert in release. */
    default float getDebugContextZoom() { return 0f; }
    default void setDebugContextZoom(float zoom) {}

    /** Poll more often while the car is moving, instead of the configured idle cadence. */
    default boolean isDriveTrackingEnabled() { return false; }
    default void setDriveTrackingEnabled(boolean enabled) {}
    default int getDriveIntervalMinutes() { return DEFAULT_DRIVE_INTERVAL_MINUTES; }
    default void setDriveIntervalMinutes(int minutes) {}
    default void setLastVehicleOn(boolean on, long timestampMs) {}
    default boolean isRecentlyVehicleOn(long maxAgeMs) { return false; }

    /**
     * End of the short fast-polling burst armed by an in-app unlock, in epoch millis. Zero when no
     * burst is running; the cadence falls back to the idle interval once this moment passes.
     */
    default long getDriveBurstUntilMs() { return 0L; }
    default void setDriveBurstUntilMs(long untilMs) {}

    static int normalizeDriveIntervalMinutes(int minutes) {
        return Math.max(MIN_DRIVE_INTERVAL_MINUTES, Math.min(MAX_DRIVE_INTERVAL_MINUTES, minutes));
    }
    default void setVerboseLogsEnabled(boolean enabled) {}

    String LANG_SYSTEM = "system";
    String LANG_EN = "en";
    String LANG_ID = "id";
    String DEFAULT_APP_LANGUAGE = LANG_SYSTEM;

    default String getAppLanguage() { return DEFAULT_APP_LANGUAGE; }
    default void setAppLanguage(String language) {}

    static String normalizeAppLanguage(String language) {
        if (language == null) {
            return DEFAULT_APP_LANGUAGE;
        }
        String clean = language.trim().toLowerCase(java.util.Locale.US);
        if (clean.equals("id") || clean.equals("in") || clean.startsWith("id-") || clean.startsWith("in-")
                || clean.equals("indonesian") || clean.equals("bahasa")) {
            return LANG_ID;
        }
        if (clean.equals("en") || clean.startsWith("en-")) {
            return LANG_EN;
        }
        return LANG_SYSTEM;
    }

    default String getWidgetStatusJson() { return null; }
    default void setWidgetStatusJson(String json) {}

    default long getWidgetLastSyncMs() { return 0L; }
    default void setWidgetLastSyncMs(long syncMs) {}

    default String getActionCombosJson() { return null; }
    default void setActionCombosJson(String json) {}

    default List<CustomActionCombo> getActionCombos() {
        return CustomActionCombo.listFromJson(getActionCombosJson());
    }

    default void setActionCombos(List<CustomActionCombo> combos) {
        setActionCombosJson(CustomActionCombo.listToJson(combos));
    }

    default String getWidgetSlotsJson() { return null; }
    default void setWidgetSlotsJson(String json) {}

    default List<WidgetSlotConfig> getWidgetSlots() {
        return WidgetSlotConfig.listFromJson(getWidgetSlotsJson());
    }

    default void setWidgetSlots(List<WidgetSlotConfig> slots) {
        setWidgetSlotsJson(WidgetSlotConfig.listToJson(slots));
    }

    default String getHomeCustomButtonsJson() { return null; }
    default void setHomeCustomButtonsJson(String json) {}

    default List<HomeButtonConfig> getHomeCustomButtons() {
        return HomeButtonConfig.listFromJson(getHomeCustomButtonsJson());
    }

    default void setHomeCustomButtons(List<HomeButtonConfig> buttons) {
        setHomeCustomButtonsJson(HomeButtonConfig.listToJson(buttons));
    }

    default boolean isShowHomeClimate() { return true; }
    default void setShowHomeClimate(boolean show) {}

    default boolean isShowHomeAlerts() { return true; }
    default void setShowHomeAlerts(boolean show) {}

    default boolean isShowHomeLocation() { return true; }
    default void setShowHomeLocation(boolean show) {}

    default boolean isShowHomeHealth() { return true; }
    default void setShowHomeHealth(boolean show) {}

    int MIN_TIMELAPSE_EXPORT_SECONDS = 5;
    int MAX_TIMELAPSE_EXPORT_SECONDS = 120;
    int DEFAULT_TIMELAPSE_EXPORT_SECONDS = 15;
    /** The preview speed last picked from the chip row; falls back to the 15s default. */
    int DEFAULT_TIMELAPSE_PREVIEW_SECONDS = 15;
    String CAMERA_MODE_OVERVIEW = "overview";
    String CAMERA_MODE_FOLLOW = "follow";
    String DEFAULT_TIMELAPSE_CAMERA_MODE = CAMERA_MODE_OVERVIEW;

    default boolean isTimelapseBrandingEnabled() { return false; }
    default void setTimelapseBrandingEnabled(boolean enabled) {}
    default int getTimelapseExportSeconds() { return DEFAULT_TIMELAPSE_EXPORT_SECONDS; }
    default void setTimelapseExportSeconds(int seconds) {}
    default int getTimelapsePreviewSeconds() { return DEFAULT_TIMELAPSE_PREVIEW_SECONDS; }
    default void setTimelapsePreviewSeconds(int seconds) {}
    default String getTimelapseCameraMode() { return DEFAULT_TIMELAPSE_CAMERA_MODE; }
    default void setTimelapseCameraMode(String mode) {}

    static String normalizeTimelapseCameraMode(String mode) {
        if (mode != null && CAMERA_MODE_FOLLOW.equalsIgnoreCase(mode.trim())) {
            return CAMERA_MODE_FOLLOW;
        }
        return CAMERA_MODE_OVERVIEW;
    }

    static int normalizeTimelapseExportSeconds(int seconds) {
        return Math.max(MIN_TIMELAPSE_EXPORT_SECONDS,
                Math.min(MAX_TIMELAPSE_EXPORT_SECONDS, seconds));
    }

    default long getLastUpdateCheckMs() { return 0L; }
    default void setLastUpdateCheckMs(long checkMs) {}

    default boolean isSupportCardDismissed() { return false; }
    default void setSupportCardDismissed(boolean dismissed) {}

    default boolean isJourneyTrackingPromptDismissed() { return false; }
    default void setJourneyTrackingPromptDismissed(boolean dismissed) {}

    default boolean isSingleFlightActionEnabled() { return true; }
    default void setSingleFlightActionEnabled(boolean enabled) {}

    String BIOMETRIC_SCOPE_OFF = "off";
    String BIOMETRIC_SCOPE_APP = "app";
    String BIOMETRIC_SCOPE_WIDGET = "widget";
    String BIOMETRIC_SCOPE_BOTH = "both";
    String DEFAULT_BIOMETRIC_SCOPE = BIOMETRIC_SCOPE_OFF;
    int DEFAULT_BIOMETRIC_GRACE_MINUTES = 0;
    int MAX_BIOMETRIC_GRACE_MINUTES = 1440;

    static String normalizeBiometricScope(String scope) {
        if (scope == null) {
            return DEFAULT_BIOMETRIC_SCOPE;
        }
        String clean = scope.trim().toLowerCase(java.util.Locale.US);
        switch (clean) {
            case BIOMETRIC_SCOPE_APP:
            case BIOMETRIC_SCOPE_WIDGET:
            case BIOMETRIC_SCOPE_BOTH:
                return clean;
            default:
                return BIOMETRIC_SCOPE_OFF;
        }
    }

    static int normalizeBiometricGraceMinutes(int minutes) {
        return Math.max(0, Math.min(MAX_BIOMETRIC_GRACE_MINUTES, minutes));
    }

    default String getBiometricScope() { return DEFAULT_BIOMETRIC_SCOPE; }
    default void setBiometricScope(String scope) {}

    default int getBiometricGraceMinutes() { return DEFAULT_BIOMETRIC_GRACE_MINUTES; }
    default void setBiometricGraceMinutes(int minutes) {}

    default boolean isBiometricWidgetSyncRequired() { return false; }
    default void setBiometricWidgetSyncRequired(boolean required) {}

    default long getLastBiometricAuthElapsedMs() { return -1L; }
    default void setLastBiometricAuthElapsedMs(long elapsedMs) {}

    default int getLastBiometricAuthBootCount() { return -1; }
    default void setLastBiometricAuthBootCount(int bootCount) {}

    default void clearBiometricAuthTimestamp() {
        setLastBiometricAuthElapsedMs(-1L);
        setLastBiometricAuthBootCount(-1);
    }

    boolean isConfigured();

    void clear();
}
