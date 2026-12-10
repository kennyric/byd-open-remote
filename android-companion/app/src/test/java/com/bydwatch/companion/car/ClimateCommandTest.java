package com.bydwatch.companion.car;

import com.bydwatch.companion.data.BydRepositoryTest.InMemoryConfigStore;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.VehicleStatus;
import com.bydwatch.companion.protocol.WatchProtocol;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Plain JVM: the command is built from the same fields the phone's AC popup sends. */
public class ClimateCommandTest {

    @Test
    public void manualModeSendsTheLiveGearNotTheConfiguredDefault() throws Exception {
        InMemoryConfigStore config = new InMemoryConfigStore();
        config.setDefaultTempGear(3);
        VehicleStatus car = new VehicleStatus.Builder(80, 400, true, true, 24, 22, 1_000L)
                .manualAc(true)
                .acPreset(6, 3, ConfigStore.WIND_MODE_FEET)
                .build();
        ClimateDraft draft = new ClimateDraft(5);

        ClimateCommand command = ClimateCommand.forApply(draft, car, config);
        JSONObject json = command.toJson("car_test_1");

        assertTrue(command.manual);
        assertEquals(WatchProtocol.ACTION_AC_ON, json.getString("action"));
        assertEquals("car_test_1", json.getString("id"));
        assertEquals("the live gear, not the default", 6, json.getInt("tempGear"));
        assertEquals("the draft level is what gets sent", 5, json.getInt("fanLevel"));
        assertEquals(ConfigStore.WIND_MODE_FEET, json.getInt("windMode"));
        assertEquals(22, json.getInt("tempC"));
        assertEquals(config.getDefaultAcDurationMinutes(), json.getInt("acDurationMin"));
    }

    @Test
    public void autoModeSendsCelsiusOnlyAndNeverAGear() throws Exception {
        InMemoryConfigStore config = new InMemoryConfigStore();
        config.setDefaultTempGear(3);
        VehicleStatus car = new VehicleStatus.Builder(80, 400, true, true, 24, 22, 1_000L)
                .acPreset(6, 3, ConfigStore.WIND_MODE_FEET)
                .build();

        ClimateCommand command = ClimateCommand.forApply(new ClimateDraft(5), car, config);
        JSONObject json = command.toJson("car_test_2");

        assertFalse(command.manual);
        assertEquals(22, json.getInt("tempC"));
        assertFalse("auto must never force the manual AC path", json.has("tempGear"));
        assertFalse(json.has("fanLevel"));
        assertFalse(json.has("windMode"));
    }

    @Test
    public void aManualAcOffCarStartsAtTheConfiguredGearWithTheDraftLevel() throws Exception {
        InMemoryConfigStore config = new InMemoryConfigStore();
        config.setDefaultTempGear(4);
        VehicleStatus car = new VehicleStatus.Builder(80, 400, true, false, null, 0, 1_000L)
                .manualAc(true)
                .build();
        ClimateDraft draft = new ClimateDraft(7);

        JSONObject json = ClimateCommand.forApply(draft, car, config).toJson("car_test_3");

        assertEquals("no live gear when AC is off, so the default applies",
                4, json.getInt("tempGear"));
        assertEquals("the draft level is still applied", 7, json.getInt("fanLevel"));
    }

    @Test
    public void theDetectedManualFlagIsTheFallbackWhenThereIsNoStatus() {
        InMemoryConfigStore config = new InMemoryConfigStore();
        config.setDetectedManualAc(true);

        ClimateCommand command = ClimateCommand.forApply(new ClimateDraft(4), null, config);

        assertTrue(command.manual);
        assertEquals("the configured gear", ConfigStore.DEFAULT_TEMP_GEAR, command.tempGear);
        assertEquals(4, command.fanLevel);
    }
}
