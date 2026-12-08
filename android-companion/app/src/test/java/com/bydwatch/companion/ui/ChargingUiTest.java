package com.bydwatch.companion.ui;

import com.bydwatch.companion.model.VehicleSummary;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ChargingUiTest {

    @Test
    public void carouselSelectionChangesTheSaveTarget() {
        List<VehicleSummary> cars = Arrays.asList(
                new VehicleSummary("VIN_A", "Atto 3", "", ""),
                new VehicleSummary("VIN_B", "Seal", "", ""));

        assertEquals("VIN_B", ChargingActivity.vinAt(cars, 1));
        assertEquals(1, ChargingActivity.indexOfVin(cars, "VIN_B"));
        // A switched car reloads into loadedVin, so the save guard accepts the new VIN.
        assertEquals("VIN_B", ChargingActivity.saveVin("VIN_B", "VIN_B"));
        assertTrue(ChargingActivity.isSameTarget("VIN_B", "VIN_B"));
        assertNull(ChargingActivity.saveVin("VIN_A", "VIN_B"));
        assertFalse(ChargingActivity.isSameTarget("VIN_A", "VIN_B"));
        assertNull(ChargingActivity.vinAt(cars, 2));
    }

    @Test
    public void singleCarHidesTheCarousel() {
        assertFalse(ChargingActivity.showCarousel(0));
        assertFalse(ChargingActivity.showCarousel(1));
        assertTrue(ChargingActivity.showCarousel(2));
    }

    @Test
    public void weekdayChipsRestoreTheSavedDays() {
        boolean[] state = ChargingActivity.weekdayChipStateFor("0,2,4");
        assertTrue(state[0]);
        assertFalse(state[1]);
        assertTrue(state[2]);
        assertFalse(state[3]);
        assertTrue(state[4]);
        assertFalse(state[5]);
        assertFalse(state[6]);
    }

    @Test
    public void emptyCustomDaysCannotBeSaved() {
        assertFalse(ChargingActivity.canSaveCustomDays(java.util.Collections.emptyList()));
        assertTrue(ChargingActivity.canSaveCustomDays(
                java.util.Collections.singletonList(0)));
    }

    @Test
    public void overnightWindowProducesExactlyTwoSegments() {
        int[][] segments = ChargingWindowBarView.windowSegments("22:30", "17:15");

        assertEquals(2, segments.length);
        assertArrayEquals(new int[]{22 * 60 + 30, 24 * 60}, segments[0]);
        assertArrayEquals(new int[]{0, 17 * 60 + 15}, segments[1]);
    }

    @Test
    public void sameDayWindowProducesOneSegment() {
        int[][] segments = ChargingWindowBarView.windowSegments("09:00", "17:00");

        assertEquals(1, segments.length);
        assertArrayEquals(new int[]{9 * 60, 17 * 60}, segments[0]);
    }

    @Test
    public void fullEndRunsToMidnight() {
        int[][] segments = ChargingWindowBarView.windowSegments("22:00",
                com.bydwatch.companion.model.ChargingSchedule.END_FULL);

        assertEquals(1, segments.length);
        assertArrayEquals(new int[]{22 * 60, 24 * 60}, segments[0]);
    }

    @Test
    public void chargingActivityHasNoHardcodedColourConstants() throws Exception {
        String source = readSource("src/main/java/com/bydwatch/companion/ui/ChargingActivity.java",
                "app/src/main/java/com/bydwatch/companion/ui/ChargingActivity.java");
        assertFalse("hex colour literal found",
                Pattern.compile("0x[0-9A-Fa-f]{6,8}").matcher(source).find());
        assertFalse("Color.rgb found", source.contains("Color.rgb"));
        assertFalse("Color.parseColor found", source.contains("Color.parseColor"));
        assertFalse("android.graphics.Color import found",
                source.contains("import android.graphics.Color;"));
        assertFalse("local date scheduler must be gone",
                source.contains("ChargingCustomDate"));
        assertFalse("WorkManager scheduler must be gone",
                source.contains("ChargingScheduler"));
        assertFalse("pending-date store must be gone",
                source.contains("ChargingPendingStore"));
    }

    private static String readSource(String... candidates) throws Exception {
        for (String candidate : candidates) {
            File file = new File(candidate);
            if (file.isFile()) {
                return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("ChargingActivity.java not found");
    }
}
