package com.bydwatch.companion.ui;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LocationMapPaddingTest {

    @Test
    public void viewportPaddingClearsCarAndUserMarkerRadiiOnAllSides() {
        float density = 3f;
        int topBarPx = 174;
        int sheetPx = 825;

        int[] pad = LocationMapActivity.computeViewportPadding(topBarPx, sheetPx, density);

        // Car marker bitmap is 72dp (36dp radius); padding must leave clear margin beyond the marker.
        int carRadiusPx = Math.round(36f * density);
        assertTrue("left padding must clear car marker radius", pad[0] > carRadiusPx);
        assertTrue("right padding must clear car marker radius", pad[2] > carRadiusPx);
        assertTrue("top padding must clear top bar + car marker radius", pad[1] > topBarPx + carRadiusPx);
        assertTrue("bottom padding must clear sheet + car marker radius", pad[3] > sheetPx + carRadiusPx);
        assertArrayEquals(new int[]{192, 174 + 156, 192, 825 + 156}, pad);
    }

    @Test
    public void clampPaddingPreservesValuesWhenViewportHasRoom() {
        int[] clamped = MapLibreMapSurface.clampPadding(192, 330, 192, 981, 1080, 2400, 192);
        assertArrayEquals(new int[]{192, 330, 192, 981}, clamped);
    }

    @Test
    public void clampPaddingScalesDownOnTightLandscapeViewport() {
        int[] clamped = MapLibreMapSurface.clampPadding(192, 330, 192, 981, 2400, 1080, 192);
        assertTrue("horizontal padding stays unchanged on wide screen", clamped[0] == 192 && clamped[2] == 192);
        assertTrue("vertical padding leaves at least minInnerPx", clamped[1] + clamped[3] <= 1080 - 192);
        assertTrue("vertical padding remains non-negative", clamped[1] >= 0 && clamped[3] >= 0);
    }

    @Test
    public void clampPaddingHandlesZeroAndNegativeInsets() {
        assertArrayEquals(new int[]{0, 0, 0, 0},
                MapLibreMapSurface.clampPadding(-10, -20, -30, -40, 1080, 2400, 64));
        assertArrayEquals(new int[]{100, 100, 100, 100},
                MapLibreMapSurface.clampPadding(100, 100, 100, 100, 0, 0, 64));
    }

    @Test
    public void fitDefersUntilMapStylePaddingAndNativeDimsAreReady() {
        assertFalse("no map yet",
                MapLibreMapSurface.fitReady(false, true, true, 1080, 2400));
        assertFalse("style not loaded",
                MapLibreMapSurface.fitReady(true, false, true, 1080, 2400));
        assertFalse("padding not applied",
                MapLibreMapSurface.fitReady(true, true, false, 1080, 2400));
        assertFalse("native width still zero",
                MapLibreMapSurface.fitReady(true, true, true, 0, 2400));
        assertFalse("native height still zero",
                MapLibreMapSurface.fitReady(true, true, true, 1080, 0));
        assertTrue(MapLibreMapSurface.fitReady(true, true, true, 1080, 2400));
    }
}
