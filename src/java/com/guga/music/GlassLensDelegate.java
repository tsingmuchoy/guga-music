package com.guga.music;

import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.ViewOutlineProvider;

/**
 * 透镜生命周期委托：给不同父类（FrameLayout / LinearLayout / TextView /
 * EditText / ScrollView）的玻璃视图共用同一套开启、绘制、回退逻辑，
 * 避免每个子类各写一份透镜代码。
 *
 * 启用时：保存原背景并清空，改由 dispatchDraw/onDraw 先画透镜再画内容；
 * 着色器自带边缘高光，因此可选的 rim 覆盖层（如底栏的 bg_glass_rim）
 * 会被一并隐藏，关闭时恢复。未启用时行为与原视图完全一致，
 * 透镜引擎连实例都不创建。
 */
public class GlassLensDelegate {

    private LiquidGlassLens lens;
    private View backdropSource;
    private boolean on;
    private Drawable savedBackground;
    private float cornerDp;
    private int tintArgb;
    private float frost;
    private int sampleMarginPx;
    private View rimView;
    private int savedRimVisibility;
    private ViewOutlineProvider savedOutlineProvider;

    public GlassLensDelegate(float cornerDp) {
        this.cornerDp = cornerDp;
    }

    public void setCornerDp(float dp) {
        cornerDp = dp;
    }

    /** 封面背景用更宽的模糊和主题底衬，不靠更亮的边线来分出层次。 */
    void setFrost(float amount) {
        frost = amount;
    }

    /** 仅底栏使用：透镜自带高光时隐藏原 bg_glass_rim 覆盖层 */
    public void setRimView(View v) {
        rimView = v;
    }

    public boolean isOn() {
        return on;
    }

    /**
     * 选中态芯片等需要保留底色时用的本体染色（straight-alpha ARGB，
     * a=0 关闭）。着色器内按 tint alpha 向染色混合，折射与高光仍在。
     */
    public void setTint(View host, int argb) {
        tintArgb = argb;
        if (lens != null) lens.setTint(argb);
        if (on) host.invalidate();
    }

    public void setEnabled(View host, boolean enable, View backdrop) {
        if (enable && Build.VERSION.SDK_INT >= 33 && backdrop != null && backdrop != host) {
            if (on && backdropSource == backdrop) return; // 幂等：重复绑定不再重建
            float d = host.getResources().getDisplayMetrics().density;
            boolean clear = ThemeUtil.intAttr(host.getContext(), R.attr.gGlassMode, 0) == 1;
            // 所有玻璃都用平滑弧面；大面板有更宽的弧边，小芯片由短边自动限制。
            float bevelDp = host instanceof GlassBarLayout ? 14f
                    : (host instanceof GlassLinearLayout || host instanceof GlassScrollView) ? 20f : 12f;
            float blurDp = (clear ? 1.8f : 2.35f) + 2.1f * frost;
            sampleMarginPx = (int) ((blurDp * 2.6f + 3f) * d + 0.5f);
            LiquidGlassLens l = new LiquidGlassLens(
                    cornerDp * d,
                    bevelDp * d,
                    bevelDp * 0.55f * d,           // 不让采样折回叠影，宽边缘上仍能看见折曲
                    -1f,                           // 平滑曲面剖面
                    0f,                           // 不拆成 RGB 边纹，也少两个纹理采样
                    blurDp * d,
                    clear ? 0.57f : 0.54f,
                    -0.5f, -0.866f,
                    6f * d, 1.04f);
            l.setTint(tintArgb);
            l.setSurfaceColor(ThemeUtil.color(host.getContext(), R.attr.gSurface));
            l.setFrost(frost * 0.105f);
            if (!l.prepare()) {
                revert(host);
                return;
            }
            if (lens != null) lens.release();
            lens = l;
            backdropSource = backdrop;
            if (!on) {
                savedBackground = host.getBackground();
                savedOutlineProvider = host.getOutlineProvider();
                if (rimView != null) savedRimVisibility = rimView.getVisibility();
            }
            host.setBackground(null);
            final float radius = cornerDp * d;
            host.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    // 圆角不超出半高，避免小芯片的阴影轮廓异常
                    float r = Math.min(radius, Math.min(view.getWidth(), view.getHeight()) / 2f);
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
                }
            });
            if (rimView != null) rimView.setVisibility(View.GONE);
            on = true;
            host.invalidate();
        } else {
            revert(host);
        }
    }

    /** 绘制透镜；返回 true 表示已画，调用方继续画内容；false 则走回退 */
    public boolean draw(Canvas canvas, View host) {
        if (!on || lens == null || BackdropCapture.isCapturing()) return false;
        if (!canvas.isHardwareAccelerated()) {
            revert(host);
            return false;
        }
        int save = canvas.save();
        try {
            // 编辑框和日志面板可滚动；玻璃固定在视口，而不是随它自己的文字一起移走。
            canvas.translate(host.getScrollX(), host.getScrollY());
            if (lens.draw(canvas, host, backdropSource, sampleMarginPx)) return true;
        } catch (RuntimeException e) {
            // 设备的硬件效果不可用时保留静态背景。
        } finally {
            canvas.restoreToCount(save);
        }
        revert(host);
        return false;
    }

    /** 回退到主题级样式：恢复背景与覆盖层，透镜引擎释放 */
    public void revert(View host) {
        if (!on && lens == null) return;
        on = false;
        if (lens != null) {
            lens.release();
            lens = null;
        }
        backdropSource = null;
        host.setBackground(savedBackground);
        savedBackground = null;
        host.setOutlineProvider(savedOutlineProvider);
        savedOutlineProvider = null;
        if (rimView != null) rimView.setVisibility(savedRimVisibility);
        host.invalidate();
    }

    public void release(View host) {
        // detach 后 View 可能被复用；恢复背景，避免重绑定保存到 null 背景。
        revert(host);
    }
}
