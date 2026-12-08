package com.bydwatch.companion.ui;

import android.content.Context;
import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

import androidx.annotation.Nullable;

import com.bydwatch.companion.model.ChargingSchedule;

/**
 * Read-only 24-hour charging window bar. It draws the actual start/end window (splitting
 * overnight windows in two) and never handles touch: the only input path is the two time
 * buttons, which open MaterialTimePicker.
 */
public class ChargingWindowBarView extends View {

    static final float TRACK_HEIGHT_DP = 6f;
    static final float SEGMENT_CORNER_DP = 3f;
    private static final float TICK_TEXT_SP = 9.5f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String startHhMm = "22:00";
    private String endHhMm = ChargingSchedule.END_FULL;
    private boolean enabled = true;
    private float fillProgress = 1f;
    private ValueAnimator fillAnimator;

    private static final Interpolator FILL_EASE =
            new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);

    private int trackColor = Color.TRANSPARENT;
    private int activeColor = Color.TRANSPARENT;
    private int inactiveColor = Color.TRANSPARENT;
    private int labelColor = Color.TRANSPARENT;

    public ChargingWindowBarView(Context context) {
        super(context);
    }

    public ChargingWindowBarView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public ChargingWindowBarView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setColors(int track, int active, int inactive, int label) {
        this.trackColor = track;
        this.activeColor = active;
        this.inactiveColor = inactive;
        this.labelColor = label;
        invalidate();
    }

    public void setWindow(String start, String end, boolean enabled) {
        setWindow(start, end, enabled, false);
    }

    public void setWindow(String start, String end, boolean enabled, boolean animate) {
        this.startHhMm = start;
        this.endHhMm = end;
        this.enabled = enabled;
        if (fillAnimator != null) {
            fillAnimator.cancel();
            fillAnimator = null;
        }
        if (animate && ChargingMotion.enabled()) {
            fillProgress = 0f;
            fillAnimator = ValueAnimator.ofFloat(0f, 1f);
            fillAnimator.setDuration(200);
            fillAnimator.setInterpolator(FILL_EASE);
            fillAnimator.addUpdateListener(animator -> {
                fillProgress = animator.getAnimatedFraction();
                invalidate();
            });
            fillAnimator.start();
        } else {
            fillProgress = 1f;
        }
        invalidate();
    }

    /**
     * Window segments in minutes from midnight. Same-day windows produce one segment;
     * overnight windows produce start→24:00 and 00:00→end.
     */
    static int[][] windowSegments(String start, String end) {
        if (!ChargingSchedule.isValidTime(start)) return new int[0][];
        int from = ChargingSchedule.minutesOfDay(start, 0);
        if (ChargingSchedule.END_FULL.equals(end)) {
            return new int[][]{{from, 24 * 60}};
        }
        if (!ChargingSchedule.isValidTime(end)) return new int[0][];
        int to = ChargingSchedule.minutesOfDay(end, from);
        if (from < to) return new int[][]{{from, to}};
        if (from > to) return new int[][]{{from, 24 * 60}, {0, to}};
        return new int[0][];
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth();
        float density = getResources().getDisplayMetrics().density;
        float trackHeight = TRACK_HEIGHT_DP * density;
        float radius = SEGMENT_CORNER_DP * density;

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(trackColor);
        canvas.drawRoundRect(new RectF(0, 0, width, trackHeight), radius, radius, paint);

        paint.setColor(enabled ? activeColor : inactiveColor);
        for (int[] segment : windowSegments(startHhMm, endHhMm)) {
            float left = width * segment[0] / (24f * 60f);
            float right = width * segment[1] / (24f * 60f);
            right = left + (right - left) * fillProgress;
            if (right <= left) continue;
            canvas.drawRoundRect(new RectF(left, 0, right, trackHeight), radius, radius, paint);
        }

        paint.setColor(labelColor);
        paint.setTextSize(TICK_TEXT_SP * density);
        String[] ticks = {"00", "06", "12", "18", "24"};
        float baseline = getHeight() - 2f * density;
        for (int i = 0; i < ticks.length; i++) {
            float x = width * i / 4f;
            if (i == 0) {
                paint.setTextAlign(Paint.Align.LEFT);
            } else if (i == ticks.length - 1) {
                paint.setTextAlign(Paint.Align.RIGHT);
            } else {
                paint.setTextAlign(Paint.Align.CENTER);
            }
            canvas.drawText(ticks[i], x, baseline, paint);
        }
        paint.setTextAlign(Paint.Align.LEFT);
    }
}
