package com.guga.music;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.TypedValue;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.widget.TextView;

public class ThemeUtil {

    public enum Material {
        GLASS, SOFT, PAPER, DECK, INK
    }

    public static final class Def {
        public final String id, name, detail;
        public final int styleRes, bg, surface, accent;
        public final int[] grad;
        public final Material material;

        Def(String id, String name, String detail, Material material, int styleRes,
            int bg, int surface, int accent, int... grad) {
            this.id = id; this.name = name; this.detail = detail; this.material = material;
            this.styleRes = styleRes;
            this.bg = bg; this.surface = surface; this.accent = accent;
            // 纯色主题保留两个相同端点，继续复用强调色的渐变绘制管线。
            this.grad = grad.length == 0 ? new int[]{accent, accent} : grad;
        }

        public boolean usesRefraction() { return material == Material.GLASS; }
        public boolean isLight() { return material == Material.PAPER; }
    }

    public static final Def[] DEFS = {
            new Def("pink", "哔哩粉", "粉蓝环境光 · 通透折光", Material.GLASS,
                    R.style.ThemePink, 0xFF171218, 0xFF2A2029, 0xFFFB7299, 0xFFFB7299, 0xFF56B6F7),
            new Def("matcha", "抹茶玄米", "青绿与暖米色 · 通透折光", Material.GLASS,
                    R.style.ThemeMatcha, 0xFF10160B, 0xFF202D14, 0xFFB5E048, 0xFFB5E048, 0xFF4CC38A),
            new Def("rainbow", "彩虹桥", "七色渐变 · 通透折光", Material.GLASS,
                    R.style.ThemeRainbow, 0xFF101421, 0xFF202A40, 0xFFBDEBFF,
                    0xFFFF8F9E, 0xFFFFB07B, 0xFFFFE29A, 0xFF8BE3BC,
                    0xFF7ADCEB, 0xFF8FAEFF, 0xFFC4A0F4),
            new Def("glass", "液态玻璃", "冰蓝紫光 · 通透折光", Material.GLASS,
                    R.style.ThemeGlass, 0xFF0A0E16, 0xFF182238, 0xFF7DD3FC, 0xFF67E8F9, 0xFFA78BFA),
            // Apple Liquid Glass（测试版）。与上面「液态玻璃」是两个不同取向：
            // 那个是冰蓝紫的赛博玻璃，这个是 Apple HIG 的中性玻璃——无色偏光晕、
            // 纯白镜面边、颜色交给透过的内容。grad 只给一个端点（即纯色），
            // 因为 Apple 的控件不用渐变，克制是这套设计语言的基调。
            new Def("liquid", "Liquid Glass", "测试版 · 苹果液态玻璃 · 中性高光", Material.GLASS,
                    R.style.ThemeLiquid, 0xFF0B0B0D, 0xFF1C1C21, 0xFF0A84FF),
            // detail 说明它和其它主题的关键差别：Android 12+ 的强调色由系统按壁纸生成，
            // 不是固定色；12 以下回落到 MD3 的紫色基线。文案必须讲清楚，否则用户会觉得
            // 「这个主题怎么每次颜色都不一样」。
            new Def("material", "Material You", "跟随壁纸取色（12+）· 大圆角", Material.SOFT,
                    R.style.ThemeMaterial, 0xFF0D0D12, 0xFF1E1E26, 0xFFD0BCFF, 0xFFD0BCFF, 0xFF4F378B),
            new Def("paper", "暖纸唱片", "暖白纸底 · 细墨线 · 小圆角", Material.PAPER,
                    R.style.ThemePaper, 0xFFF2E9D7, 0xFFFFF9ED, 0xFF8B382E),
            new Def("deck", "琥珀机匣", "复古音响 · 金属面板 · 深边框", Material.DECK,
                    R.style.ThemeDeck, 0xFF1B140F, 0xFF37291E, 0xFFF5BE75, 0xFFF8CF91, 0xFFEBA460),
            new Def("ink", "墨黑极简", "纯黑底 · 直角面板 · 无高光", Material.INK,
                    R.style.ThemeInk, 0xFF000000, 0xFF151515, 0xFFE1E1E1),
    };

    private static Def find(String id) {
        for (Def d : DEFS) if (d.id.equals(id)) return d;
        return DEFS[0];
    }

    /** 合并旧主题时保留最接近的设计；不改动其它偏好。 */
    private static String normalizeId(String id) {
        if ("sky".equals(id) || "aurora".equals(id) || "grape".equals(id)) return "glass";
        if ("mint".equals(id)) return "matcha";
        return find(id).id;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("ui", Context.MODE_PRIVATE);
    }

    public static String currentId(Context c) {
        return normalizeId(prefs(c).getString("theme_id", "pink"));
    }

    public static Def current(Context c) { return find(currentId(c)); }

    public static String effectiveId(Context c) { return currentId(c); }

    public static Def effective(Context c) { return current(c); }

    public static void setTheme(Context c, String id) {
        prefs(c).edit().putString("theme_id", normalizeId(id)).putBoolean("theme_dirty", true).apply();
        LyricWidget.refresh(c);
    }

    public static boolean consumeDirty(Context c) {
        boolean d = prefs(c).getBoolean("theme_dirty", false);
        // 所选主题与已应用的不一致（如存量主题被下线回退）也要重建
        if (!d) {
            String applied = prefs(c).getString("applied_id", "");
            if (!applied.isEmpty() && !effectiveId(c).equals(applied)) d = true;
        }
        if (d) prefs(c).edit().putBoolean("theme_dirty", false).apply();
        return d;
    }

    /** 在 setContentView 之前调用 */
    public static void apply(Activity a) {
        SharedPreferences p = prefs(a);
        String saved = p.getString("theme_id", "pink");
        Def def = find(normalizeId(saved));
        SharedPreferences.Editor editor = p.edit().putString("applied_id", def.id);
        if (!def.id.equals(saved)) editor.putString("theme_id", def.id);
        editor.apply();
        a.setTheme(def.styleRes);
    }

    // ---------------- 渐变渲染（v1.24.1：主题不再只是纯色强调） ----------------
    /** Material You 渐变的调色板缓存：同一主题内 accent 不变，没必要每次调用都重算 18 档 Lab */
    private static int cachedGradAccent;
    private static Md3Palette cachedGradPalette;

    /**
     * 主题渐变端点。
     *
     * <p>Material You 主题特殊处理：它的强调色来自 {@code @color/md_primary}，在 Android 12+
     * 会随壁纸变（见 values-v31/md3_colors.xml）。如果渐变仍用 DEFS 里写死的 #A8B6FF，
     * 就会出现「按钮是壁纸色、渐变文字还是旧蓝紫」的脱节。所以这里改为从当前主题实取
     * gAccent，再用 Md3Palette 生成同色相的深一档作第二端点。
     *
     * <p>调色板按 accent 缓存：本方法在绘制路径上（渐变文字、图标、背景）被反复调用，
     * 每次重建调色板意味着 18 次 sRGB↔Lab 三角运算，滚动列表时会累加成明显开销。
     * 返回的数组每次都新建——GradientDrawable / LinearGradient 会持有它，不能共用。
     *
     * <p>其它主题（玻璃/纸张/机匣…）保持各自手工调好的固定渐变，不受影响。
     */
    public static int[] gradColors(Context c) {
        Def d = effective(c);
        if (d.material == Material.SOFT) {
            int accent = color(c, R.attr.gAccent);
            if (accent != 0) {
                if (cachedGradPalette == null || accent != cachedGradAccent) {
                    cachedGradPalette = Md3Palette.fromSeed(accent);
                    cachedGradAccent = accent;
                }
                return cachedGradPalette.gradientPair();
            }
        }
        return d.grad;
    }

    /** 主题渐变填充：cornerDp>=999 为椭圆（播放键/进度圆钮），否则圆角矩形 */
    public static GradientDrawable accentGradient(Context c, float cornerDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, gradColors(c));
        if (cornerDp >= 999) g.setShape(GradientDrawable.OVAL);
        else g.setCornerRadius(cornerDp * c.getResources().getDisplayMetrics().density);
        return g;
    }

    /** 文字渐变：给 TextView 的画笔挂主题渐变着色器；按 gravity 算文本起始 x，短标签也从色带起点着色 */
    public static void gradientText(TextView tv) {
        if (tv == null) return;
        CharSequence t = tv.getText();
        float w = tv.getPaint().measureText(t == null ? "" : t.toString());
        if (w <= 0) return;
        float start = tv.getPaddingLeft();
        int avail = tv.getWidth() - tv.getPaddingLeft() - tv.getPaddingRight();
        if (avail > w) {
            int g = tv.getGravity() & android.view.Gravity.HORIZONTAL_GRAVITY_MASK;
            if (g == android.view.Gravity.CENTER_HORIZONTAL) start += (avail - w) / 2f;
            else if (g == android.view.Gravity.RIGHT || g == android.view.Gravity.END) start += avail - w;
        }
        LinearGradient lg = new LinearGradient(0, 0, w, 0,
                gradColors(tv.getContext()), null, Shader.TileMode.CLAMP);
        if (start != 0) {
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setTranslate(start, 0);
            lg.setLocalMatrix(m);
        }
        tv.getPaint().setShader(lg);
        tv.invalidate();
    }

    /** 渐变图标：把矢量图标的形状填成主题渐变（播放/暂停键用，保持字形本身着色、无底圆） */
    public static android.graphics.drawable.Drawable gradientIcon(Context c, int resId, int sizeDp) {
        int size = Math.round(sizeDp * c.getResources().getDisplayMetrics().density);
        android.graphics.drawable.Drawable vector = c.getDrawable(resId).mutate();
        return new GradientVectorDrawable(vector, size, gradColors(c));
    }

    /** 还原纯色文字（列表复用时给非当前项用） */
    public static void plainText(TextView tv, int color) {
        if (tv == null) return;
        tv.getPaint().setShader(null);
        tv.setTextColor(color);
    }

    /** 解析预览和静态形状所用的主题尺寸，并转回 dp。 */
    public static float dimension(Context c, int attr) {
        TypedValue value = new TypedValue();
        if (!c.getTheme().resolveAttribute(attr, value, true)) return 0f;
        android.util.DisplayMetrics metrics = c.getResources().getDisplayMetrics();
        return TypedValue.complexToDimension(value.data, metrics) / metrics.density;
    }

    public static int color(Context c, int attr) {
        TypedValue tv = new TypedValue();
        c.getTheme().resolveAttribute(attr, tv, true);
        return tv.data;
    }

    /** 读整数型主题属性（如 gGlassMode）。未设置或类型不对时返回 def。 */
    public static int intAttr(Context c, int attr, int def) {
        TypedValue tv = new TypedValue();
        if (!c.getTheme().resolveAttribute(attr, tv, true)) return def;
        return tv.type == TypedValue.TYPE_INT_DEC || tv.type == TypedValue.TYPE_INT_HEX ? tv.data : def;
    }
}
