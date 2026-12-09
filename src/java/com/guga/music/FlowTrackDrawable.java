package com.guga.music;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** Reuses the player's position updates. ClipDrawable controls the played length. */
final class FlowTrackDrawable extends Drawable {
    private static final int CYCLE_MS = 16000;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix translation = new Matrix();
    private final int[] colors;
    private LinearGradient gradient;
    private int phase;

    FlowTrackDrawable(int[] palette) {
        if (palette.length == 2 && palette[0] == palette[1]) {
            int base = palette[0];
            int highlight = Color.rgb((Color.red(base) + 255) / 2,
                    (Color.green(base) + 255) / 2, (Color.blue(base) + 255) / 2);
            colors = new int[]{base, highlight};
        } else {
            colors = palette;
        }
    }

    @Override protected void onBoundsChange(Rect bounds) {
        gradient = bounds.width() > 0 ? new LinearGradient(bounds.left, 0, bounds.right, 0,
                colors, null, Shader.TileMode.MIRROR) : null;
        paint.setShader(gradient);
        updateTranslation();
    }

    void setPosition(int positionMs) {
        int next = positionMs % CYCLE_MS;
        if (phase == next) return;
        phase = next;
        updateTranslation();
        invalidateSelf();
    }

    private void updateTranslation() {
        if (gradient == null) return;
        translation.setTranslate(2f * getBounds().width() * phase / CYCLE_MS, 0);
        gradient.setLocalMatrix(translation);
    }

    @Override public void draw(Canvas canvas) {
        Rect b = getBounds();
        float radius = b.height() * 0.5f;
        canvas.drawRoundRect(b.left, b.top, b.right, b.bottom, radius, radius, paint);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
