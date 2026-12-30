package com.guga.music;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import android.view.ViewGroup;
import android.content.DialogInterface;
import android.widget.ProgressBar;
import android.widget.TextView;

/** 全 App 统一弹窗：按材质自绘卡片（bg_dialog），不许再用系统灰底弹窗（用户明令：不要大灰块） */
public class UiDialog {

    public interface Pick { void onPick(int idx); }

    private static int dp(Activity a, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                a.getResources().getDisplayMetrics());
    }

    private static int accent(Activity a) {
        TypedValue tv = new TypedValue();
        if (a.getTheme().resolveAttribute(R.attr.gAccent, tv, true)) return tv.data;
        return 0xFFFB7299;
    }

    private static LinearLayout card(Activity a) {
        GlassLinearLayout ll = new GlassLinearLayout(a);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setBackgroundResource(R.drawable.bg_dialog);
        ll.setPadding(dp(a, 22), dp(a, 20), dp(a, 22), dp(a, 16));
        return ll;
    }

    private static TextView titleView(Activity a, String t) {
        TextView tv = new TextView(a);
        tv.setText(t);
        tv.setTextColor(ThemeUtil.color(a, R.attr.gTextPri));
        tv.setTextSize(16.5f);
        tv.setMaxLines(2);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private static AlertDialog show(Activity a, View root) {
        AlertDialog d = new AlertDialog.Builder(a).setView(root).create();
        // 异步回调里弹窗时 Activity 可能已销毁：BadTokenException 会直接崩进程，
        // 这里吞掉（调用方对未显示的 dialog 调 dismiss 是安全的），绝不为个弹窗炸掉 App
        try {
            d.show();
        } catch (Exception ignored) {}
        if (d.getWindow() != null)
            d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        // 透镜底衬取宿主 Activity 的布局根（弹窗是独立窗口，底衬不能是自己）
        GlassTheme.bindWithBackdrop(root, GlassTheme.activityBackdrop(a));
        return d;
    }

    // Only the body scrolls. Respect the smaller window when the IME is open.
    private static void body(Activity a, LinearLayout card, View content) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2, 1f);
        lp.topMargin = dp(a, 8);
        card.addView(content, lp);
    }

    public static AlertDialog menu(Activity a, String title, String[] items, Pick cb) {
        LinearLayout root = card(a);
        if (title != null && !title.isEmpty()) root.addView(titleView(a, title));
        ListView list = new ListView(a) {
            protected void onMeasure(int w, int h) {
                super.onMeasure(w, capped(a, h));
            }
        };
        list.setTag("apollo-menu");
        list.setDivider(null);
        list.setBackgroundColor(Color.TRANSPARENT);
        list.setAdapter(new BaseAdapter() {
            public int getCount() { return items.length; }
            public String getItem(int i) { return items[i]; }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) {
                TextView row = old == null ? new TextView(a) : (TextView) old;
                row.setText(getItem(i));
                row.setTextColor(ThemeUtil.color(a, R.attr.gTextPri));
                row.setTextSize(15.5f);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinHeight(dp(a, 48));
                row.setPadding(dp(a, 2), dp(a, 9), dp(a, 2), dp(a, 9));
                return row;
            }
        });
        body(a, root, list);
        AlertDialog dialog = show(a, root);
        list.setOnItemClickListener((parent, view, i, id) -> {
            dialog.dismiss();
            cb.onPick(i);
        });
        return dialog;
    }

    private static int capped(Activity a, int spec) {
        int cap = (int)(a.getResources().getDisplayMetrics().heightPixels * .64f);
        int mode = View.MeasureSpec.getMode(spec);
        if (mode == View.MeasureSpec.EXACTLY) return spec;
        if (mode != View.MeasureSpec.UNSPECIFIED) cap = Math.min(cap, View.MeasureSpec.getSize(spec));
        return View.MeasureSpec.makeMeasureSpec(cap, View.MeasureSpec.AT_MOST);
    }

    static void style(Activity a, View view) {
        ColorStateList tint = ColorStateList.valueOf(accent(a));
        if (view instanceof TextView) {
            TextView t = (TextView)view;
            t.setTextColor(ThemeUtil.color(a, R.attr.gTextPri));
            t.setHintTextColor(ThemeUtil.color(a, R.attr.gTextSec));
            if (t instanceof EditText) t.setBackgroundTintList(tint);
            if (t instanceof Button) {
                t.setBackgroundTintList(tint);
                t.setTextColor(ThemeUtil.color(a, R.attr.gOnAccent));
            }
        } else if (view instanceof SeekBar) {
            SeekBar bar = (SeekBar)view;
            bar.setProgressTintList(tint);
            bar.setThumbTintList(tint);
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(ThemeUtil.color(a, R.attr.gTextFaint)));
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)view;
            for (int i=0; i<group.getChildCount(); i++) style(a, group.getChildAt(i));
        }
    }

    static final class Panel {
        private final Activity a;
        private final LinearLayout root, buttons;
        private AlertDialog dialog;
        private TextView positive;

        Panel(Activity activity, String title) {
            a = activity;
            root = card(a);
            root.addView(titleView(a, title));
            buttons = new LinearLayout(a);
            buttons.setGravity(Gravity.CENTER_VERTICAL);
        }
        Panel setMessage(String text) {
            TextView message = new TextView(a);
            message.setText(text);
            message.setTextSize(15);
            return setView(message);
        }
        Panel setView(View view) {
            style(a, view);
            ScrollView scroll = new ScrollView(a) {
                protected void onMeasure(int w, int h) {
                    super.onMeasure(w, capped(a, h));
                }
            };
            scroll.addView(view);
            body(a, root, scroll);
            return this;
        }
        private TextView action(String label, int which, DialogInterface.OnClickListener listener) {
            TextView button = btn(a, label, which == DialogInterface.BUTTON_NEGATIVE
                    ? ThemeUtil.color(a, R.attr.gTextSec) : accent(a));
            button.setMinHeight(dp(a, 48));
            button.setGravity(Gravity.CENTER);
            button.setFocusable(true);
            button.setOnClickListener(v -> {
                dialog.dismiss();
                if (listener != null) listener.onClick(dialog, which);
            });
            buttons.addView(button, which == DialogInterface.BUTTON_NEUTRAL ? 0 : buttons.getChildCount() - (positive == null ? 0 : 1), new LinearLayout.LayoutParams(0, -2, 1f));
            return button;
        }
        Panel setPositiveButton(String label, DialogInterface.OnClickListener listener) {
            positive = action(label, DialogInterface.BUTTON_POSITIVE, listener);
            return this;
        }
        Panel setNeutralButton(String label, DialogInterface.OnClickListener listener) {
            action(label, DialogInterface.BUTTON_NEUTRAL, listener);
            return this;
        }
        Panel setNegativeButton(String label, DialogInterface.OnClickListener listener) {
            action(label, DialogInterface.BUTTON_NEGATIVE, listener);
            return this;
        }
        Panel show() {
            root.addView(buttons);
            dialog = UiDialog.show(a, root);
            return this;
        }
        void setPositiveText(String text) { positive.setText(text); }
        void setPositiveEnabled(boolean enabled) {
            positive.setEnabled(enabled);
            positive.setAlpha(enabled ? 1f : .45f);
        }
        boolean isShowing() { return dialog.isShowing(); }
        void dismiss() { dialog.dismiss(); }
    }

    /** 确认框：标题 + 说明（可空） + 取消/确认两键 */
    public static void confirm(final Activity a, String title, String msg, String okText, final Runnable ok) {
        LinearLayout ll = card(a);
        ll.addView(titleView(a, title));
        if (msg != null && !msg.isEmpty()) {
            TextView m = new TextView(a);
            m.setText(msg);
            m.setTextColor(ThemeUtil.color(a, R.attr.gTextSec));
            m.setTextSize(14f);
            m.setLineSpacing(0, 1.25f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(a, 10);
            ll.addView(m, lp);
        }
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = dp(a, 18);
        ll.addView(row, rlp);
        final AlertDialog[] holder = new AlertDialog[1];
        TextView cancel = btn(a, "取消", ThemeUtil.color(a, R.attr.gTextSec));
        cancel.setOnClickListener(v -> { if (holder[0] != null) holder[0].dismiss(); });
        row.addView(cancel);
        TextView okb = btn(a, okText, accent(a));
        okb.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(-2, -2);
        olp.leftMargin = dp(a, 26);
        okb.setOnClickListener(v -> {
            if (holder[0] != null) holder[0].dismiss();
            ok.run();
        });
        row.addView(okb, olp);
        holder[0] = show(a, ll);
    }

    private static TextView btn(Activity a, String t, int color) {
        TextView tv = new TextView(a);
        tv.setText(t);
        tv.setTextColor(color);
        tv.setTextSize(15f);
        tv.setPadding(dp(a, 6), dp(a, 6), dp(a, 6), dp(a, 6));
        return tv;
    }

    /** 进度卡句柄：调用方在任意线程更新进度/文案（内部切主线程），取消键置 cancelled 并回调 */
    public static class Progress {
        public AlertDialog dialog;
        public ProgressBar bar;
        public TextView msg;
        public volatile boolean cancelled = false;

        public void setProgress(final int pct) {
            if (bar == null) return;
            bar.post(() -> {
                if (pct < 0) {
                    bar.setIndeterminate(true);
                } else {
                    bar.setIndeterminate(false);
                    bar.setProgress(Math.max(0, Math.min(100, pct)));
                }
            });
        }

        public void setMessage(final String s) {
            if (msg == null) return;
            msg.post(() -> msg.setText(s));
        }

        public void dismiss() {
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
        }
    }

    /** 进度框：标题 + 状态文案 + 横向进度条 + 取消键；下载类长任务用，禁点外部/返回键关掉防状态错乱 */
    public static Progress progress(final Activity a, String title, String message, final Runnable onCancel) {
        final Progress p = new Progress();
        LinearLayout ll = card(a);
        ll.addView(titleView(a, title));
        TextView m = new TextView(a);
        m.setText(message);
        m.setTextColor(ThemeUtil.color(a, R.attr.gTextSec));
        m.setTextSize(14f);
        m.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
        mlp.topMargin = dp(a, 10);
        ll.addView(m, mlp);
        p.msg = m;
        ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgressTintList(ColorStateList.valueOf(accent(a)));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(ThemeUtil.color(a, R.attr.gTrack)));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = dp(a, 14);
        ll.addView(bar, blp);
        p.bar = bar;
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = dp(a, 12);
        ll.addView(row, rlp);
        final AlertDialog[] holder = new AlertDialog[1];
        TextView cancel = btn(a, "取消", ThemeUtil.color(a, R.attr.gTextSec));
        cancel.setOnClickListener(v -> {
            p.cancelled = true;
            if (holder[0] != null) holder[0].dismiss();
            if (onCancel != null) onCancel.run();
        });
        row.addView(cancel);
        AlertDialog d = show(a, ll);
        d.setCancelable(false);
        d.setCanceledOnTouchOutside(false);
        holder[0] = d;
        p.dialog = d;
        return p;
    }
}
