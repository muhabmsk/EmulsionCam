package com.emulsioncam.render

import android.opengl.GLES11Ext
import android.opengl.GLES30

/** Isolates very bright sources and blurs them widely. Create and use on a GL thread. */
class Halation(external: Boolean) {
    private val target =
        if (external) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D
    private val extract = program(
        (if (external) "#extension GL_OES_EGL_image_external_essl3 : require\n" else "") + """
        precision highp float;
        uniform ${if (external) "samplerExternalOES" else "sampler2D"} uSource;
        uniform vec2 uStep;
        in vec2 uv;
        out vec4 color;
        void main() {
            float sum = 0.0;
            for (int x = 0; x < 4; x++) for (int y = 0; y < 4; y++) {
                vec2 offset = (vec2(x, y) - 1.5) * 0.25 * uStep;
                vec3 c = texture(uSource, uv + offset).rgb;
                sum += smoothstep(0.88, 0.99, dot(c, vec3(0.2126, 0.7152, 0.0722)));
            }
            color = vec4(sum / 16.0);
        }""")
    private val blur = program("""
        precision highp float;
        uniform sampler2D uSource;
        uniform vec2 uStep;
        in vec2 uv;
        out vec4 color;
        void main() {
            float sum = 0.0;
            float total = 0.0;
            for (int i = -6; i <= 6; i++) {
                float w = exp(-float(i * i) / 18.0);
                sum += texture(uSource, uv + float(i) * uStep).r * w;
                total += w;
            }
            color = vec4(sum / total);
        }""")
    private val textures = IntArray(2)
    private val buffers = IntArray(2)

    fun render(source: Int, width: Int, height: Int): Int {
        if (textures[0] == 0) allocate(width, height)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        pass(extract, target, source, 0, 1f / width, 1f / height)
        // Two widths of separable blur give a soft falloff.
        for (spread in floatArrayOf(1f, 2f)) {
            pass(blur, GLES30.GL_TEXTURE_2D, textures[0], 1, spread / width, 0f)
            pass(blur, GLES30.GL_TEXTURE_2D, textures[1], 0, 0f, spread / height)
        }
        return textures[0]
    }

    private fun pass(program: Int, type: Int, input: Int, output: Int, x: Float, y: Float) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, buffers[output])
        GLES30.glUseProgram(program)
        GLES30.glBindTexture(type, input)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uSource"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uStep"), x, y)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun allocate(width: Int, height: Int) {
        GLES30.glGenTextures(2, textures, 0)
        GLES30.glGenFramebuffers(2, buffers, 0)
        for (i in 0..1) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textures[i])
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            listOf(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER).forEach {
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, it, GLES30.GL_LINEAR)
            }
            listOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T).forEach {
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, it, GLES30.GL_CLAMP_TO_EDGE)
            }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, buffers[i])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, textures[i], 0)
        }
    }

    private fun program(fragment: String): Int {
        val vertex = """#version 300 es
            out vec2 uv;
            void main() {
                uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
            }"""
        val id = GLES30.glCreateProgram()
        listOf(
            GLES30.GL_VERTEX_SHADER to vertex,
            GLES30.GL_FRAGMENT_SHADER to "#version 300 es\n$fragment",
        ).forEach { (type, source) ->
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { GLES30.glGetShaderInfoLog(shader) }
            GLES30.glAttachShader(id, shader)
        }
        GLES30.glLinkProgram(id)
        return id
    }
}
