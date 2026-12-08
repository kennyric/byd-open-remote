package com.bydwatch.companion.ui;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Pattern;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Guards the charging screen against drifting away from the main page's card language and
 * against re-growing its own copy of the carousel.
 */
public class ChargingStyleParityTest {

    private static final String SHARED_CAROUSEL =
            "com.bydwatch.companion.ui.VehicleCarouselView";

    @Test
    public void chargingCardsUseTheSharedStyleAndThemeAttributes() throws Exception {
        String layout = read("src/main/res/layout/activity_charging.xml");

        assertTrue("charging cards must use the shared card style",
                layout.contains("@style/Widget.BydWatch.Card"));
        assertFalse("charging must not use a raw Material3 CardView style",
                layout.contains("Widget.Material3.CardView"));
        assertFalse("charging layout must not contain hex colours",
                Pattern.compile("#[0-9A-Fa-f]{3,8}").matcher(layout).find());
        assertTrue("body text must use the on-surface attribute",
                layout.contains("?attr/colorOnSurface"));
        assertTrue("secondary text must use on-surface-variant",
                layout.contains("?attr/colorOnSurfaceVariant"));
        assertTrue("cards must use a tonal surface attribute",
                layout.contains("?attr/colorSurfaceContainerHigh"));
    }

    @Test
    public void bothScreensInstantiateTheSameCarouselComponent() throws Exception {
        String mainLayout = read("src/main/res/layout/activity_main.xml");
        String chargingLayout = read("src/main/res/layout/activity_charging.xml");
        String mainSource = read("src/main/java/com/bydwatch/companion/ui/MainActivity.java");
        String chargingSource = read("src/main/java/com/bydwatch/companion/ui/ChargingActivity.java");

        assertTrue("main page must instantiate the shared carousel",
                mainLayout.contains(SHARED_CAROUSEL));
        assertTrue("charging page must instantiate the shared carousel",
                chargingLayout.contains(SHARED_CAROUSEL));
        assertTrue("main page must talk to VehicleCarouselView",
                mainSource.contains("VehicleCarouselView"));
        assertTrue("charging page must talk to VehicleCarouselView",
                chargingSource.contains("VehicleCarouselView"));
        assertFalse("main page must not inflate the carousel item itself",
                mainSource.contains("R.layout.item_vehicle_card"));
        assertFalse("charging page must not inflate the carousel item itself",
                chargingSource.contains("R.layout.item_vehicle_card"));
        assertFalse("main page must not keep the old swipe renderer",
                mainSource.contains("setupVehicleSwipeHandler"));
        assertFalse("main page must not keep the old dot renderer",
                mainSource.contains("rebuildVehicleDots"));
        assertFalse("charging page must not keep a scroll implementation",
                chargingSource.contains("HorizontalScrollView"));
        assertFalse("charging page must not keep a swipe tracker",
                chargingSource.contains("VelocityTracker"));
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app/" + relative);
        assertTrue("missing " + relative, file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
