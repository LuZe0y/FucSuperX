package io.github.luze0y.fucsuperx;

import android.graphics.Color;
import android.graphics.RuntimeShader;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** 字形遮罩与背景由 vivo 的文字合成器提供。 */
final class NcTextGlassShader {
    private static final float STROKE_SCALE = 1.25f; // 预设的 4px → 5px
    // 预设 414 对应字形着色器原有的 UV 偏移和归一化距离。
    private static final float REFRACTION_INTENSITY_SCALE = 0.08f / 160f;
    private static final float REFRACTION_RANGE_SCALE = 0.70f / 56f;
    private static final String SOURCE = """
            uniform shader uContext;
            uniform shader uBackground;
            uniform shader sdfTex;
            uniform float2 texSize;
            uniform float2 sdfTexSize;
            uniform float2 uBackgroundSize;
            uniform float2 uContextSize;

            uniform float4 uTint;       // RGB, opacity
            uniform float4 uLight;      // RGB, intensity
            uniform float4 uStroke;     // width, saturation, primary and secondary weights
            uniform float4 uMaterial;   // refraction displacement, range, saturation, opacity
            uniform float2 uReveal;     // opacity multiplier (0..1), allow no-backdrop fallback (0 or 1)

            float3 ncBackdrop(float2 coord, float distance, float2 normal, float4 backdrop) {
                float backdropAlpha = max(backdrop.a, 0.00001);
                float3 base = backdrop.rgb / backdropAlpha;
                if (uMaterial.x <= 0.0 || uMaterial.y <= 0.0) return base;
                float epsilon = 2.0 / max(1.0, sdfTexSize.y);
                float edgeFade = 1.0 - smoothstep(0.0, epsilon, distance);
                float boundary = saturate((distance + uMaterial.y) / (epsilon + uMaterial.y)) * edgeFade;
                float bend = 1.0 - cos(boundary * 1.57079633);
                float2 offset = -normal * uMaterial.x * bend * edgeFade * texSize;
                float4 warped = uBackground.eval(coord + offset);

                // Panel alpha affects both samples. Match their coverage so refraction
                // follows the first visible frame and fades smoothly at texture edges.
                float coverage = saturate(warped.a / backdropAlpha);
                return base * (1.0 - coverage) + warped.rgb / max(backdropAlpha, warped.a);
            }

            float4 main(float2 coord) {
                float glyphAlpha = uContext.eval(coord).a * uMaterial.w * uReveal.x;
                if (glyphAlpha <= 0.0) return float4(0.0);

                float4 backdrop = uBackground.eval(coord);
                if (backdrop.a <= 0.0 && uReveal.y <= 0.0) return float4(0.0);

                float3 sdf = sdfTex.eval(coord).xyz;
                float distance = sdf.x / (16.0 * sqrt(2.0));
                float2 normal = sdf.yz / max(length(sdf.yz), 0.00001);

                // Keep the same tint and rim over the live scene while the recorder starts.
                float4 fill = float4(uTint.rgb * uTint.a, uTint.a);
                if (backdrop.a > 0.0) {
                    float3 color = ncBackdrop(coord, distance, normal, backdrop);
                    float gray = dot(color, float3(0.299, 0.587, 0.114));
                    color = saturate(mix(float3(gray), color, uMaterial.z));
                    color = mix(color, uTint.rgb, uTint.a);
                    fill = mix(fill, float4(color, 1.0), saturate(backdrop.a));
                }

                float edge = uStroke.x > 0.0 ? saturate(1.0 - abs(sdf.x) / uStroke.x) : 0.0;
                float facing = dot(normal, float2(-0.70710678, -0.70710678));
                float direction = max(0.0, facing) * uStroke.z + max(0.0, -facing) * uStroke.w;
                float rim = direction * edge * edge * uLight.a;
                float3 lightColor = uLight.rgb;
                if (fill.a > uTint.a) {
                    float3 base = fill.rgb / fill.a;
                    float mid = 0.5 * (min(base.r, min(base.g, base.b)) + max(base.r, max(base.g, base.b)));
                    lightColor = saturate(lightColor + (base - mid) * uStroke.y);
                }
                return (float4(lightColor * rim, rim) + fill * (1.0 - rim)) * glyphAlpha;
            }
            """;

    record Preset(int tintColor, float tintOpacity, int lightColor, float lightIntensity,
                  float lightWidth, float lightSaturation, float refractionIntensity, float refractionRange) {}
    private record Api(Method geometry, Field tintColor, Field tintOpacity, Field lightColor,
                       Field lightIntensity, Field lightWidth, Field lightSaturation,
                       Field refractionIntensity, Field refractionRange) {}
    private Api api;

    RuntimeShader create() {
        RuntimeShader shader = new RuntimeShader(SOURCE);
        setReveal(shader, 1f, true);
        return shader;
    }

    void setReveal(RuntimeShader shader, float alpha, boolean allowFallback) {
        shader.setFloatUniform("uReveal", Math.max(0f, Math.min(1f, alpha)), allowFallback ? 1f : 0f);
    }

    Preset readPreset(View view) throws ReflectiveOperationException {
        if (api == null) {
            Method geometry = View.class.getMethod("getBlurGeometry", int.class);
            Class<?> type = geometry.getReturnType();
            api = new Api(geometry, type.getField("mMaskColor_1"), type.getField("mMaskOpacity_1"),
                    type.getField("mLightColor"), type.getField("mLight1Intensity"),
                    type.getField("mLight1StrokeWidth"), type.getField("mLight1Saturation"),
                    type.getField("mRefractionIntensity"), type.getField("mRefractionRange"));
        }
        Object geometry = api.geometry().invoke(view, 0);
        if (geometry == null) throw new IllegalStateException("Missing vivo glyph material geometry");
        return new Preset(api.tintColor().getInt(geometry), api.tintOpacity().getFloat(geometry),
                api.lightColor().getInt(geometry), api.lightIntensity().getFloat(geometry),
                api.lightWidth().getFloat(geometry), api.lightSaturation().getFloat(geometry),
                api.refractionIntensity().getFloat(geometry), api.refractionRange().getFloat(geometry));
    }

    void configure(RuntimeShader shader, Preset preset, NcTextGlass.Options options, boolean night) {
        // 笔画比卡片窄，用较淡的染色保留通透感，并让首帧与背景就绪后的颜色一致。
        setColor(shader, "uTint", preset.tintColor(), preset.tintOpacity() * 0.25f * options.tint());
        setColor(shader, "uLight", preset.lightColor(), preset.lightIntensity() * options.light());
        // 两组高光的日夜亮度比例取自通知卡。
        shader.setFloatUniform("uStroke", preset.lightWidth() * STROKE_SCALE * options.lightWidth(),
                preset.lightSaturation(), night ? 10f / 65f : 1f, (night ? 6f : 25f) / 65f);
        shader.setFloatUniform("uMaterial",
                preset.refractionIntensity() * REFRACTION_INTENSITY_SCALE * options.refraction(),
                preset.refractionRange() * REFRACTION_RANGE_SCALE * options.refractionRange(),
                options.saturation(), options.opacity());
    }

    private static void setColor(RuntimeShader shader, String name, int color, float opacity) {
        shader.setFloatUniform(name, Color.red(color) / 255f, Color.green(color) / 255f,
                Color.blue(color) / 255f, Math.min(1f, opacity * (Color.alpha(color) / 255f)));
    }
}
