package com.garickbox.igruxa2.tv

import android.opengl.GLES11Ext
import android.opengl.GLES20
import org.webrtc.GlShader
import org.webrtc.GlUtil
import org.webrtc.RendererCommon

class TvShaderState(
    @Volatile var mode: TvShaderMode = TvShaderMode.OFF,
    @Volatile var strength: TvShaderStrength = TvShaderStrength.MED,
)

class TvShaderDrawer(
    private val state: TvShaderState,
) : RendererCommon.GlDrawer {

    private enum class Kind { OES, RGB, YUV }

    private class Program(
        val shader: GlShader,
        val texMatrixLoc: Int,
        val modeLoc: Int,
        val strengthLoc: Int,
        val texelLoc: Int,
    )

    private var activeKind: Kind? = null
    private var activeProgram: Program? = null

    override fun drawOes(
        oesTextureId: Int,
        texMatrix: FloatArray,
        frameWidth: Int,
        frameHeight: Int,
        viewportX: Int,
        viewportY: Int,
        viewportWidth: Int,
        viewportHeight: Int,
    ) {
        prepareShader(Kind.OES, texMatrix, frameWidth, frameHeight)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glViewport(viewportX, viewportY, viewportWidth, viewportHeight)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    override fun drawRgb(
        textureId: Int,
        texMatrix: FloatArray,
        frameWidth: Int,
        frameHeight: Int,
        viewportX: Int,
        viewportY: Int,
        viewportWidth: Int,
        viewportHeight: Int,
    ) {
        prepareShader(Kind.RGB, texMatrix, frameWidth, frameHeight)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glViewport(viewportX, viewportY, viewportWidth, viewportHeight)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    override fun drawYuv(
        yuvTextures: IntArray,
        texMatrix: FloatArray,
        frameWidth: Int,
        frameHeight: Int,
        viewportX: Int,
        viewportY: Int,
        viewportWidth: Int,
        viewportHeight: Int,
    ) {
        prepareShader(Kind.YUV, texMatrix, frameWidth, frameHeight)
        for (i in 0 until 3) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, yuvTextures[i])
        }
        GLES20.glViewport(viewportX, viewportY, viewportWidth, viewportHeight)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        for (i in 0 until 3) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }
    }

    override fun release() {
        activeProgram?.shader?.release()
        activeProgram = null
        activeKind = null
    }

    private fun prepareShader(
        kind: Kind,
        texMatrix: FloatArray,
        frameWidth: Int,
        frameHeight: Int,
    ) {
        var prog = activeProgram
        if (prog == null || activeKind != kind) {
            prog?.shader?.release()
            val shader = GlShader(VERTEX_SHADER, buildFragmentShader(kind))
            shader.useProgram()
            if (kind == Kind.YUV) {
                GLES20.glUniform1i(shader.getUniformLocation("y_tex"), 0)
                GLES20.glUniform1i(shader.getUniformLocation("u_tex"), 1)
                GLES20.glUniform1i(shader.getUniformLocation("v_tex"), 2)
            } else {
                GLES20.glUniform1i(shader.getUniformLocation("tex"), 0)
            }
            shader.setVertexAttribArray("in_pos", 2, FULL_RECTANGLE_BUFFER)
            shader.setVertexAttribArray("in_tc", 2, FULL_RECTANGLE_TEXTURE_BUFFER)
            prog = Program(
                shader = shader,
                texMatrixLoc = shader.getUniformLocation("tex_mat"),
                modeLoc = shader.getUniformLocation("u_mode"),
                strengthLoc = shader.getUniformLocation("u_strength"),
                texelLoc = shader.getUniformLocation("u_texel"),
            )
            activeProgram = prog
            activeKind = kind
            GlUtil.checkNoGLES2Error("TvShaderDrawer init")
        } else {
            prog.shader.useProgram()
        }
        val w = frameWidth.coerceAtLeast(1).toFloat()
        val h = frameHeight.coerceAtLeast(1).toFloat()
        GLES20.glUniformMatrix4fv(prog.texMatrixLoc, 1, false, texMatrix, 0)
        GLES20.glUniform1f(prog.modeLoc, state.mode.glMode)
        GLES20.glUniform1f(prog.strengthLoc, state.strength.value)
        GLES20.glUniform2f(prog.texelLoc, 1f / w, 1f / h)
    }

    companion object {
        private val FULL_RECTANGLE_BUFFER = GlUtil.createFloatBuffer(
            floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f),
        )
        private val FULL_RECTANGLE_TEXTURE_BUFFER = GlUtil.createFloatBuffer(
            floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f),
        )

        private const val VERTEX_SHADER =
            "varying vec2 tc;\n" +
                "attribute vec4 in_pos;\n" +
                "attribute vec4 in_tc;\n" +
                "uniform mat4 tex_mat;\n" +
                "void main() {\n" +
                "  gl_Position = in_pos;\n" +
                "  tc = (tex_mat * in_tc).xy;\n" +
                "}\n"

        private const val COMMON_BODY =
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
                "  vec3 n = tvSample(p + vec2(0.0, -u_texel.y)).rgb;\n" +
                "  vec3 s = tvSample(p + vec2(0.0, u_texel.y)).rgb;\n" +
                "  vec3 e = tvSample(p + vec2(u_texel.x, 0.0)).rgb;\n" +
                "  vec3 w = tvSample(p + vec2(-u_texel.x, 0.0)).rgb;\n" +
                "  vec3 mn = min(c, min(min(n, s), min(e, w)));\n" +
                "  vec3 mx = max(c, max(max(n, s), max(e, w)));\n" +
                "  vec3 amp = clamp(min(mn, 1.0 - mx) / max(mx, vec3(0.001)), 0.0, 1.0);\n" +
                "  float wt = -0.18 * k * (0.5 + amp.g * 0.5);\n" +
                "  vec3 sharp = (c + (n + s + e + w) * wt) / (1.0 + 4.0 * wt);\n" +
                "  return clamp(sharp, 0.0, 1.0);\n" +
                "}\n" +
                "void main() {\n" +
                "  vec4 src = tvSample(tc);\n" +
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

        private fun buildFragmentShader(kind: Kind): String = when (kind) {
            Kind.OES ->
                "#extension GL_OES_EGL_image_external : require\n" +
                    "precision mediump float;\n" +
                    "varying vec2 tc;\n" +
                    "uniform samplerExternalOES tex;\n" +
                    "vec4 tvSample(vec2 p) { return texture2D(tex, p); }\n" +
                    COMMON_BODY
            Kind.RGB ->
                "precision mediump float;\n" +
                    "varying vec2 tc;\n" +
                    "uniform sampler2D tex;\n" +
                    "vec4 tvSample(vec2 p) { return texture2D(tex, p); }\n" +
                    COMMON_BODY
            Kind.YUV ->
                "precision mediump float;\n" +
                    "varying vec2 tc;\n" +
                    "uniform sampler2D y_tex;\n" +
                    "uniform sampler2D u_tex;\n" +
                    "uniform sampler2D v_tex;\n" +
                    "vec4 tvSample(vec2 p) {\n" +
                    "  float y = texture2D(y_tex, p).r * 1.16438;\n" +
                    "  float u = texture2D(u_tex, p).r;\n" +
                    "  float v = texture2D(v_tex, p).r;\n" +
                    "  return vec4(\n" +
                    "    y + 1.59603 * v - 0.874202,\n" +
                    "    y - 0.391762 * u - 0.812968 * v + 0.531668,\n" +
                    "    y + 2.01723 * u - 1.08563,\n" +
                    "    1.0\n" +
                    "  );\n" +
                    "}\n" +
                    COMMON_BODY
        }
    }
}
