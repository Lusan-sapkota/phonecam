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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.view.LifecycleCameraController
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleStartEffect

class MainActivity : ComponentActivity() {
    private var cameraAllowed by mutableStateOf(false)
    private var developerOptions by mutableStateOf(false)
    private var usbDebugging by mutableStateOf(false)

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

        setContent {
            PhoneCamTheme {
                if (cameraAllowed) {
                    var front by rememberSaveable { mutableStateOf(!hasBack) }
                    var wifi by rememberSaveable { mutableStateOf(true) }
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
                        onSelectFront = { front = it },
                        wifi = wifi,
                        onSelectWifi = { wifi = it },
                        usbDebugging = usbDebugging,
                        developerOptions = developerOptions,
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

    override fun onResume() {
        super.onResume()
        cameraAllowed =
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        developerOptions =
            Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        usbDebugging = Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
    }
}
