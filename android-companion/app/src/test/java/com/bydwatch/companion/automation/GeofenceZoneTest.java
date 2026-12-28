package com.bydwatch.companion.automation;

import com.bydwatch.companion.model.VehicleStatus;

import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GeofenceZoneTest {

    private static final double HOME_LAT = -6.2000;
    private static final double HOME_LNG = 106.8167;
    private static final double AWAY_LAT = -6.2200; // ~2.2 km south
    private static final double AWAY_LNG = 106.8167;

    @Test
    public void containsAndJsonRoundTripWork() throws Exception {
        GeofenceZone home = new GeofenceZone(
                "z-home", "Home", HOME_LAT, HOME_LNG, 200, true, true, true, 50);
        assertTrue(home.contains(HOME_LAT, HOME_LNG));
        assertTrue(home.contains(HOME_LAT + 0.001, HOME_LNG)); // ~111 m
        assertFalse(home.contains(AWAY_LAT, AWAY_LNG));

        GeofenceZone parsed = GeofenceZone.fromJson(home.toJson());
        assertNotNull(parsed);
        assertEquals("z-home", parsed.id);
        assertEquals("Home", parsed.name);
        assertEquals(200, parsed.radiusMeters);
        assertTrue(parsed.notifyOnArrive);
        assertTrue(parsed.notifyOnLeave);
        assertTrue(parsed.plugInReminderEnabled);
        assertEquals(50, parsed.plugInMinSocPercent);
    }

    @Test
    public void firstReadingSeedsSilentlyThenFiresArriveLeaveAndPlugIn() throws Exception {
        GeofenceZone home = new GeofenceZone(
                "z-home", "Home", HOME_LAT, HOME_LNG, 200, true, true, true, 50);
        List<GeofenceZone> zones = Collections.singletonList(home);
        SmartAlertSettings settings = SmartAlertSettings.defaults();
        SmartAlertEvaluator.AlertState state = new SmartAlertEvaluator.AlertState();

        // First reading away from Home -> seeds state, no leave/arrive alert.
        VehicleStatus away = new VehicleStatus(40, 120, true, false, 28, 22, 1000L)
                .toBuilder().location(AWAY_LAT, AWAY_LNG, 1000L).build();
        assertTrue(SmartAlertEvaluator.evaluate("VIN1", "Atto 1", away, settings, zones, state, 1000L).isEmpty());

        // Transition inside Home unplugged at 40% (< 50%) -> ARRIVE + PLUG_IN.
        VehicleStatus arrivedLow = new VehicleStatus(40, 120, true, false, 28, 22, 2000L)
                .toBuilder().location(HOME_LAT, HOME_LNG, 2000L).build();
        List<SmartAlertEvaluator.Alert> arrivedAlerts = SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", arrivedLow, settings, zones, state, 2000L);
        assertEquals(2, arrivedAlerts.size());
        assertEquals(SmartAlertEvaluator.AlertType.GEOFENCE_ARRIVE, arrivedAlerts.get(0).type);
        assertEquals(SmartAlertEvaluator.AlertType.GEOFENCE_PLUG_IN, arrivedAlerts.get(1).type);

        // Next poll still parked inside Home -> no duplicate alerts.
        assertTrue(SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", arrivedLow, settings, zones, state, 3000L).isEmpty());

        // State JSON round-trip preserves zone state.
        SmartAlertEvaluator.AlertState restored = SmartAlertEvaluator.AlertState.fromJson(state.toJson());
        assertTrue(Boolean.TRUE.equals(restored.insideZoneById.get("z-home")));
        assertTrue(restored.parkedInsideZoneIds.contains("z-home"));
        assertTrue(restored.notifiedPlugInZoneIds.contains("z-home"));

        // Plug in -> clears plug-in flag; leave Home -> fires LEAVE.
        VehicleStatus leaving = new VehicleStatus(40, 120, true, true, 28, 22, 4000L)
                .toBuilder().location(AWAY_LAT, AWAY_LNG, 4000L).build();
        List<SmartAlertEvaluator.Alert> leftAlerts = SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", leaving, settings, zones, restored, 4000L);
        assertEquals(1, leftAlerts.size());
        assertEquals(SmartAlertEvaluator.AlertType.GEOFENCE_LEAVE, leftAlerts.get(0).type);
        assertFalse(restored.parkedInsideZoneIds.contains("z-home"));
        assertFalse(restored.notifiedPlugInZoneIds.contains("z-home"));
    }

    @Test
    public void passingByZoneDoesNotTriggerArriveOrLeave() {
        GeofenceZone office = new GeofenceZone(
                "z-office", "Office", HOME_LAT, HOME_LNG, 200, true, true, true, 50);
        List<GeofenceZone> zones = Collections.singletonList(office);
        SmartAlertSettings settings = SmartAlertSettings.defaults();
        SmartAlertEvaluator.AlertState state = new SmartAlertEvaluator.AlertState();

        // Start outside.
        VehicleStatus away = new VehicleStatus(40, 120, true, false, 28, 22, 1000L)
                .toBuilder().location(AWAY_LAT, AWAY_LNG, 1000L).build();
        assertTrue(SmartAlertEvaluator.evaluate("VIN1", "Atto 1", away, settings, zones, state, 1000L).isEmpty());

        // Drive through Office (vehicleOn = true) -> NO arrive, NO plug-in alert.
        VehicleStatus passing = new VehicleStatus(40, 120, true, false, 28, 22, 2000L)
                .toBuilder().vehicleOn(true).location(HOME_LAT, HOME_LNG, 2000L).build();
        assertTrue(SmartAlertEvaluator.evaluate("VIN1", "Atto 1", passing, settings, zones, state, 2000L).isEmpty());
        assertFalse(state.parkedInsideZoneIds.contains("z-office"));

        // Drive out the other side -> NO leave alert because car never parked there!
        assertTrue(SmartAlertEvaluator.evaluate("VIN1", "Atto 1", away, settings, zones, state, 3000L).isEmpty());

        // Now actually arrive (driving) then park (vehicleOn = false) -> ARRIVE + PLUG_IN fire once.
        assertTrue(SmartAlertEvaluator.evaluate("VIN1", "Atto 1", passing, settings, zones, state, 4000L).isEmpty());
        VehicleStatus parked = new VehicleStatus(40, 120, true, false, 28, 22, 5000L)
                .toBuilder().vehicleOn(false).location(HOME_LAT, HOME_LNG, 5000L).build();
        List<SmartAlertEvaluator.Alert> arrived = SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", parked, settings, zones, state, 5000L);
        assertEquals(2, arrived.size());
        assertEquals(SmartAlertEvaluator.AlertType.GEOFENCE_ARRIVE, arrived.get(0).type);
        assertEquals(SmartAlertEvaluator.AlertType.GEOFENCE_PLUG_IN, arrived.get(1).type);
    }

    @Test
    public void scheduleZoneConditionGatesExecutionAndRoundTrips() throws Exception {
        GeofenceZone home = new GeofenceZone(
                "z-home", "Home", HOME_LAT, HOME_LNG, 200, false, false, false, 50);
        ClimateSchedule zoned = new ClimateSchedule(
                "s1", "VIN1", "Morning Home", 7, 30,
                ClimateSchedule.MASK_WEEKDAYS, 22, 15, 30, false, true, true,
                false, 3, 4, 1, "z-home");

        ClimateSchedule parsed = ClimateSchedule.fromJson(zoned.toJson());
        assertNotNull(parsed);
        assertEquals("z-home", parsed.zoneId);
        assertEquals("z-home", parsed.withEnabled(false).zoneId);

        VehicleStatus atHome = new VehicleStatus(70, 220, true, false, 28, 22, 1000L)
                .toBuilder().location(HOME_LAT, HOME_LNG, 1000L).build();
        VehicleStatus away = new VehicleStatus(70, 220, true, false, 28, 22, 1000L)
                .toBuilder().location(AWAY_LAT, AWAY_LNG, 1000L).build();
        VehicleStatus noGps = new VehicleStatus(70, 220, true, false, 28, 22, 1000L);

        assertNull(AutomationActionReceiver.evaluateSkipReason(zoned, atHome, home));
        assertNotNull(AutomationActionReceiver.evaluateSkipReason(zoned, away, home));
        assertNotNull(AutomationActionReceiver.evaluateSkipReason(zoned, noGps, home));
        assertNotNull(AutomationActionReceiver.evaluateSkipReason(zoned, atHome, null));

        // Everywhere schedule runs regardless of location.
        ClimateSchedule everywhere = ClimateSchedule.createDefault("VIN1");
        assertNull(AutomationActionReceiver.evaluateSkipReason(everywhere, away, null));
        assertNull(AutomationActionReceiver.evaluateSkipReason(everywhere, noGps, null));
    }

    @Test
    public void geocoderParsesNominatimResultsAndGeneratesClosedCircle() {
        String sample = "["
                + "{\"name\":\"Monas\",\"display_name\":\"Monas, Gambir, Central Jakarta, Indonesia\",\"lat\":\"-6.175392\",\"lon\":\"106.827153\"},"
                + "{\"display_name\":\"Grand Indonesia, Jalan M.H. Thamrin, Jakarta\",\"lat\":\"-6.1950\",\"lon\":\"106.8200\"}"
                + "]";
        List<GeofenceGeocoder.PlaceResult> parsed = GeofenceGeocoder.parseResults(sample);
        assertEquals(2, parsed.size());
        assertEquals("Monas", parsed.get(0).title);
        assertEquals("Gambir, Central Jakarta, Indonesia", parsed.get(0).subtitle);
        assertEquals(-6.175392, parsed.get(0).latitude, 1e-6);
        assertEquals("Grand Indonesia", parsed.get(1).title);
        assertEquals("Jalan M.H. Thamrin, Jakarta", parsed.get(1).subtitle);

        double[][] ring = GeofenceGeocoder.circleLngLatRing(HOME_LAT, HOME_LNG, 200, 32);
        assertEquals(33, ring.length);
        assertEquals(ring[0][0], ring[32][0], 1e-5);
        assertEquals(ring[0][1], ring[32][1], 1e-5);
        double distM = com.bydwatch.companion.model.LocationMath.distanceMeters(
                HOME_LAT, HOME_LNG, ring[0][1], ring[0][0]);
        assertEquals(200.0, distM, 2.0);
    }
}
