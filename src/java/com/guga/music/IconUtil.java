package com.guga.music;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Vector icons for text actions, icon-only controls and theme-colored badges. */
public final class IconUtil {
    private IconUtil() {}

    public static void leading(TextView tv, int resId, int colorAttr) {
        leading(tv, resId, colorAttr, 8);
    }

    public static void leading(TextView tv, int resId, int colorAttr, int padDp) {
        ends(tv, resId, 0, colorAttr, padDp);
    }

    public static void ends(TextView tv, int start, int end, int colorAttr, int padDp) {
        tv.setCompoundDrawablesRelativeWithIntrinsicBounds(
                tinted(tv, start, colorAttr), null, tinted(tv, end, colorAttr), null);
        tv.setCompoundDrawablePadding(dp(tv, padDp));
    }

    public static void above(TextView tv, int resId, int colorAttr, int padDp) {
        tv.setCompoundDrawablesRelativeWithIntrinsicBounds(null, tinted(tv, resId, colorAttr), null, null);
        tv.setCompoundDrawablePadding(dp(tv, padDp));
    }

    public static ImageView image(android.content.Context context, int resId, int colorAttr, int targetDp) {
        ImageView view = new ImageView(context);
        int size = dp(view, targetDp);
        view.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setImageDrawable(tinted(view, resId, colorAttr));
        return view;
    }

    private static Drawable tinted(android.view.View view, int resId, int colorAttr) {
        if (resId == 0) return null;
        Drawable d = view.getContext().getDrawable(resId).mutate();
        d.setTint(ThemeUtil.color(view.getContext(), colorAttr));
        return d;
    }

    private static int dp(android.view.View view, int value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }

    public static void inline(TextView view, int resId, int sizeDp) {
        inline(view, view.getText().toString(), resId, sizeDp, false);
    }

    // Keep an icon beside its label as one centered unit (e.g. a full-width action chip).
    // The placeholder is zero-width in the accessible label; only the span paints the icon.
    public static void inline(TextView view, String label, int resId, int sizeDp, boolean atEnd) {
        Drawable d = view.getContext().getDrawable(resId).mutate();
        int size = dp(view, sizeDp);
        int gap = dp(view, 4);
        d.setBounds(0, 0, size, size);
        SpannableString text = new SpannableString(atEnd ? label + "\u200B" : "\u200B" + label);
        int offset = atEnd ? label.length() : 0;
        text.setSpan(new ReplacementSpan() {
            @Override
            public int getSize(Paint paint, CharSequence value, int start, int end,
                               Paint.FontMetricsInt fm) {
                if (fm != null) {
                    Paint.FontMetricsInt labelMetrics = paint.getFontMetricsInt();
                    int iconTop = (labelMetrics.ascent + labelMetrics.descent - size) / 2;
                    fm.ascent = Math.min(labelMetrics.ascent, iconTop);
                    fm.descent = Math.max(labelMetrics.descent, iconTop + size);
                    fm.top = Math.min(labelMetrics.top, fm.ascent);
                    fm.bottom = Math.max(labelMetrics.bottom, fm.descent);
                    fm.leading = labelMetrics.leading;
                }
                return size + gap;
            }

            @Override
            public void draw(Canvas canvas, CharSequence value, int start, int end, float x,
                             int top, int baseline, int bottom, Paint paint) {
                Paint.FontMetricsInt fm = paint.getFontMetricsInt();
                int saved = canvas.save();
                canvas.translate(x + (atEnd ? gap : 0), baseline + (fm.ascent + fm.descent - size) / 2f);
                d.setTint(view.getCurrentTextColor());
                d.draw(canvas);
                canvas.restoreToCount(saved);
            }
        }, offset, offset + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        view.setText(text);
    }
}
