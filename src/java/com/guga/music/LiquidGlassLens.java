package com.guga.music;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.view.View;

/** Live rounded glass on API 33+. The host's foreground is drawn after this pass. */
final class LiquidGlassLens {

    // Backdrop architecture and earlier rounded-lens approach derived from
    // QWEA0/Liquid-Glass-Android (MIT); see docs/glass-optics.md.
    private static final String LENS =
            "uniform shader content;\n" +
            "uniform float2 size, sampleLo, sampleHi;\n" +
            "uniform float margin, radius, bevel, depth, density, tintAmount;\n" +
            "uniform float3 surface, accent; uniform float selected;\n" +
            GlassOptics.TRANSMISSION +
            "half4 main(float2 coord) {\n" +
            "  float2 p = coord - margin;\n" +
            "  if (p.x < 0.0 || p.y < 0.0 || p.x > size.x || p.y > size.y) return half4(0.0);\n" +
            // Analytic outward normal of the rounded-box SDF: only needed in the bevel.
            "  float2 centered = p - size * 0.5;\n" +
            "  float2 q = abs(centered) - size * 0.5 + radius;\n" +
            "  float2 corner = max(q, float2(0.0));\n" +
            "  float len = length(corner);\n" +
            "  float d = len + min(max(q.x, q.y), 0.0) - radius;\n" +
            "  float coverage = clamp(0.5 - d, 0.0, 1.0);\n" +
            "  if (coverage <= 0.0) return half4(0.0);\n" +
            "  float3 rgb; float reflection = 0.0;\n" +
            "  float inset = max(0.0, -d);\n" +
            "  if (inset < bevel) {\n" +
            "    float2 face = len > 0.001 ? corner / max(len, 0.001) :\n" +
            "        (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));\n" +
            "    float2 n = face * sign(centered);\n" +
            "    float rim = 1.0 - smoothstep(0.0, bevel, inset);\n" +
            "    float slope = 1.12 * rim;\n" +
            "    float3 travel = lensTravel(slope, depth);\n" +
            "    float2 r = clamp(coord - n * travel.r, sampleLo, sampleHi);\n" +
            "    float2 g = clamp(coord - n * travel.g, sampleLo, sampleHi);\n" +
            "    float2 b = clamp(coord - n * travel.b, sampleLo, sampleHi);\n" +
            "    half4 cr = content.eval(r), cg = content.eval(g), cb = content.eval(b);\n" +
            "    rgb = float3(cr.r, cg.g, cb.b) + surface * (1.0 - float3(cr.a, cg.a, cb.a));\n" +
            // Grazing reflection with broad lobes and a soft inside crest, never a white stroke.
            "    float f = dot(n, float2(-0.40, -0.9165));\n" +
            "    float across = p.x / size.x;\n" +
            "    float lobe = max(f, 0.0) * mix(1.0, 0.38, across)\n" +
            "               + max(-f, 0.0) * mix(0.31, 0.77, across);\n" +
            "    float band = inset / min(1.45 * density, bevel * 0.36);\n" +
            "    float crest = smoothstep(-0.5, 0.75, band) * (1.0 - smoothstep(0.95, 2.8, band));\n" +
            "    reflection = crest * (0.087 + 0.27 * lobe + 0.073 * abs(n.y));\n" +
            "  } else {\n" +
            "    half4 original = content.eval(coord);\n" +
            "    rgb = original.rgb + surface * (1.0 - original.a);\n" +
            "  }\n" +
            "  float luma = dot(rgb, float3(0.2126, 0.7152, 0.0722));\n" +
            "  float contrast = smoothstep(0.44, 0.98, luma) * 0.23;\n" +
            "  rgb = mix(rgb, surface, tintAmount + contrast * (1.0 - tintAmount));\n" +
            "  rgb = mix(rgb, accent, selected);\n" +
            "  rgb += reflection * max(float3(0.89, 0.94, 0.99) - rgb, float3(0.0));\n" +
            "  return half4(half3(clamp(rgb, 0.0, 1.0) * coverage), half(coverage));\n" +
            "}\n";

    private final RenderNode node = new RenderNode("ApolloGlassLens");
    private final BackdropCapture capture = new BackdropCapture();
    private final int[] location = new int[2], parentLocation = new int[2];
    private final float corner, bevel, density, frost;
    private final int surface;
    private RuntimeShader shader;
    private int width, height, margin, clarity = -1, tint;
    private boolean dirty = true;

    LiquidGlassLens(float cornerDp, float bevelDp, float density, float frost, int surface) {
        this.corner = cornerDp * density;
        this.bevel = bevelDp * density;
        this.density = density;
        this.frost = frost;
        this.surface = surface;
    }

    void setTint(int argb) {
        if (tint != argb) {
            tint = argb;
            dirty = true;
        }
    }

    boolean prepare() {
        try {
            shader = new RuntimeShader(LENS);
            return true;
        } catch (RuntimeException e) {
            android.util.Log.w("ApolloGlass", "AGSL unavailable; falling back", e);
            return false;
        }
    }

    boolean draw(Canvas canvas, View host, View source, int level) {
        int w = host.getWidth(), h = host.getHeight();
        if (source == null || w < 2 || h < 2 || shader == null) return false;

        if (dirty || w != width || h != height || level != clarity) {
            width = w;
            height = h;
            clarity = level;
            float transmission = level / 100f;
            float haze = 1f - transmission;
            float blur = (0.15f + 5.4f * haze * haze + frost * (0.16f + 2.2f * haze)) * density;
            // Skip the blur pass at the clear end; tint and refraction are independent.
            margin = blur > 0.40f * density ? (int)Math.ceil(blur * 2.6f + density) : 0;
            node.setPosition(-margin, -margin, w + margin, h + margin);
            node.setRenderEffect(buildEffect(blur, haze));
            dirty = false;
        }

        host.getLocationOnScreen(location);
        source.getLocationOnScreen(parentLocation);
        Canvas recording = node.beginRecording(w + 2 * margin, h + 2 * margin);
        try {
            recording.translate(margin + parentLocation[0] - location[0],
                    margin + parentLocation[1] - location[1]);
            capture.draw(recording, source, host);
        } finally {
            node.endRecording();
        }
        canvas.drawRenderNode(node);
        return true;
    }

    private RenderEffect buildEffect(float blur, float haze) {
        RuntimeShader sh = shader;
        float shortSide = Math.min(width, height);
        float band = Math.min(bevel, shortSide * 0.27f);
        sh.setFloatUniform("margin", (float)margin);
        sh.setFloatUniform("density", density);
        sh.setFloatUniform("size", (float)width, (float)height);
        sh.setFloatUniform("sampleLo", margin + 0.5f, margin + 0.5f);
        sh.setFloatUniform("sampleHi", margin + width - 0.5f, margin + height - 0.5f);
        sh.setFloatUniform("radius", Math.min(corner, shortSide * 0.5f));
        sh.setFloatUniform("bevel", band);
        sh.setFloatUniform("depth", band * 1.31f);
        sh.setFloatUniform("tintAmount", 0.022f + 0.55f * haze * haze + frost * (0.045f + haze * 0.16f));
        sh.setFloatUniform("selected", 0.74f * (Color.alpha(tint) / 255f));
        setRgb(sh, "surface", surface);
        setRgb(sh, "accent", tint);
        RenderEffect effect = RenderEffect.createRuntimeShaderEffect(sh, "content");
        return margin == 0 ? effect : RenderEffect.createChainEffect(effect,
                RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP));
    }

    private static void setRgb(RuntimeShader shader, String name, int color) {
        shader.setFloatUniform(name, Color.red(color) / 255f,
                Color.green(color) / 255f, Color.blue(color) / 255f);
    }

    void release() {
        node.discardDisplayList();
        shader = null;
    }
}
