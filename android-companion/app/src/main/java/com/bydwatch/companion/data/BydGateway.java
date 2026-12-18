package com.bydwatch.companion.data;

import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.model.VehicleSummary;
import com.overdrive.app.byd.cloud.CloudCapabilities;

import org.json.JSONObject;

import java.util.Collections;
import java.util.List;

/**
 * Gateway abstraction for BYD Cloud API operations.
 */
public interface BydGateway {

    void login() throws Exception;

    void verifyControlPassword(String vin) throws Exception;

    default String getLastCommandError() {
        return "";
    }

    VehicleStatus fetchVehicleRealtime(String vin) throws Exception;

    /**
     * Fast-path status fetch that returns primary telemetry as soon as the first
     * realtime API call succeeds, leaving GPS and HVAC to enrich asynchronously.
     */
    default VehicleStatus fetchVehicleRealtimeFast(String vin) throws Exception {
        return fetchVehicleRealtime(vin);
    }

    boolean lock(String vin) throws Exception;

    boolean unlock(String vin) throws Exception;

    boolean startClimate(String vin, double tempCelsius) throws Exception;

    default boolean startClimate(String vin, double tempCelsius, int durationMinutes) throws Exception {
        return startClimate(vin, tempCelsius);
    }

    default boolean startElectricClimate(String vin, int tempGear, int windLevel) throws Exception {
        int gear = Math.max(1, Math.min(9, tempGear));
        return startClimate(vin, gear + 14);
    }

    default boolean startElectricClimate(String vin, int tempGear, int windLevel, int windMode) throws Exception {
        return startElectricClimate(vin, tempGear, windLevel);
    }

    default boolean startElectricClimate(
            String vin, int tempGear, int windLevel, int windMode, int durationMinutes) throws Exception {
        return startElectricClimate(vin, tempGear, windLevel, windMode);
    }

    boolean stopClimate(String vin) throws Exception;

    boolean flashLights(String vin) throws Exception;

    boolean findCar(String vin) throws Exception;

    default String fetchFirstVin() throws Exception {
        return null;
    }

    /** Smart-charging home page; implementations that do not support it throw. */
    default JSONObject fetchSmartChargingStatus(String vin) throws Exception {
        throw new UnsupportedOperationException("smart charging not supported");
    }

    /** Saves a smart-charging schedule; returns true once the car confirms it. */
    default boolean saveChargingSchedule(String vin, String startChargeTime,
                                         String endChargeTime, String chargeWay,
                                         boolean enabled) throws Exception {
        throw new UnsupportedOperationException("smart charging not supported");
    }

    /** Starts charging immediately; returns true once the car confirms it. */
    default boolean startChargingNow(String vin) throws Exception {
        throw new UnsupportedOperationException("smart charging not supported");
    }

    default List<VehicleSummary> fetchVehicles() throws Exception {
        String vin = fetchFirstVin();
        if (vin != null && !vin.trim().isEmpty()) {
            return Collections.singletonList(new VehicleSummary(vin.trim(), VehicleSummary.DEFAULT_MODEL_NAME, "", ""));
        }
        return Collections.emptyList();
    }

    default boolean ventAllWindows(String vin) throws Exception {
        return false;
    }

    default boolean closeAllWindows(String vin) throws Exception {
        return false;
    }

    default boolean setBatteryHeat(String vin, boolean on) throws Exception {
        return false;
    }

    default boolean setDriverSeatHeat(String vin, int levelUi) throws Exception {
        return false;
    }

    default boolean setSeatClimate(String vin, String chairType,
                                   int driverHeatUi, int driverVentUi,
                                   int passengerHeatUi, int passengerVentUi,
                                   int steeringWheelHeatWireState) throws Exception {
        return false;
    }

    final class VehicleLocation {
        public final double latitude;
        public final double longitude;
        public final long timestampSec;
        /** Degrees clockwise from north, or null when the car omits it. */
        public final Double headingDeg;

        public VehicleLocation(double latitude, double longitude, long timestampSec) {
            this(latitude, longitude, timestampSec, null);
        }

        public VehicleLocation(double latitude, double longitude, long timestampSec, Double headingDeg) {
            this.latitude = latitude;
            this.longitude = longitude;
            this.timestampSec = timestampSec;
            this.headingDeg = headingDeg;
        }
    }

    default VehicleLocation fetchGpsInfo(String vin) throws Exception {
        return null;
    }

    default CloudCapabilities fetchCapabilities(String vin) throws Exception {
        return null;
    }

    /**
     * Best-effort silent enrichment (GPS + HVAC) run asynchronously after
     * fetchVehicleRealtime() returns the primary telemetry.
     */
    default VehicleStatus enrichStatusAsync(String vin, VehicleStatus baseStatus) {
        return null;
    }
}
