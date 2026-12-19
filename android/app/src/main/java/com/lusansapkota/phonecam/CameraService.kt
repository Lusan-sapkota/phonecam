package com.lusansapkota.phonecam

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import kotlin.concurrent.thread

private const val TAG = "CameraService"
private const val NOTIFICATION_ID = 1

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

/** Keeps the camera running while the app is not on screen. */
class CameraService : LifecycleService() {
    companion object {
        const val ACTION_STOP = "stop"
        private const val EXTRA_FRONT = "front"

        /** The activity attaches its viewfinder here while it is visible. */
        val preview: Preview = Preview.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .build()
            )
            .build()

        // Android only allows a camera service to start while the app is on screen.
        fun start(context: Context, front: Boolean) {
            context.startForegroundService(Intent(context, CameraService::class.java).putExtra(EXTRA_FRONT, front))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CameraService::class.java))
        }
    }

    private var front: Boolean? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP || intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val wantFront = intent.getBooleanExtra(EXTRA_FRONT, false)
        startForeground(NOTIFICATION_ID, cameraNotification(this, wantFront), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        if (wantFront != front) {
            front = wantFront
            bind(wantFront)
        }
        return START_NOT_STICKY
    }

    private fun bind(front: Boolean) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                provider.unbindAll()
                val group = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addEffect(PhoneCamEffect(effectProcessor(this)))
                    .build()
                provider.bindToLifecycle(
                    this,
                    if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA,
                    group,
                )
            } catch (e: Exception) {
                Log.e(TAG, "Camera failed to start", e)
                stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        super.onDestroy()
        sharedProcessor?.release()
        sharedProcessor = null
    }
}
