package com.bydwatch.companion.ui;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Structural checks for the battery history layout. */
public class BatteryLayoutTest {

    private static final String BUTTON_OPEN =
            "<com.google.android.material.button.MaterialButton";

    @Test
    public void rangeToggleGroupHasFourWeightedButtonsWithoutCustomBackground() throws Exception {
        String layout = read("src/main/res/layout/activity_battery.xml");

        assertTrue("range group must be a MaterialButtonToggleGroup",
                layout.contains(
                        "<com.google.android.material.button.MaterialButtonToggleGroup\n"
                                + "                    android:id=\"@+id/groupBatteryRange\""));
        String group = between(layout,
                "android:id=\"@+id/groupBatteryRange\"",
                "</com.google.android.material.button.MaterialButtonToggleGroup>");

        assertEquals("four range buttons", 4, count(group, BUTTON_OPEN));
        assertEquals("four weighted range buttons", 4, count(group, "android:layout_weight=\"1\""));
        assertFalse("MaterialButton in a toggle group must not declare android:background",
                group.contains("android:background="));
    }

    @Test
    public void batteryActivityUsesOneMergedActivityList() throws Exception {
        String layout = read("src/main/res/layout/activity_battery.xml");

        assertTrue("Activity heading must exist",
                layout.contains("android:text=\"@string/battery_activity\""));
        assertTrue("Activity container must exist",
                layout.contains("android:id=\"@+id/containerBatteryActivity\""));
        assertTrue("Activity empty state must exist",
                layout.contains("android:id=\"@+id/tvBatteryNoActivity\""));
        assertFalse("old charges heading must be gone",
                layout.contains("@string/battery_recent_charges"));
        assertFalse("old discharges heading must be gone",
                layout.contains("@string/battery_recent_discharges"));
        assertFalse("old charges container must be gone",
                layout.contains("containerBatterySessions"));
        assertFalse("old discharges container must be gone",
                layout.contains("containerBatteryDischarges"));
    }

    @Test
    public void sessionRowHasSharedUntruncatedThreeLineSchema() throws Exception {
        String row = read("src/main/res/layout/item_battery_session.xml");

        assertTrue(row.contains("android:id=\"@+id/ivSessionIcon\""));
        assertTrue(row.contains("android:id=\"@+id/tvSessionTitle\""));
        assertTrue(row.contains("android:id=\"@+id/tvSessionSub\""));
        assertTrue(row.contains("android:id=\"@+id/tvSessionSoc\""));
        assertTrue(row.contains("android:id=\"@+id/tvSessionDelta\""));
        assertTrue(row.contains("android:id=\"@+id/tvSessionKwh\""));
        assertTrue(row.contains("android:id=\"@+id/tvSessionCost\""));
        assertFalse("row text must not ellipsize at 360dp", row.contains("ellipsize"));
        assertFalse("row text must not cap lines", row.contains("maxLines"));
    }

    @Test
    public void batteryTilesUseMeasuredFactTitles() throws Exception {
        String layout = read("src/main/res/layout/activity_battery.xml");

        assertTrue(layout.contains("android:text=\"@string/battery_tile_energy\""));
        assertTrue(layout.contains("android:text=\"@string/battery_tile_consumption\""));
        assertTrue(layout.contains("android:text=\"@string/battery_tile_last_charge\""));
        assertTrue(layout.contains("android:text=\"@string/battery_tile_last_full\""));
        assertFalse("health tile label must be replaced",
                layout.contains("@string/battery_tile_health"));
        assertFalse("cycles tile label must be replaced",
                layout.contains("@string/battery_tile_cycles"));
        assertTrue(layout.contains("android:id=\"@+id/tvBatteryHealthValue\""));
        assertTrue(layout.contains("android:id=\"@+id/tvBatteryCyclesValue\""));
        assertTrue(layout.contains("android:id=\"@+id/tvBatteryLastFullCaption\""));
    }

    @Test
    public void dischargeRowResourcesAndColorsExist() throws Exception {
        String activity = read("src/main/java/com/bydwatch/companion/battery/BatteryActivity.java");
        String trending = read("src/main/res/drawable/ic_trending_down.xml");
        String strings = read("src/main/res/values/strings.xml");
        String stringsIn = read("src/main/res/values-in/strings.xml");

        assertTrue(activity.contains("R.drawable.ic_trending_down"));
        assertTrue(activity.contains("R.color.accent_amber_bg"));
        assertTrue(activity.contains("R.color.accent_amber"));
        assertTrue(trending.contains("<vector") && trending.contains("pathData"));
        assertTrue(strings.contains("name=\"battery_activity\""));
        assertTrue(stringsIn.contains("name=\"battery_activity\""));
    }

    @Test
    public void shareJsonUsesTheSameTonalButtonStyleAsCsvButtons() throws Exception {
        String layout = read("src/main/res/layout/activity_battery.xml");
        int idIndex = layout.indexOf("android:id=\"@+id/btnShareJson\"");
        int start = layout.lastIndexOf(
                "<com.google.android.material.button.MaterialButton", idIndex);
        int end = layout.indexOf("/>", idIndex) + 2;
        assertTrue("Share JSON button must exist", idIndex >= 0 && start >= 0 && end > start);
        String shareJson = layout.substring(start, end);

        assertTrue("Share JSON must be tonal",
                shareJson.contains("Widget.Material3.Button.TonalButton"));
        assertFalse("Share JSON must not be a text button",
                shareJson.contains("Widget.Material3.Button.TextButton"));
        assertTrue("Share JSON must match pill radius",
                shareJson.contains("app:cornerRadius=\"999dp\""));
    }

    @Test
    public void readHelperNormalizesCrLfLineEndings() throws Exception {
        File temp = Files.createTempFile("battery-layout-crlf-", ".xml").toFile();
        try {
            Files.write(temp.toPath(),
                    ("<com.google.android.material.button.MaterialButtonToggleGroup\r\n"
                            + "                    android:id=\"@+id/groupBatteryRange\"\r\n")
                            .getBytes(StandardCharsets.UTF_8));
            assertEquals(
                    "<com.google.android.material.button.MaterialButtonToggleGroup\n"
                            + "                    android:id=\"@+id/groupBatteryRange\"\n",
                    read(temp));
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }

    private static int count(String source, String needle) {
        int total = 0;
        int index = 0;
        while ((index = source.indexOf(needle, index)) >= 0) {
            total++;
            index += needle.length();
        }
        return total;
    }

    private static String between(String source, String startMarker, String endMarker) {
        int start = source.indexOf(startMarker);
        int end = source.indexOf(endMarker, start + startMarker.length());
        assertTrue("missing marker " + startMarker, start >= 0);
        assertTrue("missing marker " + endMarker, end > start);
        return source.substring(start, end);
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app/" + relative);
        assertTrue("missing " + relative, file.isFile());
        return read(file);
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n")
                .replace("\r", "\n");
    }
}
