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
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
