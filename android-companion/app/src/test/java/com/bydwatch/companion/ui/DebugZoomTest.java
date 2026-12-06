package com.bydwatch.companion.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;

import com.bydwatch.companion.R;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.data.SecureConfigStore;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Debug zoom knobs: the 0.5-step clamp, the debug-only preference resolution, and the guard used
 * to keep the strips out of release builds.
 */
@RunWith(RobolectricTestRunner.class)
public class DebugZoomTest {

    private static final String PREFS = "debug_zoom_test";
    private ConfigStore store;

    @Before
    public void setUp() {
        Context context = RuntimeEnvironment.getApplication();
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        store = new SecureConfigStore(prefs);
    }

    @Test
    public void clampSnapsToHalfStepsAndBoundsTenToNineteen() {
        assertEquals(10.0f, MapSurface.clampDebugZoom(9.0f), 1e-4);
        assertEquals(19.0f, MapSurface.clampDebugZoom(20.0f), 1e-4);
        assertEquals(15.0f, MapSurface.clampDebugZoom(15.24f), 1e-4);
        assertEquals(15.5f, MapSurface.clampDebugZoom(15.26f), 1e-4);
        assertEquals(10.0f, MapSurface.clampDebugZoom(10.0f), 1e-4);
        assertEquals(19.0f, MapSurface.clampDebugZoom(19.0f), 1e-4);
    }

    @Test
    public void effectiveZoomsUseTheShippedConstantsUntilThePrefIsSet() {
        assertEquals(MapSurface.PREVIEW_ZOOM, MapSurface.effectivePreviewZoom(store), 1e-4);
        assertEquals(MapSurface.CONTEXT_ZOOM, MapSurface.effectiveContextZoom(store), 1e-4);
    }

    @Test
    public void effectiveZoomsHonourPrefsOnlyWhenDebugIsEnabled() {
        store.setDebugPreviewZoom(17.0f);
        store.setDebugContextZoom(16.5f);

        assertEquals(MapSurface.PREVIEW_ZOOM, MapSurface.effectivePreviewZoom(store, false), 1e-4);
        assertEquals(MapSurface.CONTEXT_ZOOM, MapSurface.effectiveContextZoom(store, false), 1e-4);
        assertEquals(17.0f, MapSurface.effectivePreviewZoom(store, true), 1e-4);
        assertEquals(16.5f, MapSurface.effectiveContextZoom(store, true), 1e-4);

        // The one-argument overload uses BuildConfig.DEBUG; true in the debug test variant.
        assertEquals(17.0f, MapSurface.effectivePreviewZoom(store), 1e-4);
        assertEquals(16.5f, MapSurface.effectiveContextZoom(store), 1e-4);
    }

    @Test
    public void debugStripsAreGatedByTheGuard() {
        assertFalse(MapSurface.debugZoomControlsEnabled(false));
        assertTrue(MapSurface.debugZoomControlsEnabled(true));
    }

    @Test
    public void previewStripShipsGone() {
        Context context = new ContextThemeWrapper(
                RuntimeEnvironment.getApplication(), R.style.Theme_BydWatch);
        View root = LayoutInflater.from(context).inflate(R.layout.activity_main, null);
        View strip = root.findViewById(R.id.debugZoomStrip);
        assertNotNull(strip);
        assertEquals(View.GONE, strip.getVisibility());
    }
}
