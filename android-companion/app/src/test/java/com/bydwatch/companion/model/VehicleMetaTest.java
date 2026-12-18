package com.bydwatch.companion.model;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Per-car identity shown under the car name: masked VIN, or the plate number when chosen. */
public class VehicleMetaTest {

    private static final String VIN = "LC0TESTVIN6383XX";

    @Test
    public void showsPlateNumberWhenChosenAndAvailable() {
        VehicleSummary car = new VehicleSummary(VIN, "BYD Seagull", " B 1234 XYZ ", "EV");

        assertEquals("B 1234 XYZ", VehicleMeta.displayIdentity(car, true));
    }

    @Test
    public void defaultsToMaskedVinWhenPlateIsNotChosen() {
        VehicleSummary car = new VehicleSummary(VIN, "BYD Seagull", "B 1234 XYZ", "EV");

        assertEquals("••••83XX", VehicleMeta.displayIdentity(car, false));
    }

    @Test
    public void fallsBackToMaskedVinWhenPlateIsMissing() {
        VehicleSummary noPlate = new VehicleSummary(VIN, "BYD Seagull", "", "EV");
        VehicleSummary blankPlate = new VehicleSummary(VIN, "BYD Seagull", "   ", "EV");

        assertEquals("••••83XX", VehicleMeta.displayIdentity(noPlate, true));
        assertEquals("••••83XX", VehicleMeta.displayIdentity(blankPlate, true));
    }

    @Test
    public void manualPlateWinsOverCloudPlateWhenChosen() {
        VehicleSummary car = new VehicleSummary(VIN, "BYD Seagull", "B 1234 XYZ", "EV");

        assertEquals("B 9999 MAN", VehicleMeta.displayIdentity(car, true, "  B 9999 MAN  "));
    }

    @Test
    public void manualPlateIsUsedWhenCloudPlateIsMissing() {
        VehicleSummary car = new VehicleSummary(VIN, "BYD Seagull", "", "EV");

        assertEquals("B 9999 MAN", VehicleMeta.displayIdentity(car, true, "B 9999 MAN"));
    }

    @Test
    public void blankManualPlateFallsBackToCloudPlateThenMaskedVin() {
        VehicleSummary withCloud = new VehicleSummary(VIN, "BYD Seagull", "B 1234 XYZ", "EV");
        VehicleSummary noCloud = new VehicleSummary(VIN, "BYD Seagull", "", "EV");

        assertEquals("B 1234 XYZ", VehicleMeta.displayIdentity(withCloud, true, "   "));
        assertEquals("B 1234 XYZ", VehicleMeta.displayIdentity(withCloud, true, null));
        assertEquals("••••83XX", VehicleMeta.displayIdentity(noCloud, true, ""));
    }

    @Test
    public void manualPlateIsIgnoredWhenMaskedVinIsChosen() {
        VehicleSummary car = new VehicleSummary(VIN, "BYD Seagull", "B 1234 XYZ", "EV");

        assertEquals("••••83XX", VehicleMeta.displayIdentity(car, false, "B 9999 MAN"));
    }

    @Test
    public void maskVinHidesShortAndNullOrMissingVins() {
        assertEquals("••••", VehicleMeta.maskVin(null));
        assertEquals("••••", VehicleMeta.maskVin(""));
        assertEquals("••••", VehicleMeta.maskVin("1234"));
        assertEquals("••••5678", VehicleMeta.maskVin("12345678"));
    }
}
