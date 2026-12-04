package com.guga.music;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;

/**
 * glass 主题真折射的批量接线：
 * 遍历视图树，把所有 GlassLensHost 视图的透镜一次性打开，
 * 底衬来源统一为布局根视图。
 *
 * 仅折光材质在 API 33+ 启用真透镜，实体材质使用自己的静态形状和表面。
 * 切主题时 Activity 重建，旧引擎随 onDetachedFromWindow 释放。
 */
public class GlassTheme {

    /** 透镜是否应启用（材质 + 系统版本双门控） */
    public static boolean isLensActive(Context ctx) {
        return ThemeUtil.effective(ctx).usesRefraction()
                && Build.VERSION.SDK_INT >= 33;
    }

    /** 对 Activity：以布局根视图为底衬，绑定整棵树 */
    public static void bindActivity(Activity activity) {
        bindRoot(activityBackdrop(activity));
        // 绑定完立刻起一次光源扫光：这是 Liquid Glass「流动性」最直观的表达，
        // 只在 Liquid Glass 主题 + API 33+ 生效（sweepLight 内部有门控）
        sweepLight(activity);
    }

    // ---------------- Liquid Glass：动态光源 ----------------

    /** 当前页已启用的透镜（View → Lens）。用弱引用键：View 被回收时条目自动消失，
     *  不像静态强引用那样把已销毁的页面吊在内存里。 */
    private static final java.util.Map<View, LiquidGlassLens> LIVE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<View, LiquidGlassLens>());

    /** 由 GlassLensDelegate 在透镜启用时登记 */
    static void track(View host, LiquidGlassLens lens) {
        if (host == null || lens == null) return;
        LIVE.put(host, lens);
    }

    /** 由 GlassLensDelegate 在透镜释放前摘除 */
    static void untrack(View host) {
        if (host == null) return;
        LIVE.remove(host);
    }

    /**
     * 扫光轮次。新一次扫光递增，上一轮还没跑完的延时任务看到代数变了就自动作废——
     * 否则快速切页时两三轮扫光会同时改光源，玻璃边缘的高光会来回跳。
     */
    private static int sweepGen;

    /**
     * 一次性光源扫过——Liquid Glass 的「液体」感来源。
     *
     * <p>Apple 的高光不是固定的：环境光变化、设备姿态、触摸都会让它移动。这里在页面进入时
     * 让光源从左上一路扫到偏右，约 1 秒后回到默认位置，给玻璃一个「刚被点亮」的过渡。
     *
     * <p>为什么只扫一次、且只分 12 步：改光源会把 effectDirty 置位，下次绘制必须重建
     * RenderEffect（RenderNode 里的效果不跟实时 uniform 走，见 setTint 注释）。按 60fps
     * 跑满一秒意味着每个玻璃视图重建 60 次，中低端机会掉帧；12 步（约 80ms 一步）
     * 观感已经足够连贯，重建次数降到 1/5。
     */
    public static void sweepLight(final Activity activity) {
        if (activity == null || LIVE.isEmpty()) return;
        if (!isLensActive(activity)) return;
        // 扫光只属于新 Liquid Glass 主题：旧 glass 主题在 v1.54.2 已定版，进页面不扫光
        if (!"liquid".equals(ThemeUtil.effective(activity).id)) return;
        final View decor = activity.getWindow() == null ? null : activity.getWindow().getDecorView();
        if (decor == null) return;
        final int gen = ++sweepGen;
        for (int i = 0; i <= 12; i++) {
            final int step = i;
            // 用 View.postDelayed 而不是裸 Handler：页面销毁后任务随视图一起丢弃，不会泄漏
            decor.postDelayed(() -> {
                if (gen != sweepGen) return;   // 已被更新的扫光取代
                float p = step / 12f;
                // 起点 (-0.5,-0.866) 是默认的左上光；向右扫并略微下压，模拟光在曲面上滑过
                applyLight(decor, -0.5f + p, -0.866f + p * 0.42f);
            }, i * 80L);
        }
        // 扫完复位：停在偏心位置会让所有玻璃只亮一边，看着像渲染错误
        decor.postDelayed(() -> {
            if (gen == sweepGen) applyLight(decor, -0.5f, -0.866f);
        }, 13 * 80L);
    }

    /**
     * @param decor 当前页面的根视图。只驱动挂在这个根上的透镜——LIVE 是全局表，
     *              不加这层过滤，切页后新页面的扫光会把上一页还留着的玻璃一起 invalidate，
     *              那些视图已经不可见，重绘纯属浪费。
     */
    private static void applyLight(View decor, float x, float y) {
        java.util.List<java.util.Map.Entry<View, LiquidGlassLens>> snap;
        synchronized (LIVE) {
            snap = new java.util.ArrayList<>(LIVE.entrySet());
        }
        for (java.util.Map.Entry<View, LiquidGlassLens> e : snap) {
            View v = e.getKey();
            LiquidGlassLens l = e.getValue();
            if (v == null || l == null) continue;
            if (v.getRootView() != decor) continue;   // 不属于本页
            l.setLight(x, y);
            v.invalidate();
        }
    }

    /** 取 Activity 的布局根视图（content 的第一个子级） */
    public static View activityBackdrop(Activity activity) {
        View content = activity.findViewById(android.R.id.content);
        if (content instanceof ViewGroup && ((ViewGroup) content).getChildCount() > 0) {
            return ((ViewGroup) content).getChildAt(0);
        }
        return content;
    }

    /** 对任意已 inflate 的根视图：以该根视图为底衬绑定整棵树 */
    public static void bindRoot(View root) {
        if (root == null || !isLensActive(root.getContext())) return;
        bindView(root, root);
    }

    /** 对对话框根视图：底衬是宿主 Activity 的布局根（弹窗是独立窗口，底衬不能是自己） */
    public static void bindWithBackdrop(View dialogRoot, View backdrop) {
        if (dialogRoot == null || backdrop == null || !isLensActive(dialogRoot.getContext())) return;
        bindView(dialogRoot, backdrop);
    }

    private static void bindView(View v, View backdrop) {
        if (v instanceof GlassLensHost) {
            ((GlassLensHost) v).setLensEnabled(true, backdrop);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                bindView(g.getChildAt(i), backdrop);
            }
        }
    }

    /** 使某棵子树下所有已启用的透镜重录（滚动/切页后底衬变了时调用） */
    public static void invalidateGlass(View root) {
        if (root == null) return;
        if (root instanceof GlassLensHost && ((GlassLensHost) root).isLensOn()) {
            root.invalidate();
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                invalidateGlass(g.getChildAt(i));
            }
        }
    }

    /** 选中态芯片的透镜染色：accent 色 85% 混合，保留选中态可辨识 */
    public static int selectedTint(Context ctx) {
        int accent = ThemeUtil.color(ctx, R.attr.gAccent);
        return (accent & 0x00FFFFFF) | (0xD9 << 24);
    }
}
