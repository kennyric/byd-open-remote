package com.overdrive.app.byd.cloud;

import com.overdrive.app.byd.cloud.crypto.BydCryptoUtils;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BydCloudImmediateChargeTest {

    private static final String VIN = "LGX_IMMEDIATE_1";

    @Test
    public void slowPendingChangeResultFallsBackToHomePageChargingState() throws Exception {
        FakeImmediateClient client = new FakeImmediateClient();
        client.startResponse = encryptedResponse(client, "0",
                new JSONObject().put("requestSerial", "serial-1"));
        client.changeResultResponses.add(encryptedResponse(client, "0",
                new JSONObject().put("res", 1)));
        client.homePage = new JSONObject()
                .put("chargingState", 1)
                .put("connectState", 0)
                .put("soc", 50);

        assertTrue(client.startChargingNow(VIN));
        assertEquals("changeResult must be polled for the 10 x 3s window",
                10, client.changeResultCalls);
        assertEquals(1, client.homePageCalls);
        assertEquals(1, client.changeStatusCalls);
    }

    @Test
    public void pendingChangeResultFallsBackToHomePageConnectedPlugOnlyIsNotStarted() throws Exception {
        FakeImmediateClient client = new FakeImmediateClient();
        client.startResponse = encryptedResponse(client, "0",
                new JSONObject().put("requestSerial", "serial-2"));
        client.changeResultResponses.add(encryptedResponse(client, "0",
                new JSONObject().put("res", 1)));
        client.homePage = new JSONObject()
                .put("chargingState", 15)
                .put("connectState", 1)
                .put("soc", 50);

        assertFalse(client.startChargingNow(VIN));
        assertEquals(10, client.changeResultCalls);
        assertEquals(1, client.homePageCalls);
    }

    @Test
    public void homePageConnectedPlugOnlyDoesNotConfirmChargeStarted() throws Exception {
        JSONObject homePage = new JSONObject()
                .put("chargingState", 15)
                .put("connectState", 1);

        assertFalse(BydCloudClient.homePageConfirmsChargeStarted(homePage));
    }

    @Test
    public void homePageActiveChargingStateConfirmsChargeStarted() throws Exception {
        JSONObject homePage = new JSONObject()
                .put("chargingState", 1)
                .put("connectState", 0);

        assertTrue(BydCloudClient.homePageConfirmsChargeStarted(homePage));
    }

    @Test
    public void pendingChangeResultWithHomePageNotStartedReturnsFalse() throws Exception {
        FakeImmediateClient client = new FakeImmediateClient();
        client.startResponse = encryptedResponse(client, "0",
                new JSONObject().put("requestSerial", "serial-3"));
        client.changeResultResponses.add(encryptedResponse(client, "0",
                new JSONObject().put("res", 1)));
        client.homePage = new JSONObject()
                .put("chargingState", 15)
                .put("connectState", 0)
                .put("soc", 50);

        assertFalse(client.startChargingNow(VIN));
        assertEquals(10, client.changeResultCalls);
        assertEquals(1, client.homePageCalls);
    }

    @Test
    public void terminalChangeResultFailureIsAnErrorWithoutHomePageFallback() throws Exception {
        FakeImmediateClient client = new FakeImmediateClient();
        client.startResponse = encryptedResponse(client, "0",
                new JSONObject().put("requestSerial", "serial-4"));
        client.changeResultResponses.add(encryptedResponse(client, "0",
                new JSONObject().put("res", 3)));
        client.homePage = new JSONObject().put("chargingState", 1).put("connectState", 1);

        assertFalse(client.startChargingNow(VIN));
        assertEquals(1, client.changeResultCalls);
        assertEquals(0, client.homePageCalls);
    }

    @Test
    public void changeResultCloudRejectionIsAnErrorWithoutHomePageFallback() throws Exception {
        FakeImmediateClient client = new FakeImmediateClient();
        client.startResponse = encryptedResponse(client, "0",
                new JSONObject().put("requestSerial", "serial-5"));
        client.changeResultResponses.add(encryptedResponse(client, "5001", null));
        client.homePage = new JSONObject().put("chargingState", 1).put("connectState", 1);

        assertFalse(client.startChargingNow(VIN));
        assertEquals(1, client.changeResultCalls);
        assertEquals(0, client.homePageCalls);
    }

    @Test
    public void changeChargeStatueCloudRejectionIsAnErrorWithoutPolling() throws Exception {
        FakeImmediateClient client = new FakeImmediateClient();
        client.startResponse = encryptedResponse(client, "5001", null);
        client.homePage = new JSONObject().put("chargingState", 1).put("connectState", 1);

        assertFalse(client.startChargingNow(VIN));
        assertEquals(1, client.changeStatusCalls);
        assertEquals(0, client.changeResultCalls);
        assertEquals(0, client.homePageCalls);
    }

    @Test
    public void acceptedStartWithoutRequestSerialFallsBackToHomePage() throws Exception {
        FakeImmediateClient client = new FakeImmediateClient();
        client.startResponse = encryptedResponse(client, "0", new JSONObject());
        client.homePage = new JSONObject().put("chargingState", 1).put("connectState", 0);

        assertTrue(client.startChargingNow(VIN));
        assertEquals(0, client.changeResultCalls);
        assertEquals(1, client.homePageCalls);
    }

    @Test
    public void terminalChangeResultSuccessConfirmsStart() throws Exception {
        FakeImmediateClient client = new FakeImmediateClient();
        client.startResponse = encryptedResponse(client, "0",
                new JSONObject().put("requestSerial", "serial-6"));
        client.changeResultResponses.add(encryptedResponse(client, "0",
                new JSONObject().put("res", 2)));
        client.homePage = new JSONObject().put("chargingState", 1).put("connectState", 1);

        assertTrue(client.startChargingNow(VIN));
        assertEquals(1, client.changeResultCalls);
    }

    @Test
    public void transientPollFailureStillFallsBackToHomePage() throws Exception {
        FakeImmediateClient client = new FakeImmediateClient();
        client.startResponse = encryptedResponse(client, "0",
                new JSONObject().put("requestSerial", "serial-7"));
        client.failPollNetwork = true;
        client.homePage = new JSONObject().put("chargingState", 1).put("connectState", 0);

        assertTrue(client.startChargingNow(VIN));
        assertEquals(1, client.homePageCalls);
    }

    private static JSONObject encryptedResponse(
            FakeImmediateClient client, String code, JSONObject payload) throws Exception {
        JSONObject response = new JSONObject();
        response.put("code", code);
        if (payload != null) {
            response.put("respondData", BydCryptoUtils.aesEncryptHex(
                    payload.toString(), client.session.contentKey()));
        }
        return response;
    }

    private static final class FakeImmediateClient extends BydCloudClient {
        final BydCloudSession session = new BydCloudSession("123456",
                "0123456789abcdef0123456789abcdef",
                "0123456789abcdef0123456789abcdef");
        JSONObject startResponse;
        final List<JSONObject> changeResultResponses = new ArrayList<>();
        JSONObject homePage;
        int changeStatusCalls;
        int changeResultCalls;
        int homePageCalls;
        boolean failPollNetwork;

        FakeImmediateClient() {
            super(new BydCloudConfig());
        }

        @Override
        public synchronized BydCloudSession ensureSession() {
            return session;
        }

        @Override
        JSONObject postAccountSecure(String endpoint, JSONObject outer) throws IOException {
            if (endpoint.endsWith("/changeChargeStatue")) {
                changeStatusCalls++;
                return startResponse;
            }
            if (endpoint.endsWith("/changeResult")) {
                changeResultCalls++;
                if (failPollNetwork) throw new IOException("poll network down");
                int index = Math.min(changeResultCalls - 1,
                        changeResultResponses.size() - 1);
                return changeResultResponses.get(index);
            }
            throw new IOException("unexpected endpoint " + endpoint);
        }

        @Override
        public JSONObject fetchSmartChargingStatus(String vin) throws IOException {
            homePageCalls++;
            if (homePage == null) throw new IOException("homePage failed");
            return homePage;
        }

        @Override
        void sleepForSmartChargePoll(long sleepMs) {
            // Tests do not need to wait through the real polling window.
        }
    }
}
