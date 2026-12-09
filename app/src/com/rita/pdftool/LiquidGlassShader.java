package com.rita.pdftool;

import android.graphics.Color;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.Window;

/**
 * Android 13+ (API 33+) 原生 AGSL GPU 液态玻璃着色器与背景折射滤镜。
 *
 * <p>严格遵守 minSdk 24 守卫：不导入 API > 24 的类，仅在 {@code Build.VERSION.SDK_INT >= 33/31}
 * 分支内按全限定名延迟加载；任何机型或驱动编译异常都会静默回退到 {@link LiquidGlass} 的
 * Canvas 晶透绘制路径，不崩溃、不留白块。
 */
final class LiquidGlassShader {
    private LiquidGlassShader() { }

    /**
     * 圆角液态玻璃表面 AGSL 着色器（纤薄水晶光学模型）：
     * <ul>
     *   <li>内部保持均匀清澈、无断层的柔和晶透渐变，彻底避免宽雾带产生的“内嵌方框”伪影；</li>
     *   <li>仅在贴近圆角外缘 1.5–4dp 的极薄弯月面区施加锐利天光高光、细腻微色散与右下回弹光；</li>
     *   <li>触摸时在落点产生柔和焦散微光，静止时零开销。</li>
     * </ul>
     */
    private static final String SURFACE_AGSL =
            "uniform float2 uSize;\n"
            + "uniform float uRadius;\n"
            + "uniform float uRimWidth;\n"
            + "uniform float4 uTintTop;\n"
            + "uniform float4 uTintBottom;\n"
            + "uniform float4 uAccent;\n"
            + "uniform float2 uHotspot;\n"
            + "uniform float uHotspotStrength;\n"
            + "uniform float uDark;\n"
            + "uniform float uRefraction;\n"
            + "float sdRoundRect(float2 p, float2 b, float r) {\n"
            + "    float2 q = abs(p) - b + float2(r);\n"
            + "    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n"
            + "}\n"
            + "half4 main(float2 fragCoord) {\n"
            + "    float2 halfSize = max(uSize * 0.5, float2(1.0));\n"
            + "    float r = min(uRadius, min(halfSize.x, halfSize.y));\n"
            + "    float2 p = fragCoord - halfSize;\n"
            + "    float d = sdRoundRect(p, halfSize, r);\n"
            + "    float aa = clamp(1.0 - smoothstep(-0.75, 0.75, d), 0.0, 1.0);\n"
            + "    if (aa <= 0.001) return half4(0.0);\n"
            + "    float2 uv = fragCoord / max(uSize, float2(1.0));\n"
            + "    float edgePx = max(-d, 0.0);\n"
            + "    float rimBand = max(uRimWidth, 3.0);\n"
            + "    float rim = exp(-edgePx / (rimBand * 0.42));\n"
            + "    float2 eps = float2(1.0, 0.0);\n"
            + "    float2 grad = float2(\n"
            + "        sdRoundRect(p + eps.xy, halfSize, r) - sdRoundRect(p - eps.xy, halfSize, r),\n"
            + "        sdRoundRect(p + eps.yx, halfSize, r) - sdRoundRect(p - eps.yx, halfSize, r)\n"
            + "    );\n"
            + "    float2 n2 = grad / max(length(grad), 0.0001);\n"
            + "    float topLight = clamp(-n2.y * 0.75 - n2.x * 0.32 + 0.35, 0.0, 1.0);\n"
            + "    float bottomBounce = clamp(n2.y * 0.72 + n2.x * 0.25 + 0.12, 0.0, 1.0);\n"
            + "    float4 base = mix(uTintTop, uTintBottom, smoothstep(0.0, 1.0, uv.y));\n"
            + "    float3 specColor = float3(1.0) * (rim * topLight * mix(0.32, 0.20, uDark) * uRefraction);\n"
            + "    float3 dispersion = float3(\n"
            + "        max(0.0, -n2.x) * 0.10,\n"
            + "        0.02,\n"
            + "        max(0.0, n2.x) * 0.12 + max(0.0, -n2.y) * 0.06\n"
            + "    ) * rim * uRefraction;\n"
            + "    float3 bounceColor = mix(float3(0.95, 0.98, 1.0), uAccent.rgb, 0.45) * (rim * bottomBounce * mix(0.14, 0.16, uDark));\n"
            + "    float distHot = length(fragCoord - uHotspot) / max(min(uSize.x, uSize.y) * 0.85, 24.0);\n"
            + "    float caustic = exp(-distHot * distHot * 2.6) * uHotspotStrength;\n"
            + "    float3 causticRgb = mix(float3(1.0), uAccent.rgb, 0.25) * caustic * mix(0.24, 0.20, uDark);\n"
            + "    float hairline = 1.0 - smoothstep(0.0, 2.2, edgePx);\n"
            + "    float3 edgeColor = mix(float3(1.0, 1.0, 1.0), mix(float3(0.86, 0.93, 1.0), uAccent.rgb, 0.22), uDark);\n"
            + "    float edgeStrength = hairline * (mix(0.45, 0.22, uDark) + mix(0.50, 0.34, uDark) * topLight);\n"
            + "    float3 rgb = clamp(base.rgb + specColor + dispersion + bounceColor + causticRgb + edgeColor * edgeStrength, 0.0, 1.0);\n"
            + "    float alpha = clamp(base.a + hairline * mix(0.28, 0.24, uDark) + rim * 0.06 + caustic * 0.08, 0.0, 0.96) * aa;\n"
            + "    return half4(rgb * alpha, alpha);\n"
            + "}\n";

    /**
     * 背景实时光学折射 AGSL 着色器（通过 RenderEffect 链接在模糊后的背景内容之上）：
     * 针对给定屏幕矩形透镜区域（如悬浮底栏、滑动透镜），沿圆角弯月面法线偏移 UV 并引入轻微三色色散，
     * 使滚过底栏背后的卡片、封面与文字在边缘呈现真实液态弯曲。
     */
    private static final String BACKDROP_LENS_AGSL =
            "uniform shader content;\n"
            + "uniform float4 uLensRect;\n"
            + "uniform float uRadius;\n"
            + "uniform float uRefractPx;\n"
            + "uniform float uDispersionPx;\n"
            + "uniform float uBlurMix;\n"
            + "float sdRoundRect(float2 p, float2 b, float r) {\n"
            + "    float2 q = abs(p) - b + float2(r);\n"
            + "    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n"
            + "}\n"
            + "half4 main(float2 fragCoord) {\n"
            + "    float2 bMin = uLensRect.xy;\n"
            + "    float2 bMax = uLensRect.zw;\n"
            + "    float2 size = bMax - bMin;\n"
            + "    if (size.x <= 2.0 || size.y <= 2.0) return content.eval(fragCoord);\n"
            + "    float2 center = (bMin + bMax) * 0.5;\n"
            + "    float2 halfSize = size * 0.5;\n"
            + "    float r = min(uRadius, min(halfSize.x, halfSize.y));\n"
            + "    float2 p = fragCoord - center;\n"
            + "    float d = sdRoundRect(p, halfSize, r);\n"
            + "    if (d >= 1.5) return content.eval(fragCoord);\n"
            + "    float inside = clamp(1.0 - smoothstep(-1.0, 1.0, d), 0.0, 1.0);\n"
            + "    float rimBand = max(14.0, min(halfSize.x, halfSize.y) * 0.55);\n"
            + "    float rim = pow(clamp(1.0 - (-d / rimBand), 0.0, 1.0), 1.9);\n"
            + "    float2 eps = float2(1.5, 0.0);\n"
            + "    float2 grad = float2(\n"
            + "        sdRoundRect(p + eps.xy, halfSize, r) - sdRoundRect(p - eps.xy, halfSize, r),\n"
            + "        sdRoundRect(p + eps.yx, halfSize, r) - sdRoundRect(p - eps.yx, halfSize, r)\n"
            + "    );\n"
            + "    float2 n = grad / max(length(grad), 0.0001);\n"
            + "    float2 disp = -n * (rim * uRefractPx);\n"
            + "    float2 zoom = -p * (0.032 * (1.0 - rim) * uBlurMix);\n"
            + "    float2 basePos = fragCoord + disp + zoom;\n"
            + "    float2 ca = n * (rim * uDispersionPx);\n"
            + "    half4 cR = content.eval(basePos + ca);\n"
            + "    half4 cG = content.eval(basePos);\n"
            + "    half4 cB = content.eval(basePos - ca);\n"
            + "    half4 blurTap = (content.eval(basePos + float2(4.0, 3.0)) + content.eval(basePos + float2(-4.0, 3.0))\n"
            + "        + content.eval(basePos + float2(4.0, -3.0)) + content.eval(basePos + float2(-4.0, -3.0))) * 0.25;\n"
            + "    half4 caColor = half4(min(cR.r, cG.a), cG.g, min(cB.b, cG.a), cG.a);\n"
            + "    half4 refracted = mix(caColor, blurTap, half(uBlurMix * 0.52));\n"
            + "    half4 orig = content.eval(fragCoord);\n"
            + "    return mix(orig, refracted, half(inside));\n"
            + "}\n";

    private static volatile boolean surfaceFailed;
    private static volatile boolean backdropFailed;

    static boolean supported() {
        return Build.VERSION.SDK_INT >= 33 && !surfaceFailed;
    }

    /**
     * 为指定尺寸与光学参数创建或更新一个 GPU AGSL 液态玻璃表面 Shader。
     * API < 33 或编译失败时返回 null，由调用方优雅回退到 Canvas 渲染。
     */
    static Shader surfaceShader(Object existing, float w, float h, float radiusPx, float rimWidthPx,
                                int tintTop, int tintBottom, int accent,
                                float hotX, float hotY, float hotStrength,
                                boolean dark, float refraction) {
        if (Build.VERSION.SDK_INT < 33 || surfaceFailed || w <= 1f || h <= 1f) return null;
        try {
            // api-guard: 33
            android.graphics.RuntimeShader shader = existing instanceof android.graphics.RuntimeShader
                    ? (android.graphics.RuntimeShader) existing
                    : new android.graphics.RuntimeShader(SURFACE_AGSL);
            // api-guard: 33
            shader.setFloatUniform("uSize", w, h);
            shader.setFloatUniform("uRadius", Math.max(0f, radiusPx));
            shader.setFloatUniform("uRimWidth", Math.max(4f, rimWidthPx));
            setColorUniform(shader, "uTintTop", tintTop);
            setColorUniform(shader, "uTintBottom", tintBottom);
            setColorUniform(shader, "uAccent", accent);
            // api-guard: 33
            shader.setFloatUniform("uHotspot", hotX, hotY);
            shader.setFloatUniform("uHotspotStrength", hotStrength);
            shader.setFloatUniform("uDark", dark ? 1f : 0f);
            shader.setFloatUniform("uRefraction", refraction);
            return shader;
        } catch (Throwable t) {
            surfaceFailed = true;
            return null;
        }
    }

    private static void setColorUniform(Object shaderObj, String name, int argb) {
        if (Build.VERSION.SDK_INT < 33) return;
        // api-guard: 33
        android.graphics.RuntimeShader shader = (android.graphics.RuntimeShader) shaderObj;
        float a = Color.alpha(argb) / 255f;
        float r = Color.red(argb) / 255f;
        float g = Color.green(argb) / 255f;
        float b = Color.blue(argb) / 255f;
        // api-guard: 33
        shader.setFloatUniform(name, r, g, b, a);
    }

    /**
     * 在 API 33+ 上为承载背景内容的 View 施加局部透镜折射 RenderEffect（例如让滚动列表经过悬浮底栏下方时产生真实折射）。
     * 传 {@code w <= 0 || h <= 0} 时立即清除 RenderEffect，确保静止或切回旧预设时零开销。
     */
    static void applyBackdropLens(View backdropView, float left, float top, float right, float bottom,
                                  float radiusPx, float refractPx, float dispersionPx, float blurMix) {
        if (backdropView == null || Build.VERSION.SDK_INT < 33 || backdropFailed) return;
        try {
            if (right - left <= 2f || bottom - top <= 2f) {
                // api-guard: 31
                backdropView.setRenderEffect(null);
                return;
            }
            // api-guard: 33
            android.graphics.RuntimeShader shader = new android.graphics.RuntimeShader(BACKDROP_LENS_AGSL);
            shader.setFloatUniform("uLensRect", left, top, right, bottom);
            shader.setFloatUniform("uRadius", Math.max(0f, radiusPx));
            shader.setFloatUniform("uRefractPx", refractPx);
            shader.setFloatUniform("uDispersionPx", dispersionPx);
            shader.setFloatUniform("uBlurMix", blurMix);
            // api-guard: 33
            android.graphics.RenderEffect effect =
                    android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content");
            // api-guard: 31
            backdropView.setRenderEffect(effect);
        } catch (Throwable t) {
            backdropFailed = true;
            clearRenderEffect(backdropView);
        }
    }

    static void clearRenderEffect(View view) {
        if (view == null || Build.VERSION.SDK_INT < 31) return;
        try {
            // api-guard: 31
            view.setRenderEffect(null);
        } catch (Throwable ignored) { }
    }

    /** API 31+ 对弹窗启用系统级窗口背后模糊（受设备支持情况自动回退，不支持时无副作用）。 */
    static void applyDialogBackdropBlur(Window window, int blurRadiusPx) {
        if (window == null || Build.VERSION.SDK_INT < 31 || blurRadiusPx <= 0) return;
        try {
            // api-guard: 31
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            // api-guard: 31
            window.setBackgroundBlurRadius(blurRadiusPx);
        } catch (Throwable ignored) { }
    }
}
