package com.bydwatch.companion.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.Build;
import android.view.Surface;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.bydwatch.companion.R;
import com.bydwatch.companion.model.LocationMath;
import com.bydwatch.companion.model.RoutedJourney;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Turns a journey into a vertical MP4 without screen recording.
 *
 * <p>One map snapshot is captured up front and reused as the background; only the trail and the car
 * move. Frames are drawn onto the encoder's input surface and paced at 30 fps, so the encoder's
 * wall-clock timestamps produce a correctly timed video.
 */
public final class TimelapseExporter {

    public static final int WIDTH = 720;
    public static final int HEIGHT = 1280;
    public static final int FPS = 30;
    private static final int BIT_RATE = 6_000_000;
    /** Smallest span a snapshot region may cover, so a two-point drive is not a hairline crop. */
    private static final double MIN_REGION_SPAN = 0.008d;

    /** Top edge of the HUD card in export pixels. */
    static final float HUD_CARD_TOP = 116f;
    /** Height of the HUD card in export pixels. */
    static final float HUD_CARD_HEIGHT = 136f;
    /** The route must stay below the HUD card, so nothing is ever drawn under it. */
    static final float HUD_TOP_SAFE_PX = 288f;
    /** Clear space above the progress bar along the bottom edge. */
    static final float HUD_BOTTOM_SAFE_PX = 128f;
    /** Clear space between the route and each vertical edge. */
    static final float SIDE_SAFE_PX = 56f;
    /** Gap between the four HUD stat columns in export pixels. */
    static final float HUD_COLUMN_GAP = 6f;
    /** Distance gets extra room: its unit and 4-digit values are the widest. */
    static final float HUD_DISTANCE_COLUMN = 174f;

    /** Called from the render thread: percentage, remaining seconds, and the first frame. */
    public interface Progress {
        void onProgress(int percent, int secondsLeft);

        void onFirstFrame(Bitmap frame);
    }

    /** Number of freshness steps the trail is split into, one Path per step. */
    static final int FADE_BUCKETS = 12;
    /** Seconds of playback over which a fresh segment fades into the ghost trail. */
    static final float COMET_WINDOW = 0.25f;

    private TimelapseExporter() {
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

    /**
     * Fraction of the journey that should be covered at {@code frame}. The last ~1.5 s hold on the
     * destination so short drives do not blink past and arrivals read as a stop, not a cut.
     */
    static float travelProgress(int frame, int totalFrames, int fps) {
        if (totalFrames <= 1) return 1f;
        int holdFrames = Math.min(Math.round(1.5f * fps), Math.max(0, totalFrames / 5));
        int travelFrames = Math.max(1, totalFrames - holdFrames);
        if (frame >= travelFrames - 1) return 1f;
        return Math.max(0f, Math.min(1f, frame / (float) (travelFrames - 1)));
    }

    /**
     * How vivid a trail segment of this age should be. The comet head is fully vivid; the tail fades
     * to nothing over {@link #COMET_WINDOW}. Segments from an earlier trip are dimmed hard so the
     * current drive always reads ahead of yesterday's.
     */
    static float trailFreshness(float age, boolean sameTrip) {
        float clampedAge = Math.max(0f, age);
        float f = 1f - Math.min(1f, clampedAge / COMET_WINDOW);
        if (!sameTrip) {
            f *= 0.28f;
        }
        return clamp01(f);
    }

    /** Alpha for the green core line; ghost history keeps a faint floor instead of vanishing. */
    static int trailCoreAlpha(float freshness) {
        return Math.round(116f + (255f - 116f) * clamp01(freshness));
    }

    /** Alpha for the white casing; it is dropped entirely on ghost and prior-trip history. */
    static int trailCasingAlpha(float freshness) {
        float f = clamp01(freshness);
        if (f <= 0.20f) return 0;
        float t = (f - 0.20f) / 0.80f;
        return Math.round(255f * t * t);
    }

    static float trailCoreWidth(float baseWidth, float freshness) {
        return baseWidth * (0.68f + 0.32f * clamp01(freshness));
    }

    static float trailCasingWidth(float baseWidth, float freshness) {
        return baseWidth * (0.55f + 0.45f * clamp01(freshness));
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
                Math.max(0, Math.round(freshness * (FADE_BUCKETS - 1))));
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
     * The region a 9:16 snapshot must cover so the whole trip reads as a route card: the route gets
     * a tighter, slightly bottom-heavy margin.
     */
    static double[] exportRegionBounds(List<MapSurface.Point> points) {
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

        // Frame the route strictly inside the clear window between the HUD and the progress bar.
        double innerW = WIDTH - 2d * SIDE_SAFE_PX;
        double innerH = HEIGHT - HUD_TOP_SAFE_PX - HUD_BOTTOM_SAFE_PX;
        double degPerPx = Math.max(width / innerW, height / innerH);
        double totalWidth = WIDTH * degPerPx;
        double westExtent = totalWidth / 2d;
        double eastExtent = totalWidth / 2d;
        double safeMidY = (HUD_TOP_SAFE_PX + (HEIGHT - HUD_BOTTOM_SAFE_PX)) / 2d;
        double northExtent = safeMidY * degPerPx;
        double southExtent = (HEIGHT - safeMidY) * degPerPx;

        return new double[]{
                centreLat - southExtent,
                centreLng - westExtent / cos,
                centreLat + northExtent,
                centreLng + eastExtent / cos};
    }

    /**
     * One smoothed heading per frame, degrees clockwise from north. Holds the last heading while the
     * car is parked and snaps on a trip break, so the cone never spins through a whole day's gap.
     */
    static float[] computeSmoothHeadings(RoutedJourney journey, int totalFrames, int fps) {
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
                heading = LocationMath.smoothHeading(heading, target, 0.25d, 10d);
            }
            headings[frame] = (float) heading;
        }
        return headings;
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    /** Renders the app's vector icon once per export, or null when it cannot be loaded. */
    @Nullable
    private static Bitmap loadBrandIcon(@Nullable Context context, int sizePx) {
        if (context == null || sizePx <= 0) return null;
        try {
            Drawable drawable = ContextCompat.getDrawable(context, R.drawable.ic_ev_watch_fg);
            if (drawable == null) return null;
            Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            drawable.setBounds(0, 0, sizePx, sizePx);
            drawable.draw(c);
            return bmp;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String resolveBrandName(@Nullable Context context) {
        if (context != null) {
            try {
                String name = context.getString(R.string.app_name);
                if (name != null && !name.trim().isEmpty()) return name;
            } catch (RuntimeException ignored) {
            }
        }
        return "BYD Open Remote";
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
        int height = HEIGHT;
        android.graphics.Rect srcRect = mapSnapshot != null
                ? cropSourceRect(mapSnapshot.getWidth(), mapSnapshot.getHeight(), WIDTH, height)
                : null;
        double[] croppedBounds = (mapSnapshot != null && bounds != null)
                ? cropBoundsForAspect(bounds, mapSnapshot.getWidth(), mapSnapshot.getHeight(),
                        WIDTH, height)
                : bounds;
        int totalFrames = Math.max(1, seconds * FPS);
        float[] headings = computeSmoothHeadings(journey, totalFrames, FPS);

        MediaCodec codec = MediaCodec.createEncoderByType("video/avc");
        MediaFormat format = MediaFormat.createVideoFormat("video/avc", WIDTH, height);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);

        Surface input = codec.createInputSurface();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                input.setFrameRate(FPS, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
            } catch (RuntimeException ignored) {
                // Advisory only; pacing below still gives the right duration.
            }
        }
        codec.start();

        MediaMuxer muxer = new MediaMuxer(outFile.getAbsolutePath(),
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        boolean muxerStarted = false;
        int trackIndex = -1;
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

        Bitmap brandIcon = showBranding ? loadBrandIcon(context, 32) : null;
        String brandName = showBranding ? resolveBrandName(context) : null;

        try {
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            long frameNanos = 1_000_000_000L / FPS;
            long nextFrameAt = System.nanoTime();

            for (int frame = 0; frame < totalFrames; frame++) {
                float progress = travelProgress(frame, totalFrames, FPS);
                float heading = headings.length > frame ? headings[frame] : 0f;
                Canvas canvas = input.lockCanvas(null);
                if (canvas != null) {
                    drawFrame(canvas, paint, mapSnapshot, srcRect, croppedBounds, journey, progress,
                            height, heading, brandIcon, brandName);
                    input.unlockCanvasAndPost(canvas);
                }
                if (listener != null) {
                    if (frame == 0) {
                        // The result sheet needs a face for the video; one frame is enough.
                        Bitmap first = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888);
                        drawFrame(new Canvas(first), paint, mapSnapshot, srcRect, croppedBounds,
                                journey, 0f, height, heading, brandIcon, brandName);
                        listener.onFirstFrame(
                                Bitmap.createScaledBitmap(first, WIDTH / 2, height / 2, true));
                    }
                    if (frame % 15 == 0 || frame == totalFrames - 1) {
                        int percent = Math.round(100f * (frame + 1) / totalFrames);
                        int left = Math.max(0, Math.round((totalFrames - frame) / (float) FPS));
                        listener.onProgress(percent, left);
                    }
                }
                trackIndex = drain(codec, muxer, trackIndex, muxerStarted, info);
                muxerStarted = muxerStarted || trackIndex >= 0;

                nextFrameAt += frameNanos;
                long sleep = nextFrameAt - System.nanoTime();
                if (sleep > 0) {
                    Thread.sleep(sleep / 1_000_000L, (int) (sleep % 1_000_000L));
                }
            }

            codec.signalEndOfInputStream();
            for (int i = 0; i < 200; i++) {
                trackIndex = drain(codec, muxer, trackIndex, muxerStarted, info);
                muxerStarted = muxerStarted || trackIndex >= 0;
                Thread.sleep(5L);
            }
        } finally {
            try {
                codec.stop();
            } catch (Exception ignored) {
            }
            codec.release();
            input.release();
            try {
                if (muxerStarted) muxer.stop();
            } catch (Exception ignored) {
            }
            muxer.release();
            if (brandIcon != null && !brandIcon.isRecycled()) brandIcon.recycle();
        }
        return outFile;
    }

    /** Returns the track index once known, else the previous value. */
    private static int drain(MediaCodec codec, MediaMuxer muxer, int trackIndex,
                             boolean muxerStarted, MediaCodec.BufferInfo info) {
        int returned = trackIndex;
        while (true) {
            int status = codec.dequeueOutputBuffer(info, 0);
            if (status == MediaCodec.INFO_TRY_AGAIN_LATER) {
                return returned;
            } else if (status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                returned = muxer.addTrack(codec.getOutputFormat());
                if (!muxerStarted) muxer.start();
            } else if (status >= 0) {
                ByteBuffer buffer = codec.getOutputBuffer(status);
                boolean config = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                if (buffer != null && info.size > 0 && !config && returned >= 0) {
                    buffer.position(info.offset);
                    buffer.limit(info.offset + info.size);
                    muxer.writeSampleData(returned, buffer, info);
                }
                codec.releaseOutputBuffer(status, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    return returned;
                }
            }
        }
    }

    private static void drawFrame(Canvas canvas, Paint paint, Bitmap map,
                                  android.graphics.Rect srcRect, double[] bounds,
                                  RoutedJourney journey, float progress, int height,
                                  float headingDeg, @Nullable Bitmap brandIcon,
                                  @Nullable String brandName) {
        canvas.drawColor(0xFFF4F6F5);
        double momentSec = journey.timestampAtPlaybackProgress(progress);
        float scale = zoomScaleForBounds(bounds);

        // The map is never rotated and never cropped to the car: the whole route stays in frame.
        double[] viewBounds = bounds;
        double[] carPosition = journey.positionAt(momentSec);

        if (map != null && srcRect != null) {
            canvas.drawBitmap(map, srcRect,
                    new android.graphics.Rect(0, 0, WIDTH, height), paint);
        }

        // Trail up to now, bucketed by freshness so older history fades into a translucent ghost.
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        List<RoutedJourney.TrailLeg> trailLegs = journey.partialTrailLegsAt(momentSec);
        int currentTripIndex = trailLegs.isEmpty()
                ? 0
                : trailLegs.get(trailLegs.size() - 1).tripIndex;

        Path[] paths = new Path[FADE_BUCKETS];
        for (RoutedJourney.TrailLeg leg : trailLegs) {
            int count = leg.vertices.size();
            if (count < 2) continue;
            int activeBucket = -1;
            Path activePath = null;
            for (int i = 1; i < count; i++) {
                RoutedJourney.Vertex a = leg.vertices.get(i - 1);
                RoutedJourney.Vertex b = leg.vertices.get(i);
                float[] from = project(a.lat, a.lng, viewBounds, WIDTH, height);
                float[] to = project(b.lat, b.lng, viewBounds, WIDTH, height);

                int bucket = fadeBucket(leg, i, currentTripIndex, progress);

                Path path = paths[bucket];
                if (path == null) {
                    path = new Path();
                    paths[bucket] = path;
                }
                if (bucket != activeBucket || activePath == null) {
                    path.moveTo(from[0], from[1]);
                    activeBucket = bucket;
                    activePath = path;
                }
                path.lineTo(to[0], to[1]);
            }
        }

        for (int b = 0; b < FADE_BUCKETS; b++) {
            Path path = paths[b];
            if (path == null) continue;
            float freshness = bucketFreshness(b);
            int casingAlpha = trailCasingAlpha(freshness);
            if (casingAlpha > 0) {
                paint.setColor(Color.argb(casingAlpha, 255, 255, 255));
                paint.setStrokeWidth(trailCasingWidth(Math.max(8f, 22f * scale), freshness));
                canvas.drawPath(path, paint);
            }
            paint.setColor(Color.argb(trailCoreAlpha(freshness), 0x1E, 0x8E, 0x63));
            paint.setStrokeWidth(trailCoreWidth(Math.max(4.5f, 12.5f * scale), freshness));
            canvas.drawPath(path, paint);
        }

        // Parked stops: where a previous trip ended and the car sat until the next one began.
        for (double[] stop : journey.parkedStopsAt(momentSec)) {
            float[] at = project(stop[0], stop[1], viewBounds, WIDTH, height);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(at[0], at[1], Math.max(7f, 12f * scale), paint);
            paint.setColor(0xCC2E3D37);
            canvas.drawCircle(at[0], at[1], Math.max(4f, 7f * scale), paint);
        }

        drawEndpoints(canvas, paint, journey, viewBounds, height, scale, progress);

        double[] position = carPosition;
        if (position != null) {
            float[] at = project(position[0], position[1], viewBounds, WIDTH, height);

            // Heading cone: the same smoothed heading the live preview uses, so the car never snaps
            // back to north on a frame where the fix happens to be stationary.
            float coneTip = Math.max(28f, 70f * scale);
            float coneBase = Math.max(12f, 26f * scale);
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
        }

        drawHud(canvas, paint, journey, momentSec, progress, brandIcon, brandName);
        drawProgressBar(canvas, paint, progress, height);
    }

    /** Start disc + destination disc, so the video reads even before the car has moved. */
    private static void drawEndpoints(Canvas canvas, Paint paint, RoutedJourney journey,
                                      double[] bounds, int height, float scale, float progress) {
        double[] start = journey.startPoint();
        if (start != null) {
            float[] at = project(start[0], start[1], bounds, WIDTH, height);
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
            float[] at = project(end[0], end[1], bounds, WIDTH, height);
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
     * Option A top banner, Strava/Fitness style: date and clock, optional brand pill, then a
     * three-column hero grid for distance, speed and elapsed duration.
     */
    static void drawHud(Canvas canvas, Paint paint, RoutedJourney journey, double momentSec,
                        float progress, @Nullable Bitmap brandIcon, @Nullable String brandName) {
        float left = 24f;
        float top = HUD_CARD_TOP;
        float right = WIDTH - 24f;
        float bottom = top + HUD_CARD_HEIGHT;

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xE00D1210);
        canvas.drawRoundRect(left, top, right, bottom, 24f, 24f, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f);
        paint.setColor(0x24FFFFFF);
        canvas.drawRoundRect(left, top, right, bottom, 24f, 24f, paint);

        // Slim header row: date and clock on the left, brand badge on the right when branding is on.
        String stamp = new java.text.SimpleDateFormat("d MMM · HH:mm", java.util.Locale.US)
                .format(new java.util.Date((long) (momentSec * 1000d)));
        paint.setStyle(Paint.Style.FILL);
        paint.setFakeBoldText(false);
        paint.setTextSize(22f);
        paint.setColor(0xB8E1E8E3);
        canvas.drawText(stamp, left + 22f, top + 34f, paint);

        boolean showBrand = brandName != null && !brandName.trim().isEmpty();
        if (showBrand) {
            float badgeSize = 22f;
            float gap = 8f;
            paint.setFakeBoldText(true);
            paint.setTextSize(21f);
            float brandTextWidth = paint.measureText(brandName);
            float brandX = right - 22f - brandTextWidth;
            float badgeLeft = brandX - gap - badgeSize;
            float badgeTop = top + 16f;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xFF101B18);
            canvas.drawRoundRect(badgeLeft, badgeTop, badgeLeft + badgeSize,
                    badgeTop + badgeSize, 6f, 6f, paint);
            if (brandIcon != null && !brandIcon.isRecycled()) {
                canvas.drawBitmap(brandIcon, null,
                        new android.graphics.RectF(badgeLeft, badgeTop,
                                badgeLeft + badgeSize, badgeTop + badgeSize), paint);
            }

            paint.setStyle(Paint.Style.FILL);
            paint.setFakeBoldText(true);
            paint.setTextSize(21f);
            paint.setColor(0xFFE1E8E3);
            canvas.drawText(brandName, brandX, top + 34f, paint);
        }

        // Four-column hero stats. The exporter canvas is 720x1280; at the 1080x1920 output
        // scale these are 1.5x. Distance gets a little more room so its unit and 4-digit
        // values stay clear of the speed column without shrinking any type.
        float statsLeft = left + 22f;
        float statsRight = right - 22f;
        float available = Math.max(0f,
                statsRight - statsLeft - 3f * HUD_COLUMN_GAP);
        float distanceColW = Math.min(HUD_DISTANCE_COLUMN, available);
        float otherColW = Math.max(0f, (available - distanceColW) / 3f);
        float col0 = statsLeft;
        float col1 = col0 + distanceColW + HUD_COLUMN_GAP;
        float col2 = col1 + otherColW + HUD_COLUMN_GAP;
        float col3 = col2 + otherColW + HUD_COLUMN_GAP;
        float valueY = top + 88f;
        float labelY = top + 116f;
        paint.setStyle(Paint.Style.FILL);

        // Distance.
        float colLeft = col0;
        String distanceText = String.format(java.util.Locale.US, "%.1f",
                journey.distanceMetersAt(momentSec) / 1000d);
        paint.setFakeBoldText(true);
        paint.setTextSize(44f);
        paint.setColor(0xFF6DDBAC);
        canvas.drawText(distanceText, colLeft, valueY, paint);
        float distanceWidth = paint.measureText(distanceText);
        paint.setTextSize(22f);
        paint.setColor(0xB86DDBAC);
        canvas.drawText(" km", colLeft + distanceWidth, valueY, paint);
        paint.setFakeBoldText(true);
        paint.setTextSize(17f);
        paint.setColor(0x88E1E8E3);
        canvas.drawText("DISTANCE", colLeft, labelY, paint);

        // Speed.
        colLeft = col1;
        String speedText = String.valueOf(hudSpeedKmh(journey, momentSec, progress));
        paint.setFakeBoldText(true);
        paint.setTextSize(44f);
        paint.setColor(0xFFE1E8E3);
        canvas.drawText(speedText, colLeft, valueY, paint);
        float speedWidth = paint.measureText(speedText);
        paint.setFakeBoldText(false);
        paint.setTextSize(20f);
        paint.setColor(0x99E1E8E3);
        canvas.drawText(" km/h", colLeft + speedWidth, valueY, paint);
        paint.setFakeBoldText(true);
        paint.setTextSize(17f);
        paint.setColor(0x88E1E8E3);
        canvas.drawText("SPEED", colLeft, labelY, paint);

        // Duration.
        colLeft = col2;
        long elapsedSec = journey != null
                ? Math.max(0L, Math.round(momentSec - journey.startTs()))
                : 0L;
        String duration = formatHudDuration(elapsedSec);
        paint.setColor(0xFFE1E8E3);
        if (duration.endsWith(" min")) {
            String number = duration.substring(0, duration.length() - 4);
            paint.setFakeBoldText(true);
            paint.setTextSize(44f);
            canvas.drawText(number, colLeft, valueY, paint);
            float numberWidth = paint.measureText(number);
            paint.setFakeBoldText(false);
            paint.setTextSize(20f);
            paint.setColor(0x99E1E8E3);
            canvas.drawText(" min", colLeft + numberWidth, valueY, paint);
        } else {
            paint.setFakeBoldText(true);
            paint.setTextSize(40f);
            canvas.drawText(duration, colLeft, valueY, paint);
        }
        paint.setFakeBoldText(true);
        paint.setTextSize(17f);
        paint.setColor(0x88E1E8E3);
        canvas.drawText("DURATION", colLeft, labelY, paint);

        // Battery. Unknown/legacy journeys show an em dash, never a false 0%.
        colLeft = col3;
        Integer soc = hudSocPercent(journey, momentSec);
        String socValue = hudSocValue(soc);
        paint.setFakeBoldText(true);
        paint.setTextSize(44f);
        paint.setColor(0xFFE1E8E3);
        canvas.drawText(socValue, colLeft, valueY, paint);
        if (soc != null) {
            float socWidth = paint.measureText(socValue);
            paint.setFakeBoldText(false);
            paint.setTextSize(20f);
            paint.setColor(0x99E1E8E3);
            canvas.drawText(" %", colLeft + socWidth, valueY, paint);
        }
        paint.setFakeBoldText(true);
        paint.setTextSize(17f);
        paint.setColor(0x88E1E8E3);
        canvas.drawText("BATTERY", colLeft, labelY, paint);

        paint.setFakeBoldText(false);
        paint.setStyle(Paint.Style.FILL);
    }

    /** Elapsed drive time as the HUD prints it: {@code "22 min"} or {@code "1h 05m"}. */
    static String formatHudDuration(long elapsedSec) {
        if (elapsedSec < 0L) elapsedSec = 0L;
        if (elapsedSec < 3600L) {
            return (elapsedSec / 60L) + " min";
        }
        long h = elapsedSec / 3600L;
        long m = (elapsedSec % 3600L) / 60L;
        return String.format(java.util.Locale.US, "%dh %02dm", h, m);
    }

    /** Thin bar along the bottom edge showing how much of the drive has played. */
    private static void drawProgressBar(Canvas canvas, Paint paint, float progress, int height) {
        float left = 28f;
        float right = WIDTH - 28f;
        float top = height - 96f;
        float bottom = height - 88f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x550D1210);
        canvas.drawRoundRect(left, top, right, bottom, 4f, 4f, paint);
        if (progress > 0f) {
            paint.setColor(0xFF1E8E63);
            canvas.drawRoundRect(left, top, left + (right - left) * progress, bottom, 4f, 4f, paint);
        }
    }
}
