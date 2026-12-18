package com.bydwatch.companion.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.GraphicsMode;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CropImageViewTest {

    private Context context;
    private CropImageView view;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        view = new CropImageView(context);
        view.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(100, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(100, android.view.View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 100, 100);
    }

    private static Bitmap horizontalBands(int width, int height) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        for (int x = 0; x < width; x++) {
            int color = x < 50 ? Color.RED : (x >= 150 ? Color.BLUE : Color.GREEN);
            for (int y = 0; y < height; y++) {
                bitmap.setPixel(x, y, color);
            }
        }
        return bitmap;
    }

    @Test
    public void defaultCropCentersAndFillsSquare() {
        view.setSourceBitmap(horizontalBands(200, 100));

        Bitmap out = view.exportCropped(100);

        assertNotNull(out);
        assertEquals(100, out.getWidth());
        assertEquals(100, out.getHeight());
        assertEquals(Color.GREEN, out.getPixel(50, 50));
        assertEquals(Color.GREEN, out.getPixel(5, 50));
        assertEquals(Color.GREEN, out.getPixel(95, 50));
    }

    @Test
    public void focusMovesTheVisibleWindowInsideTheImage() {
        view.setSourceBitmap(horizontalBands(200, 100));

        view.setCropState(1f, 0.25f, 0.5f);
        Bitmap out = view.exportCropped(100);

        assertEquals(Color.RED, out.getPixel(10, 50));
        assertEquals(Color.GREEN, out.getPixel(90, 50));
    }

    @Test
    public void cropStateClampsZoomAndFocusSoNoBlankEdgesShow() {
        view.setSourceBitmap(horizontalBands(200, 100));

        view.setCropState(0.2f, 2f, -1f);
        assertEquals(1f, view.getZoom(), 0.001f);
        assertEquals(0.75f, view.getFocusX(), 0.001f);
        assertEquals(0.5f, view.getFocusY(), 0.001f);

        view.setCropState(2f, 2f, 2f);
        assertEquals(2f, view.getZoom(), 0.001f);
        assertEquals(0.875f, view.getFocusX(), 0.001f);
        assertEquals(0.75f, view.getFocusY(), 0.001f);
    }

    @Test
    public void exportRequiresASourceBitmap() {
        assertTrue(view.exportCropped(100) == null);
    }
}
