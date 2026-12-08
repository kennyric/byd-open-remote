package com.bydwatch.companion.ui;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Structural checks for the approved option-A charging layout. */
public class ChargingLayoutTest {

    @Test
    public void repeatSegmentsAndDayPillsShareEqualWidths() throws Exception {
        String layout = read("src/main/res/layout/activity_charging.xml");

        String segments = between(layout,
                "android:id=\"@+id/repeatButtons\"",
                "</LinearLayout>");
        assertEquals("three equal repeat segments", 3, count(segments, "android:layout_weight=\"1\""));
        assertEquals("three zero-width weighted segments", 3,
                count(segments, "android:layout_width=\"0dp\""));
        assertFalse("repeat segments must not use the outlined style",
                segments.contains("Widget.Material3.Button.OutlinedButton"));
        assertEquals("repeat segments use TextButton", 3,
                count(segments, "Widget.Material3.Button.TextButton"));
        assertEquals("only the indicator paints the pill", 3,
                count(segments, "android:background=\"@android:color/transparent\""));
        assertEquals("drawable owns the tint", 3,
                count(segments, "app:backgroundTint=\"@null\""));
        assertEquals("no press elevation lift", 3,
                count(segments, "android:stateListAnimator=\"@null\""));
        assertEquals("all segment insets are zero", 3,
                count(segments, "android:insetLeft=\"0dp\""));
        assertEquals("all segment insets are zero", 3,
                count(segments, "android:insetRight=\"0dp\""));
        assertEquals("segments have no outline", 3,
                count(segments, "app:strokeWidth=\"0dp\""));
        assertFalse("buttons must not carry the old pill selector",
                segments.contains("bg_charging_segment_pill"));

        String textSelector = read("src/main/res/color/charging_segment_text.xml");
        assertTrue(textSelector.contains("?attr/colorOnPrimary"));
        assertTrue(textSelector.contains("?attr/colorOnSurfaceVariant"));

        String days = between(layout,
                "android:id=\"@+id/dayChips\"",
                "</LinearLayout>");
        assertEquals("seven equal day pills", 7, count(days, "android:layout_weight=\"1\""));
        assertEquals("seven zero-width weighted day pills", 7,
                count(days, "android:layout_width=\"0dp\""));
        assertEquals("day pills use the TextButton style", 7,
                count(days, "Widget.Material3.Button.TextButton"));
        assertEquals("day pills draw the checked pill selector", 7,
                count(days, "android:background=\"@drawable/bg_charging_day_pill\""));
        assertEquals("day pill drawable owns the tint", 7,
                count(days, "app:backgroundTint=\"@null\""));
        assertEquals("day pills have no outline", 7,
                count(days, "app:strokeWidth=\"0dp\""));
        assertEquals("no press elevation on day pills", 7,
                count(days, "android:stateListAnimator=\"@null\""));
        assertEquals("day gaps use the shared 6dp spacing", 7,
                count(days, "android:layout_marginHorizontal=\"@dimen/charging_day_gap\""));
        assertEquals("day text uses 11.5sp", 7,
                count(days, "android:textSize=\"@dimen/charging_day_text\""));

        assertFalse("no OutlinedButton may remain in the charging layout",
                layout.contains("Widget.Material3.Button.OutlinedButton"));
    }

    @Test
    public void timesAreButtonsAndTheBarIsReadOnly() throws Exception {
        String layout = read("src/main/res/layout/activity_charging.xml");
        String activity = read("src/main/java/com/bydwatch/companion/ui/ChargingActivity.java");
        String bar = read("src/main/java/com/bydwatch/companion/ui/ChargingWindowBarView.java");

        assertTrue(layout.contains("android:id=\"@+id/btnStartTime\""));
        assertTrue(layout.contains("android:id=\"@+id/btnEndTime\""));
        assertTrue(layout.contains("android:id=\"@+id/chipNextDay\""));
        assertTrue("bar must not be clickable",
                layout.contains("android:id=\"@+id/windowBar\"")
                        && layout.contains("android:clickable=\"false\""));
        assertTrue("bar must be focusable for TalkBack",
                layout.contains("android:focusable=\"true\""));
        assertFalse("bar must not draw a thumb", bar.contains("drawCircle"));
        assertFalse("bar must not keep a dot radius", bar.contains("DOT_RADIUS"));
        assertEquals(3f, ChargingWindowBarView.SEGMENT_CORNER_DP, 0.001f);
        assertTrue("bar segments share the track rounding",
                bar.contains("SEGMENT_CORNER_DP = 3f"));

        assertTrue("toggle group height is 40dp",
                read("src/main/res/values/dimens.xml")
                        .contains("<dimen name=\"charging_segment_height\">40dp</dimen>"));
        assertTrue("pill radius is exactly height/2",
                read("src/main/res/values/dimens.xml")
                        .contains("<dimen name=\"charging_segment_pill_radius\">20dp</dimen>"));
        assertTrue("outer track radius equals the pill radius",
                read("src/main/res/drawable/bg_charging_segment_track.xml")
                        .contains("@dimen/charging_segment_pill_radius"));

        String pill = read("src/main/res/drawable/bg_charging_segment_indicator.xml");
        assertTrue("indicator drawable exists",
                layout.contains("android:id=\"@+id/segmentIndicator\"")
                        && layout.contains("@drawable/bg_charging_segment_indicator"));
        assertTrue("indicator is primary", pill.contains("?attr/colorPrimary"));
        assertTrue("indicator corners use the shared radius",
                pill.contains("@dimen/charging_segment_pill_radius"));

        String dayPill = read("src/main/res/drawable/bg_charging_day_pill.xml");
        assertTrue("day pill selector exists",
                dayPill.contains("android:state_checked=\"true\""));
        assertTrue("checked day pill is primary", dayPill.contains("?attr/colorPrimary"));
        assertTrue("unchecked day pill is tonal",
                dayPill.contains("?attr/colorSurfaceContainerHigh"));
        assertTrue("day pill corners are 17dp",
                dayPill.contains("@dimen/charging_day_pill_radius"));
        assertTrue("day gap is 6dp between pills",
                read("src/main/res/values/dimens.xml")
                        .contains("<dimen name=\"charging_day_gap\">3dp</dimen>"));
        assertTrue("day pill radius is 17dp",
                read("src/main/res/values/dimens.xml")
                        .contains("<dimen name=\"charging_day_pill_radius\">17dp</dimen>"));
        assertTrue("day text is 11.5sp",
                read("src/main/res/values/dimens.xml")
                        .contains("<dimen name=\"charging_day_text\">11.5sp</dimen>"));

        assertTrue(activity.contains("MaterialTimePicker"));
        assertTrue(activity.contains("INPUT_MODE_KEYBOARD"));
        assertFalse("old platform TimePickerDialog must be gone",
                activity.contains("TimePickerDialog"));
        assertFalse("bar must not handle touch", bar.contains("onTouchEvent"));
        assertFalse("bar must not install a touch listener",
                bar.contains("setOnTouchListener"));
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
