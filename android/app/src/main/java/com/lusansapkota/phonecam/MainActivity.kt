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
import androidx.compose.runtime.LaunchedEffect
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
    private var customVersion by mutableIntStateOf(0)

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@registerForActivityResult
        thread {
            if (!saveCustomBackground(this, uri)) return@thread
            runOnUiThread {
                customVersion++
                applyEffects(this, currentEffects.copy(mode = EffectMode.Background, background = CUSTOM_BACKGROUND), reloadBackground = true)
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val hasFront = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)
        val hasBack = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA)
        val prefs = settings(this)
        applyEffects(this, loadEffects(this), reloadBackground = true)
        loadKeepScreen(this)

        setContent {
            PhoneCamTheme {
                if (cameraAllowed) {
                    var front by remember { mutableStateOf(prefs.getBoolean("front", !hasBack)) }
                    var wifi by remember { mutableStateOf(prefs.getBoolean("wifi", true)) }
                    // the laptop can switch cameras too; the tabs follow what is actually running
                    val running = CameraService.isFront
                    LaunchedEffect(running) { if (CameraService.camera != null) front = running }
                    if (wifi || usbDebugging) {
                        // Restarts after the notification's Stop once the app is opened again.
                        LifecycleStartEffect(front, wifi) {
                            CameraService.start(this@MainActivity, front)
                            CameraService.appVisible(true)
                            onStopOrDispose { CameraService.appVisible(false) }
                        }
                    } else {
                        LaunchedEffect(Unit) { CameraService.stop(this@MainActivity) }
                    }
                    ScreenSaver {
                    CameraScreen(
                        front = front,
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
                        effects = currentEffects,
                        onEffectsChange = { applyEffects(this@MainActivity, it) },
                        customVersion = customVersion,
                        onPickPhoto = {
                            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                    )
                    }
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
