package com.guga.music;

import android.animation.ValueAnimator;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/** 短促的触发反馈：只变换图标，不移动布局、命中区或玻璃底衬。 */
final class MotionFeedback {
    private static final OvershootInterpolator SETTLE = new OvershootInterpolator(1.15f);

    private MotionFeedback() {}

    static void pulse(View view) {
        if (view == null) return;
        view.animate().cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            view.setScaleX(1f);
            view.setScaleY(1f);
            return;
        }
        view.setScaleX(0.90f);
        view.setScaleY(0.90f);
        view.animate().scaleX(1f).scaleY(1f).setDuration(190).setInterpolator(SETTLE).start();
    }
}
