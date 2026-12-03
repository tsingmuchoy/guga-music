package com.guga.music;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.ContextThemeWrapper;
import android.view.View;

/** 轻量材质示意：用同一套主题属性绘制色板，不截图、不采样底衬。 */
public final class ThemePreviewView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ThemeUtil.Def theme;
    private final LinearGradient ambient;
    private final Shader panel;
    private final int primary, secondary, edge, onAccent;
    private final float cardCorner, barCorner, chipCorner;

    public ThemePreviewView(Context context, ThemeUtil.Def theme) {
        super(context);
        this.theme = theme;
        Context styled = new ContextThemeWrapper(context, theme.styleRes);
        primary = ThemeUtil.color(styled, R.attr.gTextPri);
        secondary = ThemeUtil.color(styled, R.attr.gTextSec);
        edge = ThemeUtil.color(styled, R.attr.gRim);
        onAccent = ThemeUtil.color(styled, R.attr.gOnAccent);
        cardCorner = ThemeUtil.dimension(styled, R.attr.gCardRadius) * 0.40f;
        barCorner = ThemeUtil.dimension(styled, R.attr.gBarRadius) * 0.36f;
        chipCorner = ThemeUtil.dimension(styled, R.attr.gChipRadius) * 0.35f;
        ambient = new LinearGradient(4, 4, 60, 52, theme.grad, null, Shader.TileMode.CLAMP);
        panel = new LinearGradient(0, 12, 0, 43, ThemeUtil.color(styled, R.attr.gGlassHi),
                ThemeUtil.color(styled, R.attr.gGlassLo), Shader.TileMode.CLAMP);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int save = canvas.save();
        canvas.scale(getWidth() / 64f, getHeight() / 56f);
        float frameCorner = theme.usesRefraction() ? 13f : Math.min(cardCorner + 2f, cardCorner * 1.5f);
        fill(canvas, 0, 0, 64, 56, frameCorner, theme.bg, null);
        if (theme.usesRefraction()) {
            fill(canvas, 4, 4, 60, 52, 10, theme.accent, ambient);
            fill(canvas, 9, 12, 55, 43, cardCorner, theme.bg, null);
        }
        fill(canvas, 9, 12, 55, 43, cardCorner, theme.surface, panel);
        if (theme.material == ThemeUtil.Material.PAPER || theme.material == ThemeUtil.Material.DECK) {
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(theme.material == ThemeUtil.Material.DECK ? 1.7f : 0.8f);
            paint.setColor(edge);
            canvas.drawRoundRect(9, 12, 55, 43, cardCorner, cardCorner, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        if (theme.material == ThemeUtil.Material.PAPER) {
            // 油墨分割线与编辑式栏头。
            fill(canvas, 15, 18, 28, 20, 0, theme.accent, null);
            fill(canvas, 15, 23, 49, 24, 0, edge, null);
            fill(canvas, 15, 29, 37, 31, 0, primary, null);
            fill(canvas, 15, 34, 33, 36, 0, secondary, null);
        } else if (theme.material == ThemeUtil.Material.DECK) {
            // 机匣的顶边斜面和面板状态灯。
            fill(canvas, 12, 14, 52, 15, 0, edge, null);
            fill(canvas, 15, 22, 37, 25, 0.5f, primary, null);
            fill(canvas, 15, 31, 35, 33, 0.5f, secondary, null);
            paint.setColor(theme.accent);
            canvas.drawCircle(47, 24, 2.8f, paint);
        } else {
            float lineRadius = theme.material == ThemeUtil.Material.INK ? 0f : 1f;
            fill(canvas, 15, 22, 37, 25, lineRadius, primary, null);
            fill(canvas, 15, 31, 32, 33, lineRadius, secondary, null);
        }
        float y = theme.usesRefraction() ? 43.5f : 46f;
        fill(canvas, 9, y, 55, 52, barCorner, theme.usesRefraction() ? theme.bg : theme.surface, null);
        fill(canvas, 35, y + 1, 51, 51, chipCorner, theme.accent, null);
        fill(canvas, 39, (y + 52) / 2, 47, (y + 52) / 2 + 1, 0, onAccent, null);
        canvas.restoreToCount(save);
    }

    private void fill(Canvas canvas, float l, float t, float r, float b, float radius, int color, Shader shader) {
        paint.setColor(color);
        paint.setShader(shader);
        canvas.drawRoundRect(l, t, r, b, radius, radius, paint);
    }
}
