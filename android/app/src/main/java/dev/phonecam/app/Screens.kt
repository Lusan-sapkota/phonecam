package dev.phonecam.app

import android.content.res.Configuration
import androidx.camera.core.CameraSelector
import androidx.camera.view.CameraController
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

@Composable
fun PermissionScreen(onAllow: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
    ) {
        Text(
            stringResource(R.string.permission_title),
            style = MaterialTheme.typography.displaySmall,
        )
        Text(
            stringResource(R.string.permission_body),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = onAllow,
            modifier = Modifier.padding(top = 20.dp).fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text(stringResource(R.string.permission_allow), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
fun CameraScreen(
    controller: CameraController?,
    selector: CameraSelector,
    hasFront: Boolean,
    hasBack: Boolean,
    onSelectFront: (Boolean) -> Unit,
) {
    val front = selector == CameraSelector.DEFAULT_FRONT_CAMERA
    val screen = Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)

    if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) {
        Row(screen, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Box(Modifier.weight(1f).fillMaxHeight(), Alignment.Center) {
                CameraPreview(controller, selector, 16f / 9f)
            }
            CameraTabs(front, hasFront, hasBack, onSelectFront, Modifier.width(200.dp))
        }
    } else {
        Column(screen, Arrangement.spacedBy(16.dp)) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                CameraPreview(controller, selector, 9f / 16f)
            }
            CameraTabs(front, hasFront, hasBack, onSelectFront, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun CameraPreview(controller: CameraController?, selector: CameraSelector, ratio: Float) {
    val modifier = Modifier.aspectRatio(ratio).clip(RoundedCornerShape(32.dp))
    if (controller == null) {
        Box(modifier.background(MaterialTheme.colorScheme.surfaceContainer))
        return
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            PreviewView(context).apply {
                // The default SurfaceView ignores the rounded corners.
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                this.controller = controller
            }
        },
        update = { controller.cameraSelector = selector },
    )
}

@Composable
private fun CameraTabs(
    front: Boolean,
    hasFront: Boolean,
    hasBack: Boolean,
    onSelectFront: (Boolean) -> Unit,
    modifier: Modifier,
) {
    val position by animateFloatAsState(
        if (front) -1f else 1f,
        spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
        label = "tab",
    )
    Box(
        modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(4.dp)
    ) {
        Box(Modifier.matchParentSize()) {
            Box(
                Modifier
                    .align(BiasAlignment(position, 0f))
                    .fillMaxWidth(0.5f)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
            )
        }
        Row(Modifier.selectableGroup()) {
            CameraTab(stringResource(R.string.camera_front), front, hasFront, Modifier.weight(1f)) {
                onSelectFront(true)
            }
            CameraTab(stringResource(R.string.camera_back), !front, hasBack, Modifier.weight(1f)) {
                onSelectFront(false)
            }
        }
    }
}

@Composable
private fun CameraTab(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val textColor by animateColorAsState(
        if (selected) colors.onPrimary else colors.onSurfaceVariant,
        label = "tabText",
    )
    Box(
        modifier
            .clip(CircleShape)
            .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick)
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else 0.38f),
        Alignment.Center,
    ) {
        Text(label, color = textColor, style = MaterialTheme.typography.titleMedium)
    }
}
