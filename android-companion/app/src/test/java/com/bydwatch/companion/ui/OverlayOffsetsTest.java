package com.bydwatch.companion.ui;

import android.content.Context;
import android.content.SharedPreferences;

import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.SecureConfigStore;
import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.RoutedJourney;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

@RunWith(RobolectricTestRunner.class)
public class OverlayOffsetsTest {

    private SecureConfigStore store;

    @Before
    public void setUp() {
        Context context = RuntimeEnvironment.getApplication();
        SharedPreferences prefs = context.getSharedPreferences(
                "overlay_offsets_test", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        store = new SecureConfigStore(prefs);
    }

    @Test
    public void freshStoreDefaultsToAnchoredZeroOffsets() {
        assertEquals(0, store.getOverlayOffsetTop());
        assertEquals(0, store.getOverlayOffsetBottom());
        assertEquals(0, store.getOverlayOffsetRight());
        assertEquals(ConfigStore.OVERLAY_PRESET_NONE, store.getOverlayOffsetPreset());
    }

    @Test
    public void presetTableIsBottomOnly() {
        assertEquals(0, TimelapseExporter.presetBottomOffset("none"));
        assertEquals(120, TimelapseExporter.presetBottomOffset("story"));
        assertEquals(250, TimelapseExporter.presetBottomOffset("reels"));
        assertEquals(320, TimelapseExporter.presetBottomOffset("tiktok"));
        assertEquals(250, TimelapseExporter.presetBottomOffset("shorts"));
    }

    @Test
    public void selectingStoryWritesOnlyTheBottomLift() {
        store.setOverlayOffsetTop(400);
        store.setOverlayOffsetRight(400);

        TimelapseExporter.applyOverlayPreset(store, ConfigStore.OVERLAY_PRESET_STORY);

        assertEquals(400, store.getOverlayOffsetTop());
        assertEquals(120, store.getOverlayOffsetBottom());
        assertEquals(400, store.getOverlayOffsetRight());
        assertEquals(ConfigStore.OVERLAY_PRESET_STORY, store.getOverlayOffsetPreset());
    }

    @Test
    public void steppingTheBottomLiftFlipsToCustom() {
        TimelapseExporter.applyOverlayPreset(store, ConfigStore.OVERLAY_PRESET_STORY);
        int stepped = ConfigStore.stepOverlayOffset(store.getOverlayOffsetBottom(), 4);
        assertEquals(124, stepped);

        TimelapseExporter.setOverlayBottomOffset(store, stepped);

        assertEquals(124, store.getOverlayOffsetBottom());
        assertEquals(ConfigStore.OVERLAY_PRESET_CUSTOM, store.getOverlayOffsetPreset());
    }

    @Test
    public void defaultCardIsBottomAnchored() {
        TimelapseExporter.ChromeLayout chrome =
                TimelapseExporter.chromeLayout(720, 1280, 0, 0, 0);

        assertRect(new android.graphics.RectF(24f, 1009f, 696f, 1256f), chrome.bottomCard);
    }

    @Test
    public void bottomOffsetLiftsTheCardByTheSameAmount() {
        TimelapseExporter.ChromeLayout chrome =
                TimelapseExporter.chromeLayout(720, 1280, 0, 250, 0);

        assertRect(new android.graphics.RectF(24f, 759f, 696f, 1006f), chrome.bottomCard);
    }

    @Test
    public void topAndRightOffsetsDoNotMoveGeometry() {
        TimelapseExporter.ChromeLayout base =
                TimelapseExporter.chromeLayout(720, 1280, 0, 0, 0);
        TimelapseExporter.ChromeLayout skewed =
                TimelapseExporter.chromeLayout(720, 1280, 999, 0, 999);

        assertRect(base.bottomCard, skewed.bottomCard);
        assertEquals(base.axisTrack, skewed.axisTrack);
    }

    @Test
    public void thereIsNoTopCardFieldAnyMore() {
        try {
            TimelapseExporter.ChromeLayout.class.getDeclaredField("headerCard");
            fail("top card must be deleted, not hidden");
        } catch (NoSuchFieldException expected) {
            // Expected.
        }
    }

    @Test
    public void clockAndFooterDotUseTheSameTimestamp() {
        RoutedJourney journey = RoutedJourney.of(
                JourneyTimeline.of(Arrays.asList(
                        new JourneyTimeline.Point(1000L, 0d, 0d),
                        new JourneyTimeline.Point(2000L, 0d, 0.01d)), 7200L),
                Collections.singletonList(null));
        double moment = 1500d;

        float fraction = TimelapseExporter.footerFraction(journey, moment);
        double reconstructed = journey.startTs()
                + fraction * (journey.endTs() - journey.startTs());

        assertEquals(moment, reconstructed, 1e-3);
        assertEquals(TimelapseExporter.hudClockText(moment),
                TimelapseExporter.hudClockText(reconstructed));
        assertTrue(fraction > 0f && fraction < 1f);
    }

    @Test
    public void exportAndPreviewReadTheSameGeometryHelper() {
        store.setOverlayOffsetBottom(250);

        TimelapseExporter.ChromeLayout export =
                TimelapseExporter.chromeLayoutForExport(store, 720, 1280);
        TimelapseExporter.ChromeLayout preview =
                TimelapseExporter.chromeLayout(720, 1280, 0, 250, 0);

        assertRect(preview.bottomCard, export.bottomCard);
        assertEquals(preview.axisTrack, export.axisTrack);
    }

    private static void assertRect(android.graphics.RectF expected,
                                   android.graphics.RectF actual) {
        assertEquals(expected.left, actual.left, 1e-4f);
        assertEquals(expected.top, actual.top, 1e-4f);
        assertEquals(expected.right, actual.right, 1e-4f);
        assertEquals(expected.bottom, actual.bottom, 1e-4f);
    }
}
