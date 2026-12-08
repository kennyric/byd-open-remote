package com.bydwatch.companion.data;

import com.overdrive.app.byd.cloud.BydCloudClient;

import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertEquals;

public class ChargingExceptionTest {

    @Test
    public void notSupportedMapsToUnsupported() {
        assertEquals(ChargingException.Kind.UNSUPPORTED,
                ChargingException.classify(
                        new BydCloudClient.SmartChargeNotSupportedException("no smart charge")));
    }

    @Test
    public void vehicleUnreachableMapsToUnreachable() {
        assertEquals(ChargingException.Kind.UNREACHABLE,
                ChargingException.classify(
                        new BydCloudClient.SmartChargeVehicleUnreachableException(
                                "save", "code 6002")));
    }

    @Test
    public void authFailuresMapToAuth() {
        assertEquals(ChargingException.Kind.AUTH,
                ChargingException.classify(new IOException("session expired")));
        assertEquals(ChargingException.Kind.AUTH,
                ChargingException.classify(new IOException("login required")));
        assertEquals(ChargingException.Kind.AUTH,
                ChargingException.classify(new IOException("401")));
    }

    @Test
    public void everythingElseMapsToGeneric() {
        assertEquals(ChargingException.Kind.GENERIC,
                ChargingException.classify(new IOException("socket closed")));
        assertEquals(ChargingException.Kind.GENERIC,
                ChargingException.classify(null));
    }
}
