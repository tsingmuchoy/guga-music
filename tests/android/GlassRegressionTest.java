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
            testPlaybackLyrics();
            testThemePicker();
            // 覆盖所有「玻璃材质」主题的截图回归：glass 与 liquid 共用同一套透镜引擎
            //（LiquidGlassLens），但参数与配色不同，两个都要跑；其余主题顺带验证不吃透镜。
            for (String theme : new String[]{"glass", "liquid", "material", "rainbow", "paper", "deck", "ink"}) captureTheme(theme);
            result.putString("stream", "PASS: visibility, exception cleanup, rebind, detach, shader, playback lyrics, theme picker, theme screenshots\n");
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

    private void expectOnMain(java.util.function.BooleanSupplier observed, String failure) throws Exception {
        for (int i = 0; i < 40; i++) {
            java.util.concurrent.atomic.AtomicBoolean yes = new java.util.concurrent.atomic.AtomicBoolean();
            onMainChecked(() -> yes.set(observed.getAsBoolean()));
            if (yes.get()) return;
            Thread.sleep(100);
        }
        throw new AssertionError(failure);
    }

    private void testPlaybackLyrics() throws Exception {
        check(MainActivity.favoriteQueueIndex(1, 19, 21) == 19, "track 20 not in full favorites queue");
        check(MainActivity.favoriteQueueIndex(2, 0, 21) == 20, "second page must start at track 21");
        check(MainActivity.favoriteQueueIndex(2, 1, 21) == -1, "footer/empty row entered queue");
        check(MainActivity.favoriteQueueIndex(1, -1, 21) == -1, "header entered queue");

        File dir = new File(getTargetContext().getFilesDir(), "lyrics_v5");
        check(dir.isDirectory() || dir.mkdirs(), "no lyrics cache test directory");
        Track a = new Track("qa_lyrics_a", "第一首", "", "", 120);
        Track b = new Track("qa_lyrics_b", "第二首", "", "", 120);
        for (Track t : new Track[]{a, b}) {
            StringBuilder lrc = new StringBuilder("#src:测试\n");
            for (int n = 0; n < 25; n++)
                lrc.append(String.format(java.util.Locale.ROOT, "[00:%02d.00]%s第%d行\n", n, t.title, n + 1));
            try (FileOutputStream out = new FileOutputStream(new File(dir, t.bvid + ".lrc"))) {
                out.write(lrc.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            new File(dir, t.bvid + ".w4").createNewFile();
        }
        // 只注入曲目/索引，既不会请求真实歌源，也不会修改用户播放档案。
        PlayerService simulated = new PlayerService();
        // getQueue() 自 PR #7 起返回防御性拷贝，直接 add 会丢进用完即弃的副本；
        // 改走反射读出内部 queue 字段再 add（queue 是 final 字段，只 get 不 set）。
        java.lang.reflect.Field queueField = PlayerService.class.getDeclaredField("queue");
        queueField.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.List<Track> q = (java.util.List<Track>) queueField.get(simulated);
        q.add(a);
        q.add(b);
        java.lang.reflect.Field index = PlayerService.class.getDeclaredField("index");
        java.lang.reflect.Field instance = PlayerService.class.getDeclaredField("inst");
        index.setAccessible(true);
        instance.setAccessible(true);
        index.setInt(simulated, 0);
        PlayerService original = PlayerService.get();
        Activity activity = null;
        try {
            runOnMainSync(() -> {
                try { instance.set(null, simulated); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
            Intent intent = new Intent(getTargetContext(), LyricsActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = startActivitySync(intent);
            android.widget.ListView list = activity.findViewById(R.id.lvLyrics);
            View follow = activity.findViewById(R.id.btnFollowLyrics);
            expectOnMain(() -> list.getCount() == 25 && list.getHeight() > 100, "initial lyrics did not load");
            onMainChecked(() -> {
                check(follow.getVisibility() == View.GONE, "follow button shown before a manual scroll");
                float x = list.getWidth() / 2f, y = list.getHeight() * .82f;
                long start = android.os.SystemClock.uptimeMillis();
                sendTouch(list, start, start, android.view.MotionEvent.ACTION_DOWN, x, y);
                for (int i = 1; i <= 6; i++)
                    sendTouch(list, start, start + i * 18L, android.view.MotionEvent.ACTION_MOVE, x, y - i * 24f);
                sendTouch(list, start, start + 150, android.view.MotionEvent.ACTION_UP, x, y - 168f);
                check(follow.getVisibility() == View.VISIBLE, "manual scroll did not reveal return-to-lyrics");
                follow.performClick();
                check(follow.getVisibility() == View.GONE, "return-to-lyrics did not restore tracking");
                try { index.setInt(simulated, 1); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
            expectOnMain(() -> list.getCount() == 25
                    && ((Lyrics.Line)list.getItemAtPosition(0)).text.equals("第二首第1行"),
                    "lyrics did not switch to the newly playing track");
        } finally {
            Activity cleanup = activity;
            runOnMainSync(() -> {
                try { instance.set(null, original); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
                if (cleanup != null) cleanup.finish();
            });
            for (Track t : new Track[]{a, b}) {
                new File(dir, t.bvid + ".lrc").delete();
                new File(dir, t.bvid + ".w4").delete();
            }
            waitForIdleSync();
        }
    }

    private static void sendTouch(View view, long down, long at, int kind, float x, float y) {
        android.view.MotionEvent event = android.view.MotionEvent.obtain(down, at, kind, x, y, 0);
        try { view.dispatchTouchEvent(event); }
        finally { event.recycle(); }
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
                // 会真正启用透镜的主题：三者都是 Material.GLASS，且 API 33+ 才有
                // RenderEffect/RuntimeShader。新增玻璃主题时这里必须同步，否则断言
                // 会在「应该有透镜」的情况下期待 0，必然失败。
                boolean expected = Build.VERSION.SDK_INT >= 33
                        && ("glass".equals(id) || "rainbow".equals(id) || "liquid".equals(id));
                if ("paper".equals(id)) {
                    check(usesLightSystemIcons(activity), "paper needs dark system icons");
                }
                check(expected ? count > 0 : count == 0, "unexpected live lens count for " + id + ": " + count);
            });
        } finally { runOnMainSync(activity::finish); waitForIdleSync(); }
    }

    /** paper 主题要把状态栏图标改成深色，这里按版本取正确的来源：
     *  API 30+ 用 WindowInsetsController；矩阵里有 API 27，只能保留 systemUiVisibility 旧路径。
     *  （旧 API 已废弃，但它是 27–29 唯一可用的读法，所以单独包一层并抑制告警。） */
    private boolean usesLightSystemIcons(Activity activity) {
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsetsController c = activity.getWindow().getInsetsController();
            return c != null && (c.getSystemBarsAppearance()
                    & android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS) != 0;
        }
        return legacyLightStatusBar(activity);
    }

    @SuppressWarnings("deprecation")
    private static boolean legacyLightStatusBar(Activity activity) {
        int flags = activity.getWindow().getDecorView().getSystemUiVisibility();
        return (flags & View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR) != 0;
    }
}
