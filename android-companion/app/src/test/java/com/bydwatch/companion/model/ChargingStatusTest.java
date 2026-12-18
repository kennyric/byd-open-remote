package com.bydwatch.companion.model;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ChargingStatusTest {

    private static JSONObject page(int connectState, int chargingState, int soc)
            throws Exception {
        JSONObject page = new JSONObject();
        page.put("soc", soc);
        page.put("connectState", connectState);
        page.put("chargingState", chargingState);
        page.put("waitStatus", 1);
        JSONObject dto = new JSONObject();
        dto.put("startChargeTime", "22:00");
        dto.put("endChargeTime", "full");
        dto.put("chargeWay", "e");
        dto.put("status", "1");
        page.put("smartChargeDto", dto);
        return page;
    }

    @Test
    public void parseReadsPluggedWaitingCarFromHomePage() throws Exception {
        ChargingStatus status = ChargingStatus.parse(page(1, 15, 30));

        assertNotNull(status);
        assertTrue(status.isPluggedIn());
        assertFalse(status.isCharging());
        assertEquals(Integer.valueOf(30), status.soc());
        assertTrue(status.offersChargeNow());
    }

    @Test
    public void offersChargeNowOnlyForPluggedWaitingCarBelowFull() throws Exception {
        assertTrue("state 15 connected and idle",
                ChargingStatus.parse(page(1, 15, 50)).offersChargeNow());
        assertTrue("state 9 is waiting for scheduled start",
                ChargingStatus.parse(page(1, 9, 50)).offersChargeNow());
        assertFalse("actively charging state",
                ChargingStatus.parse(page(1, 1, 50)).offersChargeNow());
        assertFalse("battery already full",
                ChargingStatus.parse(page(1, 15, 100)).offersChargeNow());
        assertFalse("plug removed",
                ChargingStatus.parse(page(0, 15, 50)).offersChargeNow());
        assertFalse("unknown connect state",
                ChargingStatus.parse(page(-1, 15, 50)).offersChargeNow());
    }

    @Test
    public void parseReturnsNullWhenThePayloadHasNoChargingStateFields() throws Exception {
        assertNull(ChargingStatus.parse(null));
        assertNull(ChargingStatus.parse(new JSONObject()));
        JSONObject scheduleOnly = new JSONObject();
        scheduleOnly.put("smartChargeDto", new JSONObject().put("status", "1"));
        assertNull(ChargingStatus.parse(scheduleOnly));
    }

    @Test
    public void parseReadsAStateWrappedInData() throws Exception {
        JSONObject wrapped = new JSONObject();
        wrapped.put("data", page(1, 15, 45));

        ChargingStatus status = ChargingStatus.parse(wrapped);

        assertNotNull(status);
        assertTrue(status.offersChargeNow());
    }
}
