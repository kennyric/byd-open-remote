package com.bydwatch.companion.automation;

import com.bydwatch.companion.model.VehicleStatus;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SmartAlertEvaluatorTest {

    @Test
    public void unlockedAlertFiresAfterGracePeriodWithLockAction() {
        SmartAlertSettings settings = new SmartAlertSettings(true, 10, false, 20, false, 80, false);
        SmartAlertEvaluator.AlertState state = new SmartAlertEvaluator.AlertState();
        VehicleStatus unlocked = new VehicleStatus(70, 220, false, false, 28, 22, 1000L);

        long t0 = 1_000_000L;
        assertTrue(SmartAlertEvaluator.evaluate("VIN1", "Atto 1", unlocked, settings, state, t0).isEmpty());
        assertTrue(SmartAlertEvaluator.evaluate("VIN1", "Atto 1", unlocked, settings, state, t0 + 5 * 60_000L).isEmpty());

        List<SmartAlertEvaluator.Alert> fired = SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", unlocked, settings, state, t0 + 11 * 60_000L);
        assertEquals(1, fired.size());
        assertEquals(SmartAlertEvaluator.AlertType.UNLOCKED, fired.get(0).type);
        assertTrue(fired.get(0).offerLockAction);

        // Does not repeat until locked again.
        assertTrue(SmartAlertEvaluator.evaluate("VIN1", "Atto 1", unlocked, settings, state, t0 + 20 * 60_000L).isEmpty());
    }

    @Test
    public void lowSocAlertsOnceUntilRestoredAboveThreshold() {
        SmartAlertSettings settings = new SmartAlertSettings(false, 10, true, 20, false, 80, false);
        SmartAlertEvaluator.AlertState state = new SmartAlertEvaluator.AlertState();
        VehicleStatus low = new VehicleStatus(15, 45, true, false, 28, 22, 1000L);

        List<SmartAlertEvaluator.Alert> first = SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", low, settings, state, 10_000L);
        assertEquals(1, first.size());
        assertEquals(SmartAlertEvaluator.AlertType.LOW_SOC, first.get(0).type);

        // Even hours later while still below threshold -> MUST NOT repeat.
        assertTrue(SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", low, settings, state,
                10_000L + SmartAlertEvaluator.LOW_SOC_COOLDOWN_MS * 5).isEmpty());

        // Brief charging while still below threshold -> MUST NOT reset or re-alert on unplug.
        VehicleStatus chargingLow = low.toBuilder().chargingState(VehicleStatus.CHARGING_ACTIVE).build();
        assertTrue(SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", chargingLow, settings, state,
                10_000L + SmartAlertEvaluator.LOW_SOC_COOLDOWN_MS * 6).isEmpty());
        assertTrue(SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", low, settings, state,
                10_000L + SmartAlertEvaluator.LOW_SOC_COOLDOWN_MS * 7).isEmpty());

        // Charge restored above threshold -> resets flag so a future drop alerts once again.
        VehicleStatus restored = new VehicleStatus(25, 80, true, false, 28, 22, 20_000L);
        assertTrue(SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", restored, settings, state,
                10_000L + SmartAlertEvaluator.LOW_SOC_COOLDOWN_MS * 8).isEmpty());

        assertEquals(1, SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", low, settings, state,
                10_000L + SmartAlertEvaluator.LOW_SOC_COOLDOWN_MS * 9).size());
    }

    @Test
    public void chargeTargetAndOpeningsAndScheduleGuardsWork() {
        SmartAlertSettings settings = new SmartAlertSettings(false, 10, false, 20, true, 80, true);
        SmartAlertEvaluator.AlertState state = new SmartAlertEvaluator.AlertState();
        VehicleStatus charging82 = new VehicleStatus(82, 260, true, false, 28, 22, 1000L)
                .toBuilder()
                .chargingState(VehicleStatus.CHARGING_ACTIVE)
                .doorsOpenCount(1)
                .tirePressuresKpa(190, 240, 240, 240)
                .build();

        List<SmartAlertEvaluator.Alert> alerts = SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", charging82, settings, state, 1000L);
        assertEquals(3, alerts.size());

        ClimateSchedule sched = ClimateSchedule.createDefault("VIN1");
        VehicleStatus lowSocCar = new VehicleStatus(20, 60, true, false, 28, 22, 1000L);
        assertNotNull(AutomationActionReceiver.evaluateSkipReason(sched, lowSocCar));

        VehicleStatus okCar = new VehicleStatus(75, 240, true, false, 28, 22, 1000L);
        assertNull(AutomationActionReceiver.evaluateSkipReason(sched, okCar));
    }

    @Test
    public void tpmsIsConfigurableIndependentAndRespectsCarUnit() {
        SmartAlertSettings tpmsOnly = new SmartAlertSettings(
                false, 10, false, 20, false, 80, false, true, 230);
        SmartAlertEvaluator.AlertState state = new SmartAlertEvaluator.AlertState();

        VehicleStatus psiCar = new VehicleStatus(70, 220, true, false, 28, 22, 1000L)
                .toBuilder()
                .doorsOpenCount(1) // openings alert is OFF so must not fire
                .units("km", "C", "PSI")
                .tirePressuresKpa(220, 245, 245, 245)
                .build();

        List<SmartAlertEvaluator.Alert> psiAlerts = SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", psiCar, tpmsOnly, state, 1000L);
        assertEquals(1, psiAlerts.size());
        assertEquals(SmartAlertEvaluator.AlertType.LOW_TPMS, psiAlerts.get(0).type);
        assertTrue("Expected PSI in message: " + psiAlerts.get(0).message,
                psiAlerts.get(0).message.contains("PSI"));

        // Bar formatting check with fresh state.
        SmartAlertEvaluator.AlertState barState = new SmartAlertEvaluator.AlertState();
        VehicleStatus barCar = psiCar.toBuilder().units("km", "C", "bar").build();
        List<SmartAlertEvaluator.Alert> barAlerts = SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", barCar, tpmsOnly, barState, 1000L);
        assertEquals(1, barAlerts.size());
        assertTrue("Expected bar in message: " + barAlerts.get(0).message,
                barAlerts.get(0).message.contains("bar"));
        assertTrue(barAlerts.get(0).message.contains("2.20 bar"));

        // kPa formatting check + openings-only does NOT trigger TPMS.
        SmartAlertSettings openingsOnly = new SmartAlertSettings(
                false, 10, false, 20, false, 80, true, false, 230);
        SmartAlertEvaluator.AlertState openState = new SmartAlertEvaluator.AlertState();
        VehicleStatus kpaCar = psiCar.toBuilder().units("km", "C", "kPa").build();
        List<SmartAlertEvaluator.Alert> openAlerts = SmartAlertEvaluator.evaluate(
                "VIN1", "Atto 1", kpaCar, openingsOnly, openState, 1000L);
        assertEquals(1, openAlerts.size());
        assertEquals(SmartAlertEvaluator.AlertType.OPENING, openAlerts.get(0).type);
    }

    @Test
    public void settingsJsonRoundTripPreservesTpmsFields() throws Exception {
        SmartAlertSettings original = new SmartAlertSettings(
                true, 30, true, 25, true, 90, false, true, 225);
        SmartAlertSettings parsed = SmartAlertSettings.fromJson(original.toJson());
        assertEquals(false, parsed.openingsEnabled);
        assertEquals(true, parsed.tpmsEnabled);
        assertEquals(225, parsed.lowTpmsKpa);
    }
}
