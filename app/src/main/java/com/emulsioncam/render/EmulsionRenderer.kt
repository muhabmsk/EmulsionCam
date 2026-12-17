package com.emulsioncam.render

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.view.Surface
import com.emulsioncam.shader.FilmEmulsionShader
import com.emulsioncam.ui.CameraSettings
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Shared by preview and capture so both get identical values. */
fun applyFilmUniforms(program: Int, s: CameraSettings, width: Int, height: Int, time: Float) {
    fun loc(name: String) = GLES30.glGetUniformLocation(program, name)
    GLES30.glUniform1i(loc("uGlow"), 1)
    GLES30.glUniform1f(loc("uTime"), time)
    GLES30.glUniform1i(loc("uStock"), s.stock)
    GLES30.glUniform1f(loc("uGrainSize"), 0.5f + 2f * s.grain)
    GLES30.glUniform1f(loc("uCrystalDensity"), 0.2f + 0.8f * s.crystal)
    GLES30.glUniform1f(loc("uHalationSpread"), s.halation)
    GLES30.glUniform1f(loc("uEmulsionBlur"), s.blur)
    GLES30.glUniform1f(loc("uChemicalDev"), 0.5f + s.chemical)
    GLES30.glUniform1f(loc("uIsoNorm"), if (s.manualExposure) s.iso / 800f else 1f)
    GLES30.glUniform1f(loc("uEvOffset"), 0f) // exposure is handled by the camera
}

class EmulsionRenderer(
    private val view: GLSurfaceView,
    private val onSurface: (Surface) -> Unit,
) : GLSurfaceView.Renderer {
    @Volatile var settings = CameraSettings()
    @Volatile var width = 1
        private set
    @Volatile var height = 1
        private set
    @Volatile var time = 0f
        private set

    private var program = 0
    private var cameraTex = 0
    private var glow: Halation? = null
    private var texture: SurfaceTexture? = null
    private val start = System.nanoTime()
    private val matrix = FloatArray(16)
    private fun floats() = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val positions = floats().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
    }
    private val coords = floats()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = GLES30.glCreateProgram()
        listOf(
            GLES30.GL_VERTEX_SHADER to FilmEmulsionShader.VERTEX_SHADER,
            GLES30.GL_FRAGMENT_SHADER to FilmEmulsionShader.FRAGMENT_SHADER,
        ).forEach { (type, source) ->
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { GLES30.glGetShaderInfoLog(shader) }
            GLES30.glAttachShader(program, shader)
        }
        GLES30.glLinkProgram(program)
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        cameraTex = ids[0]
        glow = Halation(external = true)
        texture = SurfaceTexture(ids[0]).apply {
            setDefaultBufferSize(1440, 1080)
            setOnFrameAvailableListener { view.requestRender() }
            val surface = Surface(this)
            view.post { onSurface(surface) }
        }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w
        height = h
        GLES30.glViewport(0, 0, w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = texture ?: return
        st.updateTexImage()
        st.getTransformMatrix(matrix)
        // Apply the camera transform (rotation/crop) to the four texture corners.
        for (i in 0..3) {
            val u = (i % 2).toFloat()
            val v = (i / 2).toFloat()
            coords.put(i * 2, matrix[0] * u + matrix[4] * v + matrix[12])
            coords.put(i * 2 + 1, matrix[1] * u + matrix[5] * v + matrix[13])
        }
        time = (System.nanoTime() - start) / 1e9f
        val halo = glow!!.render(cameraTex, 320, 240)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, halo)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTex)
        GLES30.glUseProgram(program)
        applyFilmUniforms(program, settings, width, height, time)
        listOf("aPosition" to positions, "aTexCoord" to coords).forEach { (name, data) ->
            val a = GLES30.glGetAttribLocation(program, name)
            GLES30.glEnableVertexAttribArray(a)
            GLES30.glVertexAttribPointer(a, 2, GLES30.GL_FLOAT, false, 0, data)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }
}
