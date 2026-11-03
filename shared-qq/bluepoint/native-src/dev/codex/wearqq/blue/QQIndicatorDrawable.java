package dev.codex.wearqq.blue;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Blue chat badge at platform indicator dimensions, without bitmap allocations. */
public final class QQIndicatorDrawable extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF(), bubble = new RectF();
    private final Path tail = new Path();
    private int opacity = 255;
    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        float w = b.width(), h = b.height();
        if (w <= 0 || h <= 0) return;
        float cx = b.exactCenterX(), cy = b.exactCenterY(), size = Math.min(w, h);
        oval.set(b);
        paint.setColor(0xFF227BFF); paint.setAlpha(opacity); canvas.drawOval(oval, paint);
        bubble.set(cx - size * .28f, cy - size * .23f, cx + size * .28f, cy + size * .16f);
        paint.setColor(0xFFFFFFFF); paint.setAlpha(opacity);
        canvas.drawRoundRect(bubble, size * .095f, size * .095f, paint);
        tail.reset(); tail.moveTo(cx - size * .17f, cy + size * .10f);
        tail.lineTo(cx - size * .19f, cy + size * .27f); tail.lineTo(cx + size * .01f, cy + size * .10f);
        tail.close(); canvas.drawPath(tail, paint);
        paint.setColor(0xFF227BFF); paint.setAlpha(opacity);
        canvas.drawCircle(cx - size * .10f, cy - size * .03f, size * .03f, paint);
        canvas.drawCircle(cx + size * .10f, cy - size * .03f, size * .03f, paint);
    }
    @Override public void setAlpha(int value) { opacity = value; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
