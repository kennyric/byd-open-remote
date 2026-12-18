package com.bydwatch.companion.data;

import android.app.Application;

import com.bydwatch.companion.battery.BatteryPoint;
import com.bydwatch.companion.model.VehicleStatus;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class BatterySamplingTest {

    private Application app;
    private LocationStore store;

    @Before
    public void setUp() {
        LocationStore.resetSingletonForTesting();
        app = RuntimeEnvironment.getApplication();
        store = LocationStore.get(app);
        store.resetForTesting();
    }

    @After
    public void tearDown() {
        LocationStore.resetSingletonForTesting();
    }

    @Test
    public void eachPollAppendsAFullBatterySample() {
        long ts = System.currentTimeMillis() / 1000L - 3600L;
        VehicleStatus status = new VehicleStatus.Builder(64, 155, true, false, null, 22, ts)
                .vin("VINBATT")
                .location(-5.420587, 105.269643, ts)
                .chargingState(VehicleStatus.CHARGING_ACTIVE)
                .chargePowerKw(7.2)
                .chargeRemainingMinutes(45)
                .totalMileageKm(12345)
                .build();

        long before = System.currentTimeMillis() / 1000L;
        store.recordNowForTesting(status, "test");
        long after = System.currentTimeMillis() / 1000L;

        List<BatteryPoint> points = store.batteryPoints("VINBATT", 0L, Long.MAX_VALUE);
        assertEquals(1, points.size());
        BatteryPoint point = points.get(0);
        assertTrue(point.ts >= before && point.ts <= after);
        assertEquals(ts, store.lastTimestampForTesting());
        assertEquals(Integer.valueOf(64), point.soc);
        assertEquals(Integer.valueOf(VehicleStatus.CHARGING_ACTIVE), point.charging);
        assertEquals(Double.valueOf(7.2), point.chargeKw);
        assertEquals(Integer.valueOf(45), point.remainingMin);
        assertEquals(Integer.valueOf(12345), point.odoKm);
        assertEquals(Integer.valueOf(155), point.rangeKm);
        assertEquals(1, store.rowCountForTesting());
    }

    @Test
    public void aPollWithoutLocationStillSamplesTheBatteryButUnknownFieldsStayNull() {
        long before = System.currentTimeMillis() / 1000L;
        VehicleStatus status = new VehicleStatus.Builder(50, 180, false, false, null, 22, before - 90L)
                .vin("VINBATT")
                .chargingState(VehicleStatus.CHARGING_UNKNOWN)
                .chargePowerKw(0.0)
                .build();

        store.recordNowForTesting(status, "test");

        List<BatteryPoint> points = store.batteryPoints("VINBATT", 0L, Long.MAX_VALUE);
        assertEquals(1, points.size());
        BatteryPoint point = points.get(0);
        long after = System.currentTimeMillis() / 1000L;
        assertTrue(point.ts >= before && point.ts <= after);
        assertEquals(Integer.valueOf(50), point.soc);
        assertEquals(Integer.valueOf(VehicleStatus.CHARGING_UNKNOWN), point.charging);
        assertNull(point.chargeKw);
        assertNull(point.remainingMin);
        assertNull(point.odoKm);
        assertEquals(Integer.valueOf(180), point.rangeKm);
        assertEquals("loc_ping still skips a fix without coordinates", 0, store.rowCountForTesting());
    }

    @Test
    public void aZeroSocPollStoresNullSoc() {
        long ts = System.currentTimeMillis() / 1000L - 75L;
        VehicleStatus status = new VehicleStatus.Builder(0, 300, false, false, null, 22, ts)
                .vin("VINBATT")
                .chargingState(VehicleStatus.CHARGING_UNKNOWN)
                .build();

        store.recordNowForTesting(status, "test");

        List<BatteryPoint> points = store.batteryPoints("VINBATT", 0L, Long.MAX_VALUE);
        assertEquals(1, points.size());
        assertNull(points.get(0).soc);
    }

    @Test
    public void repeatedPollsSharingOneGpsFixKeepDistinctBatterySamples() {
        long gpsTs = System.currentTimeMillis() / 1000L - 120L;
        long before = System.currentTimeMillis() / 1000L;
        VehicleStatus first = new VehicleStatus.Builder(64, 155, true, false, null, 22, gpsTs)
                .vin("VINBATT")
                .location(-5.420587, 105.269643, gpsTs)
                .build();
        VehicleStatus second = first.toBuilder().soc(60).build();

        store.recordNowForTesting(first, "test");
        store.recordNowForTesting(second, "test");
        long after = System.currentTimeMillis() / 1000L;

        List<BatteryPoint> points = store.batteryPoints("VINBATT", 0L, Long.MAX_VALUE);
        assertEquals(2, points.size());
        assertEquals(Integer.valueOf(64), points.get(0).soc);
        assertEquals(Integer.valueOf(60), points.get(1).soc);
        assertTrue(points.get(0).ts >= before && points.get(0).ts <= after + 2);
        assertTrue(points.get(1).ts > points.get(0).ts);
        assertTrue(points.get(1).ts <= after + 2);
        assertEquals(1, store.rowCountForTesting());
        assertEquals(gpsTs, store.lastTimestampForTesting());
    }

    @Test
    public void batteryPointsAreOrderedAscendingAndFilteredByVinAndWindow() {
        long now = System.currentTimeMillis() / 1000L;
        VehicleStatus early = new VehicleStatus.Builder(40, 100, false, false, null, 22, now - 300L)
                .vin("VIN_A")
                .location(-5.420587, 105.269643, now - 300L)
                .build();
        VehicleStatus middle = new VehicleStatus.Builder(50, 120, false, false, null, 22, now - 200L)
                .vin("VIN_A")
                .location(-5.420587, 105.269643, now - 200L)
                .build();
        VehicleStatus late = new VehicleStatus.Builder(60, 140, false, false, null, 22, now - 100L)
                .vin("VIN_A")
                .location(-5.420587, 105.269643, now - 100L)
                .build();
        VehicleStatus otherCar = new VehicleStatus.Builder(70, 160, false, false, null, 22, now - 150L)
                .vin("VIN_B")
                .location(-5.420587, 105.269643, now - 150L)
                .build();

        store.recordNowForTesting(early, "test");
        store.recordNowForTesting(middle, "test");
        store.recordNowForTesting(late, "test");
        store.recordNowForTesting(otherCar, "test");

        List<BatteryPoint> points = store.batteryPoints("VIN_A", 0L, Long.MAX_VALUE);
        assertEquals(3, points.size());
        assertEquals(Integer.valueOf(40), points.get(0).soc);
        assertEquals(Integer.valueOf(50), points.get(1).soc);
        assertEquals(Integer.valueOf(60), points.get(2).soc);
        assertTrue(points.get(0).ts < points.get(1).ts);
        assertTrue(points.get(1).ts < points.get(2).ts);

        long middleTs = points.get(1).ts;
        List<BatteryPoint> windowed = store.batteryPoints("VIN_A", middleTs, middleTs);
        assertEquals(1, windowed.size());
        assertEquals(Integer.valueOf(50), windowed.get(0).soc);
        assertEquals(1, store.batteryPoints("VIN_B", 0L, Long.MAX_VALUE).size());
        assertTrue(store.batteryPoints("VIN_C", 0L, Long.MAX_VALUE).isEmpty());
    }
}
