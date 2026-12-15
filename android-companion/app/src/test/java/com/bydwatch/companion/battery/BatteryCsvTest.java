package com.bydwatch.companion.battery;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** CSV/JSON export formatting, including samples where the car reported no SOC. */
public class BatteryCsvTest {

    @Test
    public void theHeaderIsExact() {
        assertEquals("timestamp_iso,timestamp_epoch,soc_percent,soc_first_percent,odo_km,charging,source",
                BatteryCsv.HEADER);
    }

    @Test
    public void aRowCarriesEveryColumn() {
        BatterySample sample = new BatterySample(0L, 81, 80, 12_345, 1, "byd");

        assertEquals("1970-01-01T00:00:00Z,0,81,80,12345,1,byd", BatteryCsv.row(sample));
    }

    @Test
    public void aNullSocLeavesTheFieldEmpty() {
        BatterySample sample = new BatterySample(0L, null, null, null, 0, "byd");

        assertEquals("1970-01-01T00:00:00Z,0,,,,0,byd", BatteryCsv.row(sample));
    }

    @Test
    public void aSourceWithACommaIsQuoted() {
        BatterySample sample = new BatterySample(0L, 50, 50, null, 0, "a,b");

        assertTrue(BatteryCsv.row(sample).endsWith(",\"a,b\""));
    }

    @Test
    public void theCsvStartsWithTheHeaderAndHasOneRowPerSample() {
        List<BatterySample> samples = new ArrayList<>();
        samples.add(new BatterySample(0L, 50, 50, null, 0, "a"));
        samples.add(new BatterySample(60L, 51, 50, null, 0, "a"));

        String[] lines = BatteryCsv.csv(samples).split("\n");

        assertEquals(3, lines.length);
        assertEquals(BatteryCsv.HEADER, lines[0]);
        assertTrue(lines[1].startsWith("1970-01-01T00:00:00Z,0,50,50,"));
    }

    @Test
    public void theJsonExportCarriesMetaAndPoints() throws Exception {
        List<BatterySample> samples = new ArrayList<>();
        samples.add(new BatterySample(0L, 50, 50, 1200, 0, "a"));

        JSONObject json = new JSONObject(BatteryCsv.json("VIN123", "7d", samples));

        JSONObject meta = json.getJSONObject("meta");
        assertEquals("VIN123", meta.getString("vin"));
        assertEquals("7d", meta.getString("range"));
        assertEquals(1, meta.getInt("point_count"));
        assertTrue(meta.getString("generated_at").endsWith("Z"));
        assertEquals(1, json.getJSONArray("points").length());
        assertEquals(50, json.getJSONArray("points").getJSONObject(0).getInt("soc_percent"));
    }
}
