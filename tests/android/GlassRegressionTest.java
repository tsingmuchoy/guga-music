package com.guga.music;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.atomic.AtomicReference;
import android.view.ViewGroup;

/** 无第三方测试依赖；在真实 Android 图形栈上验证采样和生命周期。 */
public final class GlassRegressionTest extends Instrumentation {
    private void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            onMainChecked(this::testCaptureAndLifecycle);
            onMainChecked(this::testVectorControls);
            onMainChecked(this::testSurfacesAndLegacyIds);
            testThemePicker();
            for (String theme : new String[]{"glass", "material", "rainbow", "paper", "deck", "ink"}) captureTheme(theme);
            result.putString("stream", "PASS: visibility, exception cleanup, rebind, detach, shader, theme picker, theme screenshots\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            result.putString("stream", "FAIL: " + android.util.Log.getStackTraceString(error));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void onMainChecked(Runnable action) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        runOnMainSync(() -> {
            try { action.run(); } catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new AssertionError("Main-thread check failed", failure.get());
    }

    private int activeLenses(View view) {
        int count = view instanceof GlassLensHost && ((GlassLensHost) view).isLensOn() ? 1 : 0;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) count += activeLenses(group.getChildAt(i));
        }
        return count;
    }

    private void testCaptureAndLifecycle() {
        Context context = new ContextThemeWrapper(getTargetContext(), R.style.ThemeGlass);
        FrameLayout root = new FrameLayout(context);
        GlassLinearLayout visible = new GlassLinearLayout(context);
        GlassLinearLayout gone = new GlassLinearLayout(context);
        GlassLinearLayout invisible = new GlassLinearLayout(context);
        root.addView(visible); root.addView(gone); root.addView(invisible);
        gone.setVisibility(View.GONE); invisible.setVisibility(View.INVISIBLE);
        root.layout(0, 0, 200, 200);
        Bitmap bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
        try {
            BackdropCapture capture = new BackdropCapture();
            capture.draw(new Canvas(bitmap), root, visible);
            check(visible.getVisibility() == View.VISIBLE, "visible glass was not restored");
            check(gone.getVisibility() == View.GONE, "capture revealed GONE glass");
            check(invisible.getVisibility() == View.INVISIBLE, "capture revealed INVISIBLE glass");

            FrameLayout throwing = new FrameLayout(context) {
                @Override public void draw(Canvas canvas) { throw new IllegalStateException("expected"); }
            };
            throwing.addView(visible = new GlassLinearLayout(context));
            try { capture.draw(new Canvas(bitmap), throwing, visible); }
            catch (IllegalStateException expected) { /* must unwind hidden views and depth */ }
            check(!BackdropCapture.isCapturing(), "capture depth leaked after exception");
            check(visible.getVisibility() == View.VISIBLE, "hidden view leaked after exception");

            if (Build.VERSION.SDK_INT >= 33) {
                GlassLensDelegate delegate = new GlassLensDelegate(24);
                View host = new View(context);
                ColorDrawable background = new ColorDrawable(Color.DKGRAY);
                host.setBackground(background);
                ViewOutlineProvider outline = host.getOutlineProvider();
                View rim = new View(context); rim.setVisibility(View.INVISIBLE);
                delegate.setRimView(rim);
                delegate.setEnabled(host, true, root);
                check(delegate.isOn(), "AGSL compilation failed");
                delegate.setEnabled(host, true, new FrameLayout(context));
                delegate.release(host);
                check(host.getBackground() == background, "rebind lost original background");
                check(host.getOutlineProvider() == outline, "outline was not restored");
                check(rim.getVisibility() == View.INVISIBLE, "rim visibility was not restored");
                delegate.setEnabled(host, true, host);
                check(!delegate.isOn() && host.getBackground() == background, "self backdrop must use fallback");
                delegate.setEnabled(host, true, root);
                delegate.draw(new Canvas(bitmap), host);
                check(!delegate.isOn() && host.getBackground() == background, "software fallback lost background");
            }
        } finally { bitmap.recycle(); }
    }

    private double contrast(int a, int b) {
        double lo = Math.min(luminance(a), luminance(b));
        double hi = Math.max(luminance(a), luminance(b));
        return (hi + 0.05) / (lo + 0.05);
    }

    private double luminance(int color) {
        return 0.2126 * linear(Color.red(color)) + 0.7152 * linear(Color.green(color)) + 0.0722 * linear(Color.blue(color));
    }

    private double linear(int channel) {
        double unit = channel / 255.0;
        return unit <= 0.04045 ? unit / 12.92 : Math.pow((unit + 0.055) / 1.055, 2.4);
    }

    private void testSurfacesAndLegacyIds() {
        Context context = getTargetContext();
        android.content.SharedPreferences preferences = context.getSharedPreferences("ui", Context.MODE_PRIVATE);
        String[][] aliases = {{"sky", "glass"}, {"aurora", "glass"}, {"grape", "glass"}, {"mint", "matcha"}};
        for (String[] pair : aliases) {
            preferences.edit().putString("theme_id", pair[0]).putString("applied_id", pair[0]).apply();
            check(pair[1].equals(ThemeUtil.currentId(context)), "lost legacy selection: " + pair[0]);
        }
        for (ThemeUtil.Def def : ThemeUtil.DEFS) {
            for (String[] pair : aliases) check(!pair[0].equals(def.id), "retired entry still in picker: " + def.id);
            if (def.usesRefraction() || def.material == ThemeUtil.Material.SOFT) continue;
            Context styled = new ContextThemeWrapper(context, def.styleRes);
            float radius = ThemeUtil.dimension(styled, R.attr.gCardRadius);
            float expected = def.material == ThemeUtil.Material.PAPER ? 4f
                    : def.material == ThemeUtil.Material.DECK ? 10f : 0f;
            check(Math.abs(radius - expected) < 0.01f, def.id + " uses the wrong material shape: " + radius);
            for (int surface : new int[]{R.attr.gBg, R.attr.gGlassHi, R.attr.gDialog}) {
                int bg = ThemeUtil.color(styled, surface);
                for (int text : new int[]{R.attr.gTextPri, R.attr.gTextSec, R.attr.gAccent}) {
                    check(contrast(bg, ThemeUtil.color(styled, text)) >= 4.5, "poor text contrast for " + def.id);
                }
            }
            check(contrast(def.accent, ThemeUtil.color(styled, R.attr.gOnAccent)) >= 4.5,
                    "poor contrast on selected chip for " + def.id);
        }
        preferences.edit().putString("theme_id", "sky").apply();
    }

    private void testThemePicker() throws Exception {
        Intent intent = new Intent(getTargetContext(), ThemeSettingsActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity activity = startActivitySync(intent);
        android.app.Application app = activity.getApplication();
        java.util.concurrent.CountDownLatch recreated = new java.util.concurrent.CountDownLatch(1);
        AtomicReference<Activity> replacement = new AtomicReference<>();
        android.app.Application.ActivityLifecycleCallbacks observer = new android.app.Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityResumed(Activity a) {
                if (a != activity && a instanceof ThemeSettingsActivity) {
                    replacement.set(a);
                    recreated.countDown();
                }
            }
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        };
        app.registerActivityLifecycleCallbacks(observer);
        try {
            onMainChecked(() -> {
                Context context = getTargetContext();
                android.content.SharedPreferences preferences = context.getSharedPreferences("ui", Context.MODE_PRIVATE);
                check("glass".equals(preferences.getString("theme_id", "")), "legacy theme was not migrated on apply");
                ViewGroup picker = activity.findViewById(R.id.llThemes);
                check(picker.getChildCount() == ThemeUtil.DEFS.length, "theme count mismatch");
                View choice = null;
                for (int i = 0; i < picker.getChildCount(); i++) {
                    View row = picker.getChildAt(i);
                    if ("暖纸唱片，点按切换".contentEquals(row.getContentDescription())) choice = row;
                }
                check(choice != null && choice.performClick(), "paper theme row cannot be selected");
                check("paper".equals(ThemeUtil.currentId(context)), "paper theme tap did not persist");
            });
            check(recreated.await(8, java.util.concurrent.TimeUnit.SECONDS), "theme picker did not reload");
            onMainChecked(() -> {
                Activity active = replacement.get();
                check(ThemeUtil.color(active, R.attr.gBg) == 0xFFF2E9D7, "paper taps did not update the activity style");
                check(activeLenses(active.getWindow().getDecorView()) == 0, "paper should not start live lenses");
            });
        } finally {
            app.unregisterActivityLifecycleCallbacks(observer);
            runOnMainSync(() -> {
                Activity active = replacement.get();
                if (active != null) active.finish();
                else activity.finish();
            });
            waitForIdleSync();
        }
    }

    private void testVectorControls() {
        Context context = new ContextThemeWrapper(getTargetContext(), R.style.ThemeGlass);
        android.view.LayoutInflater inflater = android.view.LayoutInflater.from(context);
        int[] backLayouts = {R.layout.activity_lyrics, R.layout.activity_local_playlist,
                R.layout.activity_lyrics_search, R.layout.activity_playlist_import};
        int[] backIds = {R.id.btnBack, R.id.btnBack, R.id.btnBackSearch, R.id.btnBackImport};
        for (int i = 0; i < backLayouts.length; i++) {
            android.widget.ImageButton back = inflater.inflate(backLayouts[i], null).findViewById(backIds[i]);
            check(back.getDrawable() instanceof android.graphics.drawable.VectorDrawable,
                    "back control is not a vector");
            check("返回".contentEquals(back.getContentDescription()), "missing accessible back label");
        }

        android.widget.TextView importLabel = new android.widget.TextView(context);
        IconUtil.inline(importLabel, "开始导入", R.drawable.ic_import, 18, false);
        check(importLabel.getText().toString().replace("\u200B", "").equals("开始导入"),
                "the icon must not replace the voice label");
        android.text.Spanned label = (android.text.Spanned) importLabel.getText();
        check(label.getSpans(0, label.length(), android.text.style.ReplacementSpan.class).length == 1,
                "missing inline vector");

        android.widget.TextView selected = new android.widget.TextView(context);
        IconUtil.leading(selected, R.drawable.ic_check, R.attr.gAccent, 4);
        check(selected.getCompoundDrawablesRelative()[0] instanceof android.graphics.drawable.VectorDrawable,
                "selected badge is not a vector");

        android.graphics.drawable.Drawable icon = ThemeUtil.gradientIcon(context, R.drawable.ic_play, 30);
        check(!(icon instanceof android.graphics.drawable.BitmapDrawable), "gradient icon was rasterized");
        for (int size : new int[]{48, 96}) {
            Bitmap iconBitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            try {
                icon.setBounds(0, 0, size, size);
                icon.draw(new Canvas(iconBitmap));
                check(Color.alpha(iconBitmap.getPixel(size / 2, size / 2)) > 0, "empty gradient vector");
                check(Color.alpha(iconBitmap.getPixel(0, 0)) == 0, "gradient leaked outside the icon");
            } finally { iconBitmap.recycle(); }
        }
    }

    private void captureTheme(String id) throws Exception {
        ThemeUtil.setTheme(getTargetContext(), id);
        Intent intent = new Intent(getTargetContext(), ThemeSettingsActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Activity activity = startActivitySync(intent);
        try {
            waitForIdleSync();
            Thread.sleep(700); // allow RenderThread to submit the first glass frame
            Bitmap screenshot = getUiAutomation().takeScreenshot();
            check(screenshot != null, "no screenshot for " + id);
            File directory = new File(getTargetContext().getExternalFilesDir(null), "glass-preview");
            check(directory.isDirectory() || directory.mkdirs(), "cannot create screenshot directory");
            try (FileOutputStream out = new FileOutputStream(new File(directory, id + ".png"))) {
                screenshot.compress(Bitmap.CompressFormat.PNG, 100, out);
            } finally { screenshot.recycle(); }
            onMainChecked(() -> {
                int count = activeLenses(activity.getWindow().getDecorView());
                boolean expected = Build.VERSION.SDK_INT >= 33
                        && ("glass".equals(id) || "rainbow".equals(id));
                if ("paper".equals(id)) {
                    int flags = activity.getWindow().getDecorView().getSystemUiVisibility();
                    check((flags & View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR) != 0, "paper needs dark system icons");
                }
                check(expected ? count > 0 : count == 0, "unexpected live lens count for " + id + ": " + count);
            });
        } finally { runOnMainSync(activity::finish); waitForIdleSync(); }
    }
}
