package com.bydwatch.companion.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.io.FileOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class VehicleIconStoreTest {

    private static final String VIN = "LC0TESTVIN1234567";

    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        VehicleIconStore.deletePhoto(context, VIN);
    }

    @After
    public void tearDown() {
        VehicleIconStore.deletePhoto(context, VIN);
    }

    @Test
    public void saveSquareBitmapStoresPhotoAt1024Px() {
        Bitmap big = Bitmap.createBitmap(1400, 1400, Bitmap.Config.ARGB_8888);
        big.eraseColor(Color.BLUE);

        String path = VehicleIconStore.saveSquareBitmap(context, VIN, big);

        assertNotNull(path);
        assertTrue(path.endsWith(".jpg"));
        Bitmap saved = BitmapFactory.decodeFile(path);
        assertNotNull(saved);
        assertEquals(1024, saved.getWidth());
        assertEquals(1024, saved.getHeight());
    }

    @Test
    public void saveSquareBitmapCenterCropsNonSquareInputTo1024Square() {
        Bitmap wide = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888);
        wide.eraseColor(Color.GREEN);

        String path = VehicleIconStore.saveSquareBitmap(context, VIN, wide);

        assertNotNull(path);
        assertTrue(path.endsWith(".jpg"));
        Bitmap saved = BitmapFactory.decodeFile(path);
        assertNotNull(saved);
        assertEquals(1024, saved.getWidth());
        assertEquals(1024, saved.getHeight());
    }

    @Test
    public void decodeSourceScalesLargeImagesDownToWorkingSize() throws Exception {
        File inFile = new File(context.getCacheDir(), "icon-source-test.png");
        Bitmap source = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.GREEN);
        try (FileOutputStream out = new FileOutputStream(inFile)) {
            source.compress(Bitmap.CompressFormat.PNG, 100, out);
        }

        Bitmap decoded = VehicleIconStore.decodeSource(
                context, Uri.fromFile(inFile), 800);

        assertNotNull(decoded);
        assertTrue("width should be capped at 800, was " + decoded.getWidth(),
                decoded.getWidth() <= 800);
        assertEquals(450, decoded.getHeight());
        inFile.delete();
    }
}
