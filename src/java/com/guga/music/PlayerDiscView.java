package com.guga.music;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.ImageView;

/** Give the disc only the space left above the controls on shorter displays. */
public final class PlayerDiscView extends ImageView {
    public PlayerDiscView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setScaleType(ScaleType.FIT_CENTER);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int max = Math.round(248f * getResources().getDisplayMetrics().density);
        int side = Math.min(resolveSize(max, widthSpec), resolveSize(max, heightSpec));
        setMeasuredDimension(side, side);
    }
}
