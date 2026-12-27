package com.bydwatch.companion.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Build;
import android.view.Surface;

import androidx.annotation.Nullable;

import com.bydwatch.companion.BuildConfig;
import com.bydwatch.companion.R;
import com.bydwatch.companion.data.ConfigStore;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.RoutedJourney;
import com.bydwatch.companion.model.UnitPreferences;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns a journey into a vertical MP4 without screen recording.
 *
 * <p>One map snapshot is captured up front and reused as the background; only the trail and the car
 * move. Frames are drawn onto the encoder's input surface and muxed with a fixed frame-index
 * presentation-timestamp timeline, so slow rendering cannot stretch the video duration.
 */
public final class TimelapseExporter {

    public static final int WIDTH = 720;
    public static final int HEIGHT = 1280;
    public static final int FPS = 30;
    private static final int BIT_RATE = 6_000_000;
    private static final long EOS_DRAIN_TIMEOUT_US = 10_000L;
    private static final long EOS_DRAIN_DEADLINE_NANOS = 10_000_000_000L;
    /** Smallest span a snapshot region may cover, so a two-point drive is not a hairline crop. */
    private static final double MIN_REGION_SPAN = 0.008d;

    /** Single bottom card, in 720x1280 base pixels. Only the bottom offset moves it. */
    static final float CARD_SIDE_MARGIN_PX = 24f;
    static final float CARD_BOTTOM_MARGIN_PX = 24f;
    static final float CARD_HEIGHT_PX = 247f;
    static final float CARD_GAP_PX = 20f;
    static final float CONTENT_INSET_X_PX = 24f;
    static final float CONTENT_INSET_Y_PX = 22f;
    /** Final card type ramp, in base pixels. */
    static final float CARD_CLOCK_TEXT_SIZE = 60f;
    static final float CARD_VALUE_TEXT_SIZE = 50f;
    static final float CARD_TIME_TEXT_SIZE = 17f;
    static final float CARD_LABEL_TEXT_SIZE = 15f;
    static final float CARD_DATE_TEXT_SIZE = 14f;
    static final float CARD_BRAND_TEXT_SIZE = 17f;
    /** Largest marker halo; the map fit insets the polyline by this so markers stay in view. */
    static final float MARKER_SAFE_RADIUS_PX = 46f;

    // Preset bottom lifts, in base pixels.
    static final int PRESET_NONE_BOTTOM = 0;
    static final int PRESET_STORY_BOTTOM = 120;
    static final int PRESET_REELS_BOTTOM = 250;
    static final int PRESET_TIKTOK_BOTTOM = 320;
    static final int PRESET_SHORTS_BOTTOM = 250;

    /** Physical draw order; tests assert it instead of inspecting pixels. */
    enum DrawLayer {
        MAP, TRAVELLED_TRAIL, PARKED_STOPS, CAR_MARKER, START_END_PINS, END_CARD
    }

    static final List<DrawLayer> DRAW_ORDER =
            Collections.unmodifiableList(Arrays.asList(DrawLayer.values()));

    /**
     * Speed ramp stops: amber at or below 15 km/h, yellow-green through the middle of the band,
     * the trail accent green at or above 40 km/h. Below 15 stays amber, above 40 stays green.
     */
    static final int TRAIL_SPEED_AMBER = 0xFFC98F2E;
    static final int TRAIL_SPEED_LIME = 0xFFA9C93F;
    static final int TRAIL_SPEED_GREEN = 0xFF1E8E63;
    static final float TRAIL_SPEED_SLOW_KMH = 15f;
    static final float TRAIL_SPEED_FAST_KMH = 40f;

    /** Low-alpha green hint for the road ahead. */

    /**
     * Static arrival tail reserved at the end of the video. The animation ends at
     * {@code totalFrames - holdFrames}; only frames in this tail may show the summary card.
     */
    static final float HOLD_SECONDS = 2.0f;

    /** Everything in the chrome layout is authored against this 720x1280 base. */
    static final float BASE_WIDTH = 720f;
    static final float BASE_HEIGHT = 1280f;

    // Approved light-mode palette; no dark chrome anywhere.
    static final int INK = 0xFF0D1210;
    static final int MUTED = 0xFF5C6B64;
    static final int ACCENT = 0xFF1E8E63;
    static final int PANEL = 0xFFFFFFFF;
    static final int TRACK = 0xFFC4CEC8;
    /** 1 px card perimeter stroke. */
    static final int PANEL_STROKE = 0xFFC4CEC8;
    /** Ambient shadow under both floating cards. */
    static final int CARD_SHADOW = 0x1F0D1210;
    static final int LOCKUP_LINE_ONE_COLOR = ACCENT;
    static final int LOCKUP_LINE_TWO_COLOR = INK;
    /** Extra white casing beyond the core stroke, in export pixels at base scale. */
    static final float TRAIL_CASING_EXTRA_PX = 2.5f;
    /** Visible but subdued casing on the oldest history. */
    static final int TRAIL_CASING_FLOOR_ALPHA = 64;
    /** Casing reaches full strength here and stays there for the freshest trail. */
    static final float TRAIL_CASING_FULL_FRESHNESS = 0.75f;
    /** The current trip's trail never drops below this alpha fraction. */
    static final float ACTIVE_TRAIL_FRESHNESS_FLOOR = 0.55f;
    /** Earlier trips stay deliberately dimmed at roughly a quarter alpha. */
    static final float PRIOR_TRAIL_FRESHNESS = 0.25f;

    /** Called from the render thread: percentage, remaining seconds, and the first frame. */
    public interface Progress {
        void onProgress(int percent, int secondsLeft);

        void onFirstFrame(Bitmap frame);

        default void onFrameStart(int index) { }
        default void onFrameDrainComplete() { }
        default void onLoopEnd() { }

        default void onFrameRendered(long durationMs) { }

        default void onFrameRendered(long durationMs, int frameIndex, float progress,
                                     Map<String, Long> stages) {
            onFrameRendered(durationMs);
        }
    }

    /** Number of freshness steps the trail is split into, one Path per step. */
    static final int FADE_BUCKETS = 20;
    /** Seconds of playback over which a fresh segment fades into the ghost trail. */
    static final float COMET_WINDOW = 0.25f;

    private TimelapseExporter() {
    }

    /** The one scale factor for the chrome, width- and height-aware. */
    static float chromeScale(int width, int height) {
        return Math.min(width / BASE_WIDTH, height / BASE_HEIGHT);
    }

    /**
     * Geometry for the single bottom card. Top and right offsets are accepted for compatibility
     * but deliberately do not move anything; only the bottom lift changes the rect.
     */
    static final class ChromeLayout {
        final float scale;
        final float offsetX;
        final android.graphics.RectF bottomCard;
        final android.graphics.RectF axisTrack;
        final float contentLeft;
        final float contentRight;
        final float clockBaseline;
        final float brandRight;
        final float brandBaseline;
        final float dateBaseline;
        final float[] rowCenterX;
        final float valueBaseline;
        final float labelBaseline;
        final float axisDotRadius;
        final float timesBaseline;
        final float timesLeft;
        final float timesRight;
        final float clockTextSize;
        final float valueTextSize;
        final float timeTextSize;
        final float labelTextSize;
        final float dateTextSize;
        final float brandTextSize;
        final float cardRadius;

        ChromeLayout(int width, int height, int topOffset, int bottomOffset, int rightOffset,
                     boolean debugOffsets) {
            scale = chromeScale(width, height);
            offsetX = (width - BASE_WIDTH * scale) / 2f;
            int bottomOff = ConfigStore.clampOverlayOffset(bottomOffset);
            int topOff = debugOffsets ? ConfigStore.clampOverlayOffset(topOffset) : 0;
            int rightOff = debugOffsets ? ConfigStore.clampOverlayOffset(rightOffset) : 0;

            float cardLeft = offsetX + CARD_SIDE_MARGIN_PX * scale;
            float cardRight = offsetX + (BASE_WIDTH - CARD_SIDE_MARGIN_PX - rightOff) * scale;
            float cardBottom = (BASE_HEIGHT - CARD_BOTTOM_MARGIN_PX
                    - bottomOff - topOff) * scale;
            float cardTop = cardBottom - CARD_HEIGHT_PX * scale;
            bottomCard = new android.graphics.RectF(cardLeft, cardTop, cardRight, cardBottom);

            contentLeft = cardLeft + CONTENT_INSET_X_PX * scale;
            contentRight = cardRight - CONTENT_INSET_X_PX * scale;

            clockBaseline = cardTop + 74f * scale;
            brandRight = contentRight;
            brandBaseline = cardTop + 36f * scale;
            dateBaseline = cardTop + 55f * scale;

            float innerWidth = Math.max(0f, contentRight - contentLeft);
            rowCenterX = new float[]{
                    contentLeft + 0.5f * innerWidth / 3f,
                    contentLeft + 1.5f * innerWidth / 3f,
                    contentLeft + 2.5f * innerWidth / 3f};
            valueBaseline = cardTop + 148f * scale;
            labelBaseline = cardTop + 178f * scale;

            axisTrack = new android.graphics.RectF(contentLeft, cardTop + 198f * scale,
                    contentRight, cardTop + 202f * scale);
            axisDotRadius = 5f * scale;
            timesBaseline = cardTop + 225f * scale;
            timesLeft = contentLeft;
            timesRight = contentRight;

            clockTextSize = CARD_CLOCK_TEXT_SIZE * scale;
            valueTextSize = CARD_VALUE_TEXT_SIZE * scale;
            timeTextSize = CARD_TIME_TEXT_SIZE * scale;
            labelTextSize = CARD_LABEL_TEXT_SIZE * scale;
            dateTextSize = CARD_DATE_TEXT_SIZE * scale;
            brandTextSize = CARD_BRAND_TEXT_SIZE * scale;
            cardRadius = 26f * scale;
        }
    }

    static ChromeLayout chromeLayout(int width, int height) {
        return chromeLayout(width, height, 0, 0, 0);
    }

    static ChromeLayout chromeLayout(int width, int height, int topOffset, int bottomOffset,
                                     int rightOffset) {
        return chromeLayout(width, height, topOffset, bottomOffset, rightOffset, false);
    }

    static ChromeLayout chromeLayout(int width, int height, int topOffset, int bottomOffset,
                                     int rightOffset, boolean debugOffsets) {
        return new ChromeLayout(width, height, topOffset, bottomOffset, rightOffset, debugOffsets);
    }

    /** Convenience for the usual 9:16 frame. */
    static ChromeLayout chromeLayout(int height) {
        int assumedWidth = Math.round(BASE_WIDTH * height / BASE_HEIGHT);
        return chromeLayout(assumedWidth, height);
    }

    /** The export path's single entry to the same geometry the preview uses. */
    static ChromeLayout chromeLayoutForExport(@Nullable ConfigStore store, int width, int height) {
        int top = store != null ? store.getOverlayOffsetTop() : 0;
        int bottom = store != null ? store.getOverlayOffsetBottom() : 0;
        int right = store != null ? store.getOverlayOffsetRight() : 0;
        return chromeLayout(width, height, top, bottom, right, BuildConfig.DEBUG);
    }

    /** Preset table shared by the tuning sheet and the geometry helper (bottom-only lifts). */
    static int[] presetOffsets(String preset) {
        return new int[]{0, presetBottomOffset(preset), 0};
    }

    static int presetBottomOffset(String preset) {
        String clean = ConfigStore.normalizeOverlayPreset(preset);
        if (ConfigStore.OVERLAY_PRESET_STORY.equals(clean)) return PRESET_STORY_BOTTOM;
        if (ConfigStore.OVERLAY_PRESET_REELS.equals(clean)) return PRESET_REELS_BOTTOM;
        if (ConfigStore.OVERLAY_PRESET_TIKTOK.equals(clean)) return PRESET_TIKTOK_BOTTOM;
        if (ConfigStore.OVERLAY_PRESET_SHORTS.equals(clean)) return PRESET_SHORTS_BOTTOM;
        return PRESET_NONE_BOTTOM;
    }

    /** Choosing a preset writes its bottom lift and the preset label; top/right stay untouched. */
    static void applyOverlayPreset(ConfigStore store, String preset) {
        String clean = ConfigStore.normalizeOverlayPreset(preset);
        store.setOverlayOffsetBottom(presetBottomOffset(clean));
        store.setOverlayOffsetPreset(clean);
    }

    /** Editing the only live control: bottom lift. Flips the preset label to custom. */
    static void setOverlayBottomOffset(ConfigStore store, int bottom) {
        store.setOverlayOffsetBottom(ConfigStore.clampOverlayOffset(bottom));
        store.setOverlayOffsetPreset(ConfigStore.OVERLAY_PRESET_CUSTOM);
    }

    /** Compatibility helper; top/right are stored but no longer move geometry. */
    static void setOverlayOffsets(ConfigStore store, int top, int bottom, int right) {
        store.setOverlayOffsetTop(ConfigStore.clampOverlayOffset(top));
        store.setOverlayOffsetBottom(ConfigStore.clampOverlayOffset(bottom));
        store.setOverlayOffsetRight(ConfigStore.clampOverlayOffset(right));
        store.setOverlayOffsetPreset(ConfigStore.OVERLAY_PRESET_CUSTOM);
    }

    /**
     * Web-Mercator projection of a coordinate into a bitmap that covers exactly
     * {@code {south, west, north, east}}.
     */
    static float[] project(double lat, double lng, double[] bounds, int width, int height) {
        double south = bounds[0], west = bounds[1], north = bounds[2], east = bounds[3];
        double mercNorth = mercY(north);
        double mercSouth = mercY(south);
        double x = (lng - west) / Math.max(1e-9, east - west) * width;
        double y = (mercNorth - mercY(lat)) / Math.max(1e-9, mercNorth - mercSouth) * height;
        return new float[]{(float) x, (float) y};
    }

    private static double mercY(double lat) {
        double clamped = Math.max(-85d, Math.min(85d, lat));
        return Math.log(Math.tan(Math.PI / 4d + Math.toRadians(clamped) / 2d));
    }

    private static double invMercY(double merc) {
        return Math.toDegrees(2d * Math.atan(Math.exp(merc)) - Math.PI / 2d);
    }

    /**
     * Centred crop of {@code mapWidth x mapHeight} that matches {@code targetWidth:targetHeight}, or
     * null when any dimension is unusable.
     */
    @Nullable
    static android.graphics.Rect cropSourceRect(int mapWidth, int mapHeight, int targetWidth,
                                                int targetHeight) {
        if (mapWidth <= 0 || mapHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) {
            return null;
        }
        int cropW;
        int cropH;
        int left;
        int top;
        if (mapHeight * (long) targetWidth > mapWidth * (long) targetHeight) {
            // Taller than the target: keep the full width, crop top and bottom evenly.
            cropW = mapWidth;
            cropH = Math.max(1, Math.min(mapHeight,
                    Math.round(mapWidth * (float) targetHeight / targetWidth)));
            left = 0;
            top = (mapHeight - cropH) / 2;
        } else {
            // Wider than the target: keep the full height, crop left and right evenly.
            cropH = mapHeight;
            cropW = Math.max(1, Math.min(mapWidth,
                    Math.round(mapHeight * (float) targetWidth / targetHeight)));
            left = (mapWidth - cropW) / 2;
            top = 0;
        }
        return new android.graphics.Rect(left, top, left + cropW, top + cropH);
    }

    /**
     * Bounds that match the centre crop, so a coordinate projects to the same visual spot on the
     * cropped frame as it did on the full snapshot.
     */
    static double[] cropBoundsForAspect(double[] bounds, int mapWidth, int mapHeight,
                                        int targetWidth, int targetHeight) {
        if (bounds == null || bounds.length < 4) return bounds;
        android.graphics.Rect rect = cropSourceRect(mapWidth, mapHeight, targetWidth, targetHeight);
        if (rect == null) return bounds;

        double leftFrac = rect.left / (double) mapWidth;
        double rightFrac = rect.right / (double) mapWidth;
        double topFrac = rect.top / (double) mapHeight;
        double bottomFrac = rect.bottom / (double) mapHeight;

        double south = bounds[0], west = bounds[1], north = bounds[2], east = bounds[3];
        double newWest = west + (east - west) * leftFrac;
        double newEast = west + (east - west) * rightFrac;

        double mercN = mercY(north);
        double mercS = mercY(south);
        double mercSpan = mercN - mercS;
        double newNorth = invMercY(mercN - mercSpan * topFrac);
        double newSouth = invMercY(mercN - mercSpan * bottomFrac);

        return new double[]{newSouth, newWest, newNorth, newEast};
    }

    /** The export is always portrait 9:16, so the frame height never depends on the snapshot. */
    static int heightFor(Bitmap map) {
        return HEIGHT;
    }

    /**
     * Shrinks trail and marker sizes as the framed area grows, so a cross-city route does not turn
     * into one solid blob of line at the same stroke width a neighbourhood uses.
     */
    static float zoomScaleForBounds(double[] bounds) {
        if (bounds == null || bounds.length < 4) return 1f;
        double lonSpan = Math.max(1e-5d, Math.abs(bounds[3] - bounds[1]));
        double zoom = Math.log(360d / lonSpan) / Math.log(2d);
        float raw = (float) ((zoom - 9.8d) / 5.2d);
        return Math.max(0.48f, Math.min(1f, raw));
    }

    /** Outer radius of the endpoint discs, kept large enough to read on a zoomed-out city route. */
    static float endpointRadius(float scale) {
        return Math.max(14f, 24f * scale);
    }

    /** Reserved static tail length in frames. */
    static int holdFrames(int totalFrames, int fps) {
        if (totalFrames <= 1 || fps <= 0) return 0;
        return Math.min(totalFrames - 1, Math.round(HOLD_SECONDS * fps));
    }

    /** Frames spent animating; the requested duration minus the static tail. */
    static int animationFrames(int totalFrames, int fps) {
        return Math.max(1, totalFrames - holdFrames(totalFrames, fps));
    }

    /**
     * Fraction of the journey covered at {@code frame}. The animation completes at the first
     * arrival frame and every tail frame stays parked on the destination.
     */
    static float travelProgress(int frame, int totalFrames, int fps) {
        int animation = animationFrames(totalFrames, fps);
        if (animation <= 1) return 1f;
        if (frame >= animation - 1) return 1f;
        return Math.max(0f, Math.min(1f, frame / (float) (animation - 1)));
    }

    /**
     * The docked card is present from frame 0 to the last frame at constant full opacity. The
     * helper deliberately takes no frame, progress or tail argument, so nothing can gate it.
     */
    static float cardOpacity() {
        return 1f;
    }

    /** Overall 0..1 position on the speed ramp, monotonic with speed. */
    static float trailSpeedRampT(float speedKmh) {
        return clamp01((Math.max(0f, speedKmh) - TRAIL_SPEED_SLOW_KMH)
                / (TRAIL_SPEED_FAST_KMH - TRAIL_SPEED_SLOW_KMH));
    }

    /**
     * Speed-colour ramp. The speed source is {@link RoutedJourney#speedKmhAt(double)} sampled at
     * the midpoint of each trail segment: vertices carry geometry only, so distance/dt between
     * them would reproduce the same per-leg average. The ramp clamps below 15 km/h to amber and
     * above 40 km/h to the accent green, interpolating amber to yellow-green to green between.
     */
    static int trailSpeedColor(float speedKmh) {
        float t = trailSpeedRampT(speedKmh);
        if (t < 0.5f) {
            return blendColor(TRAIL_SPEED_AMBER, TRAIL_SPEED_LIME, t / 0.5f);
        }
        return blendColor(TRAIL_SPEED_LIME, TRAIL_SPEED_GREEN, (t - 0.5f) / 0.5f);
    }

    /** Speed of the trail segment ending at {@code vertexIndex}, in km/h. */
    static float trailSegmentSpeedKmh(RoutedJourney journey, RoutedJourney.TrailLeg leg,
                                      int vertexIndex) {
        float midProgress = (leg.vertexProgress[vertexIndex - 1]
                + leg.vertexProgress[vertexIndex]) * 0.5f;
        double ts = journey.timestampAtPlaybackProgress(midProgress);
        return (float) journey.speedKmhAt(ts);
    }

    static int blendColor(int from, int to, float t) {
        float f = clamp01(t);
        int a = Math.round(Color.alpha(from)
                + (Color.alpha(to) - Color.alpha(from)) * f);
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * f);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * f);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * f);
        return Color.argb(a, r, g, b);
    }

    /** Clock text from the exact moment the trail uses, in the header's locale/timezone. */
    static String hudClockText(double momentSec) {
        return new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
                .format(new java.util.Date(Math.round(momentSec * 1000d)));
    }

    /** Convenience for tests/consumers: the trail's moment at this playback progress. */
    static String hudClockText(RoutedJourney journey, float progress) {
        return hudClockText(journey != null
                ? journey.timestampAtPlaybackProgress(progress)
                : 0d);
    }

    /** Combined brand line for the single card, or null when branding is unavailable. */
    @Nullable
    static String hudBrandText(@Nullable String lineOne, @Nullable String lineTwo) {
        if (lineOne == null || lineOne.trim().isEmpty()
                || lineTwo == null || lineTwo.trim().isEmpty()) {
            return null;
        }
        return lineOne.trim() + " · " + lineTwo.trim();
    }

    /** Card date from the exact moment the trail uses: two-digit day and short month, e.g. "07 Dec". */
    static String hudCardDateText(double momentSec) {
        return new java.text.SimpleDateFormat("dd MMM", java.util.Locale.US)
                .format(new java.util.Date(Math.round(momentSec * 1000d)));
    }

    /** Card date: two-digit day and short month, e.g. "07 Dec". */
    static String hudCardDateText(RoutedJourney journey) {
        return hudCardDateText(journey != null ? journey.startTs() : 0d);
    }

    /** Real-time fraction of the trip at {@code momentSec}; drives the footer dot. */
    static float footerFraction(RoutedJourney journey, double momentSec) {
        if (journey == null) return 0f;
        long start = journey.startTs();
        long end = journey.endTs();
        if (end <= start) return 0f;
        return clamp01((float) ((momentSec - start) / (double) (end - start)));
    }

    /** Header date label: the trip date in the header's locale, uppercase for the time axis. */
    static String hudDateText(RoutedJourney journey) {
        long dateSec = journey != null ? journey.startTs() : 0L;
        return new java.text.SimpleDateFormat("d MMM", java.util.Locale.US)
                .format(new java.util.Date(dateSec * 1000L))
                .toUpperCase(java.util.Locale.US);
    }

    /**
     * How vivid a trail segment of this age should be. The comet head is fully vivid; the active
     * trip fades only down to {@link #ACTIVE_TRAIL_FRESHNESS_FLOOR}, so a long drive never turns
     * grey. Earlier trips sit at {@link #PRIOR_TRAIL_FRESHNESS} so they stay clearly behind.
     */
    static float trailFreshness(float age, boolean sameTrip) {
        float clampedAge = Math.max(0f, age);
        float f = 1f - Math.min(1f, clampedAge / COMET_WINDOW);
        if (!sameTrip) return PRIOR_TRAIL_FRESHNESS;
        return Math.max(ACTIVE_TRAIL_FRESHNESS_FLOOR, f);
    }

    /** Alpha for the green core line, as a direct (rounded-up) percentage of freshness. */
    static int trailCoreAlpha(float freshness) {
        return (int) Math.ceil(255f * clamp01(freshness));
    }

    /** Alpha for the white casing; strong along most of the trail, with a small visible floor. */
    static int trailCasingAlpha(float freshness) {
        float f = clamp01(freshness);
        if (f >= TRAIL_CASING_FULL_FRESHNESS) return 255;
        float t = f / TRAIL_CASING_FULL_FRESHNESS;
        return Math.round(TRAIL_CASING_FLOOR_ALPHA
                + (255f - TRAIL_CASING_FLOOR_ALPHA) * t);
    }

    static float trailCoreWidth(float baseWidth, float freshness) {
        return baseWidth * (0.68f + 0.32f * clamp01(freshness));
    }

    /** Casing is the core stroke plus a deliberate white border, never narrower than the core. */
    static float trailCasingWidth(float baseWidth, float freshness) {
        return trailCoreWidth(baseWidth, freshness) + TRAIL_CASING_EXTRA_PX;
    }

    /**
     * Freshness bucket for the segment ending at {@code vertexIndex}, from the same age/same-trip
     * rules the export and the live preview share.
     */
    static int fadeBucket(RoutedJourney.TrailLeg leg, int vertexIndex, int currentTripIndex,
                          float progress) {
        float segProgress = (leg.vertexProgress[vertexIndex - 1] + leg.vertexProgress[vertexIndex])
                * 0.5f;
        float age = Math.max(0f, progress - segProgress);
        float freshness = trailFreshness(age, leg.tripIndex == currentTripIndex);
        return Math.min(FADE_BUCKETS - 1,
                Math.max(0, (int) Math.ceil(freshness * (FADE_BUCKETS - 1))));
    }

    /** Freshness represented by a bucket, so a whole bucket can be drawn with one style. */
    static float bucketFreshness(int bucket) {
        return bucket / (float) (FADE_BUCKETS - 1);
    }

    /**
     * The trail as the live preview should draw it: contiguous runs per bucket and leg, so separate
     * trips and legs are never bridged into one polyline. Ordered by ascending freshness.
     */
    static List<MapSurface.TrailSegment> previewTrailSegments(RoutedJourney journey, float progress,
                                                              double momentSec) {
        if (journey == null || journey.isEmpty()) return Collections.emptyList();

        List<RoutedJourney.TrailLeg> trailLegs = journey.partialTrailLegsAt(momentSec);
        int currentTripIndex = trailLegs.isEmpty()
                ? 0
                : trailLegs.get(trailLegs.size() - 1).tripIndex;

        List<List<MapSurface.Point>> runs = new ArrayList<>();
        List<Integer> runBuckets = new ArrayList<>();
        for (RoutedJourney.TrailLeg leg : trailLegs) {
            int count = leg.vertices.size();
            if (count < 2) continue;
            int activeBucket = -1;
            List<MapSurface.Point> activeRun = null;
            for (int i = 1; i < count; i++) {
                int bucket = fadeBucket(leg, i, currentTripIndex, progress);
                RoutedJourney.Vertex a = leg.vertices.get(i - 1);
                RoutedJourney.Vertex b = leg.vertices.get(i);
                if (activeRun == null || bucket != activeBucket) {
                    activeRun = new ArrayList<>();
                    runs.add(activeRun);
                    runBuckets.add(bucket);
                    activeRun.add(new MapSurface.Point(a.lat, a.lng));
                    activeBucket = bucket;
                }
                activeRun.add(new MapSurface.Point(b.lat, b.lng));
            }
        }

        List<MapSurface.TrailSegment> segments = new ArrayList<>();
        for (int bucket = 0; bucket < FADE_BUCKETS; bucket++) {
            for (int run = 0; run < runs.size(); run++) {
                if (runBuckets.get(run) != bucket) continue;
                List<MapSurface.Point> points = runs.get(run);
                if (points.size() < 2) continue;
                segments.add(new MapSurface.TrailSegment(points, bucketFreshness(bucket)));
            }
        }
        return segments;
    }

    /** Parked stops the playback has already passed, as map points for the live preview. */
    static List<MapSurface.Point> previewStopPoints(RoutedJourney journey, double momentSec) {
        if (journey == null) return Collections.emptyList();
        List<double[]> stops = journey.parkedStopsAt(momentSec);
        List<MapSurface.Point> points = new ArrayList<>(stops.size());
        for (double[] stop : stops) {
            points.add(new MapSurface.Point(stop[0], stop[1]));
        }
        return points;
    }

    /**
     * Top edge of the exported bottom card in 720x1280 pixels. This is the card band the route
     * must stay above: card height plus the user lift (and, in debug, the tuning offsets).
     */
    static double exportCardTopPx(int topOffset, int bottomOffset) {
        int top = BuildConfig.DEBUG ? ConfigStore.clampOverlayOffset(topOffset) : 0;
        int bottom = ConfigStore.clampOverlayOffset(bottomOffset);
        return BASE_HEIGHT - CARD_BOTTOM_MARGIN_PX - CARD_HEIGHT_PX - bottom - top;
    }

    /**
     * The region a 9:16 snapshot must cover so the whole trip reads as a route card: the route
     * sits between the two offset cards with a 20 px gap, marker radii included.
     */
    static double[] exportRegionBounds(List<MapSurface.Point> points) {
        return exportRegionBounds(points, 0, 0, 0);
    }

    static double[] exportRegionBounds(List<MapSurface.Point> points,
                                       int topOffset, int bottomOffset, int rightOffset) {
        double south = 0d;
        double west = 0d;
        double north = 0d;
        double east = 0d;
        boolean any = false;
        if (points != null) {
            for (MapSurface.Point point : points) {
                if (point == null) continue;
                if (!any) {
                    south = north = point.lat;
                    west = east = point.lng;
                    any = true;
                    continue;
                }
                south = Math.min(south, point.lat);
                north = Math.max(north, point.lat);
                west = Math.min(west, point.lng);
                east = Math.max(east, point.lng);
            }
        }

        double centreLat = (south + north) / 2d;
        double centreLng = (west + east) / 2d;
        double cos = Math.max(0.05d, Math.cos(Math.toRadians(centreLat)));

        double width = Math.max(MIN_REGION_SPAN, east - west) * cos;
        double height = Math.max(MIN_REGION_SPAN, north - south);

        ChromeLayout chrome = chromeLayout(WIDTH, HEIGHT, topOffset, bottomOffset, rightOffset,
                BuildConfig.DEBUG);
        // Reserve the actual card band (height + user lift + bottom margin) before fitting.
        double topSafe = 20d + MARKER_SAFE_RADIUS_PX;
        double bottomSafe = exportCardTopPx(topOffset, bottomOffset)
                - CARD_GAP_PX - MARKER_SAFE_RADIUS_PX;
        double leftSafe = chrome.bottomCard.left + CARD_GAP_PX + MARKER_SAFE_RADIUS_PX;
        double rightSafe = chrome.bottomCard.right - CARD_GAP_PX - MARKER_SAFE_RADIUS_PX;
        double innerW = rightSafe - leftSafe;
        double innerH = bottomSafe - topSafe;
        double degPerPx = Math.max(width / innerW, height / innerH);
        double centreX = (leftSafe + rightSafe) / 2d;
        double westExtent = centreX * degPerPx;
        double eastExtent = (WIDTH - centreX) * degPerPx;
        double safeMidY = (topSafe + bottomSafe) / 2d;
        double northExtent = safeMidY * degPerPx;
        double southExtent = (HEIGHT - safeMidY) * degPerPx;

        return new double[]{
                centreLat - southExtent,
                centreLng - westExtent / cos,
                centreLat + northExtent,
                centreLng + eastExtent / cos};
    }

    static final double HEADING_SMOOTH_ALPHA = 0.25d;
    static final double HEADING_MAX_STEP_DEG = 10d;
    static final double CALMER_FOLLOW_HEADING_MAX_STEP_DEG = 5d;

    static double followHeadingMaxStepDeg(boolean calmerFollow) {
        return calmerFollow ? CALMER_FOLLOW_HEADING_MAX_STEP_DEG : HEADING_MAX_STEP_DEG;
    }

    /**
     * One smoothed heading per frame, degrees clockwise from north. Holds the last heading while the
     * car is parked and snaps on a trip break, so the cone never spins through a whole day's gap.
     */
    static float[] computeSmoothHeadings(RoutedJourney journey, int totalFrames, int fps) {
        return computeSmoothHeadings(journey, totalFrames, fps, HEADING_MAX_STEP_DEG);
    }

    static float[] computeSmoothHeadings(RoutedJourney journey, int totalFrames, int fps,
                                         double maxStepDeg) {
        return computeSmoothHeadings(journey, totalFrames, fps, HEADING_SMOOTH_ALPHA, maxStepDeg);
    }

    static float[] computeFollowHeadings(RoutedJourney journey, FollowCamera.Plan plan,
                                         int totalFrames, int fps) {
        return computeSmoothHeadings(journey, totalFrames, fps,
                plan.profile.headingAlpha, plan.profile.headingMaxStepDeg);
    }

    private static float[] computeSmoothHeadings(RoutedJourney journey, int totalFrames, int fps,
                                                  double alpha, double maxStepDeg) {
        float[] headings = new float[Math.max(0, totalFrames)];
        if (journey == null || journey.isEmpty()) return headings;

        double heading = 0d;
        int tripIndex = Integer.MIN_VALUE;
        boolean started = false;
        for (int frame = 0; frame < headings.length; frame++) {
            float progress = travelProgress(frame, totalFrames, fps);
            double momentSec = journey.timestampAtPlaybackProgress(progress);
            double target = journey.bearingAt(momentSec, heading);
            int trip = journey.tripIndexAt(momentSec);
            if (!started || trip != tripIndex) {
                heading = LocationMath.normalizeHeading(target);
                tripIndex = trip;
                started = true;
            } else {
                heading = LocationMath.smoothHeading(heading, target, alpha, maxStepDeg);
            }
            headings[frame] = (float) heading;
        }
        return headings;
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    /** Brand lockup line from resources; null when it cannot be resolved. */
    @Nullable
    private static String resolveBrandString(@Nullable Context context, int resId) {
        if (context == null) return null;
        try {
            String value = context.getString(resId);
            return value != null && !value.trim().isEmpty() ? value : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public static File export(Context context, Bitmap mapSnapshot, double[] bounds,
                              RoutedJourney journey, int seconds, File outFile,
                              Progress listener) throws Exception {
        return export(context, mapSnapshot, bounds, journey, seconds, outFile, false, listener);
    }

    /**
     * Renders {@code seconds} of video, optionally with the app's brand row in the HUD. Returns the
     * finished file, or null when the device has no AVC encoder. Must not run on the main thread.
     */
    public static File export(Context context, Bitmap mapSnapshot, double[] bounds,
                              RoutedJourney journey, int seconds, File outFile,
                              boolean showBranding, Progress listener) throws Exception {
        return export(context, mapSnapshot, bounds, journey, seconds, outFile, showBranding,
                UnitPreferences.DIST_KM, listener);
    }

    /** As above, but the summary card prints distance in {@code distanceUnit}. */
    public static File export(Context context, Bitmap mapSnapshot, double[] bounds,
                              RoutedJourney journey, int seconds, File outFile,
                              boolean showBranding, String distanceUnit,
                              Progress listener) throws Exception {
        return export(context, mapSnapshot, bounds, journey, seconds, outFile, showBranding,
                distanceUnit, null, listener);
    }

    private interface FrameRenderer {
        void render(Canvas canvas, Paint paint, int frame, float progress, float headingDeg);
    }

    /** Debug-only timings for the current encoded frame, excluding thumbnail rendering. */
    private static final class FrameProfile {
        Map<String, Long> stages;
        long stageStartedNanos;
        boolean rendering;

        long beginRender(long lockStartedNanos) {
            long lockFinishedNanos = System.nanoTime();
            stages = new HashMap<>();
            stages.put("lock_us", (lockFinishedNanos - lockStartedNanos) / 1_000L);
            rendering = true;
            stageStartedNanos = System.nanoTime();
            return stageStartedNanos;
        }

        void finishDrawStage(String key) {
            long now = System.nanoTime();
            long elapsedUs = (now - stageStartedNanos) / 1_000L;
            stages.put(key, stages.getOrDefault(key, 0L) + elapsedUs);
            stageStartedNanos = now;
        }
    }

    /**
     * As above, with the persisted overlay offsets read through the same geometry helper the
     * preview uses.
     */
    public static File export(Context context, Bitmap mapSnapshot, double[] bounds,
                              RoutedJourney journey, int seconds, File outFile,
                              boolean showBranding, String distanceUnit,
                              @Nullable ConfigStore configStore,
                              Progress listener) throws Exception {
        int height = HEIGHT;
        ChromeLayout chrome = chromeLayoutForExport(configStore, WIDTH, height);
        android.graphics.Rect srcRect = mapSnapshot != null
                ? cropSourceRect(mapSnapshot.getWidth(), mapSnapshot.getHeight(), WIDTH, height)
                : null;
        double[] croppedBounds = (mapSnapshot != null && bounds != null)
                ? cropBoundsForAspect(bounds, mapSnapshot.getWidth(), mapSnapshot.getHeight(),
                        WIDTH, height)
                : bounds;
        String brandLineOne = showBranding
                ? resolveBrandString(context, R.string.timelapse_brand_line_one) : null;
        String brandLineTwo = showBranding
                ? resolveBrandString(context, R.string.timelapse_brand_line_two) : null;
        int totalFrames = Math.max(1, seconds * FPS);
        TrailRenderCache trailCache = new TrailRenderCache(journey);
        FrameProfile profile = BuildConfig.DEBUG && listener != null ? new FrameProfile() : null;
        return runEncoder(totalFrames, outFile, height,
                computeSmoothHeadings(journey, totalFrames, FPS), listener, profile,
                (canvas, paint, frame, progress, headingDeg) -> drawFrame(
                        canvas, paint, mapSnapshot, srcRect, croppedBounds, journey, progress,
                        height, headingDeg, brandLineOne, brandLineTwo, distanceUnit, chrome,
                        profile != null && profile.rendering ? profile : null, trailCache));
    }

    /**
     * Renders {@code seconds} of Follow car video using a validated bounded atlas or patch set.
     * Caller owns {@code patches} and must recycle them after this method returns.
     */
    static File exportFollow(Context context, FollowCamera.Plan plan,
                             List<FollowCamera.CapturedPatch> patches,
                             RoutedJourney journey, int seconds, File outFile,
                             boolean showBranding, String distanceUnit,
                             @Nullable ConfigStore configStore,
                             Progress listener) throws Exception {
        return exportFollow(context, plan, patches, null, journey, seconds, outFile,
                showBranding, distanceUnit, configStore, listener);
    }

    /**
     * Renders {@code seconds} of Follow car video with an optional dedicated whole-route ending
     * atlas used for the pullback zoom-out and settled hold inside the existing tail.
     */
    static File exportFollow(Context context, FollowCamera.Plan plan,
                             List<FollowCamera.CapturedPatch> patches,
                             @Nullable FollowCamera.CapturedPatch endingPatch,
                             RoutedJourney journey, int seconds, File outFile,
                             boolean showBranding, String distanceUnit,
                             @Nullable ConfigStore configStore,
                             Progress listener) throws Exception {
        int totalFrames = Math.max(1, seconds * FPS);
        if (plan == null || patches == null || patches.isEmpty()) {
            throw new IllegalArgumentException("Follow export requires a valid plan and patches");
        }
        if (plan.framePatchIndex.length != totalFrames
                || plan.frameViewports.length != totalFrames
                || plan.frameEndingProgress.length != totalFrames) {
            throw new IllegalArgumentException("Follow plan frame count mismatch");
        }
        if (plan.endingPatch != null
                && (endingPatch == null || endingPatch.bitmap == null
                || endingPatch.bitmap.isRecycled())) {
            throw new IllegalStateException("Follow ending atlas bitmap missing or recycled");
        }
        for (int f = 0; f < totalFrames; f++) {
            int patchIdx = plan.framePatchIndex[f];
            if (patchIdx < 0 || patchIdx >= patches.size()) {
                throw new IllegalStateException("Follow patch index out of range: " + patchIdx);
            }
            FollowCamera.CapturedPatch patch = patches.get(patchIdx);
            if (patch == null || patch.bitmap == null || patch.bitmap.isRecycled()) {
                throw new IllegalStateException("Follow patch bitmap missing or recycled at " + patchIdx);
            }
        }
        int height = HEIGHT;
        ChromeLayout chrome = chromeLayoutForExport(configStore, WIDTH, height);
        String brandLineOne = showBranding
                ? resolveBrandString(context, R.string.timelapse_brand_line_one) : null;
        String brandLineTwo = showBranding
                ? resolveBrandString(context, R.string.timelapse_brand_line_two) : null;
        String attribution = resolveBrandString(context, R.string.timelapse_map_attribution);
        TrailRenderCache trailCache = new TrailRenderCache(journey);
        FrameProfile profile = BuildConfig.DEBUG && listener != null ? new FrameProfile() : null;
        return runEncoder(totalFrames, outFile, height,
                computeFollowHeadings(journey, plan, totalFrames, FPS), listener, profile,
                (canvas, paint, frame, progress, headingDeg) -> drawFollowFrame(
                        canvas, paint, patches.get(plan.framePatchIndex[frame]), endingPatch,
                        plan.frameViewports[frame], plan.frameEndingProgress[frame],
                        journey, progress, height, headingDeg,
                        brandLineOne, brandLineTwo, distanceUnit, chrome, attribution,
                        profile != null && profile.rendering ? profile : null, trailCache));
    }

    private static File runEncoder(int totalFrames, File outFile, int height, float[] headings,
                                   Progress listener, @Nullable FrameProfile profile,
                                   FrameRenderer renderer) throws Exception {

        MediaCodec codec = null;
        Surface input = null;
        MediaMuxer muxer = null;
        final boolean[] muxerStarted = new boolean[1];
        boolean muxerStopped = false;
        boolean exportSucceeded = false;
        int trackIndex = -1;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        FixedFrameTimeline timeline = new FixedFrameTimeline(totalFrames, FPS);

        try {
            if (outFile == null) {
                throw new IllegalArgumentException("Output file must not be null");
            }
            codec = MediaCodec.createEncoderByType("video/avc");
            MediaFormat format = MediaFormat.createVideoFormat("video/avc", WIDTH, height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);

            input = codec.createInputSurface();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    input.setFrameRate(FPS, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
                } catch (RuntimeException ignored) {
                    // Advisory only; fixed frame-index timestamps give the exact duration.
                }
            }
            codec.start();

            muxer = new MediaMuxer(outFile.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            final MediaCodec activeCodec = codec;
            final MediaMuxer activeMuxer = muxer;
            EncoderSource encoderSource = new EncoderSource() {
                @Override
                public int dequeueOutputBuffer(MediaCodec.BufferInfo bufferInfo, long timeoutUs) {
                    return activeCodec.dequeueOutputBuffer(bufferInfo, timeoutUs);
                }

                @Override
                public MediaFormat getOutputFormat() {
                    return activeCodec.getOutputFormat();
                }

                @Nullable
                @Override
                public ByteBuffer getOutputBuffer(int index) {
                    return activeCodec.getOutputBuffer(index);
                }

                @Override
                public void releaseOutputBuffer(int index, boolean render) {
                    activeCodec.releaseOutputBuffer(index, render);
                }
            };
            MuxerSink muxerSink = new MuxerSink() {
                @Override
                public int addTrack(MediaFormat outputFormat) {
                    return activeMuxer.addTrack(outputFormat);
                }

                @Override
                public void start() {
                    activeMuxer.start();
                    muxerStarted[0] = true;
                }

                @Override
                public void writeSampleData(int targetTrack, ByteBuffer byteBuf,
                                            MediaCodec.BufferInfo bufferInfo) {
                    activeMuxer.writeSampleData(targetTrack, byteBuf, bufferInfo);
                }
            };

            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            long frameNanos = 1_000_000_000L / FPS;
            long nextFrameAt = System.nanoTime();

            for (int frame = 0; frame < totalFrames; frame++) {
                float progress = travelProgress(frame, totalFrames, FPS);
                float heading = headings.length > frame ? headings[frame] : 0f;
                if (profile != null) listener.onFrameStart(frame);
                long lockStartedNanos = profile != null ? System.nanoTime() : 0L;
                Canvas canvas = input.lockCanvas(null);
                long renderDurationMs = 0L;
                if (canvas != null) {
                    long renderStartedNanos = profile != null
                            ? profile.beginRender(lockStartedNanos) : 0L;
                    renderer.render(canvas, paint, frame, progress, heading);
                    if (profile != null) {
                        renderDurationMs = (System.nanoTime() - renderStartedNanos) / 1_000_000L;
                        profile.rendering = false;
                    }
                    long postStartedNanos = profile != null ? System.nanoTime() : 0L;
                    input.unlockCanvasAndPost(canvas);
                    if (profile != null) {
                        profile.stages.put("post_us", (System.nanoTime() - postStartedNanos) / 1_000L);
                    }
                }
                if (listener != null) {
                    if (frame == 0) {
                        // The result sheet needs a face for the video; one frame is enough.
                        Bitmap first = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888);
                        renderer.render(new Canvas(first), paint, 0, 0f, heading);
                        listener.onFirstFrame(
                                Bitmap.createScaledBitmap(first, WIDTH / 2, height / 2, true));
                    }
                    if (frame % 15 == 0 || frame == totalFrames - 1) {
                        int percent = Math.round(100f * (frame + 1) / totalFrames);
                        int left = Math.max(0, Math.round((totalFrames - frame) / (float) FPS));
                        listener.onProgress(percent, left);
                    }
                }
                long drainStartedNanos = profile != null ? System.nanoTime() : 0L;
                trackIndex = drain(encoderSource, muxerSink, trackIndex, timeline, info, 0L);

                if (profile != null) listener.onFrameDrainComplete();
                nextFrameAt += frameNanos;
                if (profile != null && canvas != null) {
                    long finishedNanos = System.nanoTime();
                    profile.stages.put("encoder_drain_us", (finishedNanos - drainStartedNanos) / 1_000L);
                    // Relative lateness against the scheduled end of this frame.
                    profile.stages.put("lateness_us", Math.max(0L, finishedNanos - nextFrameAt) / 1_000L);
                    listener.onFrameRendered(renderDurationMs, frame, progress, profile.stages);
                }
                long sleep = nextFrameAt - System.nanoTime();
                if (sleep > 0) {
                    Thread.sleep(sleep / 1_000_000L, (int) (sleep % 1_000_000L));
                }
            }

            if (profile != null) listener.onLoopEnd();
            codec.signalEndOfInputStream();
            trackIndex = drainUntilEos(encoderSource, muxerSink, trackIndex, timeline, info,
                    EOS_DRAIN_TIMEOUT_US, EOS_DRAIN_DEADLINE_NANOS);
            timeline.finish(muxerSink, trackIndex);
            muxer.stop();
            muxerStopped = true;
            if (!outFile.exists() || outFile.length() <= 0L) {
                throw new IllegalStateException("Export produced an empty MP4 file");
            }
            exportSucceeded = true;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                try {
                    codec.release();
                } catch (Exception ignored) {
                }
            }
            if (input != null) {
                try {
                    input.release();
                } catch (Exception ignored) {
                }
            }
            if (muxer != null) {
                if (muxerStarted[0] && !muxerStopped) {
                    try {
                        muxer.stop();
                    } catch (Exception ignored) {
                    }
                }
                try {
                    muxer.release();
                } catch (Exception ignored) {
                }
            }
            cleanupIncompleteOutput(outFile, exportSucceeded, muxer != null);
        }
        return outFile;
    }

    /** Adapter over {@link MediaCodec} output operations so draining is directly unit-testable. */
    interface EncoderSource {
        int dequeueOutputBuffer(MediaCodec.BufferInfo info, long timeoutUs);

        MediaFormat getOutputFormat();

        @Nullable
        ByteBuffer getOutputBuffer(int index);

        void releaseOutputBuffer(int index, boolean render);
    }

    /** Adapter over {@link MediaMuxer} output operations so muxing is directly unit-testable. */
    interface MuxerSink {
        int addTrack(MediaFormat format);

        void start();

        void writeSampleData(int trackIndex, ByteBuffer byteBuf, MediaCodec.BufferInfo info);
    }

    /** Exact microsecond timestamp for {@code frameIndex} on a fixed-rate timeline. */
    static long framePtsUs(int frameIndex, int fps) {
        if (frameIndex < 0) {
            throw new IllegalArgumentException("Frame index must not be negative: " + frameIndex);
        }
        if (fps <= 0) {
            throw new IllegalArgumentException("FPS must be positive: " + fps);
        }
        return Math.floorDiv((long) frameIndex * 1_000_000L, fps);
    }

    /**
     * Tracks a single fixed-rate output timeline across all drain calls. Codec config and empty
     * buffers are skipped by the caller; every real video frame receives {@code floor(i*1e6/fps)}
     * while preserving encoder order, offsets, sizes, and non-EOS flags.
     */
    static final class FixedFrameTimeline {
        private final int totalFrames;
        private final int fps;
        private int writtenFrames;
        private boolean hasLastCodecPts;
        private long lastCodecPtsUs;
        private long lastWrittenPtsUs = -1L;
        private boolean eosSeen;
        private boolean eosWritten;

        FixedFrameTimeline(int totalFrames, int fps) {
            if (totalFrames <= 0) {
                throw new IllegalArgumentException("Total frames must be positive: " + totalFrames);
            }
            if (fps <= 0) {
                throw new IllegalArgumentException("FPS must be positive: " + fps);
            }
            this.totalFrames = totalFrames;
            this.fps = fps;
        }

        int totalFrames() {
            return totalFrames;
        }

        int writtenFrames() {
            return writtenFrames;
        }

        boolean eosSeen() {
            return eosSeen;
        }

        long endPtsUs() {
            return framePtsUs(totalFrames, fps);
        }

        void markEosSeen() {
            eosSeen = true;
        }

        MediaCodec.BufferInfo nextSampleInfo(MediaCodec.BufferInfo codecInfo) {
            if (codecInfo == null) {
                throw new IllegalArgumentException("BufferInfo must not be null");
            }
            if ((codecInfo.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                throw new IllegalArgumentException(
                        "Codec config buffer must not be assigned a frame timestamp");
            }
            if ((codecInfo.flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0) {
                throw new IllegalStateException("Unsupported partial encoded frame buffer");
            }
            if (codecInfo.offset < 0 || codecInfo.size <= 0) {
                throw new IllegalArgumentException("Invalid encoded frame bounds: offset="
                        + codecInfo.offset + ", size=" + codecInfo.size);
            }
            if (eosWritten) {
                throw new IllegalStateException("Video sample received after EOS was written");
            }
            if (writtenFrames >= totalFrames) {
                throw new IllegalStateException(
                        "Unexpected extra encoded frame: expected " + totalFrames + " frames");
            }
            long codecPtsUs = codecInfo.presentationTimeUs;
            if (hasLastCodecPts && codecPtsUs < lastCodecPtsUs) {
                throw new IllegalStateException("Unexpected out-of-order encoded frame PTS: "
                        + codecPtsUs + " < " + lastCodecPtsUs);
            }
            hasLastCodecPts = true;
            lastCodecPtsUs = codecPtsUs;

            long ptsUs = framePtsUs(writtenFrames, fps);
            int flags = codecInfo.flags & ~MediaCodec.BUFFER_FLAG_END_OF_STREAM;
            MediaCodec.BufferInfo sampleInfo = new MediaCodec.BufferInfo();
            sampleInfo.set(codecInfo.offset, codecInfo.size, ptsUs, flags);
            lastWrittenPtsUs = ptsUs;
            writtenFrames++;
            return sampleInfo;
        }

        void finish(MuxerSink muxer, int trackIndex) {
            if (trackIndex < 0) {
                throw new IllegalStateException("No video track was added before end of export");
            }
            if (!eosSeen) {
                throw new IllegalStateException("Encoder end-of-stream was not received");
            }
            if (writtenFrames != totalFrames) {
                throw new IllegalStateException("Encoded frame count mismatch: wrote "
                        + writtenFrames + ", expected " + totalFrames);
            }
            if (eosWritten) {
                return;
            }
            long endPtsUs = endPtsUs();
            if (lastWrittenPtsUs >= endPtsUs) {
                throw new IllegalStateException("EOS timestamp " + endPtsUs
                        + " must exceed last frame timestamp " + lastWrittenPtsUs);
            }
            MediaCodec.BufferInfo eosInfo = new MediaCodec.BufferInfo();
            eosInfo.set(0, 0, endPtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            muxer.writeSampleData(trackIndex, ByteBuffer.allocateDirect(0), eosInfo);
            eosWritten = true;
        }
    }

    /** Drains available encoder buffers until retry-later or EOS. Returns the track index. */
    static int drain(EncoderSource codec, MuxerSink muxer, int trackIndex,
                     FixedFrameTimeline timeline, MediaCodec.BufferInfo info, long timeoutUs) {
        int returned = trackIndex;
        long waitUs = timeoutUs;
        while (true) {
            int status = codec.dequeueOutputBuffer(info, waitUs);
            waitUs = 0L;
            if (status == MediaCodec.INFO_TRY_AGAIN_LATER) {
                return returned;
            } else if (status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (returned >= 0) {
                    throw new IllegalStateException("Encoder output format changed more than once");
                }
                int addedTrack = muxer.addTrack(codec.getOutputFormat());
                if (addedTrack < 0) {
                    throw new IllegalStateException(
                            "Muxer returned invalid track index: " + addedTrack);
                }
                muxer.start();
                returned = addedTrack;
            } else if (status >= 0) {
                boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                try {
                    if (info.size < 0) {
                        throw new IllegalStateException(
                                "Encoder returned negative buffer size: " + info.size);
                    }
                    if (!config && info.size > 0) {
                        if (returned < 0) {
                            throw new IllegalStateException(
                                    "Encoder output sample before output format was set");
                        }
                        ByteBuffer buffer = codec.getOutputBuffer(status);
                        if (buffer == null) {
                            throw new IllegalStateException(
                                    "Encoder returned null output buffer for non-empty frame");
                        }
                        MediaCodec.BufferInfo sampleInfo = timeline.nextSampleInfo(info);
                        buffer.position(sampleInfo.offset);
                        buffer.limit(sampleInfo.offset + sampleInfo.size);
                        muxer.writeSampleData(returned, buffer, sampleInfo);
                    }
                } finally {
                    codec.releaseOutputBuffer(status, false);
                }
                if (eos) {
                    timeline.markEosSeen();
                    return returned;
                }
            }
        }
    }

    /** Drains encoder output until EOS is seen or {@code deadlineNanos} expires. */
    static int drainUntilEos(EncoderSource codec, MuxerSink muxer, int trackIndex,
                             FixedFrameTimeline timeline, MediaCodec.BufferInfo info,
                             long timeoutUs, long deadlineNanos) {
        long deadline = System.nanoTime() + Math.max(0L, deadlineNanos);
        int returned = trackIndex;
        while (!timeline.eosSeen()) {
            returned = drain(codec, muxer, returned, timeline, info, timeoutUs);
            if (!timeline.eosSeen() && System.nanoTime() >= deadline) {
                throw new IllegalStateException("Timed out waiting for encoder end-of-stream after "
                        + timeline.writtenFrames() + "/" + timeline.totalFrames() + " frames");
            }
        }
        return returned;
    }

    static void cleanupIncompleteOutput(@Nullable File outFile, boolean exportSucceeded,
                                        boolean muxerCreated) {
        if (!exportSucceeded && muxerCreated && outFile != null && outFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outFile.delete();
        }
    }

    private static void drawFrame(Canvas canvas, Paint paint, Bitmap map,
                                  android.graphics.Rect srcRect, double[] bounds,
                                  RoutedJourney journey, float progress, int height,
                                  float headingDeg, @Nullable String brandLineOne,
                                  @Nullable String brandLineTwo, String distanceUnit,
                                  ChromeLayout chrome, @Nullable FrameProfile profile,
                                  TrailRenderCache trailCache) {
        canvas.drawColor(0xFFF4F6F5);
        double momentSec = journey.timestampAtPlaybackProgress(progress);
        float scale = zoomScaleForBounds(bounds);

        // The map is never rotated and never cropped to the car: the whole route stays in frame.
        double[] viewBounds = bounds;
        if (profile != null) profile.finishDrawStage("base_map_us");
        double[] carPosition = journey.positionAt(momentSec);
        if (profile != null) profile.finishDrawStage("vehicle_us");

        if (map != null && srcRect != null) {
            canvas.drawBitmap(map, srcRect,
                    new android.graphics.Rect(0, 0, WIDTH, height), paint);
        }

        if (profile != null) profile.finishDrawStage("base_map_us");
        drawTravelledTrail(canvas, paint, journey, momentSec, progress, viewBounds, height, scale,
                false, trailCache);
        if (profile != null) profile.finishDrawStage("trail_us");

        // Parked stops: where a previous trip ended and the car sat until the next one began.
        for (double[] stop : journey.parkedStopsAt(momentSec)) {
            float[] at = project(stop[0], stop[1], viewBounds, WIDTH, height);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(at[0], at[1], Math.max(7f, 12f * scale), paint);
            paint.setColor(0xCC2E3D37);
            canvas.drawCircle(at[0], at[1], Math.max(4f, 7f * scale), paint);
        }

        if (profile != null) profile.finishDrawStage("stops_us");
        // Car marker and heading cone, then the pins, so the destination disc is never hidden by
        // the car parked on it at the end of the drive.
        drawCarMarker(canvas, paint, carPosition, viewBounds, height, scale, headingDeg, false, 1f);
        if (profile != null) profile.finishDrawStage("vehicle_us");

        drawEndpoints(canvas, paint, journey, viewBounds, height, scale, progress, false);
        if (profile != null) profile.finishDrawStage("endpoints_us");

        drawEndCard(canvas, paint, journey, momentSec, progress, distanceUnit,
                brandLineOne, brandLineTwo, chrome);
        if (profile != null) profile.finishDrawStage("hud_us");
    }

    /**
     * Draws one north-up Follow car frame by cropping the validated atlas/patch at sub-pixel
     * precision so the car remains anchored at {@code (0.5 * W, 0.43 * H)}, overlays stay aligned,
     * licensed map attribution stays visible, and the HUD card does not move or change.
     */
    static void drawFollowFrame(Canvas canvas, Paint paint,
                                FollowCamera.CapturedPatch patch,
                                FollowCamera.Viewport viewport,
                                RoutedJourney journey, float progress, int height,
                                float headingDeg, @Nullable String brandLineOne,
                                @Nullable String brandLineTwo, String distanceUnit,
                                ChromeLayout chrome, @Nullable String attribution) {
        drawFollowFrame(canvas, paint, patch, null, viewport, 0d, journey, progress, height,
                headingDeg, brandLineOne, brandLineTwo, distanceUnit, chrome, attribution);
    }

    /**
     * Draws one north-up Follow car frame, optionally transitioning smoothly from the crisp
     * near-destination Follow patch onto a geographically aligned wide ending atlas using the
     * exact shared {@code viewport.bounds} transform for map, car, pins, stops, and trail.
     */
    static void drawFollowFrame(Canvas canvas, Paint paint,
                                FollowCamera.CapturedPatch patch,
                                @Nullable FollowCamera.CapturedPatch endingPatch,
                                FollowCamera.Viewport viewport,
                                double endingRaw,
                                RoutedJourney journey, float progress, int height,
                                float headingDeg, @Nullable String brandLineOne,
                                @Nullable String brandLineTwo, String distanceUnit,
                                ChromeLayout chrome, @Nullable String attribution) {
        drawFollowFrame(canvas, paint, patch, endingPatch, viewport, endingRaw, journey, progress,
                height, headingDeg, brandLineOne, brandLineTwo, distanceUnit, chrome, attribution,
                null, null);
    }

    private static void drawFollowFrame(Canvas canvas, Paint paint,
                                        FollowCamera.CapturedPatch patch,
                                        @Nullable FollowCamera.CapturedPatch endingPatch,
                                        FollowCamera.Viewport viewport, double endingRaw,
                                        RoutedJourney journey, float progress, int height,
                                        float headingDeg, @Nullable String brandLineOne,
                                        @Nullable String brandLineTwo, String distanceUnit,
                                        ChromeLayout chrome, @Nullable String attribution,
                                        @Nullable FrameProfile profile,
                                        @Nullable TrailRenderCache trailCache) {
        canvas.drawColor(0xFFF4F6F5);
        double momentSec = journey.timestampAtPlaybackProgress(progress);
        double[] viewBounds = viewport.bounds;
        float scale = zoomScaleForBounds(viewBounds);

        android.graphics.RectF dst = new android.graphics.RectF(0f, 0f, WIDTH, height);
        if (endingPatch != null && endingRaw > 0d) {
            drawAlignedPatch(canvas, paint, endingPatch, viewBounds, dst, 255);
            float detailAlpha = FollowCamera.endingDetailBlendAlpha(patch, viewBounds, endingRaw);
            int alphaByte = Math.round(detailAlpha * 255f);
            if (alphaByte > 0) {
                drawAlignedPatch(canvas, paint, patch, viewBounds, dst, alphaByte);
            }
        } else {
            drawAlignedPatch(canvas, paint, patch, viewBounds, dst, 255);
        }

        if (profile != null) profile.finishDrawStage("base_map_us");
        drawTravelledTrail(canvas, paint, journey, momentSec, progress, viewBounds, height, scale,
                true, trailCache);
        if (profile != null) profile.finishDrawStage("trail_us");

        for (double[] stop : journey.parkedStopsAt(momentSec)) {
            float[] at = projectPoint(stop[0], stop[1], viewBounds, WIDTH, height, true);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(at[0], at[1], Math.max(7f, 12f * scale), paint);
            paint.setColor(0xCC2E3D37);
            canvas.drawCircle(at[0], at[1], Math.max(4f, 7f * scale), paint);
        }

        if (profile != null) profile.finishDrawStage("stops_us");
        drawCarMarker(canvas, paint, journey.positionAt(momentSec), viewBounds, height, scale,
                headingDeg, true, viewport.markerOpacity);
        if (profile != null) profile.finishDrawStage("vehicle_us");
        drawEndpoints(canvas, paint, journey, viewBounds, height, scale, progress, true);
        if (profile != null) profile.finishDrawStage("endpoints_us");
        drawFollowAttribution(canvas, paint, chrome, attribution);
        drawEndCard(canvas, paint, journey, momentSec, progress, distanceUnit,
                brandLineOne, brandLineTwo, chrome);
        if (profile != null) profile.finishDrawStage("hud_us");
    }

    private static void drawAlignedPatch(Canvas canvas, Paint paint,
                                         @Nullable FollowCamera.CapturedPatch patch,
                                         double[] viewBounds, android.graphics.RectF dst,
                                         int alpha) {
        if (patch == null || patch.bitmap == null || patch.bitmap.isRecycled() || alpha <= 0) {
            return;
        }
        android.graphics.RectF src = FollowCamera.cropRectForViewport(
                patch.measuredBounds, patch.bitmap.getWidth(), patch.bitmap.getHeight(),
                viewBounds);
        android.graphics.Matrix matrix = new android.graphics.Matrix();
        matrix.setRectToRect(src, dst, android.graphics.Matrix.ScaleToFit.FILL);
        boolean prevFilter = paint.isFilterBitmap();
        int prevAlpha = paint.getAlpha();
        paint.setFilterBitmap(true);
        paint.setAlpha(alpha);
        canvas.drawBitmap(patch.bitmap, matrix, paint);
        paint.setAlpha(prevAlpha);
        paint.setFilterBitmap(prevFilter);
    }

    private static float[] projectPoint(double lat, double lng, double[] bounds, int width,
                                        int height, boolean unwrap) {
        return unwrap
                ? FollowCamera.project(lat, lng, bounds, width, height)
                : project(lat, lng, bounds, width, height);
    }

    /** Projection constants for a single trail draw, using that frame's viewport. */
    private static final class TrailProjection {
        final int width, height;
        final boolean unwrap;
        final double west, midLng, mercNorth, lonSpan, mercSpan;

        TrailProjection(double[] bounds, int width, int height, boolean unwrap) {
            this.width = width;
            this.height = height;
            this.unwrap = unwrap;
            west = bounds[1];
            double east = bounds[3];
            midLng = (west + east) * 0.5d;
            mercNorth = unwrap ? FollowCamera.mercY(bounds[2]) : mercY(bounds[2]);
            double mercSouth = unwrap ? FollowCamera.mercY(bounds[0]) : mercY(bounds[0]);
            double floor = unwrap ? 1e-12d : 1e-9;
            lonSpan = Math.max(floor, east - west);
            mercSpan = Math.max(floor, mercNorth - mercSouth);
        }
    }

    private static float[] projectPoint(double lat, double lng, TrailProjection projection) {
        float[] point = new float[2];
        projectPoint(lat, lng, projection, point);
        return point;
    }

    private static void projectPoint(double lat, double lng, TrailProjection projection, float[] point) {
        double mercLat = projection.unwrap ? FollowCamera.mercY(lat) : mercY(lat);
        projectMercatorPoint(mercLat, lng, projection, point);
    }

    private static float[] projectMercatorPoint(double mercLat, double lng, TrailProjection projection) {
        float[] point = new float[2];
        projectMercatorPoint(mercLat, lng, projection, point);
        return point;
    }

    private static void projectMercatorPoint(double mercLat, double lng, TrailProjection projection,
                                             float[] point) {
        double uLng = projection.unwrap ? FollowCamera.unwrapLng(lng, projection.midLng) : lng;
        double x = (uLng - projection.west) / projection.lonSpan * projection.width;
        double y = (projection.mercNorth - mercLat) / projection.mercSpan * projection.height;
        point[0] = (float) x;
        point[1] = (float) y;
    }

    private static void drawCarMarker(Canvas canvas, Paint paint, @Nullable double[] position,
                                      double[] viewBounds, int height, float scale,
                                      float headingDeg, boolean unwrap, float opacity) {
        if (position == null || opacity <= 0f) return;
        float[] at = projectPoint(position[0], position[1], viewBounds, WIDTH, height, unwrap);

        float coneTip = Math.max(28f, 70f * scale);
        float coneBase = Math.max(12f, 26f * scale);
        if (opacity < 1f) {
            float radius = coneTip + 2f;
            canvas.saveLayerAlpha(at[0] - radius, at[1] - radius, at[0] + radius,
                    at[1] + radius, Math.round(255f * opacity));
        }
        Path cone = new Path();
        cone.moveTo(coneTip, 0f);
        cone.lineTo(0f, -coneBase / 2f);
        cone.lineTo(0f, coneBase / 2f);
        cone.close();
        canvas.save();
        canvas.translate(at[0], at[1]);
        // 0° heading points up on screen, and the cone's tip points along +x.
        canvas.rotate(headingDeg - 90f);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x7A1E8E63);
        canvas.drawPath(cone, paint);
        canvas.restore();

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x661E8E63);
        canvas.drawCircle(at[0], at[1], Math.max(16f, 46f * scale), paint);
        paint.setColor(Color.WHITE);
        canvas.drawCircle(at[0], at[1], Math.max(10f, 30f * scale), paint);
        paint.setColor(0xFF1E8E63);
        canvas.drawCircle(at[0], at[1], Math.max(7f, 22f * scale), paint);
        if (opacity < 1f) canvas.restore();
    }

    /** Bounds of the subtle licensed map attribution pill drawn above the HUD in Follow exports. */
    static android.graphics.RectF followAttributionRect(ChromeLayout chrome) {
        float s = chrome.scale;
        float pillH = 26f * s;
        float pillW = Math.min(chrome.bottomCard.width(), 370f * s);
        float right = chrome.bottomCard.right;
        float bottom = chrome.bottomCard.top - 8f * s;
        return new android.graphics.RectF(right - pillW, bottom - pillH, right, bottom);
    }

    private static void drawFollowAttribution(Canvas canvas, Paint paint, ChromeLayout chrome,
                                              @Nullable String attribution) {
        if (attribution == null || attribution.trim().isEmpty()) return;
        float s = chrome.scale;
        float textSize = 13f * s;
        paint.setStyle(Paint.Style.FILL);
        paint.setFakeBoldText(false);
        paint.setTextSize(textSize);
        paint.setTextAlign(Paint.Align.RIGHT);
        android.graphics.RectF bounds = followAttributionRect(chrome);
        float measured = paint.measureText(attribution);
        float padX = 10f * s;
        float pillLeft = Math.max(chrome.bottomCard.left, bounds.right - measured - padX * 2f);
        android.graphics.RectF pill = new android.graphics.RectF(
                pillLeft, bounds.top, bounds.right, bounds.bottom);
        paint.setColor(0xD9FFFFFF);
        canvas.drawRoundRect(pill, 13f * s, 13f * s, paint);
        paint.setColor(0xFF333E39);
        Paint.FontMetrics fm = paint.getFontMetrics();
        float baseline = pill.centerY() - (fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(attribution, pill.right - padX, baseline, paint);
        paint.setTextAlign(Paint.Align.LEFT);
    }

    /** One export owns this cache. Partial legs are transient and retain their exact tip colour. */
    private static final class TrailRenderCache {
        private final Map<RoutedJourney.TrailLeg, PreparedTrailLeg> completed = new IdentityHashMap<>();

        // One cache per serial export. Rewind preserves native storage while clearing
        // contours. Bound retention for unusually colorful routes.
        private final List<Path> pathPool = new ArrayList<>();
        private int usedPaths;

        private Path acquirePath() {
            if (usedPaths == 320) return new Path();
            if (usedPaths == pathPool.size()) pathPool.add(new Path());
            Path path = pathPool.get(usedPaths++);
            path.rewind();
            return path;
        }

        TrailRenderCache(RoutedJourney journey) {
            if (journey == null) return;
            for (RoutedJourney.TrailLeg leg : journey.partialTrailLegsAt(Double.POSITIVE_INFINITY)) {
                completed.put(leg, new PreparedTrailLeg(journey, leg));
            }
        }

        @Nullable PreparedTrailLeg get(RoutedJourney.TrailLeg leg) {
            return completed.get(leg);
        }
    }

    private static final class PreparedTrailLeg {
        final int[] colors;
        final int[] orderedColors;
        final int[] colorRunEnds;
        final boolean monotoneProgress;
        final double[] mercatorLatitudes, followMercatorLatitudes;
        final double minLat, minLng, maxLat, maxLng;

        PreparedTrailLeg(RoutedJourney journey, RoutedJourney.TrailLeg leg) {
            colors = new int[leg.vertices.size()];
            mercatorLatitudes = new double[leg.vertices.size()];
            double[] followLatitudes = mercatorLatitudes;
            double south = Double.POSITIVE_INFINITY, west = Double.POSITIVE_INFINITY;
            double north = Double.NEGATIVE_INFINITY, east = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < leg.vertices.size(); i++) {
                RoutedJourney.Vertex vertex = leg.vertices.get(i);
                mercatorLatitudes[i] = mercY(vertex.lat);
                // Both modes agree within Overview's latitude clamp.
                if (Math.abs(vertex.lat) > 85d) {
                    if (followLatitudes == mercatorLatitudes) {
                        followLatitudes = mercatorLatitudes.clone();
                    }
                    followLatitudes[i] = FollowCamera.mercY(vertex.lat);
                } else if (followLatitudes != mercatorLatitudes) {
                    followLatitudes[i] = mercatorLatitudes[i];
                }
                south = Math.min(south, vertex.lat);
                north = Math.max(north, vertex.lat);
                west = Math.min(west, vertex.lng);
                east = Math.max(east, vertex.lng);
                if (i > 0) {
                    colors[i] = trailSpeedColor(trailSegmentSpeedKmh(journey, leg, i)) & 0xFFFFFF;
                }
            }
            // Preserve first insertion order even when a hidden leg contributes no pixels.
            java.util.LinkedHashSet<Integer> unique = new java.util.LinkedHashSet<>();
            boolean ordered = Float.isFinite(leg.vertexProgress[0]);
            for (int i = 1; i < colors.length; i++) {
                if (i == 1 || colors[i] != colors[i - 1]) unique.add(colors[i]);
                ordered &= Float.isFinite(leg.vertexProgress[i])
                        && leg.vertexProgress[i] >= leg.vertexProgress[i - 1];
            }
            // Segment indices start at one. Only uniform-freshness legs can
            // consume a complete color run without checking intermediate buckets.
            colorRunEnds = new int[colors.length];
            for (int i = colors.length - 1; i >= 1; i--) {
                colorRunEnds[i] = i + 1 < colors.length && colors[i] == colors[i + 1]
                        ? colorRunEnds[i + 1] : i;
            }
            monotoneProgress = ordered;
            orderedColors = new int[unique.size()];
            int index = 0;
            for (int color : unique) orderedColors[index++] = color;
            followMercatorLatitudes = followLatitudes;
            minLat = south;
            minLng = west;
            maxLat = north;
            maxLng = east;
        }

        /** Reject only whole independent legs, including room for their round casing and AA. */
        boolean isOutside(double[] bounds, int height, float margin, boolean unwrap, Rect clip) {
            return isOutside(new TrailProjection(bounds, WIDTH, height, unwrap), margin, clip);
        }

        boolean isOutside(TrailProjection projection, float margin, Rect clip) {
            if (!Double.isFinite(minLat) || !Double.isFinite(maxLat)
                    || !Double.isFinite(minLng) || !Double.isFinite(maxLng)) return false;
            float[] southwest = projectPoint(minLat, minLng, projection);
            float[] northeast = projectPoint(maxLat, maxLng, projection);
            if (!Float.isFinite(southwest[0]) || !Float.isFinite(southwest[1])
                    || !Float.isFinite(northeast[0]) || !Float.isFinite(northeast[1])) return false;
            if (southwest[1] < clip.top - margin || northeast[1] > clip.bottom + margin) {
                return true;
            }
            // Longitude projection is monotone only within one unwrap interval. A leg crossing
            // the discontinuity may have visible segments even if both extremes are off-screen.
            double midLng = projection.midLng;
            boolean monotone = !projection.unwrap || (minLng - midLng >= -180d && maxLng - midLng <= 180d);
            return monotone && (northeast[0] < clip.left - margin
                    || southwest[0] > clip.right + margin);
        }
    }

    /**
     * The driven prefix up to {@code momentSec}. Casing and freshness behave exactly as before;
     * the core colour now follows {@link #trailSpeedColor(float)}, bucketed with freshness so a
     * whole run still draws in one paint call.
     */
    private static void drawTravelledTrail(Canvas canvas, Paint paint, RoutedJourney journey,
                                           double momentSec, float progress, double[] bounds,
                                           int height, float scale, boolean unwrap,
                                           @Nullable TrailRenderCache trailCache) {
        if (journey == null || journey.isEmpty()) return;
        List<RoutedJourney.TrailLeg> trailLegs = journey.partialTrailLegsAt(momentSec);
        int currentTripIndex = trailLegs.isEmpty()
                ? 0
                : trailLegs.get(trailLegs.size() - 1).tripIndex;

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setPathEffect(null);

        float trailBaseWidth = Math.max(4.5f, 12.5f * scale);
        float margin = trailCasingWidth(trailBaseWidth, 1f) + 2f;
        Rect clip = canvas.getClipBounds();
        if (trailCache != null) trailCache.usedPaths = 0;
        Path[] casingPaths = new Path[FADE_BUCKETS];
        Map<Long, Path> corePaths = new HashMap<>();
        TrailProjection projection = new TrailProjection(bounds, WIDTH, height, unwrap);
        float[] from = new float[2];
        float[] to = new float[2];
        for (RoutedJourney.TrailLeg leg : trailLegs) {
            int count = leg.vertices.size();
            if (count < 2) continue;
            PreparedTrailLeg prepared = trailCache != null ? trailCache.get(leg) : null;
            boolean visible = prepared == null || !prepared.isOutside(projection, margin, clip);
            int uniformBucket = -1;
            // With ordered progress, freshness is monotone, so matching endpoints
            // prove every segment has the same bucket, including across the floor.
            if (prepared != null && prepared.monotoneProgress) {
                int first = fadeBucket(leg, 1, currentTripIndex, progress);
                if (first == fadeBucket(leg, count - 1, currentTripIndex, progress)) {
                    uniformBucket = first;
                    if (!visible) {
                        if (casingPaths[first] == null) casingPaths[first] = trailCache.acquirePath();
                        for (int color : prepared.orderedColors) {
                            long key = ((long) first << 24) | color;
                            if (!corePaths.containsKey(key)) corePaths.put(key, trailCache.acquirePath());
                        }
                        continue;
                    }
                }
            }
            int runEnd = 0;
            int activeBucket = -1;
            int activeColor = 0;
            Path activeCasing = null;
            Path activeCore = null;
            RoutedJourney.Vertex a = leg.vertices.get(0);
            if (prepared != null) {
                projectMercatorPoint(unwrap ? prepared.followMercatorLatitudes[0]
                        : prepared.mercatorLatitudes[0], a.lng, projection, from);
            } else {
                projectPoint(a.lat, a.lng, projection, from);
            }
            for (int i = 1; i < count; i++) {
                RoutedJourney.Vertex b = leg.vertices.get(i);
                if (visible) {
                    if (prepared != null) {
                        projectMercatorPoint(unwrap ? prepared.followMercatorLatitudes[i]
                                : prepared.mercatorLatitudes[i], b.lng, projection, to);
                    } else {
                        projectPoint(b.lat, b.lng, projection, to);
                    }
                } else {
                    to[0] = from[0];
                    to[1] = from[1];
                }

                // Within a visible uniform run both paths are already selected.
                if (i <= runEnd) {
                    activeCasing.lineTo(to[0], to[1]);
                    activeCore.lineTo(to[0], to[1]);
                    float[] previous = from;
                    from = to;
                    to = previous;
                    continue;
                }
                if (uniformBucket >= 0 && prepared != null) runEnd = prepared.colorRunEnds[i];
                int bucket = uniformBucket >= 0 ? uniformBucket
                        : fadeBucket(leg, i, currentTripIndex, progress);
                int color = prepared != null ? prepared.colors[i]
                        : trailSpeedColor(trailSegmentSpeedKmh(journey, leg, i)) & 0xFFFFFF;

                boolean newRun = bucket != activeBucket || color != activeColor
                        || activeCasing == null || activeCore == null;
                if (newRun) {
                    long key = ((long) bucket << 24) | color;
                    Path casing = casingPaths[bucket];
                    if (casing == null) {
                        casing = trailCache == null ? new Path() : trailCache.acquirePath();
                        casingPaths[bucket] = casing;
                    }
                    Path core = corePaths.get(key);
                    if (core == null) {
                        core = trailCache == null ? new Path() : trailCache.acquirePath();
                        corePaths.put(key, core);
                    }
                    // Even invisible runs establish keys in their original order, since equal-
                    // freshness core paths are painted in HashMap iteration order.
                    if (visible) {
                        casing.moveTo(from[0], from[1]);
                        core.moveTo(from[0], from[1]);
                    }
                    activeBucket = bucket;
                    activeColor = color;
                    activeCasing = casing;
                    activeCore = core;
                }
                if (visible) {
                    activeCasing.lineTo(to[0], to[1]);
                    activeCore.lineTo(to[0], to[1]);
                }
                float[] previous = from;
                from = to;
                to = previous;
            }
        }

        for (int bucket = 0; bucket < FADE_BUCKETS; bucket++) {
            Path casing = casingPaths[bucket];
            if (casing == null) continue;
            float freshness = bucketFreshness(bucket);
            int casingAlpha = trailCasingAlpha(freshness);
            if (casingAlpha <= 0) continue;
            paint.setColor(Color.argb(casingAlpha, 255, 255, 255));
            paint.setStrokeWidth(trailCasingWidth(trailBaseWidth, freshness));
            canvas.drawPath(casing, paint);
        }

        // Least-fresh first, so the vivid comet head always sits on top.
        for (int bucket = 0; bucket < FADE_BUCKETS; bucket++) {
            float freshness = bucketFreshness(bucket);
            int coreAlpha = trailCoreAlpha(freshness);
            float coreWidth = trailCoreWidth(trailBaseWidth, freshness);
            for (Map.Entry<Long, Path> entry : corePaths.entrySet()) {
                if ((int) (entry.getKey() >> 24) != bucket) continue;
                int rgb = (int) (entry.getKey() & 0xFFFFFF);
                paint.setColor(Color.argb(coreAlpha,
                        (rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF));
                paint.setStrokeWidth(coreWidth);
                canvas.drawPath(entry.getValue(), paint);
            }
        }
    }

    /**
     * The single bottom card: brand, advancing clock, date, three stats and the trip footer.
     * Drawn on every frame at constant full opacity.
     */
    static void drawEndCard(Canvas canvas, Paint paint, RoutedJourney journey,
                                    double momentSec, float progress, String distanceUnit,
                                    @Nullable String brandLineOne, @Nullable String brandLineTwo,
                                    ChromeLayout chrome) {
        if (journey == null || journey.isEmpty()) return;
        float s = chrome.scale;
        float opacity = cardOpacity();
        int textAlpha = Math.round(255f * opacity);
        drawChromePanel(canvas, paint, chrome.bottomCard, chrome.cardRadius, s, opacity);

        paint.setStyle(Paint.Style.FILL);
        paint.setTextAlign(Paint.Align.LEFT);

        // Clock, left, near the top padding.
        paint.setFakeBoldText(true);
        paint.setFontFeatureSettings("tnum");
        paint.setTextSize(chrome.clockTextSize);
        paint.setLetterSpacing(-1.5f / chrome.clockTextSize);
        paint.setColor(withAlpha(INK, textAlpha));
        canvas.drawText(hudClockText(momentSec), chrome.contentLeft, chrome.clockBaseline, paint);
        paint.setLetterSpacing(0f);
        paint.setFontFeatureSettings(null);

        // Brand and date, right-aligned block.
        String brand = hudBrandText(brandLineOne, brandLineTwo);
        paint.setTextAlign(Paint.Align.RIGHT);
        if (brand != null) {
            paint.setFakeBoldText(true);
            paint.setTextSize(chrome.brandTextSize);
            paint.setLetterSpacing(0.06f);
            paint.setColor(withAlpha(ACCENT, textAlpha));
            canvas.drawText(brand, chrome.brandRight, chrome.brandBaseline, paint);
            paint.setLetterSpacing(0f);
        }
        paint.setFakeBoldText(false);
        paint.setTextSize(chrome.dateTextSize);
        paint.setColor(withAlpha(MUTED, textAlpha));
        canvas.drawText(hudCardDateText(momentSec), chrome.brandRight, chrome.dateBaseline, paint);

        // Three equal stat columns.
        String[] values = summaryValues(journey, momentSec, progress, distanceUnit);
        String[] labels = summaryLabels(distanceUnit);
        paint.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < labels.length; i++) {
            paint.setFakeBoldText(true);
            paint.setFontFeatureSettings("tnum");
            paint.setTextSize(chrome.valueTextSize);
            paint.setColor(withAlpha(i == 2 ? ACCENT : INK, textAlpha));
            canvas.drawText(values[i], chrome.rowCenterX[i], chrome.valueBaseline, paint);
            paint.setFontFeatureSettings(null);

            paint.setFakeBoldText(false);
            paint.setTextSize(chrome.labelTextSize);
            paint.setLetterSpacing(0.03f);
            paint.setColor(withAlpha(MUTED, textAlpha));
            canvas.drawText(labels[i], chrome.rowCenterX[i], chrome.labelBaseline, paint);
            paint.setLetterSpacing(0f);
        }
        paint.setTextAlign(Paint.Align.LEFT);

        // Axis track, fill and dot.
        paint.setFakeBoldText(false);
        paint.setColor(0xFFE4EAE7);
        canvas.drawRoundRect(chrome.axisTrack, 2f * s, 2f * s, paint);
        float fraction = footerFraction(journey, momentSec);
        float dotX = chrome.axisTrack.left + chrome.axisTrack.width() * fraction;
        if (fraction > 0f) {
            paint.setColor(ACCENT);
            canvas.drawRoundRect(new android.graphics.RectF(
                    chrome.axisTrack.left, chrome.axisTrack.top, dotX,
                    chrome.axisTrack.bottom), 2f * s, 2f * s, paint);
        }
        paint.setColor(withAlpha(ACCENT, textAlpha));
        canvas.drawCircle(dotX, chrome.axisTrack.centerY(), chrome.axisDotRadius, paint);

        // Start / End times.
        paint.setTextSize(chrome.timeTextSize);
        paint.setFontFeatureSettings("tnum");
        paint.setColor(withAlpha(0xFF414944, textAlpha));
        paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(hudClockText(journey.startTs()), chrome.timesLeft,
                chrome.timesBaseline, paint);
        paint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("End " + hudClockText(journey.endTs()), chrome.timesRight,
                chrome.timesBaseline, paint);
        paint.setFontFeatureSettings(null);
        paint.setTextAlign(Paint.Align.LEFT);
    }

    /** Rounded light panel with a 1 px perimeter stroke and the approved ambient shadow. */
    private static void drawChromePanel(Canvas canvas, Paint paint, android.graphics.RectF rect,
                                        float radius, float scale, float alpha) {
        paint.setStyle(Paint.Style.FILL);
        paint.setPathEffect(null);
        paint.setColor(withAlpha(PANEL, Math.round(Color.alpha(PANEL) * alpha)));
        paint.setShadowLayer(24f * scale, 0f, 7f * scale,
                withAlpha(CARD_SHADOW, Math.round(Color.alpha(CARD_SHADOW) * alpha)));
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.clearShadowLayer();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1f * scale);
        paint.setColor(withAlpha(PANEL_STROKE,
                Math.round(Color.alpha(PANEL_STROKE) * alpha)));
        canvas.drawRoundRect(rect, radius, radius, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    /** Start disc + destination disc, so the video reads even before the car has moved. */
    private static void drawEndpoints(Canvas canvas, Paint paint, RoutedJourney journey,
                                      double[] bounds, int height, float scale, float progress,
                                      boolean unwrap) {
        double[] start = journey.startPoint();
        if (start != null) {
            float[] at = projectPoint(start[0], start[1], bounds, WIDTH, height, unwrap);
            float outer = endpointRadius(scale);
            float halo = Math.max(24f, 40f * scale);
            float inner = Math.max(8f, 14f * scale);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x331E8E63);
            canvas.drawCircle(at[0], at[1], halo, paint);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(at[0], at[1], outer, paint);
            paint.setColor(0xFF1E8E63);
            canvas.drawCircle(at[0], at[1], inner, paint);
        }

        double[] end = journey.endPoint();
        if (end != null) {
            float[] at = projectPoint(end[0], end[1], bounds, WIDTH, height, unwrap);
            float outer = endpointRadius(scale);
            float halo = Math.max(24f, 40f * scale);
            float inner = Math.max(8f, 14f * scale);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(progress >= 0.999f ? 0x441E8E63 : 0x330D1210);
            canvas.drawCircle(at[0], at[1], halo, paint);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(at[0], at[1], outer, paint);
            if (progress >= 0.999f) {
                paint.setColor(0xFF1E8E63);
                canvas.drawCircle(at[0], at[1], inner, paint);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(3.5f, 6f * scale));
                paint.setColor(0xFF0D1210);
                canvas.drawCircle(at[0], at[1], inner, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFF0D1210);
                canvas.drawCircle(at[0], at[1], Math.max(3f, 5f * scale), paint);
            }
        }
    }

    /**
     * Speed the HUD should print. The arrival hold parks the car on the destination, so the last
     * frames read {@code 0 km/h} instead of the average speed of the final leg.
     */
    static long hudSpeedKmh(RoutedJourney journey, double momentSec, float progress) {
        if (progress >= 0.999f || journey == null) return 0L;
        return Math.round(journey.speedKmhAt(momentSec));
    }

    /** Battery percentage the HUD should print, or null when the recording had no SOC. */
    static Integer hudSocPercent(RoutedJourney journey, double momentSec) {
        return journey != null ? journey.socAt(momentSec) : null;
    }

    /** The HUD value alone: digits, or an em dash for unknown/legacy recordings. */
    static String hudSocValue(Integer soc) {
        return soc == null ? "—" : String.valueOf(soc);
    }

    /** The HUD text with its unit, used by tests and any one-line consumer. */
    static String hudSocText(Integer soc) {
        return soc == null ? "—" : soc + "%";
    }

    /**
     * The three video-overlay values at a playback moment: distance, live speed and battery.
     * Duration is deliberately absent here; it stays in the app UI, not the canvas.
     */
    static String[] summaryValues(RoutedJourney journey, double momentSec, float progress,
                                  String distanceUnit) {
        String unit = UnitPreferences.normalizeDistanceUnit(distanceUnit);
        boolean miles = UnitPreferences.DIST_MI.equals(unit);
        double km = journey.distanceMetersAt(momentSec) / 1000d;
        double shownDistance = miles ? km * 0.621371d : km;
        Integer soc = hudSocPercent(journey, momentSec);
        return new String[]{
                String.format(java.util.Locale.US, "%.1f", shownDistance),
                String.valueOf(hudSpeedKmh(journey, momentSec, progress)),
                hudSocText(soc)
        };
    }

    /** The three stat labels on the single card, with units. */
    static String[] summaryLabels(String distanceUnit) {
        String unit = UnitPreferences.normalizeDistanceUnit(distanceUnit);
        return new String[]{
                "DISTANCE · " + unit.toUpperCase(java.util.Locale.US),
                "SPEED · KM/H",
                "BATTERY"
        };
    }
}
