package com.skypilot.agent.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush

class FluidOrbHandle internal constructor(
    internal val shaderObj: Any,
    val brush: ShaderBrush
)

/**
 * Sculpted optical orb shader (Android 13+ / API 33+).
 *
 * The disc is computed in its own unit space (`p = (fragCoord - iCenter) / iRadius`), so lighting, rim
 * and highlight always sit on the visible sphere whatever its drawn radius (the 2.x shader normalised to
 * the whole canvas, which hid the rim). One RuntimeShader + ShaderBrush is allocated per orb and only its
 * uniforms change per frame.
 *
 * Optical model: pseudo-normal of a sphere lit from the top-left, 3-step body ramp (deep, primary, light),
 * two-octave warped internal flow whose strength follows audio energy, Fresnel rim in the secondary colour,
 * a sharp specular and a 1.5px anti-aliased edge.
 */
object AgslOrbShader {

    private const val ORB_AGSL = """
        uniform float2 iCenter;
        uniform float iRadius;
        uniform float iTime;
        uniform float iEnergy;
        uniform float3 iPrimary;
        uniform float3 iSecondary;
        uniform float3 iDeep;
        uniform float3 iLight;
        uniform float iPhaseMode;

        half4 main(float2 fragCoord) {
            float2 p = (fragCoord - iCenter) / iRadius;
            float r = length(p);
            if (r > 1.0) {
                return half4(0.0);
            }
            float z = sqrt(max(1.0 - r * r, 0.0));
            float3 n = float3(p.x, p.y, z);
            float3 L = normalize(float3(-0.45, -0.55, 0.70));
            float diff = max(dot(n, L), 0.0);

            float3 body = mix(iDeep, iPrimary, smoothstep(0.0, 0.75, diff));
            body = mix(body, iLight, smoothstep(0.80, 1.0, diff) * 0.55);

            // Phase tempo: 0 idle, 1 connecting, 2 listening, 3 thinking, 4 acting, 5 speaking, 6 error.
            float speed = iPhaseMode < 0.5 ? 0.0
                : (iPhaseMode < 1.5 ? 1.2
                : (iPhaseMode < 2.5 ? 1.0
                : (iPhaseMode < 3.5 ? 1.8
                : (iPhaseMode < 4.5 ? 2.2
                : (iPhaseMode < 5.5 ? 1.4 : 0.4)))));
            float t = iTime * speed;
            float2 q = p * 2.2;
            float f1 = sin(q.x * 2.1 + t + sin(q.y * 1.7 - t * 0.6) * 1.3);
            float f2 = sin(q.y * 2.6 - t * 0.8 + sin(q.x * 1.9 + t * 0.5) * 1.1);
            float flow = (f1 * 0.55 + f2 * 0.45) * 0.5 + 0.5;
            // Subsurface: the flow glows mostly in the lower hemisphere, away from the light.
            float flowAmount = (0.10 + iEnergy * 0.30) * smoothstep(-0.4, 0.9, p.y + 0.2);
            body = mix(body, iSecondary, flow * flowAmount);

            float fresnel = pow(1.0 - z, 3.0);
            body += iSecondary * fresnel * (0.55 + iEnergy * 0.45);

            float3 R = reflect(-L, n);
            float rv = max(R.z, 0.0);
            float spec = pow(rv, 48.0);
            float broad = pow(rv, 6.0) * 0.10;
            body += float3(spec * 0.85 + broad);

            float edge = smoothstep(1.0, 1.0 - 1.5 / iRadius, r);
            body = clamp(body, 0.0, 1.0);
            return half4(half3(body * edge), half(edge));
        }
    """

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun createFluidHandle(): FluidOrbHandle? {
        if (!isSupported()) return null
        return createFluidHandleApi33()
    }

    /** Updates uniforms in place and returns the cached brush, or null when the shader is unavailable. */
    fun updateFluidHandle(
        handle: FluidOrbHandle,
        centerX: Float,
        centerY: Float,
        radiusPx: Float,
        timeSec: Float,
        energy: Float,
        primary: Color,
        secondary: Color,
        deep: Color,
        light: Color,
        phaseMode: Int
    ): ShaderBrush? {
        if (!isSupported() || radiusPx <= 1f) return null
        return updateFluidHandleApi33(handle, centerX, centerY, radiusPx, timeSec, energy, primary, secondary, deep, light, phaseMode)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun createFluidHandleApi33(): FluidOrbHandle? = try {
        val shader = RuntimeShader(ORB_AGSL)
        FluidOrbHandle(shaderObj = shader, brush = ShaderBrush(shader))
    } catch (_: Throwable) {
        null
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun updateFluidHandleApi33(
        handle: FluidOrbHandle,
        centerX: Float,
        centerY: Float,
        radiusPx: Float,
        timeSec: Float,
        energy: Float,
        primary: Color,
        secondary: Color,
        deep: Color,
        light: Color,
        phaseMode: Int
    ): ShaderBrush? = try {
        val shader = handle.shaderObj as? RuntimeShader ?: return null
        shader.setFloatUniform("iCenter", centerX, centerY)
        shader.setFloatUniform("iRadius", radiusPx)
        shader.setFloatUniform("iTime", timeSec)
        shader.setFloatUniform("iEnergy", energy.coerceIn(0f, 1f))
        shader.setFloatUniform("iPrimary", primary.red, primary.green, primary.blue)
        shader.setFloatUniform("iSecondary", secondary.red, secondary.green, secondary.blue)
        shader.setFloatUniform("iDeep", deep.red, deep.green, deep.blue)
        shader.setFloatUniform("iLight", light.red, light.green, light.blue)
        shader.setFloatUniform("iPhaseMode", phaseMode.toFloat())
        handle.brush
    } catch (_: Throwable) {
        null
    }
}
