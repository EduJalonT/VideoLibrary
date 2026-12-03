package com.videolibrary.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * Indicador de progreso ondulado al estilo Material 3 Expressive.
 * Sirve como barra de progreso en las tarjetas y, con interactive=true, como barra de búsqueda del reproductor.
 */
public class WavyProgress extends View {

    public interface Listener {
        void onSeekStart();

        void onSeekChange(float fraction);

        void onSeekEnd(float fraction);
    }

    private final Paint active = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private float progress;       // 0..1
    private float secondary;      // 0..1 (búfer)
    private boolean interactive;
    private boolean animating;
    private boolean dragging;
    private float phase;
    private float amplitude;      // amplitud actual (se anima)
    private Listener listener;
    private final float density;

    public WavyProgress(Context c) {
        this(c, null);
    }

    public WavyProgress(Context c, AttributeSet a) {
        super(c, a);
        density = getResources().getDisplayMetrics().density;
        active.setStyle(Paint.Style.STROKE);
        active.setStrokeCap(Paint.Cap.ROUND);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeCap(Paint.Cap.ROUND);
        thumbPaint.setStyle(Paint.Style.FILL);
        setColors(c.getColor(R.color.primary), c.getColor(R.color.secondary_container));
        setStroke(4);
    }

    void setColors(int activeColor, int trackColor) {
        active.setColor(activeColor);
        thumbPaint.setColor(activeColor);
        track.setColor(trackColor);
        invalidate();
    }

    void setStroke(float dp) {
        active.setStrokeWidth(dp * density);
        track.setStrokeWidth(dp * density);
    }

    void setInteractive(boolean on) {
        interactive = on;
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setProgress(float f) {
        if (dragging) return;
        progress = clamp(f);
        invalidate();
    }

    void setSecondary(float f) {
        secondary = clamp(f);
    }

    float getProgress() {
        return progress;
    }

    /** Activa la onda en movimiento (p. ej. mientras se reproduce). */
    void setAnimating(boolean on) {
        if (animating == on) return;
        animating = on;
        postInvalidateOnAnimation();
    }

    boolean isDragging() {
        return dragging;
    }

    private static float clamp(float f) {
        return f < 0 ? 0 : f > 1 ? 1 : f;
    }

    @Override
    protected void onMeasure(int w, int h) {
        int desiredH = Math.round((interactive ? 32 : 8) * density);
        setMeasuredDimension(getDefaultSize(getSuggestedMinimumWidth(), w), resolveSize(desiredH, h));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float sw = active.getStrokeWidth();
        float left = getPaddingLeft() + sw;
        float right = getWidth() - getPaddingRight() - sw;
        float cy = getHeight() / 2f;
        float width = right - left;
        if (width <= 0) return;

        float targetAmp = (animating && !dragging ? 3f : (interactive ? 0f : 1.6f)) * density;
        amplitude += (targetAmp - amplitude) * 0.15f;
        float wave = 24f * density;
        float x1 = left + width * progress;
        float gap = interactive ? 6f * density : 3f * density;

        // Parte activa ondulada
        if (x1 - left > 1) {
            path.reset();
            float end = Math.max(left, x1 - (interactive ? gap : 0));
            for (float x = left; x <= end; x += 2f) {
                float y = cy + (float) Math.sin((x - left) / wave * 2 * Math.PI + phase) * amplitude;
                if (x == left) path.moveTo(x, y);
                else path.lineTo(x, y);
            }
            canvas.drawPath(path, active);
        }
        // Pista restante (plana)
        float trackStart = x1 + gap;
        if (trackStart < right) canvas.drawLine(trackStart, cy, right, cy, track);
        // Punto final de la pista (detalle M3)
        if (interactive) {
            canvas.drawCircle(right, cy, sw * 0.6f, thumbPaint);
            // Asa vertical
            float hw = 2f * density;
            float hh = (dragging ? 14f : 11f) * density;
            canvas.drawRoundRect(x1 - hw, cy - hh, x1 + hw, cy + hh, hw, hw, thumbPaint);
        }

        if (animating || Math.abs(targetAmp - amplitude) > 0.1f) {
            phase -= 0.12f;
            postInvalidateOnAnimation();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (!interactive || !isEnabled()) return false;
        float sw = active.getStrokeWidth();
        float left = getPaddingLeft() + sw;
        float right = getWidth() - getPaddingRight() - sw;
        float f = clamp((e.getX() - left) / Math.max(1, right - left));
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                if (listener != null) listener.onSeekStart();
                progress = f;
                if (listener != null) listener.onSeekChange(f);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                progress = f;
                if (listener != null) listener.onSeekChange(f);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                progress = f;
                if (listener != null) listener.onSeekEnd(f);
                invalidate();
                return true;
        }
        return false;
    }
}
