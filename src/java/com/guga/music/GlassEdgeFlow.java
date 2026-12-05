package com.guga.music;

import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.os.Build;
import android.view.View;

/** 内部长列表可穿过玻璃的上下弧沿；中间不扭曲，也不重绘文字或改命中区域。 */
final class GlassEdgeFlow {
    private static final String CURVE =
            "uniform shader inputTex;\n" +
            "uniform float height; uniform float bevel; uniform float shift;\n" +
            "half4 main(float2 p) {\n" +
            "  float top = 1.0 - smoothstep(0.0, bevel, p.y);\n" +
            "  float bottom = 1.0 - smoothstep(0.0, bevel, height - p.y);\n" +
            "  return inputTex.eval(float2(p.x, clamp(p.y + shift * (top - bottom), 0.5, height - 0.5)));\n" +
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
            shader.setFloatUniform("shift", Math.min(4.0f * d, bevel * 0.50f));
            list.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "inputTex"));
            height = h;
        } catch (RuntimeException ignored) {
            broken = true;
            list.setRenderEffect(null);
        }
    }
}
