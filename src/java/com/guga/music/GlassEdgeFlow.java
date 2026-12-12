package com.guga.music;

import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.os.Build;
import android.view.View;

/** 内部长列表可穿过玻璃的上下弧沿；中间不扭曲，也不重绘文字或改命中区域。 */
final class GlassEdgeFlow {
    private static final String CURVE =
            "uniform shader inputTex;\n" +
            "uniform float height; uniform float bevel;\n" +
            GlassOptics.TRANSMISSION +
            "half4 main(float2 p) {\n" +
            "  float inset = min(p.y, height - p.y);\n" +
            "  if (inset >= bevel) return inputTex.eval(p);\n" +
            "  float rim = 1.0 - smoothstep(0.0, bevel, inset);\n" +
            "  float3 y = p.y + (p.y < height * 0.5 ? 1.0 : -1.0) * lensTravel(1.12 * rim, bevel * 0.97);\n" +
            "  y = clamp(y, 0.5, height - 0.5);\n" +
            "  half4 r = inputTex.eval(float2(p.x, y.r));\n" +
            "  half4 g = inputTex.eval(float2(p.x, y.g));\n" +
            "  half4 b = inputTex.eval(float2(p.x, y.b));\n" +
            "  return half4(r.r, g.g, b.b, max(r.a, max(g.a, b.a)));\n" +
            "}\n";

    private final View list;
    private boolean enabled;
    private boolean broken;
    private int height;
    private RuntimeShader shader;

    GlassEdgeFlow(View list) {
        this.list = list;
        list.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> refresh());
    }

    void setEnabled(boolean requested) {
        if (Build.VERSION.SDK_INT < 33 || broken) return;
        if (requested == enabled) return;
        enabled = requested;
        if (enabled) refresh();
        else {
            height = 0;
            list.setRenderEffect(null);
        }
    }

    boolean isApplied() { return enabled && height > 0 && !broken; }

    private void refresh() {
        if (Build.VERSION.SDK_INT < 33 || !enabled || broken) return;
        int h = list.getHeight();
        if (h <= 1 || height == h) return;
        float d = list.getResources().getDisplayMetrics().density;
        try {
            if (shader == null) shader = new RuntimeShader(CURVE);
            float bevel = Math.min(13f * d, h * 0.15f);
            shader.setFloatUniform("height", (float) h);
            shader.setFloatUniform("bevel", bevel);
            list.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "inputTex"));
            height = h;
        } catch (RuntimeException ignored) {
            broken = true;
            list.setRenderEffect(null);
        }
    }
}
