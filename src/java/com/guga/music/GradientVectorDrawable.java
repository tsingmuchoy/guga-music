package com.guga.music;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** Composites the theme gradient into the vector at its current drawing size. */
final class GradientVectorDrawable extends Drawable {
    private final Drawable vector;
    private final int size;
    private final int[] colors;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    GradientVectorDrawable(Drawable vector, int size, int[] colors) {
        this.vector = vector;
        this.size = size;
        this.colors = colors.clone();
        paint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        vector.setBounds(bounds);
        if (!bounds.isEmpty()) {
            paint.setShader(new LinearGradient(bounds.left, bounds.top, bounds.right, bounds.bottom,
                    colors, null, Shader.TileMode.CLAMP));
        }
    }

    @Override
    public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        if (bounds.isEmpty()) return;
        int layer = canvas.saveLayer(bounds.left, bounds.top, bounds.right, bounds.bottom, null);
        vector.draw(canvas);
        canvas.drawRect(bounds, paint);
        canvas.restoreToCount(layer);
    }

    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    @Override public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override public int getAlpha() { return paint.getAlpha(); }

    @Override public void setColorFilter(ColorFilter filter) {
        paint.setColorFilter(filter);
        invalidateSelf();
    }
}
