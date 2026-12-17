package com.emulsioncam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.emulsioncam.capture.StillCapture
import com.emulsioncam.ui.CameraLimits
import com.emulsioncam.ui.CameraSettings

class CameraController(context: Context) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("EmulsionCam2").apply { start() }
    private val handler = Handler(thread.looper)

    // The logical back camera; zoom ratio selects the physical lens.
    private val id = manager.cameraIdList.first {
        manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
            CameraCharacteristics.LENS_FACING_BACK
    }
    private val chars = manager.getCameraCharacteristics(id)

    val limits: CameraLimits = run {
        val iso = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)!!
        val time = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)!!
        val ev = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)!!
        CameraLimits(
            iso.lower..iso.upper,
            time.lower..minOf(time.upper, 1_000_000_000L),
            ev.lower..ev.upper,
            chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)!!.toFloat(),
        )
    }

    // All fields below are only touched on the camera thread.
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var preview: CaptureRequest.Builder? = null
    private var still: StillCapture? = null
    private var settings = CameraSettings()
    private var transform: ColorSpaceTransform? = null
    private var generation = 0

    @SuppressLint("MissingPermission")
    fun open(surface: Surface, initial: CameraSettings) {
        handler.post {
            closeNow()
            settings = initial
            val mine = generation
            val size = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
                .getOutputSizes(ImageFormat.JPEG)
                .filter { it.width * 3 == it.height * 4 }
                .maxBy { it.width.toLong() * it.height }
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (mine != generation) return camera.close()
                    device = camera
                    val capture = StillCapture(size, handler).also { still = it }
                    start(camera, surface, capture.surface, mine)
                }
                override fun onDisconnected(camera: CameraDevice) = camera.close()
                override fun onError(camera: CameraDevice, error: Int) = camera.close()
            }, handler)
        }
    }

    @Suppress("DEPRECATION")
    private fun start(camera: CameraDevice, view: Surface, jpeg: Surface, mine: Int) {
        camera.createCaptureSession(listOf(view, jpeg), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (mine != generation) return
                session = s
                preview = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    .apply { addTarget(view) }
                repeat()
            }
            override fun onConfigureFailed(s: CameraCaptureSession) {}
        }, handler)
    }

    fun update(next: CameraSettings) {
        handler.post {
            settings = next
            repeat()
        }
    }

    private fun repeat() {
        val builder = preview ?: return
        builder.applySettings()
        session?.setRepeatingRequest(builder.build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(
                s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult,
            ) {
                if (settings.autoWb) {
                    transform = result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
                }
            }
        }, handler)
    }

    fun takePhoto(onFailed: () -> Unit, onJpeg: (ByteArray) -> Unit) {
        handler.post {
            val s = session
            val capture = still
            if (s == null || capture == null) return@post onFailed()
            capture.capture(s, {
                applySettings()
                set(CaptureRequest.JPEG_ORIENTATION,
                    chars.get(CameraCharacteristics.SENSOR_ORIENTATION))
            }, onFailed, onJpeg)
        }
    }

    private fun CaptureRequest.Builder.applySettings() {
        val st = settings
        if (Build.VERSION.SDK_INT >= 30) {
            val zoom = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (zoom != null) set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom.clamp(st.lens))
        }
        if (st.manualExposure) {
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            set(CaptureRequest.SENSOR_SENSITIVITY, st.iso.coerceIn(limits.iso))
            set(CaptureRequest.SENSOR_EXPOSURE_TIME, st.shutterNs.coerceIn(limits.shutterNs))
        } else {
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, st.evSteps)
        }
        if (st.autoWb) {
            set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_FAST)
        } else {
            // Approximate Kelvin to gains, same curve as your original controller.
            val t = ((st.kelvin - 2800f) / 3700f).coerceIn(0f, 1f)
            set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            set(CaptureRequest.COLOR_CORRECTION_MODE,
                CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            transform?.let { set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, it) }
            set(CaptureRequest.COLOR_CORRECTION_GAINS,
                RggbChannelVector(1.45f + t * 0.45f, 1f, 1f, 2.05f - t * 0.7f))
        }
        set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
    }

    private fun closeNow() {
        generation++
        session = null
        preview = null
        device?.close()
        device = null
        still?.close()
        still = null
    }

    fun close() { handler.post { closeNow() } }

    fun release() {
        close()
        thread.quitSafely()
    }
}
