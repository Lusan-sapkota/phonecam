package com.lusansapkota.phonecam

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.util.concurrent.Executor
import kotlin.concurrent.thread
import kotlin.math.roundToInt

private const val TAG = "CameraService"
private const val NOTIFICATION_ID = 1
private const val IDLE_STOP_MS = 5 * 60_000L

private var sharedProcessor: EffectProcessor? = null

/** Main thread only. Created with the saved effects, released when the service stops. */
fun effectProcessor(context: Context): EffectProcessor = sharedProcessor ?: run {
    val app = context.applicationContext
    EffectProcessor(app).also { p ->
        sharedProcessor = p
        p.effects = loadEffects(app)
        thread { p.setBackground(backgroundBitmap(app, p.effects)) }
    }
}

/** Keeps the camera running while the app is not on screen. Camera controls live here so they keep working in the background. */
class CameraService : LifecycleService() {
    companion object {
        const val ACTION_STOP = "stop"
        private const val EXTRA_FRONT = "front"

        /** Rebuilt on each bind; the activity attaches its viewfinder to it while visible. */
        var preview by mutableStateOf(buildPreview(hd = true))
            private set

        /** Main thread only, null while no camera is bound. */
        var camera: Camera? = null
            private set
        val zoom = mutableFloatStateOf(1f)
        var torch by mutableStateOf(false)
            private set
        var hasFlash by mutableStateOf(false)
            private set
        var isFront by mutableStateOf(false)
            private set
        private var instance: CameraService? = null
        private val idle = Handler(Looper.getMainLooper())
        /** Set by the stream while a laptop is receiving video; a call with the screen off must never be cut. */
        @Volatile var laptopConnected = false
        private val stopWhenIdle: Runnable = Runnable {
            if (laptopConnected) idle.postDelayed(stopWhenIdle, IDLE_STOP_MS) else instance?.stopSelf()
        }

        // While the app is hidden the stream still needs frames, so they are drawn here and dropped.
        val offScreen = Preview.SurfaceProvider { request ->
            val size = request.resolution
            val reader = ImageReader.newInstance(
                size.width, size.height, PixelFormat.RGBA_8888, 2, HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
            )
            reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, idle)
            request.provideSurface(reader.surface, Executor { idle.post(it) }) { reader.close() }
        }

        /** Off screen and no laptop for [IDLE_STOP_MS] means it was forgotten, so the camera stops. */
        fun appVisible(visible: Boolean) {
            idle.removeCallbacks(stopWhenIdle)
            if (!visible) idle.postDelayed(stopWhenIdle, IDLE_STOP_MS)
        }

        // Photo autofocus jumps between subjects; video autofocus moves slowly, as a webcam should.
        @OptIn(ExperimentalCamera2Interop::class)
        private fun buildPreview(hd: Boolean): Preview {
            val size = if (hd) Size(1920, 1080) else Size(1280, 720)
            val builder = Preview.Builder().setTargetRotation(Surface.ROTATION_0).setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                    )
                    .build()
            )
            Camera2Interop.Extender(builder).setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE,
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO,
            )
            return builder.build()
        }

        /** Saved per camera, so each one opens at the zoom it was left at. */
        fun setZoom(context: Context, ratio: Float) {
            val c = camera ?: return
            val state = c.cameraInfo.zoomState.value
            val r = if (state == null) ratio else ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
            c.cameraControl.setZoomRatio(r)
            zoom.floatValue = r
            settings(context).edit().putFloat(if (isFront) "zoom_front" else "zoom_back", r).apply()
        }

        /** -1 darkest to 1 brightest, mapped onto whatever steps the camera offers. */
        fun setExposure(context: Context, amount: Float) {
            settings(context).edit().putFloat("exposure", amount).apply()
            val c = camera ?: return
            val range = c.cameraInfo.exposureState.exposureCompensationRange
            val index = if (amount >= 0) amount * range.upper else -amount * range.lower
            c.cameraControl.setExposureCompensationIndex(index.roundToInt())
        }

        fun setTorch(context: Context, on: Boolean) {
            settings(context).edit().putBoolean("torch", on).apply()
            torch = on
            if (hasFlash) camera?.cameraControl?.enableTorch(on)
        }

        /** Only the front camera is mirrored, a back camera view is never flipped. */
        fun setMirror(context: Context, on: Boolean) {
            settings(context).edit().putBoolean("mirror", on).apply()
            sharedProcessor?.mirror = on && isFront
        }

        /** From the laptop; the phone's own tabs follow through [isFront]. */
        fun switchCamera(context: Context, front: Boolean) {
            settings(context).edit().putBoolean("front", front).apply()
            instance?.let {
                it.bound = front
                it.bind(front)
            }
        }

        fun setHd(context: Context, hd: Boolean) {
            settings(context).edit().putBoolean("hd", hd).apply()
            if (camera != null) instance?.bind(isFront)
        }

        /** Values the camera supports for a mode list such as white balance, empty while no camera is bound. */
        @OptIn(ExperimentalCamera2Interop::class)
        fun available(key: CameraCharacteristics.Key<IntArray>): IntArray =
            camera?.let { Camera2CameraInfo.from(it.cameraInfo).getCameraCharacteristic(key) } ?: IntArray(0)

        @OptIn(ExperimentalCamera2Interop::class)
        fun supportsFps(fps: Int): Boolean = camera?.let {
            Camera2CameraInfo.from(it.cameraInfo).getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.contains(Range(fps, fps))
        } == true

        /** Saves one of anti-flicker, white balance, stabilization or frame rate and applies them all. */
        fun setControl(context: Context, key: String, value: Int) {
            settings(context).edit().putInt(key, value).apply()
            applyControls(context)
        }

        // Unsupported values are skipped, so a setting saved on another camera never breaks this one.
        @OptIn(ExperimentalCamera2Interop::class)
        private fun applyControls(context: Context) {
            val c = camera ?: return
            val p = settings(context)
            val options = CaptureRequestOptions.Builder()
            val antiflicker = p.getInt("antiflicker", CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO)
            if (antiflicker in available(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)) {
                options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, antiflicker)
            }
            val whiteBalance = p.getInt("white_balance", CaptureRequest.CONTROL_AWB_MODE_AUTO)
            if (whiteBalance in available(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)) {
                options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, whiteBalance)
            }
            val stabilize = p.getInt("stabilize", CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            if (stabilize in available(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)) {
                options.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, stabilize)
            }
            val fps = p.getInt("fps", 30)
            if (supportsFps(fps)) options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(fps, fps))
            Camera2CameraControl.from(c.cameraControl).setCaptureRequestOptions(options.build())
        }

        // Android only allows a camera service to start while the app is on screen.
        fun start(context: Context, front: Boolean) {
            context.startForegroundService(Intent(context, CameraService::class.java).putExtra(EXTRA_FRONT, front))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CameraService::class.java))
        }
    }

    private var bound: Boolean? = null
    private var streamer: Streamer? = null
    private var streamWifi: Boolean? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP || intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        instance = this
        val front = intent.getBooleanExtra(EXTRA_FRONT, false)
        startForeground(NOTIFICATION_ID, cameraNotification(this, front), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        if (front != bound) {
            bound = front
            bind(front)
        }
        val wifi = settings(this).getBoolean("wifi", true)
        if (wifi != streamWifi) {
            streamWifi = wifi
            streamer?.stop()
            streamer = Streamer(this, wifi, effectProcessor(this))
        }
        return START_NOT_STICKY
    }

    private fun bind(front: Boolean) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val prefs = settings(this)
                val provider = future.get()
                provider.unbindAll()
                isFront = front
                preview = buildPreview(prefs.getBoolean("hd", true)).also { it.surfaceProvider = offScreen }
                val processor = effectProcessor(this)
                processor.mirror = front && prefs.getBoolean("mirror", false)
                val group = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addEffect(PhoneCamEffect(processor))
                    .build()
                val c = provider.bindToLifecycle(
                    this,
                    if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA,
                    group,
                )
                camera = c
                hasFlash = c.cameraInfo.hasFlashUnit()
                setZoom(this, prefs.getFloat(if (front) "zoom_front" else "zoom_back", 1f))
                setExposure(this, prefs.getFloat("exposure", 0f))
                setTorch(this, prefs.getBoolean("torch", false))
                applyControls(this)
            } catch (e: Exception) {
                Log.e(TAG, "Camera failed to start", e)
                stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        super.onDestroy()
        idle.removeCallbacks(stopWhenIdle)
        streamer?.stop()
        streamer = null
        instance = null
        camera = null
        hasFlash = false
        sharedProcessor?.release()
        sharedProcessor = null
    }
}
