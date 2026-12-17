package dev.phonecam.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.view.LifecycleCameraController
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

private val PhoneCamColors = darkColorScheme(
    primary = Color(0xFFF1F4FA),
    onPrimary = Color.Black,
    surface = Color.Black,
    onSurface = Color(0xFFF1F4FA),
    onSurfaceVariant = Color(0xFFA3ABBA),
    surfaceContainer = Color(0xFF1E222B),
)

class MainActivity : ComponentActivity() {
    private var cameraAllowed by mutableStateOf(false)

    private val requestCamera =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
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
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        val hasFront = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)
        val hasBack = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA)

        setContent {
            MaterialTheme(colorScheme = PhoneCamColors) {
                Surface(Modifier.fillMaxSize()) {
                    if (cameraAllowed) {
                        var front by rememberSaveable { mutableStateOf(!hasBack) }
                        CameraScreen(
                            controller = controller,
                            selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA
                            else CameraSelector.DEFAULT_BACK_CAMERA,
                            hasFront = hasFront,
                            hasBack = hasBack,
                            onSelectFront = { front = it },
                        )
                    } else {
                        PermissionScreen(
                            onAllow = { requestCamera.launch(Manifest.permission.CAMERA) },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        cameraAllowed =
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
}
