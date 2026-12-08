package com.bydwatch.companion.data;

import com.bydwatch.companion.model.ChargingSchedule;
import com.bydwatch.companion.model.VehicleSummary;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ChargingRepositoryTest {

    private BydRepositoryTest.InMemoryConfigStore store;
    private ChargingGateway gateway;
    private BydRepository repository;

    @Before
    public void setUp() {
        store = new BydRepositoryTest.InMemoryConfigStore();
        store.setVin("VIN_A");
        store.setVehicles(Arrays.asList(
                new VehicleSummary("VIN_A", "Atto 3", "", ""),
                new VehicleSummary("VIN_B", "Seal", "", "")));
        gateway = new ChargingGateway();
        repository = new BydRepository(gateway, store);
    }

    @Test
    public void eachVinReadsItsOwnSchedule() throws Exception {
        gateway.pages.put("VIN_A", page("22:00", "full", "1", "e"));
        gateway.pages.put("VIN_B", page("01:15", "05:45", "0", "s"));

        ChargingSchedule a = repository.getChargingSchedule("VIN_A");
        ChargingSchedule b = repository.getChargingSchedule("VIN_B");

        assertEquals("22:00", a.startHhMm());
        assertTrue(a.isUntilFull());
        assertTrue(a.enabled());
        assertEquals("01:15", b.startHhMm());
        assertEquals("05:45", b.endHhMm());
        assertFalse(b.enabled());
    }

    @Test
    public void savingForBOnlyCallsTheGatewayWithB() throws Exception {
        ChargingSchedule b = new ChargingSchedule(true, "02:00", "full", "e");

        ChargingSaveResult result = repository.setChargingSchedule("VIN_B", b);

        assertEquals(ChargingSaveResult.APPLIED, result);
        assertEquals(Arrays.asList("VIN_B"), gateway.savedVins);
        assertEquals("02:00", gateway.lastStart);
        assertEquals("full", gateway.lastEnd);
        assertEquals("e", gateway.lastWay);
        assertTrue(gateway.lastEnabled);
    }

    @Test
    public void unknownVinIsRejected() {
        try {
            repository.getChargingSchedule("VIN_X");
            fail("expected UNKNOWN_VEHICLE");
        } catch (ChargingException expected) {
            assertEquals(ChargingException.Kind.UNKNOWN_VEHICLE, expected.kind());
        }
    }

    @Test
    public void emptyVehicleListDoesNotCrashAndStillAllowsTheActiveVin() throws Exception {
        store.setVehicles(new ArrayList<>());
        store.setVin("VIN_A");
        gateway.pages.put("VIN_A", page("23:00", "full", "1", "e"));

        ChargingSchedule schedule = repository.getChargingSchedule("VIN_A");

        assertEquals("23:00", schedule.startHhMm());
        try {
            repository.getChargingSchedule("VIN_X");
            fail("expected UNKNOWN_VEHICLE");
        } catch (ChargingException expected) {
            assertEquals(ChargingException.Kind.UNKNOWN_VEHICLE, expected.kind());
        }
    }

    private static JSONObject page(String start, String end, String status, String way) {
        JSONObject dto = new JSONObject();
        JSONObject page = new JSONObject();
        try {
            dto.put("startChargeTime", start);
            dto.put("endChargeTime", end);
            dto.put("status", status);
            dto.put("chargeWay", way);
            page.put("smartChargeDto", dto);
        } catch (Exception ignored) {
        }
        return page;
    }

    private static final class ChargingGateway extends BydRepositoryTest.FakeBydGateway {
        final Map<String, JSONObject> pages = new HashMap<>();
        final List<String> savedVins = new ArrayList<>();
        String lastStart;
        String lastEnd;
        String lastWay;
        boolean lastEnabled;

        @Override
        public JSONObject fetchSmartChargingStatus(String vin) {
            return pages.get(vin);
        }

        @Override
        public boolean saveChargingSchedule(String vin, String startChargeTime,
                                            String endChargeTime, String chargeWay,
                                            boolean enabled) {
            savedVins.add(vin);
            lastStart = startChargeTime;
            lastEnd = endChargeTime;
            lastWay = chargeWay;
            lastEnabled = enabled;
            return true;
        }
    }
}
