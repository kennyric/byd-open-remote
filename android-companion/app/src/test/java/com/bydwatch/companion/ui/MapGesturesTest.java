package com.bydwatch.companion.ui;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
public class MapGesturesTest {

    @Test
    public void dragZoomMovesOneLevelPer140DpAndClamps() {
        assertEquals(0d, MapGestures.zoomDeltaForDrag(0f, 2f), 1e-6);
        assertEquals(1d, MapGestures.zoomDeltaForDrag(280f, 2f), 1e-6);
        assertEquals(-1d, MapGestures.zoomDeltaForDrag(-280f, 2f), 1e-6);
        assertEquals(0.5d, MapGestures.zoomDeltaForDrag(140f, 2f), 1e-6);
        assertEquals(2.5d, MapGestures.zoomDeltaForDrag(10000f, 2f), 1e-6);
        assertEquals(-2.5d, MapGestures.zoomDeltaForDrag(-10000f, 2f), 1e-6);
        assertEquals(0d, MapGestures.zoomDeltaForDrag(100f, 0f), 1e-6);
    }
}
