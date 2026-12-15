package com.bydwatch.companion.battery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.bydwatch.companion.R;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * SOC line chart on a fixed 0-100 scale. Charging sessions are drawn as translucent accent
 * bands, and missing SOC samples break the line into gaps. All colours come from colors.xml.
 */
public final class SocChartView extends View {

    private final List<BatteryPoint> points = new ArrayList<>();
    private final List<BatteryStats.ChargeSession> sessions = new ArrayList<>();
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bandPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bandCapPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF plot = new RectF();
    private final RectF bandCap = new RectF();
    private final Path linePath = new Path();
    private final Path fillPath = new Path();

    public SocChartView(Context context) {
        this(context, null);
    }

    public SocChartView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        float density = getResources().getDisplayMetrics().density;
        int accent = ContextCompat.getColor(context, R.color.accent_emerald);
        int grid = ContextCompat.getColor(context, R.color.stroke_subtle);
        int label = ContextCompat.getColor(context, R.color.text_secondary);
        int card = ContextCompat.getColor(context, R.color.surface_card);

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2.5f * density);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setColor(accent);

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(accent);
        fillPaint.setAlpha(18);

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(1f * density);
        gridPaint.setColor(grid);

        dotFillPaint.setStyle(Paint.Style.FILL);
        dotFillPaint.setColor(card);

        dotStrokePaint.setStyle(Paint.Style.STROKE);
        dotStrokePaint.setStrokeWidth(2.5f * density);
        dotStrokePaint.setColor(accent);

        bandPaint.setStyle(Paint.Style.FILL);
        bandPaint.setColor(accent);
        bandPaint.setAlpha(26);

        bandCapPaint.setStyle(Paint.Style.FILL);
        bandCapPaint.setColor(accent);
        bandCapPaint.setAlpha(140);

        labelPaint.setColor(label);
        labelPaint.setTextSize(10f * getResources().getDisplayMetrics().scaledDensity);
    }

    public void setData(@Nullable List<BatteryPoint> data,
                        @Nullable List<BatteryStats.ChargeSession> chargeSessions) {
        points.clear();
        if (data != null) points.addAll(data);
        sessions.clear();
        if (chargeSessions != null) sessions.addAll(chargeSessions);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float density = getResources().getDisplayMetrics().density;
        float padLeft = 34f * density;
        float padRight = 8f * density;
        float padTop = 10f * density;
        float padBottom = 22f * density;
        plot.set(padLeft, padTop, getWidth() - padRight, getHeight() - padBottom);
        if (plot.width() <= 0f || plot.height() <= 0f) return;

        int[] gridValues = {0, 25, 50, 75, 100};
        for (int value : gridValues) {
            float y = yFor(value);
            canvas.drawLine(plot.left, y, plot.right, y, gridPaint);
            canvas.drawText(String.valueOf(value), 2f * density,
                    y + labelPaint.getTextSize() / 3f, labelPaint);
        }
        if (points.isEmpty()) return;

        long firstTs = points.get(0).ts;
        long lastTs = points.get(points.size() - 1).ts;
        if (lastTs < firstTs) {
            lastTs = firstTs;
        }
        float span = Math.max(1f, lastTs - firstTs);

        drawChargingBands(canvas, firstTs, span, density);
        drawSocLine(canvas, firstTs, span, density);

        SimpleDateFormat format = timeFormat(lastTs - firstTs);
        canvas.drawText(format.format(new Date(firstTs * 1000L)), plot.left,
                getHeight() - 4f * density, labelPaint);
        String midLabel = format.format(new Date((firstTs + lastTs) / 2L * 1000L));
        float midWidth = labelPaint.measureText(midLabel);
        canvas.drawText(midLabel, plot.centerX() - midWidth / 2f,
                getHeight() - 4f * density, labelPaint);
        String lastLabel = format.format(new Date(lastTs * 1000L));
        canvas.drawText(lastLabel, plot.right - labelPaint.measureText(lastLabel),
                getHeight() - 4f * density, labelPaint);
    }

    private void drawChargingBands(Canvas canvas, long firstTs, float span, float density) {
        float minWidth = 2f * density;
        float capHeight = 3f * density;
        float capRadius = capHeight / 2f;
        for (BatteryStats.ChargeSession session : sessions) {
            if (session == null) continue;
            float x1 = xFor(session.startTs, firstTs, span);
            float x2 = xFor(session.endTs, firstTs, span);
            x1 = Math.max(plot.left, Math.min(plot.right, x1));
            x2 = Math.max(plot.left, Math.min(plot.right, x2));
            if (x2 < x1) {
                float swap = x1;
                x1 = x2;
                x2 = swap;
            }
            if (x2 - x1 < minWidth) {
                float center = (x1 + x2) / 2f;
                x1 = Math.max(plot.left, center - minWidth / 2f);
                x2 = Math.min(plot.right, x1 + minWidth);
                x1 = Math.max(plot.left, x2 - minWidth);
            }
            if (x2 <= x1) continue;
            canvas.drawRect(x1, plot.top, x2, plot.bottom, bandPaint);
            bandCap.set(x1, plot.top, x2, plot.top + capHeight);
            canvas.drawRoundRect(bandCap, capRadius, capRadius, bandCapPaint);
        }
    }

    private void drawSocLine(Canvas canvas, long firstTs, float span, float density) {
        linePath.reset();
        fillPath.reset();
        boolean inSegment = false;
        boolean hasValid = false;
        float lastX = plot.left;
        float lastY = plot.bottom;
        float lastValidX = plot.left;
        float lastValidY = plot.bottom;

        for (BatteryPoint point : points) {
            boolean valid = point != null && point.soc != null
                    && point.soc > 0 && point.soc <= 100;
            if (!valid) {
                if (inSegment) {
                    fillPath.lineTo(lastX, plot.bottom);
                    fillPath.close();
                    inSegment = false;
                }
                continue;
            }
            float x = xFor(point.ts, firstTs, span);
            float y = yFor(point.soc);
            if (!inSegment) {
                linePath.moveTo(x, y);
                fillPath.moveTo(x, plot.bottom);
                fillPath.lineTo(x, y);
                inSegment = true;
            } else {
                linePath.lineTo(x, y);
                fillPath.lineTo(x, y);
            }
            lastX = x;
            lastY = y;
            lastValidX = x;
            lastValidY = y;
            hasValid = true;
        }
        if (inSegment) {
            fillPath.lineTo(lastX, plot.bottom);
            fillPath.close();
        }

        if (!hasValid) return;
        canvas.drawPath(fillPath, fillPaint);
        canvas.drawPath(linePath, linePaint);
        canvas.drawCircle(lastValidX, lastValidY, 4f * density, dotFillPaint);
        canvas.drawCircle(lastValidX, lastValidY, 4f * density, dotStrokePaint);
    }

    private float xFor(long ts, long firstTs, float span) {
        return plot.left + (ts - firstTs) / span * plot.width();
    }

    private float yFor(int soc) {
        return plot.bottom - Math.max(0, Math.min(100, soc)) / 100f * plot.height();
    }

    private static SimpleDateFormat timeFormat(long spanSeconds) {
        if (spanSeconds <= 48 * 3600L) return new SimpleDateFormat("HH:mm", Locale.getDefault());
        if (spanSeconds <= 31 * 24 * 3600L) return new SimpleDateFormat("d MMM", Locale.getDefault());
        return new SimpleDateFormat("MMM yy", Locale.getDefault());
    }
}
