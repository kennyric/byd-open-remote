package com.bydwatch.companion.model;

/** Per-car identity text shown under the car name. */
public final class VehicleMeta {

    private static final String MASK_PREFIX = "\u2022\u2022\u2022\u2022";

    private VehicleMeta() {
    }

    /** Privacy-safe VIN label: only the last four characters are shown. */
    public static String maskVin(String vin) {
        if (vin == null) return MASK_PREFIX;
        String clean = vin.trim();
        if (clean.length() <= 4) return MASK_PREFIX;
        return MASK_PREFIX + clean.substring(clean.length() - 4);
    }

    /**
     * Identity under a car's name: when the car opted into showing a plate, the manual plate if
     * set, else the plate number BYD returned, else the masked VIN.
     */
    public static String displayIdentity(VehicleSummary car, boolean preferPlate) {
        return displayIdentity(car, preferPlate, "");
    }

    public static String displayIdentity(VehicleSummary car, boolean preferPlate, String manualPlate) {
        if (preferPlate) {
            if (manualPlate != null) {
                String manual = manualPlate.trim();
                if (!manual.isEmpty()) return manual;
            }
            if (car != null && car.plateNo != null) {
                String plate = car.plateNo.trim();
                if (!plate.isEmpty()) return plate;
            }
        }
        return maskVin(car != null ? car.vin : null);
    }
}
