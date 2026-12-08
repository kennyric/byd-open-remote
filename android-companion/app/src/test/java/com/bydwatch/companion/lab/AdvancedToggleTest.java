package com.bydwatch.companion.lab;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The Advanced screen must expose exactly one control per menu pref. */
public class AdvancedToggleTest {

    @Test
    public void overdriveHasOneVisibleControl() throws Exception {
        String layout = read("src/main/res/layout/activity_advanced.xml");
        String advanced = read("src/main/java/com/bydwatch/companion/lab/AdvancedActivity.java");
        String main = read("src/main/java/com/bydwatch/companion/ui/MainActivity.java");

        assertEquals("Menus card must own the only Overdrive toggle",
                1, count(layout, "@+id/switchAdvShowOverdriveMenu"));
        assertFalse("duplicate Overdrive id must be gone",
                Pattern.compile("switchAdvShowOverdrive(?![A-Za-z])").matcher(layout).find());
        assertFalse("AdvancedActivity must not reference the removed id",
                Pattern.compile("R\\.id\\.switchAdvShowOverdrive(?![A-Za-z])")
                        .matcher(advanced).find());
        assertFalse("AdvancedActivity must not write the legacy pref",
                advanced.contains("CarWebPrefs.setShowOverdrive"));
        assertFalse("AdvancedActivity must not read the legacy pref",
                advanced.contains("CarWebPrefs.showOverdrive"));
        assertFalse("drawer visibility must not read the legacy pref",
                main.contains("CarWebPrefs.showOverdrive"));
    }

    @Test
    public void watchBridgeHasOneVisibleControlAndOneGate() throws Exception {
        String layout = read("src/main/res/layout/activity_advanced.xml");
        String advanced = read("src/main/java/com/bydwatch/companion/lab/AdvancedActivity.java");
        String main = read("src/main/java/com/bydwatch/companion/ui/MainActivity.java");

        assertEquals("Menus card must own the only Watch Bridge toggle",
                1, count(layout, "@+id/switchAdvShowWatchBridgeMenu"));
        assertTrue(advanced.contains("configStore.isShowWatchBridgeMenu()"));
        assertTrue(advanced.contains("configStore.setShowWatchBridgeMenu("));
        assertTrue(main.contains("showWatchBridgeMenuItem(configStore)"));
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

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app/" + relative);
        assertTrue("missing " + relative, file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
