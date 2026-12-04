package com.guga.music;

import android.app.Activity;
import android.os.Build;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * 预测性返回（predictive back）兼容层，零 AndroidX 依赖。
 *
 * <p>为什么不用 {@code OnBackPressedDispatcher}：本项目不引任何 AndroidX 库，那个类在
 * androidx.activity 里；只能用平台 API {@code android.window.OnBackInvokedDispatcher}
 * （API 33 起）。官方的两条迁移路径就是这么分的：有 AndroidX 用 OnBackPressedCallback，
 * 没有就用 OnBackInvokedCallback。
 *
 * <p>三级降级（按系统能力）：
 * <ol>
 *   <li><b>API 34+</b>：注册 {@code OnBackAnimationCallback}，能拿到手势进度
 *       （0→1）与取消事件，界面可以跟手做动画。这是真正的「预测性」体验。</li>
 *   <li><b>API 33</b>：只有 {@code OnBackInvokedCallback}，没有进度回调。
 *       行为正确，但没有跟手动画。</li>
 *   <li><b>API 27–32</b>：系统不给调度器，Activity 的 {@code onBackPressed()} 仍是唯一入口，
 *       所以 Activity 里要写 {@code if (BackCompat.dispatch(this)) return;} 把事件转进来。</li>
 * </ol>
 *
 * <p><b>只在真正需要拦截的界面状态下注册</b>。按官方说明，用 PRIORITY_DEFAULT 注册期间
 * 系统不会播放预测性返回动画（因为它把返回交给应用了）。根页面（主界面搜索页、设置页等）
 * 应该保持不注册，让系统自己处理，用户才能看到「返回主屏幕」的桌面预览动画。
 */
public final class BackCompat {

    private BackCompat() {}

    /** 返回事件处理者，在主线程被调用。 */
    public interface Handler {
        void onBack();
    }

    /**
     * 带进度的返回处理者（仅 API 34+ 会收到进度与取消）。
     * API 33 与更低版本只会收到 {@link #onBack()}。
     */
    public interface AnimatedHandler extends Handler {
        /**
         * 手势进度。0 表示刚起手，1 表示已达到触发阈值（松手就会返回）。
         * @param progress 0..1
         */
        void onBackProgress(float progress);

        /** 用户滑到一半又收回去了：把界面恢复到手势开始前的样子。 */
        void onBackCancelled();
    }

    /** API &lt; 33 的转发表。只在主线程读写；用同步包装兜住偶发的跨线程注册。 */
    private static final Map<Activity, Handler> FALLBACK =
            java.util.Collections.synchronizedMap(new WeakHashMap<Activity, Handler>());

    /**
     * 低版本路径的 token 哨兵。
     *
     * <p>必须非 null：调用方（如 MainActivity.syncBackCallback）用 {@code backToken != null}
     * 判断「当前是否已注册」，进而在不需要拦截时走注销分支。早先这里返回 null，导致低版本
     * 永远判断为「没注册过」，handler 只增不减——虽然当前 handleBack 与 super.onBackPressed()
     * 恰好都走 finish() 看不出问题，但语义是错的，改一次返回逻辑就会暴露。
     */
    private static final Object FALLBACK_TOKEN = new Object();

    /**
     * 注册普通返回拦截（无进度回调）。返回的 token 交给 {@link #unregister}；
     * 任何情况下都不会返回 null（除非入参为空），这样调用方能可靠地判断「已注册」。
     */
    public static Object register(Activity act, Handler h) {
        if (act == null || h == null) return null;
        if (Build.VERSION.SDK_INT >= 33) {
            Object token = Api33.register(act, h);
            // dispatcher 为 null（极罕见）时退化为低版本路径，保证仍能拦截、仍能注销
            if (token != null) return token;
        }
        FALLBACK.put(act, h);
        return FALLBACK_TOKEN;
    }

    /**
     * 注册带进度的返回拦截。API 34+ 能收到 {@link AnimatedHandler#onBackProgress}，
     * 其余版本自动退化为 {@link #register}（行为一致，只是没有跟手动画）。
     */
    public static Object registerAnimated(Activity act, AnimatedHandler h) {
        if (act == null || h == null) return null;
        if (Build.VERSION.SDK_INT >= 34) {
            return Api34.register(act, h);
        }
        return register(act, h);
    }

    /** 注销。token 为哨兵或 null（低版本路径）时从转发表移除。 */
    public static void unregister(Activity act, Object token) {
        if (act == null) return;
        if (Build.VERSION.SDK_INT >= 33 && token != null && token != FALLBACK_TOKEN) {
            Api33.unregister(act, token);
            return;
        }
        FALLBACK.remove(act);
    }

    /**
     * 低版本 onBackPressed() 的转发入口：有注册的 handler 就消费掉并返回 true，
     * 没有就返回 false 让调用方走 super.onBackPressed()（默认的 finish）。
     */
    public static boolean dispatch(Activity act) {
        if (act == null) return false;
        Handler h = FALLBACK.get(act);
        if (h == null) return false;
        h.onBack();
        return true;
    }

    /**
     * API 33+ 的实现单独放一个内部类：Java 的类加载是「用到才解析」，
     * 只要低版本不进入这个分支，就不会解析 OnBackInvokedCallback 这些 33 才有的类型，
     * 避免在 Android 8.x 上抛 NoClassDefFoundError。
     */
    private static final class Api33 {
        static Object register(Activity act, Handler h) {
            android.window.OnBackInvokedDispatcher d = act.getOnBackInvokedDispatcher();
            if (d == null) return null;
            final android.window.OnBackInvokedCallback cb = h::onBack;
            d.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb);
            return cb;
        }

        static Object registerAnimated(Activity act, AnimatedHandler h) {
            return register(act, h);
        }

        static void unregister(Activity act, Object token) {
            if (!(token instanceof android.window.OnBackInvokedCallback)) return;
            android.window.OnBackInvokedDispatcher d = act.getOnBackInvokedDispatcher();
            if (d == null) return;
            try {
                d.unregisterOnBackInvokedCallback((android.window.OnBackInvokedCallback) token);
            } catch (Exception ignored) {
                // 已随 Window 销毁时会抛，忽略
            }
        }
    }

    /** API 34+：带进度的手势回调。同样靠「用到才加载」隔离 BackEvent 等 34 才有的类型。 */
    private static final class Api34 {
        static Object register(Activity act, final AnimatedHandler h) {
            android.window.OnBackInvokedDispatcher d = act.getOnBackInvokedDispatcher();
            if (d == null) return null;
            final android.window.OnBackAnimationCallback cb = new android.window.OnBackAnimationCallback() {
                @Override public void onBackStarted(android.window.BackEvent e) { /* 起手无需处理 */ }

                @Override public void onBackProgressed(android.window.BackEvent e) {
                    h.onBackProgress(Math.max(0f, Math.min(1f, e.getProgress())));
                }

                @Override public void onBackCancelled() { h.onBackCancelled(); }

                @Override public void onBackInvoked() { h.onBack(); }
            };
            d.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb);
            return cb;
        }
    }
}
