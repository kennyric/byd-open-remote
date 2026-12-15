package com.bydwatch.companion.battery;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.bydwatch.companion.R;

/** Vertical battery outline filled proportionally to the current state of charge. */
public final class BatteryIconView extends View {

    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF body = new RectF();
    private final RectF terminal = new RectF();
    private final RectF fill = new RectF();
    private final float density;
    @Nullable
    private Integer soc;

    public BatteryIconView(Context context) {
        this(context, null);
    }

    public BatteryIconView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        density = getResources().getDisplayMetrics().density;

        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2.5f * density);
        strokePaint.setColor(ContextCompat.getColor(context, R.color.text_secondary));

        innerPaint.setStyle(Paint.Style.FILL);
        innerPaint.setColor(ContextCompat.getColor(context, R.color.surface_inner));

        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(ContextCompat.getColor(context, R.color.accent_emerald));
    }

    public void setSoc(@Nullable Integer soc) {
        this.soc = soc;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float width = getWidth();
        float height = getHeight();
        if (width <= 0f || height <= 0f) return;

        float stroke = 2.5f * density;
        float inset = stroke;
        body.set(inset, height * 0.12f, width - inset, height - inset);
        float radius = 6f * density;

        float terminalWidth = width * 0.32f;
        float terminalHeight = Math.max(4f * density, height * 0.07f);
        terminal.set((width - terminalWidth) / 2f, inset * 0.5f,
                (width + terminalWidth) / 2f, height * 0.12f + inset * 0.5f);

        canvas.drawRoundRect(terminal, radius * 0.4f, radius * 0.4f, strokePaint);
        canvas.drawRoundRect(body, radius, radius, innerPaint);

        int value = soc != null ? Math.max(0, Math.min(100, soc)) : 0;
        if (value > 0) {
            float pad = 4f * density;
            float innerBottom = body.bottom - pad;
            float innerTop = body.top + pad;
            float innerHeight = Math.max(0f, innerBottom - innerTop);
            float fillHeight = innerHeight * value / 100f;
            fill.set(body.left + pad, innerBottom - fillHeight, body.right - pad, innerBottom);
            float fillRadius = Math.max(1f, radius - pad);
            canvas.drawRoundRect(fill, fillRadius, fillRadius, fillPaint);
        }

        canvas.drawRoundRect(body, radius, radius, strokePaint);
    }
}
