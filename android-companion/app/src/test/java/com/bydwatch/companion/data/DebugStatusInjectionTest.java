package com.bydwatch.companion.data;

import android.content.Context;

import com.bydwatch.companion.model.VehicleStatus;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Proves the debug injection uses the production raw-payload mapping and stays inert when the
 * debug flag is off.
 */
@RunWith(RobolectricTestRunner.class)
public class DebugStatusInjectionTest {

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        //noinspection ResultOfMethodCallIgnored
        new File(context.getFilesDir(), DebugStatusInjection.FILE_NAME).delete();
    }

    @After
    public void tearDown() {
        //noinspection ResultOfMethodCallIgnored
        new File(context.getFilesDir(), DebugStatusInjection.FILE_NAME).delete();
    }

    @Test
    public void sharedMapperReadsTheRawPayloadAndKeepsTheLiveUnknownSentinel() throws Exception {
        JSONObject raw = new JSONObject()
                .put("elecPercent", 71)
                .put("enduranceMileage", 214)
                .put("totalMileage", 25398)
                .put("leftFrontTirepressure", 2.4)
                .put("trunkLid", 0)
                .put("vehicleState", 2)
                .put("chargingState", 0)
                .put("tempInCar", -129)
                .put("latitude", -6.2)
                .put("longitude", 106.8)
                .put("direction", 90)
                .put("gpsTimeStamp", 1_795_782_647L);

        VehicleStatus status = CloudBydGateway.mapRawStatus(raw, "TESTVIN", null);

        assertEquals(71, status.soc);
        assertEquals(214, status.rangeKm);
        assertNotNull(status.totalMileageKm);
        assertEquals(25398, status.totalMileageKm.intValue());
        // -129 is outside the live path's valid range, so it must stay unknown rather than be
        // special-cased by the debug path.
        assertNull(status.cabinTempC);
    }

    @Test
    public void debugOffInjectionIsANoOpEvenWhenTheFileExists() throws Exception {
        File file = new File(context.getFilesDir(), DebugStatusInjection.FILE_NAME);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write("{\"elecPercent\":71}".getBytes(StandardCharsets.UTF_8));
        }

        assertNull(DebugStatusInjection.load(context, null, false));
        assertNotNull(DebugStatusInjection.load(context, null, true));
    }
}
