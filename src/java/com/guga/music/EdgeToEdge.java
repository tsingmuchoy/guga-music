package com.guga.music;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;

/**
 * 顶部沉浸（v1.52.9）：状态栏透明 + 内容延伸到状态栏后方，渐变底衬直通顶边。
 * 之前主题里 statusBarColor 是纯色深色块，顶上像一条黑边，不好看。
 *
 * 内容只延伸到顶部：不改导航栏底色、不设 LAYOUT_HIDE_NAVIGATION，
 * 下面导航键栏原样不动、内容也不会顶到它（窗口本身仍在导航栏上方）。
 * 布局根视图设 fitsSystemWindows 后自动吃掉状态栏高度做上边距，
 * 卡片、搜索栏位置与原来一致，只有底衬背景会画到状态栏后面。
 * 浅色纸面使用深色系统栏图标；其余材质仍使用浅色图标。
 */
public class EdgeToEdge {

    public static void apply(Activity activity) {
        Window w = activity.getWindow();
        if (w == null) return;
        w.setStatusBarColor(Color.TRANSPARENT);
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        if (ThemeUtil.effective(activity).isLight()) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        w.getDecorView().setSystemUiVisibility(flags);
        View content = activity.findViewById(android.R.id.content);
        if (content instanceof ViewGroup && ((ViewGroup) content).getChildCount() > 0) {
            View root = ((ViewGroup) content).getChildAt(0);
            if ("rainbow".equals(ThemeUtil.effectiveId(activity))) {
                root.setBackground(new RainbowAmbientDrawable(ThemeUtil.gradColors(activity)));
            }
            root.setFitsSystemWindows(true);
            root.requestApplyInsets();
        }
    }

    /** 播放页用封面作底衬时，只把底衬延伸进状态栏，前景仍按原来的安全区布局。 */
    static void extendPlaybackBackdrop(Activity activity, View art, View dim, View shade) {
        FrameLayout root = (FrameLayout) art.getParent();
        root.setClipToPadding(false);
        // 本页自行保证深底浅字的对比，避免透明状态栏被系统另加一整条蒙层。
        if (android.os.Build.VERSION.SDK_INT >= 29)
            activity.getWindow().setStatusBarContrastEnforced(false);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x80000000, 0x80000000, Color.TRANSPARENT}));
        final int fade = Math.round(56 * activity.getResources().getDisplayMetrics().density);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.view.WindowInsets remaining = v.onApplyWindowInsets(insets);
            int top = v.getPaddingTop();
            backdropInset(art, top, ViewGroup.LayoutParams.MATCH_PARENT);
            backdropInset(dim, top, ViewGroup.LayoutParams.MATCH_PARENT);
            // 前一半为稳定暗底，后半段淡出；拐点不落在状态栏接缝处。
            backdropInset(shade, top, top == 0 ? 0 : 2 * top + fade);
            return remaining;
        });
        root.requestApplyInsets();
    }

    private static void backdropInset(View layer, int top, int height) {
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) layer.getLayoutParams();
        if (params.topMargin == -top && params.height == height) return;
        params.topMargin = -top;
        params.height = height;
        layer.setLayoutParams(params);
    }
}
