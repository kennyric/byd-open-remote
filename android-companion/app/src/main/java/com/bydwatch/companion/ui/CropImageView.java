package com.bydwatch.companion.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;

import androidx.appcompat.widget.AppCompatImageView;

/** Square photo preview with pinch-zoom and drag; export bakes the visible crop into a bitmap. */
public class CropImageView extends AppCompatImageView {

    private static final float MAX_ZOOM = 4f;

    private Bitmap source;
    private float zoom = 1f;
    private float focusX = 0.5f;
    private float focusY = 0.5f;
    private boolean pinchActive;

    private ScaleGestureDetector scaleDetector;
    private GestureDetector gestureDetector;

    public CropImageView(Context context) {
        super(context);
        init(context);
    }

    public CropImageView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public CropImageView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        setScaleType(ScaleType.MATRIX);
        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        if (source == null || getWidth() == 0 || getHeight() == 0) return false;
                        pinchActive = true;
                        zoomBy(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                        return true;
                    }
                });
        gestureDetector = new GestureDetector(context,
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                        if (source == null || pinchActive || getWidth() == 0 || getHeight() == 0) return false;
                        float scale = baseScale() * zoom;
                        focusX += distanceX / scale / source.getWidth();
                        focusY += distanceY / scale / source.getHeight();
                        clampState();
                        updateDisplayMatrix();
                        return true;
                    }
                });
    }

    /** Replaces the editable image and resets the crop to the centered fill. */
    public void setSourceBitmap(Bitmap bitmap) {
        source = bitmap;
        zoom = 1f;
        focusX = 0.5f;
        focusY = 0.5f;
        super.setImageBitmap(bitmap);
        updateDisplayMatrix();
    }

    public boolean hasSource() {
        return source != null;
    }

    public Bitmap getSourceBitmap() {
        return source;
    }

    public float getZoom() {
        return zoom;
    }

    public float getFocusX() {
        return focusX;
    }

    public float getFocusY() {
        return focusY;
    }

    /** Programmatic crop state: focus is the source point kept at the view center. */
    public void setCropState(float zoom, float focusX, float focusY) {
        this.zoom = zoom;
        this.focusX = focusX;
        this.focusY = focusY;
        clampState();
        updateDisplayMatrix();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        clampState();
        updateDisplayMatrix();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (source == null) return super.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            pinchActive = false;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
        }
        scaleDetector.onTouchEvent(event);
        gestureDetector.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_UP
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            pinchActive = false;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
        }
        return true;
    }

    /** Bakes the current square crop into a size x size bitmap, or null when empty. */
    public Bitmap exportCropped(int size) {
        if (source == null || size <= 0 || getWidth() == 0 || getHeight() == 0) return null;
        clampState();
        float scale = baseScale() * zoom;
        float outScale = scale * size / (float) getWidth();
        Matrix matrix = new Matrix();
        matrix.postScale(outScale, outScale);
        matrix.postTranslate(
                size / 2f - focusX * source.getWidth() * outScale,
                size / 2f - focusY * source.getHeight() * outScale);
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(Color.BLACK);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        canvas.drawBitmap(source, matrix, paint);
        return out;
    }

    private float baseScale() {
        return Math.max((float) getWidth() / source.getWidth(),
                (float) getHeight() / source.getHeight());
    }

    private void zoomBy(float factor, float focalX, float focalY) {
        if (source == null || getWidth() == 0 || getHeight() == 0) return;
        float oldScale = baseScale() * zoom;
        float sourceX = focusX * source.getWidth() + (focalX - getWidth() / 2f) / oldScale;
        float sourceY = focusY * source.getHeight() + (focalY - getHeight() / 2f) / oldScale;
        zoom = Math.max(1f, Math.min(MAX_ZOOM, zoom * factor));
        float newScale = baseScale() * zoom;
        focusX = (sourceX - (focalX - getWidth() / 2f) / newScale) / source.getWidth();
        focusY = (sourceY - (focalY - getHeight() / 2f) / newScale) / source.getHeight();
        clampState();
        updateDisplayMatrix();
    }

    private void clampState() {
        if (source == null || getWidth() == 0 || getHeight() == 0) return;
        zoom = Math.max(1f, Math.min(MAX_ZOOM, zoom));
        float scale = baseScale() * zoom;
        float halfW = (getWidth() / 2f) / scale;
        float halfH = (getHeight() / 2f) / scale;
        float minFx = Math.min(0.5f, halfW / source.getWidth());
        float maxFx = 1f - minFx;
        float minFy = Math.min(0.5f, halfH / source.getHeight());
        float maxFy = 1f - minFy;
        focusX = minFx >= maxFx ? 0.5f : Math.max(minFx, Math.min(maxFx, focusX));
        focusY = minFy >= maxFy ? 0.5f : Math.max(minFy, Math.min(maxFy, focusY));
    }

    private void updateDisplayMatrix() {
        if (source == null || getWidth() == 0 || getHeight() == 0) return;
        float scale = baseScale() * zoom;
        Matrix matrix = new Matrix();
        matrix.setScale(scale, scale);
        matrix.postTranslate(
                getWidth() / 2f - focusX * source.getWidth() * scale,
                getHeight() / 2f - focusY * source.getHeight() * scale);
        setImageMatrix(matrix);
        invalidate();
    }
}
