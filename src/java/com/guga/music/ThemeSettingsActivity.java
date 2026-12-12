package com.guga.music;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.widget.FrameLayout;
import android.widget.SeekBar;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** 二级设置：主题配色（从主设置页拆出） */
public class ThemeSettingsActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeUtil.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_theme_settings);
        EdgeToEdge.apply(this);
        Haptics.ratchetPage(this);
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        buildGlassClarity();
        buildThemeRows();
        GlassTheme.bindActivity(this);
    }

    private boolean changedClarity;
    private final Runnable persistClarity = this::persistClarity;

    private void persistClarity() {
        if (!changedClarity) return;
        changedClarity = false;
        GlassTheme.saveClarity(this);
    }

    @Override protected void onPause() {
        View slider = findViewById(R.id.seekGlassClarity);
        slider.removeCallbacks(persistClarity);
        persistClarity();
        super.onPause();
    }

    private void buildGlassClarity() {
        if (!ThemeUtil.effective(this).usesRefraction()) return;
        if (android.os.Build.VERSION.SDK_INT < 33) {
            findViewById(R.id.tvGlassLegacy).setVisibility(View.VISIBLE);
            return;
        }
        findViewById(R.id.llGlassClarity).setVisibility(View.VISIBLE);
        FrameLayout preview = findViewById(R.id.glassClarityPreview);
        // Vector test chart: neutral colors make real, content-dependent color splitting visible.
        preview.addView(new View(this) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                float d = getResources().getDisplayMetrics().density;
                float w = getWidth(), h = getHeight();
                canvas.drawColor(0xff202020);
                paint.setColor(0xffdedede);
                canvas.drawRect(w / 2f, 0f, w, h, paint);
                paint.setStrokeWidth(1.65f * d);
                for (float x = -h; x < w; x += 8f * d) {
                    // Two-tone chart with slanted lines crossing the bevel and center.
                    canvas.save();
                    canvas.clipRect(0f, 0f, w / 2f, h);
                    paint.setColor(0xff777777);
                    canvas.drawLine(x, 0, x + h * 0.72f, h, paint);
                    canvas.restore();
                    canvas.save();
                    canvas.clipRect(w / 2f, 0f, w, h);
                    paint.setColor(0xff818181);
                    canvas.drawLine(x, 0, x + h * 0.72f, h, paint);
                    canvas.restore();
                }
            }
        }, new FrameLayout.LayoutParams(-1, -1));
        GlassLinearLayout pane = new GlassLinearLayout(this);
        pane.setCornerDp(18f);
        pane.setBackgroundResource(R.drawable.bg_card);
        FrameLayout.LayoutParams glass = new FrameLayout.LayoutParams(-1, -1);
        glass.setMargins(dp(18), dp(12), dp(18), dp(12));
        preview.addView(pane, glass);

        TextView label = findViewById(R.id.tvGlassClarity);
        SeekBar slider = findViewById(R.id.seekGlassClarity);
        int initial = GlassTheme.clarity(this);
        slider.setProgress(Math.round(initial / 5f));
        label.setText("玻璃通透度 · " + initial + "%");
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int value = progress * 5;
                GlassTheme.previewClarity(value);
                changedClarity = true;
                label.setText("玻璃通透度 · " + value + "%");
                GlassTheme.invalidateGlass(GlassTheme.activityBackdrop(ThemeSettingsActivity.this));
                bar.removeCallbacks(persistClarity);
                bar.postDelayed(persistClarity, 350L);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {
                bar.removeCallbacks(persistClarity);
                persistClarity();
            }
        });
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void buildThemeRows() {
        LinearLayout box = findViewById(R.id.llThemes);
        String cur = ThemeUtil.currentId(this);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        for (ThemeUtil.Def d : ThemeUtil.DEFS) {
            GlassLinearLayout row = new GlassLinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(pad, pad, pad, pad);
            row.setBackgroundResource(R.drawable.bg_card);
            row.setFocusable(true);
            row.setMinimumHeight((int) (88 * getResources().getDisplayMetrics().density));
            row.setContentDescription(d.name + (d.id.equals(cur) ? "，使用中" : "，点按切换"));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = (int) (10 * getResources().getDisplayMetrics().density);
            row.setLayoutParams(lp);

            View preview = new ThemePreviewView(this, d);
            preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(preview, new LinearLayout.LayoutParams(
                    (int) (64 * getResources().getDisplayMetrics().density),
                    (int) (56 * getResources().getDisplayMetrics().density)));

            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            labelParams.leftMargin = pad;
            labels.setLayoutParams(labelParams);

            TextView name = new TextView(this);
            name.setText(d.name);
            name.setTextSize(15);
            name.setTextColor(ThemeUtil.color(this, R.attr.gTextPri));
            name.setTypeface(null, android.graphics.Typeface.BOLD);
            labels.addView(name);
            TextView detail = new TextView(this);
            detail.setText(d.detail);
            detail.setTextSize(12);
            detail.setTextColor(ThemeUtil.color(this, R.attr.gTextSec));
            detail.setPadding(0, (int) (4 * getResources().getDisplayMetrics().density), 0, 0);
            labels.addView(detail);
            row.addView(labels);

            row.setSelected(d.id.equals(cur));
            if (d.id.equals(cur)) {
                android.widget.ImageView check = IconUtil.image(this, R.drawable.ic_check, R.attr.gAccent, 18);
                check.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                row.addView(check);
            }

            row.setOnClickListener(v -> {
                if (!d.id.equals(ThemeUtil.currentId(this))) {
                    ThemeUtil.setTheme(this, d.id);
                    Haptics.press(this);
                    Toast.makeText(this, "已切换到「" + d.name + "」", Toast.LENGTH_SHORT).show();
                    recreate();
                }
            });
            box.addView(row);
        }
    }
}
