// Change the package to match your app.
package com.emulsioncam.capture

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.graphics.Matrix
import android.hardware.camera2.*
import android.media.ExifInterface
import android.media.ImageReader
import android.net.Uri
import android.opengl.*
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.provider.MediaStore
import android.util.Size
import com.emulsioncam.render.Halation
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Add [surface] to the capture session's outputs when the session is created. */
class StillCapture(size: Size, private val handler: Handler) : AutoCloseable {
    private val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
    val surface get() = reader.surface

    fun capture(
        session: CameraCaptureSession,
        configure: CaptureRequest.Builder.() -> Unit, // ISO, shutter, WB, JPEG_ORIENTATION
        onFailed: () -> Unit,
        onJpeg: (ByteArray) -> Unit,
    ) {
        reader.setOnImageAvailableListener({ r ->
            r.acquireNextImage()?.use { image ->
                val buffer = image.planes[0].buffer
                onJpeg(ByteArray(buffer.remaining()).also { buffer.get(it) })
            }
        }, handler)
        val request = session.device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        request.addTarget(surface)
        request.set(CaptureRequest.JPEG_QUALITY, 100.toByte())
        request.configure()
        session.capture(request.build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureFailed(
                s: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure,
            ) = onFailed()
        }, handler)
    }

    override fun close() = reader.close()
}

object FilmCapturePipeline {
    /** Call off the main thread. [setUniforms] must set the same film uniforms as the preview. */
    fun processAndSave(
        context: Context,
        jpeg: ByteArray,
        fragmentShader: String,
        samplerName: String = "sTexture",
        varyingName: String = "vTexCoord",
        setUniforms: (program: Int, width: Int, height: Int) -> Unit,
    ): Uri {
        val film = render(decodeUpright(jpeg), fragmentShader, samplerName, varyingName, setUniforms)
        return try { save(context, film) } finally { film.recycle() }
    }

    private fun decodeUpright(jpeg: ByteArray): Bitmap {
        val source = requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
        val orientation = ExifInterface(jpeg.inputStream())
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return source
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
            .also { source.recycle() }
    }

    private fun render(
        input: Bitmap,
        fragment: String,
        sampler: String,
        varying: String,
        setUniforms: (Int, Int, Int) -> Unit,
    ): Bitmap {
        val w = input.width
        val h = input.height
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1))
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE), 0, configs, 0, 1, count, 0) && count[0] > 0)
        val egl = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        val pbuffer = EGL14.eglCreatePbufferSurface(display, configs[0],
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, pbuffer, pbuffer, egl))
        try {
            // Reuse the preview shader, swapping the camera OES sampler for a 2D one.
            val fs = fragment.trimIndent().trim()
                .replace(Regex("#extension\\s+GL_OES_EGL_image_external\\w*.*"), "")
                .replace("samplerExternalOES", "sampler2D")
            val header = fs.lineSequence().first().takeIf { it.startsWith("#version") }
            requireNotNull(header) { "Fragment shader must start with #version 3xx es" }
            val vs = """$header
                out vec2 $varying;
                void main() {
                    vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                    $varying = p;
                    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
                }"""
            val program = link(vs, fs)

            val tex = IntArray(2)
            GLES30.glGenTextures(2, tex, 0)
            for (i in 0..1) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[i])
                for (p in listOf(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER))
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, p, GLES30.GL_LINEAR)
                for (p in listOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T))
                    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, p, GLES30.GL_CLAMP_TO_EDGE)
                if (i == 0) GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, input, 0)
                else GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            }
            input.recycle()

            val halo = Halation(external = false)
                .render(tex[0], if (w > h) 320 else 240, if (w > h) 240 else 320)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, halo)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            val fbo = IntArray(1)
            GLES30.glGenFramebuffers(1, fbo, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, tex[1], 0)
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) ==
                GLES30.GL_FRAMEBUFFER_COMPLETE)

            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
            GLES30.glViewport(0, 0, w, h)
            GLES30.glUseProgram(program)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, sampler), 0)
            setUniforms(program, w, h)

            // Draw in strips so no single draw call runs long on the GPU.
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
            for (y in 0 until h step 512) {
                GLES30.glScissor(0, y, w, minOf(512, h - y))
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
                GLES30.glFinish()
            }

            val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
            check(GLES30.glGetError() == GLES30.GL_NO_ERROR) { "GL render failed" }
            pixels.rewind()
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                .apply { copyPixelsFromBuffer(pixels) }
        } finally {
            // Destroying the context frees its textures, FBO and program.
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, pbuffer)
            EGL14.eglDestroyContext(display, egl)
            // No eglTerminate: the preview shares this display.
        }
    }

    private fun link(vs: String, fs: String): Int {
        val program = GLES30.glCreateProgram()
        for ((type, src) in listOf(GLES30.GL_VERTEX_SHADER to vs, GLES30.GL_FRAGMENT_SHADER to fs)) {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, src)
            GLES30.glCompileShader(shader)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { GLES30.glGetShaderInfoLog(shader) }
            GLES30.glAttachShader(program, shader)
        }
        GLES30.glLinkProgram(program)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { GLES30.glGetProgramInfoLog(program) }
        return program
    }

    /** API 28 also needs the WRITE_EXTERNAL_STORAGE runtime permission. */
    private fun save(context: Context, bitmap: Bitmap): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "EMU_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/EmulsionCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = requireNotNull(
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 97, it))
            }
            if (Build.VERSION.SDK_INT >= 29) {
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }
}
