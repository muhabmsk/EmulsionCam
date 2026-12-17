package com.emulsioncam

import android.Manifest
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.view.Surface
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.emulsioncam.camera.CameraController
import com.emulsioncam.capture.FilmCapturePipeline
import com.emulsioncam.render.EmulsionRenderer
import com.emulsioncam.render.applyFilmUniforms
import com.emulsioncam.shader.FilmEmulsionShader
import com.emulsioncam.ui.CameraSettings
import com.emulsioncam.ui.EmulsionCameraScreen
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private lateinit var camera: CameraController
    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: EmulsionRenderer
    private var surface: Surface? = null
    private var settings by mutableStateOf(CameraSettings())
    private var saving by mutableStateOf(false)
    private var resumed = false

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { startCamera() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        camera = CameraController(applicationContext)
        glView = GLSurfaceView(this)
        renderer = EmulsionRenderer(glView) { surface = it; startCamera() }
        glView.setEGLContextClientVersion(3)
        glView.preserveEGLContextOnPause = true
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY

        setContent {
            EmulsionCameraScreen(
                settings = settings,
                limits = camera.limits,
                saving = saving,
                onChange = { settings = it; renderer.settings = it; camera.update(it) },
                onShutter = ::takePhoto,
                preview = { modifier ->
                    Box(modifier, contentAlignment = Alignment.Center) {
                        AndroidView({ glView }, Modifier.aspectRatio(3f / 4f))
                    }
                },
            )
        }
        val wanted = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= 28) wanted += Manifest.permission.WRITE_EXTERNAL_STORAGE
        permissions.launch(wanted.toTypedArray())
    }

    private fun startCamera() {
        val target = surface ?: return
        if (resumed && checkSelfPermission(Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) camera.open(target, settings)
    }

    private fun takePhoto() {
        saving = true
        // Freeze the look and preview geometry at the moment of the shot.
        val look = settings
        val w = renderer.width
        val h = renderer.height
        val time = renderer.time
        val app = applicationContext
        camera.takePhoto(onFailed = { finishShot("Capture failed") }) { jpeg ->
            thread {
                val message = try {
                    FilmCapturePipeline.processAndSave(
                        app, jpeg, FilmEmulsionShader.FRAGMENT_SHADER, samplerName = "uCameraTex",
                    ) { program, _, _ -> applyFilmUniforms(program, look, w, h, time) }
                    "Saved to Pictures/EmulsionCam"
                } catch (e: Throwable) {
                    "Save failed: ${e.message}"
                }
                finishShot(message)
            }
        }
    }

    private fun finishShot(message: String) = runOnUiThread {
        saving = false
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        glView.onResume()
        startCamera()
    }

    override fun onPause() {
        resumed = false
        saving = false
        camera.close()
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        camera.release()
        super.onDestroy()
    }
}
