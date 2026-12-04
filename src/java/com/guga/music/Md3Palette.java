package com.guga.music;

/**
 * Material Design 3 调色板生成器（Material You 配色算法的精简实现）。
 *
 * <p>用途：从一个种子色推出一整套同色相的色调阶梯（tonal palette），再按 MD3 的暗色
 * 角色规则取出 primary / on-primary / container 等语义色。用于两件事：
 * <ul>
 *   <li>「Material You」主题下，渐变端点跟着系统动态色走（见 ThemeUtil.gradColors）。</li>
 *   <li>把第三方品牌色（如哔哩哔哩粉）调和到当前主题色相上，避免刺眼撞色
 *       （对应官方的 HarmonizedColors 思路）。</li>
 * </ul>
 *
 * <p>算法说明：MD3 的 tone 定义就是 CIELAB 的 L*（0 全黑、100 全白），所以这里用
 * sRGB→Lab→sRGB 来做。与 Material Color Utilities 的 HCT 相比，色相与明度的处理一致，
 * 差别只在彩度上限策略：HCT 用 CAM16 的 chroma 上限表，这里用「离中明度越远彩度收得越多」
 * 的简化曲线。对「取强调色做渐变」这个用途，视觉差异可忽略。
 *
 * <p>为什么不用官方库：项目零第三方依赖（见 README），Material Color Utilities 会带进
 * 一整套 AndroidX。这里只需要 tonal palette，一百多行足够。
 */
public final class Md3Palette {

    /** MD3 标准色调档位。tone = CIELAB 的 L*，0 黑 / 100 白。 */
    public static final int[] TONES = {0, 4, 6, 10, 12, 17, 20, 22, 30, 40, 50, 60, 70, 80, 90, 95, 99, 100};

    private final int[] colors = new int[TONES.length];
    private final int seed;

    private Md3Palette(int seed) {
        this.seed = seed;
        double[] lab = rgbToLab(seed);
        double c = Math.hypot(lab[1], lab[2]);
        double h = Math.atan2(lab[2], lab[1]);
        for (int i = 0; i < TONES.length; i++) {
            int tone = TONES[i];
            double cc = chromaAt(tone, c);
            double[] out = labToRgb(tone, cc * Math.cos(h), cc * Math.sin(h));
            colors[i] = 0xFF000000 | ((int) out[0] << 16) | ((int) out[1] << 8) | (int) out[2];
        }
    }

    /** 以某个种子色建立调色板。种子色建议取当前主题的 accent。 */
    public static Md3Palette fromSeed(int seed) {
        return new Md3Palette(seed);
    }

    /** 取指定 tone 的颜色；tone 会就近吸附到标准档位。 */
    public int tone(int tone) {
        int best = 0, diff = Integer.MAX_VALUE;
        for (int i = 0; i < TONES.length; i++) {
            int d = Math.abs(TONES[i] - tone);
            if (d < diff) { diff = d; best = i; }
        }
        return colors[best];
    }

    // ---------------- MD3 暗色角色映射（tone 取值同官方 DarkColorScheme） ----------------

    public int primary() { return tone(80); }
    public int onPrimary() { return tone(20); }
    public int primaryContainer() { return tone(30); }
    public int onPrimaryContainer() { return tone(90); }

    /**
     * 渐变端点对：起点用 accent 本身，终点取更深一档的 container 色。
     * 两者同色相、明度差够大，渐变不会糊成一片，也不会像「accent + 另一个色相」
     * 那样在动态取色下变成突兀的双色渐变。
     */
    public int[] gradientPair(int accent) {
        return new int[]{accent, tone(60)};
    }

    /**
     * 把任意颜色「调和」到种子色的色相上：保留原色的明度与相对彩度，只改色相。
     * 用于第三方品牌色（哔哩粉、网易云红等）在动态主题下不显得格格不入。
     */
    public static int harmonize(int color, int seed) {
        double[] cl = rgbToLab(color);
        double[] sl = rgbToLab(seed);
        double seedHue = Math.atan2(sl[2], sl[1]);
        double c = Math.hypot(cl[1], cl[2]);
        // 彩度只保留一部分：完全追随种子色相会让品牌色失去辨识度
        double cc = Math.min(c, chromaAt(cl[0], c)) * 0.75;
        double[] out = labToRgb(cl[0], cc * Math.cos(seedHue), cc * Math.sin(seedHue));
        return 0xFF000000 | ((int) out[0] << 16) | ((int) out[1] << 8) | (int) out[2];
    }

    /**
     * 彩度随明度收窄：MD3 的 tonal palette 在极暗/极亮两端都会压低彩度，
     * 否则深色端发脏、浅色端刺眼。中明度（50 附近）给满额彩度。
     */
    private static double chromaAt(double tone, double baseChroma) {
        double t = 1.0 - Math.min(1.0, Math.abs(tone - 50.0) / 55.0);
        return baseChroma * (0.22 + 0.78 * t);
    }

    // ---------------- sRGB ↔ CIELAB ----------------

    private static double srgbToLinear(int c) {
        double v = c / 255.0;
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    private static int linearToSrgb(double v) {
        double s = v <= 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1 / 2.4) - 0.055;
        return (int) Math.max(0, Math.min(255, Math.round(s * 255)));
    }

    /** @return {L, a, b} */
    private static double[] rgbToLab(int color) {
        double r = srgbToLinear((color >> 16) & 0xFF);
        double g = srgbToLinear((color >> 8) & 0xFF);
        double b = srgbToLinear(color & 0xFF);
        double x = (r * 0.4124564 + g * 0.3575761 + b * 0.1804375) / 0.95047;
        double y = (r * 0.2126729 + g * 0.7151522 + b * 0.0721750);
        double z = (r * 0.0193339 + g * 0.1191920 + b * 0.9503041) / 1.08883;
        double fx = labF(x), fy = labF(y), fz = labF(z);
        return new double[]{116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz)};
    }

    private static double labF(double t) {
        return t > 0.008856 ? Math.cbrt(t) : (7.787 * t + 16.0 / 116.0);
    }

    /** @return {r, g, b}，各 0..255 */
    private static double[] labToRgb(double l, double a, double b) {
        double fy = (l + 16) / 116.0;
        double fx = fy + a / 500.0;
        double fz = fy - b / 200.0;
        double x = 0.95047 * labFinv(fx);
        double y = labFinv(fy);
        double z = 1.08883 * labFinv(fz);
        double r = x * 3.2404542 + y * -1.5371385 + z * -0.4985314;
        double g = x * -0.9692660 + y * 1.8760108 + z * 0.0415560;
        double bb = x * 0.0556434 + y * -0.2040259 + z * 1.0572252;
        return new double[]{linearToSrgb(r), linearToSrgb(g), linearToSrgb(bb)};
    }

    private static double labFinv(double t) {
        double t3 = t * t * t;
        return t3 > 0.008856 ? t3 : (t - 16.0 / 116.0) / 7.787;
    }
}
