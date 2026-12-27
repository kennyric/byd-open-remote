package com.bydwatch.companion.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import com.bydwatch.companion.model.JourneyTimeline;
import com.bydwatch.companion.model.RoutedJourney;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.GraphicsMode;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class TimelapseTrailPixelsTest {
    private static final int HEIGHT = 360;
    private static final int WIDTH = TimelapseExporter.WIDTH;

    @Test
    public void completedLegCachePreservesColorsAndPixelsAcrossGapsAndChangingBounds() throws Exception {
        RoutedJourney journey = RoutedJourney.of(JourneyTimeline.of(Arrays.asList(
                point(1000, 0, .002), point(1060, .001, .004),
                point(1120, .002, .018), point(1180, .003, .025),
                point(1240, .004, .032), point(5000, .006, .002),
                point(5090, .008, .009)), 1800), Arrays.asList(
                Arrays.asList(new double[]{0, .002}, new double[]{.002, .003},
                        new double[]{.001, .004}), null, null, null, null, null));
        Object cache = cache(journey);
        List<RoutedJourney.TrailLeg> completed = journey.partialTrailLegsAt(journey.endTs());
        Method get = cache.getClass().getDeclaredMethod("get", RoutedJourney.TrailLeg.class);
        get.setAccessible(true);
        Object prepared = get.invoke(cache, completed.get(2));
        assertNotNull(prepared);
        assertSame(prepared, get.invoke(cache, completed.get(2)));
        assertNull(get.invoke(cache, journey.partialTrailLegsAt(1030).get(0)));
        Method outside = prepared.getClass().getDeclaredMethod("isOutside",
                double[].class, int.class, float.class, boolean.class, Rect.class);
        outside.setAccessible(true);
        Rect clip = new Rect(0, 0, WIDTH, HEIGHT);
        assertTrue((Boolean) outside.invoke(prepared, new double[]{-.01, -.01, .01, .01},
                HEIGHT, 10f, true, clip));
        assertFalse((Boolean) outside.invoke(prepared, new double[]{-.01, .018, .01, .038},
                HEIGHT, 10f, true, clip));
        for (double moment : new double[]{1030, 1120, 1210, 1240, 5000, 5040, 5090}) {
            for (double[] bounds : new double[][]{
                    {-.01, -.01, .01, .01}, {-.01, .018, .01, .038},
                    {-.01, -.002, .01, .0179}}) {
                assertPixels(journey, cache, moment, bounds, true);
                assertPixels(journey, cache, moment, bounds, false);
            }
        }
    }

    @Test
    public void unwrapDiscontinuityAndCrossingSegmentsRemainVisible() throws Exception {
        RoutedJourney journey = RoutedJourney.of(JourneyTimeline.of(Arrays.asList(
                point(1000, 0, 179.99), point(1060, 0, -179.99),
                point(1120, .01, -179.98)), 1800), null);
        Object cache = cache(journey);
        assertPixels(journey, cache, 1120, new double[]{-.02, 179.98, .02, 180.02}, true);
        assertPixels(journey, cache, 1120, new double[]{-.02, -.02, .02, .02}, true);
    }

    @Test
    public void hiddenPriorTripPreservesLayerOrderAcrossFadeBoundaries() throws Exception {
        RoutedJourney journey = RoutedJourney.of(JourneyTimeline.of(Arrays.asList(
                point(1000, 0, .04), point(1060, 0, .06),
                point(5000, 0, -.008), point(5060, 0, .008),
                point(5070, 0, -.008), point(5130, 0, .008)), 1800), null);
        Object prepared = cache(journey);
        for (float progress : new float[]{0f, .12f, .25f, .5f, .95f, 1f}) {
            for (boolean follow : new boolean[]{true, false}) {
                assertPixels(journey, prepared, 5130, new double[]{-.01, -.01, .01, .01},
                        follow, progress);
            }
        }
    }

    @Test
    public void exitAndReentryPreserveCrossingsAndCaps() throws Exception {
        RoutedJourney journey = RoutedJourney.of(JourneyTimeline.of(Arrays.asList(
                point(1000, 0, -.008), point(1060, 0, .008)), 1800), Arrays.asList(
                Arrays.asList(new double[]{0, -.008}, new double[]{.004, .03},
                        new double[]{-.004, .03}, new double[]{-.004, -.03},
                        new double[]{.005, -.03}, new double[]{0, .008})));
        Object prepared = cache(journey);
        for (boolean follow : new boolean[]{true, false}) {
            for (double edge : new double[]{.01, .02999, .03, .031}) {
                assertPixels(journey, prepared, 1060, new double[]{-.01, -.01, .01, edge}, follow);
            }
        }
    }

    @Test
    public void repeatedDrawsReusePathsWithoutAccumulatingGeometry() throws Exception {
        RoutedJourney journey = RoutedJourney.of(JourneyTimeline.of(Arrays.asList(
                point(1000, 0, .002), point(1060, .001, .004),
                point(1120, .002, .018)), 1800), null);
        Object prepared = cache(journey);
        double[] bounds = {-.01, -.01, .01, .01};
        assertPixels(journey, prepared, 1120, bounds, true);
        var field = prepared.getClass().getDeclaredField("pathPool");
        field.setAccessible(true);
        List<?> paths = (List<?>) field.get(prepared);
        assertTrue(paths.size() >= 2);
        Object[] original = paths.toArray();
        assertPixels(journey, prepared, 1030, bounds, false);
        assertPixels(journey, prepared, 1120, bounds, true);
        assertArrayEquals(original, paths.toArray());
    }

    @Test
    public void cachedRunsStopAtColorChangesAndPreserveBends() throws Exception {
        RoutedJourney journey = RoutedJourney.of(JourneyTimeline.of(Arrays.asList(
                point(1000, 0, .002), point(1060, .001, .004),
                point(1120, .002, .018)), 1800), Arrays.asList(
                Arrays.asList(new double[]{0, .002}, new double[]{.003, .003},
                        new double[]{-.002, .0035}, new double[]{.001, .004}), null));
        Object prepared = cache(journey);
        Method get = prepared.getClass().getDeclaredMethod("get", RoutedJourney.TrailLeg.class);
        get.setAccessible(true);
        Object entry = get.invoke(prepared, journey.partialTrailLegsAt(1120).get(0));
        var ends = entry.getClass().getDeclaredField("colorRunEnds");
        ends.setAccessible(true);
        var colors = entry.getClass().getDeclaredField("colors");
        colors.setAccessible(true);
        int[] rgb = (int[]) colors.get(entry);
        int[] runs = (int[]) ends.get(entry);
        assertTrue(rgb.length > 2);
        for (int i = 1; i < rgb.length; i++) {
            int last = i;
            while (last + 1 < rgb.length && rgb[last + 1] == rgb[i]) last++;
            assertTrue(runs[i] == last);
        }
        for (boolean follow : new boolean[]{false, true}) {
            for (float progress : new float[]{.2f, .8f, 1f}) {
                assertPixels(journey, prepared, 1120, new double[]{-.01, -.01, .01, .02},
                        follow, progress);
            }
        }
    }

    private static JourneyTimeline.Point point(long ts, double lat, double lng) {
        return new JourneyTimeline.Point(ts, lat, lng);
    }

    private static Object cache(RoutedJourney journey) throws Exception {
        Class<?> type = Class.forName(TimelapseExporter.class.getName() + "$TrailRenderCache");
        Constructor<?> constructor = type.getDeclaredConstructor(RoutedJourney.class);
        constructor.setAccessible(true);
        return constructor.newInstance(journey);
    }

    private static void assertPixels(RoutedJourney journey, Object cache, double moment,
                                     double[] bounds, boolean unwrap) throws Exception {
        assertPixels(journey, cache, moment, bounds, unwrap, .8f);
    }

    private static void assertPixels(RoutedJourney journey, Object cache, double moment,
                                     double[] bounds, boolean unwrap, float progress) throws Exception {
        Method draw = TimelapseExporter.class.getDeclaredMethod("drawTravelledTrail", Canvas.class,
                Paint.class, RoutedJourney.class, double.class, float.class, double[].class,
                int.class, float.class, boolean.class, cache.getClass());
        draw.setAccessible(true);
        int[] expected = render(draw, journey, null, moment, progress, bounds, unwrap);
        int[] actual = render(draw, journey, cache, moment, progress, bounds, unwrap);
        assertArrayEquals("moment=" + moment + " bounds=" + Arrays.toString(bounds), expected, actual);
    }

    private static int[] render(Method draw, RoutedJourney journey, Object cache, double moment,
                                float progress, double[] bounds, boolean unwrap) throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(0xFFEEEEEE);
            draw.invoke(null, canvas, new Paint(Paint.ANTI_ALIAS_FLAG), journey, moment, progress,
                    bounds, HEIGHT, 1f, unwrap, cache);
            int[] pixels = new int[WIDTH * HEIGHT];
            bitmap.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT);
            return pixels;
        } finally {
            bitmap.recycle();
        }
    }
}
