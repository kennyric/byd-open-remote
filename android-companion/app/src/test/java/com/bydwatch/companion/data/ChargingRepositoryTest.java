package com.bydwatch.companion.data;

import com.bydwatch.companion.model.ChargingSchedule;
import com.bydwatch.companion.model.ChargingStatus;
import com.bydwatch.companion.model.VehicleSummary;
import com.overdrive.app.byd.cloud.BydCloudClient;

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

    @Test
    public void chargingStatusReadsPluggedWaitingStateFromHomePage() throws Exception {
        gateway.pages.put("VIN_A", pageWithState(1, 15, 42));

        ChargingStatus status = repository.getChargingStatus("VIN_A");

        assertTrue(status.isPluggedIn());
        assertFalse(status.isCharging());
        assertEquals(Integer.valueOf(42), status.soc());
    }

    @Test
    public void chargingStatusRejectsUnknownVin() {
        try {
            repository.getChargingStatus("VIN_X");
            fail("expected UNKNOWN_VEHICLE");
        } catch (ChargingException expected) {
            assertEquals(ChargingException.Kind.UNKNOWN_VEHICLE, expected.kind());
        }
    }

    @Test
    public void chargingStatusMissingStateFieldsIsUnsupported() {
        gateway.pages.put("VIN_A", page("22:00", "full", "1", "e"));
        try {
            repository.getChargingStatus("VIN_A");
            fail("expected UNSUPPORTED");
        } catch (ChargingException expected) {
            assertEquals(ChargingException.Kind.UNSUPPORTED, expected.kind());
        }
    }

    @Test
    public void startChargingNowCallsGatewayWithVinAndReturnsApplied() throws Exception {
        gateway.startedVins.clear();

        ChargingSaveResult result = repository.startChargingNow("VIN_B");

        assertEquals(ChargingSaveResult.APPLIED, result);
        assertEquals(Arrays.asList("VIN_B"), gateway.startedVins);
    }

    @Test
    public void startChargingNowReturnsNotConfirmedWhenCarDoesNotConfirm() throws Exception {
        gateway.startResult = false;

        ChargingSaveResult result = repository.startChargingNow("VIN_A");

        assertEquals(ChargingSaveResult.NOT_CONFIRMED, result);
    }

    @Test
    public void startChargingNowMapsUnreachableVehicle() {
        gateway.startFailure = new BydCloudClient.SmartChargeVehicleUnreachableException(
                "immediate charge start", "offline");
        try {
            repository.startChargingNow("VIN_A");
            fail("expected UNREACHABLE");
        } catch (ChargingException expected) {
            assertEquals(ChargingException.Kind.UNREACHABLE, expected.kind());
        }
    }

    @Test
    public void startChargingNowRejectsUnknownVin() {
        gateway.startedVins.clear();
        try {
            repository.startChargingNow("VIN_X");
            fail("expected UNKNOWN_VEHICLE");
        } catch (ChargingException expected) {
            assertEquals(ChargingException.Kind.UNKNOWN_VEHICLE, expected.kind());
        }
        assertTrue(gateway.startedVins.isEmpty());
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

    private static JSONObject pageWithState(int connectState, int chargingState, int soc) {
        JSONObject page = page("22:00", "full", "1", "e");
        try {
            page.put("connectState", connectState);
            page.put("chargingState", chargingState);
            page.put("soc", soc);
        } catch (Exception ignored) {
        }
        return page;
    }

    private static final class ChargingGateway extends BydRepositoryTest.FakeBydGateway {
        final Map<String, JSONObject> pages = new HashMap<>();
        final List<String> savedVins = new ArrayList<>();
        final List<String> startedVins = new ArrayList<>();
        String lastStart;
        String lastEnd;
        String lastWay;
        boolean lastEnabled;
        boolean startResult = true;
        Exception startFailure;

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

        @Override
        public boolean startChargingNow(String vin) throws Exception {
            startedVins.add(vin);
            if (startFailure != null) throw startFailure;
            return startResult;
        }
    }
}
