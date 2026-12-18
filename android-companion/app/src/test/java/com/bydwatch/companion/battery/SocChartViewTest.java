package com.bydwatch.companion.battery;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;

import com.bydwatch.companion.model.VehicleStatus;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertTrue;

/** Verifies telemetry-gap bridging, chart shading and solid line rendering. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SocChartViewTest {

    private static final int WIDTH = 400;
    private static final int HEIGHT = 200;

    private static BatteryPoint drive(long ts, int soc) {
        return new BatteryPoint(ts, soc, VehicleStatus.CHARGING_NONE, null, null, null, null);
    }

    @Test
    public void aGapOverOneHourBridgesWithSolidLineAndFill() {
        // 80% @ 0s, 60% @ 1800s, then a 3601 s gap to 70% @ 5401s, 50% @ 7201s.
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80),
                drive(1800L, 60),
                drive(5401L, 70),
                drive(7201L, 50));

        Bitmap bitmap = draw(points);
        float[] start = pointOnSegment(points.get(1), points.get(2),
                0L, 7201L, 60, 70, 0f);
        float[] end = pointOnSegment(points.get(1), points.get(2),
                0L, 7201L, 60, 70, 1f);

        int blank = 0;
        for (int i = 1; i < 40; i++) {
            float t = 0.1f + 0.8f * i / 40f;
            float x = start[0] + (end[0] - start[0]) * t;
            float y = start[1] + (end[1] - start[1]) * t;
            if (!hasPaintedPixelExact(bitmap, x, y)) {
                blank++;
            }
        }
        assertTrue("gap bridge must be a continuous solid line", blank == 0);

        float density = RuntimeEnvironment.getApplication()
                .getResources().getDisplayMetrics().density;
        for (int i = 1; i < 20; i++) {
            float t = 0.1f + 0.8f * i / 20f;
            float x = start[0] + (end[0] - start[0]) * t;
            float y = start[1] + (end[1] - start[1]) * t + 5f * density;
            assertTrue("gap bridge must fill below the line", hasPaintedPixel(bitmap, x, y));
        }
    }

    @Test
    public void aGapOfExactlyOneHourKeepsTheSegmentConnected() {
        // Same shape, but the middle gap is exactly 3600 s.
        List<BatteryPoint> points = Arrays.asList(
                drive(0L, 80),
                drive(1800L, 60),
                drive(5400L, 70),
                drive(7200L, 50));

        Bitmap bitmap = draw(points);
        float[] midpoint = segmentMidpoint(points.get(1), points.get(2),
                0L, 7200L, 60, 70);

        assertTrue("a 60 min gap must stay connected",
                hasPaintedPixel(bitmap, midpoint[0], midpoint[1]));
    }

    @Test
    public void chargingBandIsShadedOnlyWithNoBrightCapAtPlotTop() {
        List<BatteryPoint> points = Arrays.asList(
                new BatteryPoint(0L, null, null, null, null, null, null),
                new BatteryPoint(7200L, null, null, null, null, null, null));
        List<BatteryStats.ChargeSession> sessions = Collections.singletonList(
                new BatteryStats.ChargeSession(0L, 7200L, 20, 100, 10.0, 120.0,
                        5.0, 7.0, 0.0, false, true, false, null));
        Bitmap bitmap = draw(points, sessions);

        float density = RuntimeEnvironment.getApplication()
                .getResources().getDisplayMetrics().density;
        float left = 34f * density;
        float right = WIDTH - 8f * density;
        float top = 10f * density;
        float bottom = HEIGHT - 22f * density;

        int topRow = Math.round(top);
        int brightAccentPixels = 0;
        int firstBadX = -1;
        int firstBadPixel = 0;
        for (int x = Math.round(left + 8f * density);
             x <= Math.round(right - 8f * density); x++) {
            int pixel = bitmap.getPixel(x, topRow);
            int alpha = pixel >>> 24;
            int red = (pixel >> 16) & 0xFF;
            int green = (pixel >> 8) & 0xFF;
            if (alpha > 160 && green - red > 55) {
                if (brightAccentPixels == 0) {
                    firstBadX = x;
                    firstBadPixel = pixel;
                }
                brightAccentPixels++;
            }
        }
        assertTrue("charging band must not draw a bright accent cap at plot.top"
                        + " (density=" + density + ", topRow=" + topRow
                        + ", bad=" + brightAccentPixels + ", firstBadX=" + firstBadX
                        + ", firstBadPixel=" + Integer.toHexString(firstBadPixel) + ")",
                brightAccentPixels == 0);

        int bandX = Math.round((left + right) / 2f);
        int bandY = Math.round(top + (bottom - top) * 0.375f);
        int bandPixel = bitmap.getPixel(bandX, bandY);
        int bandAlpha = bandPixel >>> 24;
        int bandRed = (bandPixel >> 16) & 0xFF;
        int bandGreen = (bandPixel >> 8) & 0xFF;
        assertTrue("charging band interior below plot.top must be tinted",
                bandAlpha >= 60 && bandGreen > bandRed && bandRed < 250);
    }

    private static Bitmap draw(List<BatteryPoint> points) {
        return draw(points, Collections.emptyList());
    }

    private static Bitmap draw(List<BatteryPoint> points,
                               List<BatteryStats.ChargeSession> sessions) {
        Context context = RuntimeEnvironment.getApplication();
        SocChartView view = new SocChartView(context);
        view.layout(0, 0, WIDTH, HEIGHT);
        view.setData(points, sessions);
        Bitmap bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        return bitmap;
    }

    private static float[] segmentMidpoint(BatteryPoint a, BatteryPoint b,
                                           long firstTs, long lastTs,
                                           int socA, int socB) {
        return pointOnSegment(a, b, firstTs, lastTs, socA, socB, 0.5f);
    }

    private static float[] pointOnSegment(BatteryPoint a, BatteryPoint b,
                                          long firstTs, long lastTs,
                                          int socA, int socB, float t) {
        Context context = RuntimeEnvironment.getApplication();
        float density = context.getResources().getDisplayMetrics().density;
        float left = 34f * density;
        float right = WIDTH - 8f * density;
        float top = 10f * density;
        float bottom = HEIGHT - 22f * density;
        float span = Math.max(1f, lastTs - firstTs);
        float xa = left + (a.ts - firstTs) / span * (right - left);
        float xb = left + (b.ts - firstTs) / span * (right - left);
        float ya = bottom - socA / 100f * (bottom - top);
        float yb = bottom - socB / 100f * (bottom - top);
        return new float[]{xa + (xb - xa) * t, ya + (yb - ya) * t};
    }

    private static boolean hasPaintedPixelExact(Bitmap bitmap, float x, float y) {
        int cx = Math.round(x);
        int cy = Math.round(y);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                int px = cx + dx;
                int py = cy + dy;
                if (px < 0 || py < 0 || px >= bitmap.getWidth() || py >= bitmap.getHeight()) {
                    continue;
                }
                if ((bitmap.getPixel(px, py) >>> 24) != 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasPaintedPixel(Bitmap bitmap, float x, float y) {
        int cx = Math.round(x);
        int cy = Math.round(y);
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -3; dy <= 3; dy++) {
                int px = cx + dx;
                int py = cy + dy;
                if (px < 0 || py < 0 || px >= bitmap.getWidth() || py >= bitmap.getHeight()) {
                    continue;
                }
                if ((bitmap.getPixel(px, py) >>> 24) != 0) {
                    return true;
                }
            }
        }
        return false;
    }
}
