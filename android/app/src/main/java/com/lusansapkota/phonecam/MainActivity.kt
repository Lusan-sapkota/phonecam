package com.lusansapkota.phonecam

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.view.LifecycleCameraController
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private var cameraAllowed by mutableStateOf(false)
    private var developerOptions by mutableStateOf(false)
    private var usbDebugging by mutableStateOf(false)
    private var effects by mutableStateOf(Effects())
    private var customVersion by mutableIntStateOf(0)
    private val processor by lazy { EffectProcessor(this) }

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@registerForActivityResult
        thread {
            if (!saveCustomBackground(this, uri)) return@thread
            runOnUiThread {
                customVersion++
                updateEffects(effects.copy(mode = EffectMode.Background, background = CUSTOM_BACKGROUND), reloadBackground = true)
            }
        }
    }

    private val requestPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            val granted = results[Manifest.permission.CAMERA] == true
            cameraAllowed = granted
            // Android stops showing the dialog after repeated denials, so settings is the only way left.
            if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null),
                    )
                )
            }
        }

    private val controller by lazy {
        LifecycleCameraController(this).apply {
            setEnabledUseCases(0)
            setEffects(setOf(PhoneCamEffect(processor)))
            previewResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                .build()
            bindToLifecycle(this@MainActivity)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val hasFront = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)
        val hasBack = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA)
        val prefs = settings(this)
        updateEffects(loadEffects(this), reloadBackground = true)

        setContent {
            PhoneCamTheme {
                if (cameraAllowed) {
                    var front by remember { mutableStateOf(prefs.getBoolean("front", !hasBack)) }
                    var wifi by remember { mutableStateOf(prefs.getBoolean("wifi", true)) }
                    if (wifi || usbDebugging) {
                        LifecycleStartEffect(front) {
                            showCameraNotification(this@MainActivity, front)
                            onStopOrDispose { hideCameraNotification(this@MainActivity) }
                        }
                    }
                    CameraScreen(
                        controller = controller,
                        selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA
                        else CameraSelector.DEFAULT_BACK_CAMERA,
                        hasFront = hasFront,
                        hasBack = hasBack,
                        onSelectFront = {
                            front = it
                            prefs.edit().putBoolean("front", it).apply()
                        },
                        wifi = wifi,
                        onSelectWifi = {
                            wifi = it
                            prefs.edit().putBoolean("wifi", it).apply()
                        },
                        usbDebugging = usbDebugging,
                        developerOptions = developerOptions,
                        effects = effects,
                        onEffectsChange = { updateEffects(it) },
                        customVersion = customVersion,
                        onPickPhoto = {
                            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                    )
                } else {
                    PermissionScreen(
                        onAllow = {
                            requestPermissions.launch(
                                arrayOf(
                                    Manifest.permission.CAMERA,
                                    Manifest.permission.POST_NOTIFICATIONS,
                                )
                            )
                        },
                    )
                }
            }
        }
    }

    private fun updateEffects(new: Effects, reloadBackground: Boolean = false) {
        val old = effects
        effects = new
        saveEffects(this, new)
        processor.effects = new
        if (reloadBackground || new.mode != old.mode || new.background != old.background) {
            thread { processor.setBackground(backgroundBitmap(this, new)) }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        processor.release()
    }

    override fun onResume() {
        super.onResume()
        cameraAllowed =
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        developerOptions =
            Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        usbDebugging = Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
    }
}
