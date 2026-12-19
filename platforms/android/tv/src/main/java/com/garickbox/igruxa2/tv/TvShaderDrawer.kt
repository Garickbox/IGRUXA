package com.garickbox.igruxa2.tv

import android.opengl.GLES20
import org.webrtc.GlGenericDrawer
import org.webrtc.GlShader

class TvShaderState(
    @Volatile var mode: TvShaderMode = TvShaderMode.OFF,
    @Volatile var strength: TvShaderStrength = TvShaderStrength.MED,
)

class TvShaderDrawer(
    private val state: TvShaderState,
) : GlGenericDrawer(FRAGMENT_SHADER, TvShaderCallbacks(state)) {

    private class TvShaderCallbacks(
        private val state: TvShaderState,
    ) : ShaderCallbacks {
        private var modeLoc = -1
        private var strengthLoc = -1
        private var texelLoc = -1

        override fun onNewShader(shader: GlShader) {
            modeLoc = runCatching { shader.getUniformLocation("u_mode") }.getOrDefault(-1)
            strengthLoc = runCatching { shader.getUniformLocation("u_strength") }.getOrDefault(-1)
            texelLoc = runCatching { shader.getUniformLocation("u_texel") }.getOrDefault(-1)
        }

        override fun onPrepareShader(
            shader: GlShader,
            texMatrix: FloatArray,
            frameWidth: Int,
            frameHeight: Int,
            viewportWidth: Int,
            viewportHeight: Int,
        ) {
            val w = frameWidth.coerceAtLeast(1).toFloat()
            val h = frameHeight.coerceAtLeast(1).toFloat()
            if (modeLoc >= 0) GLES20.glUniform1f(modeLoc, state.mode.glMode)
            if (strengthLoc >= 0) GLES20.glUniform1f(strengthLoc, state.strength.value)
            if (texelLoc >= 0) GLES20.glUniform2f(texelLoc, 1f / w, 1f / h)
        }
    }

    companion object {
        // NOTE: WebRTC GlGenericDrawer prepends precision, varying vec2 tc, sampler, and replaces "sample(".
        // Keep all 3 uniforms referenced unconditionally so GLES2 never optimizes them away.
        private const val FRAGMENT_SHADER =
            "uniform float u_mode;\n" +
                "uniform float u_strength;\n" +
                "uniform vec2 u_texel;\n" +
                "vec3 tvHdrBoost(vec3 c, float k) {\n" +
                "  float luma = dot(c, vec3(0.299, 0.587, 0.114));\n" +
                "  vec3 lifted = pow(max(c, vec3(0.0)), vec3(mix(1.0, 0.90, k)));\n" +
                "  vec3 filmic = (lifted * (1.0 + 0.30 * k)) / (vec3(1.0) + lifted * (0.28 * k));\n" +
                "  vec3 sat = mix(vec3(luma), filmic, 1.0 + 0.28 * k);\n" +
                "  return clamp(sat, 0.0, 1.0);\n" +
                "}\n" +
                "vec3 tvCas(vec3 c, vec2 p, float k) {\n" +
                "  vec3 n = sample(p + vec2(0.0, -u_texel.y)).rgb;\n" +
                "  vec3 s = sample(p + vec2(0.0, u_texel.y)).rgb;\n" +
                "  vec3 e = sample(p + vec2(u_texel.x, 0.0)).rgb;\n" +
                "  vec3 w = sample(p + vec2(-u_texel.x, 0.0)).rgb;\n" +
                "  vec3 mn = min(c, min(min(n, s), min(e, w)));\n" +
                "  vec3 mx = max(c, max(max(n, s), max(e, w)));\n" +
                "  vec3 amp = clamp(min(mn, 1.0 - mx) / max(mx, vec3(0.001)), 0.0, 1.0);\n" +
                "  float weight = -0.18 * k;\n" +
                "  vec3 sharp = (c + (n + s + e + w) * (weight * (0.5 + amp.g * 0.5))) / (1.0 + 4.0 * weight * (0.5 + amp.g * 0.5));\n" +
                "  return clamp(sharp, 0.0, 1.0);\n" +
                "}\n" +
                "void main() {\n" +
                "  vec4 src = sample(tc);\n" +
                "  vec3 col = src.rgb;\n" +
                "  float k = clamp(u_strength, 0.0, 1.0);\n" +
                "  if (u_mode > 0.5 && u_mode < 1.5) {\n" +
                "    col = tvCas(col, tc, k);\n" +
                "  } else if (u_mode >= 1.5 && u_mode < 2.5) {\n" +
                "    col = tvHdrBoost(col, k);\n" +
                "  } else if (u_mode >= 2.5 && u_mode < 3.5) {\n" +
                "    col = tvHdrBoost(tvCas(col, tc, k), k);\n" +
                "  } else if (u_mode >= 3.5) {\n" +
                "    float yLines = sin(tc.y / max(u_texel.y, 0.0005) * 3.14159);\n" +
                "    float scan = mix(1.0, 0.80 + 0.20 * yLines, k * 0.85);\n" +
                "    vec2 edge = tc * 2.0 - 1.0;\n" +
                "    float vig = 1.0 - dot(edge, edge) * 0.14 * k;\n" +
                "    col = clamp(col * scan * vig * (1.0 + 0.08 * k), 0.0, 1.0);\n" +
                "  }\n" +
                "  gl_FragColor = vec4(col, src.a);\n" +
                "}\n"
    }
}
