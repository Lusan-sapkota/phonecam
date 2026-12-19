package com.lusansapkota.phonecam

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.camera.core.FocusMeteringAction
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.IconButtonColors
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.delay

@Composable
fun PermissionScreen(onAllow: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(bottom = 12.dp)
                .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(32.dp)),
            Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_notification),
                contentDescription = null,
                modifier = Modifier.fillMaxHeight(0.5f).aspectRatio(1f),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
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
    front: Boolean,
    hasFront: Boolean,
    hasBack: Boolean,
    onSelectFront: (Boolean) -> Unit,
    wifi: Boolean,
    onSelectWifi: (Boolean) -> Unit,
    usbDebugging: Boolean,
    developerOptions: Boolean,
    effects: Effects,
    onEffectsChange: (Effects) -> Unit,
    customVersion: Int,
    onPickPhoto: () -> Unit,
) {
    var showEffects by rememberSaveable { mutableStateOf(false) }
    if (showEffects) {
        EffectsSheet(effects, onEffectsChange, customVersion, onPickPhoto) { showEffects = false }
    }
    var showCamera by rememberSaveable { mutableStateOf(false) }
    if (showCamera) CameraSheet { showCamera = false }
    PairingDialog()
    val pager = rememberPagerState { 2 }
    val scope = rememberCoroutineScope()
    val openConnection = { scope.launch { pager.animateScrollToPage(1) }; Unit }
    BackHandler(pager.currentPage == 1) { scope.launch { pager.animateScrollToPage(0) } }
    val screen = Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)
    // translucent so the camera shows through, white so it reads on any scene
    val glass = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = Color.Black.copy(alpha = 0.35f),
        contentColor = Color.White,
    )
    val viewfinder = @Composable { ratio: Float ->
        val showGuide = !wifi && !usbDebugging
        Box(if (showGuide) Modifier.fillMaxSize() else Modifier.aspectRatio(ratio)) {
            if (showGuide) UsbGuide(developerOptions) else CameraPreview()
            if (!showGuide) LinkHint(wifi, Modifier.align(Alignment.BottomCenter).padding(16.dp))
            if (!showGuide) {
                Column(Modifier.align(Alignment.TopStart).padding(12.dp), Arrangement.spacedBy(8.dp)) {
                    FilledTonalIconButton(onClick = { showEffects = true }, colors = glass) {
                        Icon(painterResource(R.drawable.ic_effects), stringResource(R.string.effects))
                    }
                    FilledTonalIconButton(onClick = { showCamera = true }, colors = glass) {
                        Icon(painterResource(R.drawable.ic_tune), stringResource(R.string.camera_settings))
                    }
                    ReactionPicker(glass)
                }
            }
            Column(Modifier.align(Alignment.TopEnd).padding(12.dp), Arrangement.spacedBy(8.dp)) {
                FilledTonalIconButton(onClick = { onSelectWifi(!wifi) }, colors = glass) {
                    Icon(
                        painterResource(if (wifi) R.drawable.ic_usb else R.drawable.ic_wifi),
                        stringResource(if (wifi) R.string.switch_to_usb else R.string.switch_to_wifi),
                    )
                }
                if (!showGuide && !front && CameraService.hasFlash) {
                    val torch = CameraService.torch
                    val context = LocalContext.current
                    FilledTonalIconButton(onClick = { CameraService.setTorch(context, !torch) }, colors = glass) {
                        Icon(
                            painterResource(if (torch) R.drawable.ic_flashlight_on else R.drawable.ic_flashlight_off),
                            stringResource(if (torch) R.string.flashlight_off else R.string.flashlight_on),
                        )
                    }
                }
            }
        }
    }

    // swipe left for the connection page; one finger only, so pinch zoom on the picture still works
    HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
        if (page == 1) {
            ConnectionPage(wifi, onSelectWifi)
            return@HorizontalPager
        }
        if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            Row(screen, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                        viewfinder(16f / 9f)
                    }
                    StatusLine(wifi, openConnection, Modifier.fillMaxWidth())
                }
                CameraTabs(front, hasFront, hasBack, onSelectFront, Modifier.width(112.dp), vertical = true)
            }
        } else {
            Column(screen, Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                    viewfinder(9f / 16f)
                }
                StatusLine(wifi, openConnection, Modifier.fillMaxWidth())
                CameraTabs(front, hasFront, hasBack, onSelectFront, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun CameraPreview() {
    val context = LocalContext.current
    // The default SurfaceView ignores the rounded corners.
    val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    // Hand back to the off-screen surface while hidden, so the service never holds on to this screen.
    val preview = CameraService.preview
    LifecycleStartEffect(view, preview) {
        preview.surfaceProvider = view.surfaceProvider
        onStopOrDispose { preview.surfaceProvider = CameraService.offScreen }
    }
    var focus by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(focus) {
        if (focus != null) {
            delay(1200)
            focus = null
        }
    }
    val zoom by CameraService.zoom
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(32.dp))) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { view })
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    // two fingers only, so a one finger swipe turns the page instead
                    awaitEachGesture {
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } >= 2) {
                                val scale = event.calculateZoom()
                                if (scale != 1f) {
                                    CameraService.setZoom(context, CameraService.zoom.floatValue * scale)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        // Holds focus on the tapped spot until the next tap; double tap hands it back to auto.
                        onTap = { at ->
                            val point = view.meteringPointFactory.createPoint(at.x, at.y)
                            CameraService.camera?.cameraControl?.startFocusAndMetering(
                                FocusMeteringAction.Builder(point).disableAutoCancel().build()
                            )
                            focus = at
                        },
                        onDoubleTap = { CameraService.camera?.cameraControl?.cancelFocusAndMetering() },
                    )
                },
        )
        focus?.let { at ->
            val ring = 64.dp
            Box(
                Modifier
                    .offset { IntOffset((at.x - ring.toPx() / 2).toInt(), (at.y - ring.toPx() / 2).toInt()) }
                    .size(ring)
                    .border(2.dp, Color.White, CircleShape)
            )
        }
        if (zoom != 1f) {
            Text(
                "%.1f×".format(zoom),
                modifier = Modifier
                    // top, so it never covers the USB hint at the bottom
                    .align(Alignment.TopCenter)
                    .padding(top = 18.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.35f))
                    .clickable(onClickLabel = stringResource(R.string.zoom_reset)) { CameraService.setZoom(context, 1f) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun CameraTabs(
    front: Boolean,
    hasFront: Boolean,
    hasBack: Boolean,
    onSelectFront: (Boolean) -> Unit,
    modifier: Modifier,
    vertical: Boolean = false,
) {
    val position by animateFloatAsState(
        if (front) -1f else 1f,
        spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
        label = "tab",
    )
    val tabs = @Composable { tab: Modifier ->
        CameraTab(stringResource(R.string.camera_front), front, hasFront, tab) { onSelectFront(true) }
        CameraTab(stringResource(R.string.camera_back), !front, hasBack, tab) { onSelectFront(false) }
    }
    Box(
        modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(4.dp)
    ) {
        Box(Modifier.matchParentSize()) {
            Box(
                Modifier
                    .align(if (vertical) BiasAlignment(0f, position) else BiasAlignment(position, 0f))
                    .fillMaxWidth(if (vertical) 1f else 0.5f)
                    .fillMaxHeight(if (vertical) 0.5f else 1f)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
            )
        }
        if (vertical) {
            Column(Modifier.selectableGroup()) { tabs(Modifier.fillMaxWidth().heightIn(min = 104.dp)) }
        } else {
            Row(Modifier.selectableGroup()) { tabs(Modifier.weight(1f)) }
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

/**
 * The default reaction, sent with one tap once the row is open. Each one in the row floats over the picture
 * the laptop sees; holding one makes it the default.
 */
@Composable
private fun ReactionPicker(glass: IconButtonColors) {
    val context = LocalContext.current
    val prefs = remember { settings(context) }
    var default by remember {
        mutableStateOf(Reaction.entries.find { it.wire == prefs.getString("reaction", null) } ?: Reaction.Like)
    }
    var chosen by remember { mutableStateOf(prefs.contains("reaction")) }
    var open by rememberSaveable { mutableStateOf(false) }
    var taps by remember { mutableStateOf(0) }
    val haptics = LocalHapticFeedback.current
    val react = { r: Reaction ->
        effectProcessor(context).react(r)
        taps++
    }
    // closes itself a while after the last tap, so it never sits over the picture for long
    LaunchedEffect(open, taps) {
        if (open) {
            delay(5000)
            open = false
        }
    }
    val label = stringResource(R.string.reactions)
    val makeDefault = stringResource(R.string.reaction_set_default)
    val hint = stringResource(R.string.reaction_make_default)
    val closeLabel = stringResource(R.string.close)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(
                onClick = { if (open) react(default) else open = true },
                colors = glass,
                modifier = Modifier.semantics { contentDescription = label },
            ) {
                Text(default.emoji, fontSize = 18.sp)
            }
            AnimatedVisibility(open, enter = fadeIn() + expandHorizontally(), exit = fadeOut() + shrinkHorizontally()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    maxItemsInEachRow = 4,
                ) {
                    for (r in Reaction.entries.filter { it != default }) {
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(glass.containerColor)
                                .combinedClickable(
                                    onLongClickLabel = makeDefault,
                                    onLongClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        default = r
                                        chosen = true
                                        prefs.edit().putString("reaction", r.wire).apply()
                                        taps++
                                    },
                                    onClick = { react(r) },
                                ),
                            Alignment.Center,
                        ) { Text(r.emoji, fontSize = 18.sp) }
                    }
                    FilledTonalIconButton(onClick = { open = false }, colors = glass, modifier = Modifier.size(40.dp)) {
                        Text("✕", fontSize = 16.sp, modifier = Modifier.semantics { contentDescription = closeLabel })
                    }
                }
            }
        }
        // shown until the first default is picked, so holding is discoverable
        if (open && !chosen) {
            Text(
                hint,
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.35f), CircleShape)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}
