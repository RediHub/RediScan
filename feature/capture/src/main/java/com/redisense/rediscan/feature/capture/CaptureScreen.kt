package com.redisense.rediscan.feature.capture

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PointF
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.HdrOn
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.exp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import com.redisense.rediscan.core.ui.RsTooltipBox
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import com.redisense.rediscan.core.ui.R as CoreUiR
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.ui.layout.positionInParent
import com.redisense.rediscan.core.ui.FrostedGlassSurface
import com.redisense.rediscan.core.ui.FrostedTokens
import com.redisense.rediscan.core.imaging.EnhanceMode
import com.redisense.rediscan.core.imaging.NativeImaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.hypot

/** Full-frame, fit-inside preview with controls and dismissible menus outside the camera feed. */
private enum class CameraMenu { FILTERS, RESOLUTION }

@Composable
fun CaptureScreen(
    viewModel: CaptureViewModel,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
    presented: Boolean = true,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hostView = LocalView.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> hasCameraPermission = granted }
    LaunchedEffect(Unit) {
        if (!hasCameraPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }
    if (!hasCameraPermission) {
        PermissionRationale(
            modifier = modifier.fillMaxSize(),
            onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
        )
        return
    }

    val previewView = remember { Camera2PreviewView(context) }
    val levelPolicy = remember { CameraLevelPolicy() }
    var levelState by remember { mutableStateOf<CameraLevelState?>(null) }
    fun readDisplayRotationDegrees(): Int = when (hostView.display?.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }
    var displayRotationDegrees by remember(hostView) { mutableIntStateOf(readDisplayRotationDegrees()) }
    val levelGravity by viewModel.levelGravity.collectAsStateWithLifecycle()
    LaunchedEffect(levelGravity, displayRotationDegrees) {
        levelState = levelPolicy.update(levelGravity, displayRotationDegrees, SystemClock.elapsedRealtimeNanos())
    }
    DisposableEffect(hostView, context) {
        val displayManager = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) { displayRotationDegrees = readDisplayRotationDegrees() }
            override fun onDisplayRemoved(displayId: Int) { displayRotationDegrees = readDisplayRotationDegrees() }
            override fun onDisplayChanged(displayId: Int) {
                if (hostView.display?.displayId == displayId) displayRotationDegrees = readDisplayRotationDegrees()
            }
        }
        displayManager?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { displayManager?.unregisterDisplayListener(listener) }
    }
    LaunchedEffect(previewView, lifecycleOwner) {
        viewModel.bindCamera(lifecycleOwner, previewView)
    }
    DisposableEffect(lifecycleOwner, viewModel, previewView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    displayRotationDegrees = readDisplayRotationDegrees()
                    viewModel.startGyroMonitor()
                }
                Lifecycle.Event.ON_STOP -> {
                    viewModel.stopGyroMonitor()
                    levelPolicy.reset()
                    levelState = null
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) viewModel.startGyroMonitor()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stopGyroMonitor()
            viewModel.releaseCameraPreview(previewView)
        }
    }

    val detectedQuad by viewModel.detectedQuad.collectAsStateWithLifecycle()
    val orientationQuat by viewModel.orientationQuat.collectAsStateWithLifecycle()
    val cameraBound by viewModel.cameraBound.collectAsStateWithLifecycle()
    val cameraMessage by viewModel.cameraMessage.collectAsStateWithLifecycle()
    val sameAsLastCapture by viewModel.sameAsLastCapture.collectAsStateWithLifecycle()
    val hasFlashUnit by viewModel.hasFlashUnit.collectAsStateWithLifecycle()
    val flashMode by viewModel.flashMode.collectAsStateWithLifecycle()
    val multiFrameMode by viewModel.multiFrameMode.collectAsStateWithLifecycle()
    val canCapture by viewModel.canCapture.collectAsStateWithLifecycle()
    val captureBusy by viewModel.captureBusy.collectAsStateWithLifecycle()
    val autoShutterEnabled by viewModel.autoShutterEnabled.collectAsStateWithLifecycle()
    val defaultEnhanceMode by viewModel.defaultEnhanceMode.collectAsStateWithLifecycle()
    val resolutions by viewModel.captureResolutions.collectAsStateWithLifecycle()
    val resolution by viewModel.captureResolution.collectAsStateWithLifecycle()
    val unavailableResolutions by viewModel.unavailableResolutions.collectAsStateWithLifecycle()
    val yuvOnlyEnabled by viewModel.yuvOnlyEnabled.collectAsStateWithLifecycle()
    val yuvCaptureActive by viewModel.yuvCaptureActive.collectAsStateWithLifecycle()
    val pendingPages by viewModel.pendingPages.collectAsStateWithLifecycle()
    var openMenu by remember { mutableStateOf<CameraMenu?>(null) }
    var menuBounds by remember { mutableStateOf(Rect.Zero) }
    var filterButtonBounds by remember { mutableStateOf(Rect.Zero) }
    var resolutionButtonBounds by remember { mutableStateOf(Rect.Zero) }
    var rootBounds by remember { mutableStateOf(Rect.Zero) }
    LaunchedEffect(presented) {
        if (!presented) openMenu = null
        viewModel.setPreviewPaused(!presented)
    }
    BackHandler(enabled = presented && openMenu != null) { openMenu = null }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .onGloballyPositioned { rootBounds = it.boundsInRoot() }
            .pointerInput(openMenu) {
                if (openMenu != null) {
                    // Observe outside presses without consuming them: shutter/flash/tray still
                    // receive the same press, so dismissing the menu doesn't cost an extra tap.
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val down = event.changes.firstOrNull { it.pressed && !it.previousPressed }
                            if (down != null) {
                                val position = down.position + rootBounds.topLeft
                                // Let the menu buttons toggle their current state on click.
                                // Clearing it on press first would make the same click reopen it.
                                if (!menuBounds.contains(position) &&
                                    !filterButtonBounds.contains(position) &&
                                    !resolutionButtonBounds.contains(position)
                                ) {
                                    openMenu = null
                                }
                            }
                        }
                    }
                }
            },
    ) {
        val density = LocalDensity.current
        val statusBarInset = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
        val navBarInset = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
        val isExpanded = maxWidth >= 600.dp
        val topBarTotalH = statusBarInset + 56.dp
        val minBottomDeckH = navBarInset + 168.dp
        val availPreviewH = if (isExpanded) {
            (maxHeight - statusBarInset - navBarInset).coerceAtLeast(240.dp)
        } else {
            (maxHeight - topBarTotalH - minBottomDeckH).coerceAtLeast(180.dp)
        }
        val targetH = maxWidth * 4f / 3f
        val previewH = if (isExpanded) availPreviewH else minOf(targetH, availPreviewH)
        val previewW = if (isExpanded) minOf(maxWidth, availPreviewH * 3f / 4f) else if (targetH <= availPreviewH) maxWidth else availPreviewH * 3f / 4f

        val flashControls: @Composable () -> Unit = {
            if (hasFlashUnit) {
                val flashActive = flashMode != FlashMode.OFF
                TranslucentIconButton(
                    painter = painterResource(
                        when (flashMode) {
                            FlashMode.OFF -> CoreUiR.drawable.ic_rs_flash_off
                            FlashMode.ON -> CoreUiR.drawable.ic_rs_flash_on_active
                            FlashMode.CAPTURE -> CoreUiR.drawable.ic_rs_flash_auto_active
                        },
                    ),
                    contentDescription = "Flash: ${flashMode.name.lowercase()}",
                    tooltipLabel = when (flashMode) {
                        FlashMode.OFF -> "Flash off"
                        FlashMode.ON -> "Flash on"
                        FlashMode.CAPTURE -> "Flash auto"
                    },
                    stateDescription = if (flashActive) "On" else "Off",
                    selected = flashActive,
                    tint = if (flashActive) Color.Unspecified else Color.White,
                    iconSize = if (flashActive) RsFlashActiveIconSize else RsCameraIconSize,
                    onClick = {
                        openMenu = null
                        viewModel.setFlashMode(
                            when (flashMode) {
                                FlashMode.OFF -> FlashMode.ON
                                FlashMode.ON -> FlashMode.CAPTURE
                                FlashMode.CAPTURE -> FlashMode.OFF
                            },
                        )
                    },
                )
            }
            RsTooltipBox(tooltip = "Resolution") { onLongClick ->
                Box(
                    modifier = Modifier
                        .height(44.dp)
                        .widthIn(min = 44.dp)
                        .clip(CircleShape)
                        .onGloballyPositioned { resolutionButtonBounds = it.boundsInRoot() }
                        .semantics {
                            contentDescription = "Capture resolution"
                            stateDescription = if (openMenu == CameraMenu.RESOLUTION) "Expanded" else "Collapsed"
                            selected = openMenu == CameraMenu.RESOLUTION
                        }
                        .combinedClickable(
                            enabled = canCapture && resolutions.isNotEmpty(),
                            role = Role.Button,
                            onClick = {
                                openMenu = if (openMenu == CameraMenu.RESOLUTION) null else CameraMenu.RESOLUTION
                            },
                            onLongClick = onLongClick,
                        )
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    ResolutionLabelIcon(
                        label = resolution?.displayLabel,
                        tint = if (openMenu == CameraMenu.RESOLUTION) RsActiveYellow else Color.White,
                    )
                }
            }
            FilterMenuButton(
                expanded = openMenu == CameraMenu.FILTERS,
                active = openMenu == CameraMenu.FILTERS || defaultEnhanceMode != EnhanceMode.CLEAN_DOCUMENT,
                modifier = Modifier.onGloballyPositioned { filterButtonBounds = it.boundsInRoot() },
                onClick = {
                    openMenu = if (openMenu == CameraMenu.FILTERS) null else CameraMenu.FILTERS
                },
            )
        }

        val fusionToggle: @Composable () -> Unit = {
            if (yuvCaptureActive) {
                CaptureModeToggle(
                    icon = Icons.Filled.Layers,
                    contentDescription = "Sensor Fusion",
                    checked = multiFrameMode.fusionEnabled,
                    enabled = canCapture,
                    onCheckedChange = { enabled ->
                        openMenu = null
                        viewModel.setMultiFrameMode(multiFrameMode.withFusionEnabled(enabled))
                    },
                )
            }
        }

        val hdrToggle: @Composable () -> Unit = {
            CaptureModeToggle(
                icon = Icons.Filled.HdrOn,
                contentDescription = "HDR",
                checked = multiFrameMode.hdrEnabled,
                enabled = canCapture,
                onCheckedChange = { enabled ->
                    openMenu = null
                    viewModel.setMultiFrameMode(multiFrameMode.withHdrEnabled(enabled))
                },
            )
        }

        val autoShutterPill: @Composable (Modifier) -> Unit = { pillMod ->
            TranslucentPill(
                onClick = {
                    openMenu = null
                    viewModel.setAutoShutterEnabled(!autoShutterEnabled)
                },
                modifier = pillMod,
                selected = autoShutterEnabled,
                contentDescription = "Auto Capture",
                stateDescription = if (autoShutterEnabled) "On" else "Off",
            ) {
                Box(
                    modifier = Modifier.size(14.dp).clip(RoundedCornerShape(3.dp))
                        .background(if (autoShutterEnabled) CaptureInk else Color.White.copy(alpha = 0.4f)),
                )
                Spacer(Modifier.width(6.dp))
                Text("Auto Capture", color = if (autoShutterEnabled) CaptureInk else Color.White, fontSize = 11.sp)
            }
        }

        val trayControl: @Composable (Modifier) -> Unit = { trayMod ->
            if (pendingPages.isNotEmpty() || captureBusy) {
                Box(
                    modifier = trayMod
                        .semantics {
                            contentDescription = "Open crop review"
                            stateDescription = if (captureBusy) "Preparing image" else "${pendingPages.size} pages"
                        }
                        .clickable(role = Role.Button) {
                            openMenu = null
                            viewModel.onDonePressed(onDone)
                        },
                ) {
                    TrayStack(
                        pages = pendingPages,
                        pendingCapture = captureBusy,
                    )
                    if (captureBusy) CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center).size(24.dp),
                        color = if (pendingPages.isEmpty()) Color.White else Color(0xFF141518),
                        strokeWidth = 2.dp,
                    )
                }
            }
        }

        val previewBackdropLayer = rememberGraphicsLayer()
        var menuOffsetInPreview by remember { mutableStateOf(Offset.Zero) }
        val statusLabel = when {
            cameraMessage != null -> cameraMessage
            detectedQuad == null && cameraBound -> "Searching for a document…"
            sameAsLastCapture -> "Page Captured. Change page"
            detectedQuad?.let { isTooSmallInFrame(it) } == true -> "Move closer"
            detectedQuad?.let { it.stable && it.sharp } == true ->
                if (autoShutterEnabled) "Capturing… move to cancel" else "Ready to capture"
            detectedQuad != null -> "Detected — hold steady"
            else -> null
        }

        val previewBox: @Composable () -> Unit = {
            // Strict 3:4 portrait viewport centered on pure black; overlays stay bound to previewW x previewH.
            Box(
                modifier = Modifier
                    .size(width = previewW, height = previewH)
                    .clipToBounds(),
            ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (openMenu != null) {
                            previewBackdropLayer.record { this@drawWithContent.drawContent() }
                            drawLayer(previewBackdropLayer)
                        } else {
                            drawContent()
                        }
                    },
            ) {
                AndroidView(
                    factory = { previewView },
                    update = { view ->
                        view.visibility = if (presented) android.view.View.VISIBLE else android.view.View.INVISIBLE
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                var overlaySize by remember { mutableStateOf(IntSize.Zero) }
                var displayedQuadPts by remember { mutableStateOf<FloatArray?>(null) }
                val latestQuad by rememberUpdatedState(detectedQuad)
                val latestQuat by rememberUpdatedState(orientationQuat)
                LaunchedEffect(detectedQuad != null) {
                    if (detectedQuad == null) {
                        displayedQuadPts = null
                        return@LaunchedEffect
                    }
                    var lastFrameNs = 0L
                    while (true) {
                        withFrameNanos { frameNs ->
                            val frame = latestQuad
                            val w = overlaySize.width.toFloat()
                            val h = overlaySize.height.toFloat()
                            if (frame == null || w < 16f || h < 16f) {
                                displayedQuadPts = null
                                lastFrameNs = frameNs
                                return@withFrameNanos
                            }
                            val matrix = previewView.sensorToViewMatrix(
                                frame.analysisWidth,
                                frame.analysisHeight,
                                frame.rotationDegrees,
                            ) ?: return@withFrameNanos
                            val q = frame.quad
                            val target = floatArrayOf(
                                q.topLeft.x, q.topLeft.y,
                                q.topRight.x, q.topRight.y,
                                q.bottomRight.x, q.bottomRight.y,
                                q.bottomLeft.x, q.bottomLeft.y,
                            )
                            matrix.mapPoints(target)
                            val anchorQuat = frame.anchorQuat
                            if (anchorQuat != null && SystemClock.elapsedRealtime() - frame.analyzedAtElapsedMs <= 600L) {
                                GyroQuadTracker.projectViewQuad(target, w, h, anchorQuat, latestQuat)
                            }
                            val cur = displayedQuadPts
                            if (cur == null || lastFrameNs == 0L) {
                                displayedQuadPts = target
                            } else {
                                val dtSec = ((frameNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                                val alpha = 1f - exp(-dtSec / 0.065f)
                                var maxDelta = 0f
                                val next = FloatArray(8)
                                for (i in 0 until 8) {
                                    val d = target[i] - cur[i]
                                    val ad = abs(d)
                                    if (ad > maxDelta) maxDelta = ad
                                    next[i] = cur[i] + d * alpha
                                }
                                if (maxDelta >= 0.25f) {
                                    displayedQuadPts = next
                                }
                            }
                            lastFrameNs = frameNs
                        }
                    }
                }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { overlaySize = it },
                ) {
                    val frame = detectedQuad
                    val pts = displayedQuadPts
                    if (frame != null && pts != null) {
                        val path = android.graphics.Path().apply {
                            moveTo(pts[0], pts[1])
                            lineTo(pts[2], pts[3])
                            lineTo(pts[4], pts[5])
                            lineTo(pts[6], pts[7])
                            close()
                        }
                        val stable = frame.stable && frame.sharp
                        drawPath(
                            path = path.asComposePath(),
                            color = if (stable) DesignAccent else DesignAccent.copy(alpha = 0.55f),
                            style = Stroke(width = (if (stable) 3.dp else 1.5.dp).toPx()),
                        )
                    }
                }
            }

            if (cameraBound && openMenu == null) {
                CameraLevelOverlay(state = levelState, modifier = Modifier.align(Alignment.Center).size(84.dp))
            }

            // These menus overlay the feed; opening them never changes preview bounds.
            var lastMenu by remember { mutableStateOf<CameraMenu?>(null) }
            if (openMenu != null) lastMenu = openMenu
            val activeMenu = openMenu ?: lastMenu
            val isResolutionMenu = activeMenu == CameraMenu.RESOLUTION
            androidx.compose.animation.AnimatedVisibility(
                visible = openMenu != null,
                enter = fadeIn(tween(180)) + scaleIn(initialScale = 0.94f, animationSpec = tween(180)),
                exit = fadeOut(tween(130)) + scaleOut(targetScale = 0.94f, animationSpec = tween(130)),
                modifier = Modifier
                    .align(if (isResolutionMenu) Alignment.TopCenter else Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = if (isResolutionMenu) 10.dp else 16.dp)
                    .widthIn(max = 560.dp)
                    .onGloballyPositioned {
                        menuBounds = it.boundsInRoot()
                        menuOffsetInPreview = it.positionInParent()
                    },
            ) {
                FrostedGlassSurface(
                    backdropLayer = previewBackdropLayer,
                    offsetFromLayer = menuOffsetInPreview,
                    shape = if (isResolutionMenu) CircleShape else FrostedTokens.DropdownShape,
                    backdropFillColor = Color.Black,
                ) {
                    Box(
                        modifier = Modifier.padding(
                            horizontal = if (isResolutionMenu) 14.dp else 16.dp,
                            vertical = if (isResolutionMenu) 5.dp else 16.dp,
                        ),
                    ) {
                        when (activeMenu) {
                            CameraMenu.FILTERS -> EnhanceModeFilmstrip(
                                selected = defaultEnhanceMode,
                                onSelected = viewModel::setDefaultEnhanceMode,
                                previewView = previewView,
                            )
                            CameraMenu.RESOLUTION -> Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                resolutions.forEach { option ->
                                    val optionTint = when {
                                        option in unavailableResolutions -> Color.White.copy(alpha = 0.35f)
                                        option == resolution -> MaterialTheme.colorScheme.primary
                                        else -> Color.White
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .semantics {
                                                contentDescription = "${option.label} resolution"
                                                selected = option == resolution
                                            }
                                            .clickable(
                                                enabled = canCapture && option !in unavailableResolutions,
                                                role = Role.Button,
                                            ) {
                                                openMenu = null
                                                viewModel.setCaptureResolution(option, lifecycleOwner, previewView)
                                            }
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        ResolutionLabelIcon(
                                            label = option.label,
                                            tint = optionTint,
                                            size = RsResolutionPillIconSize,
                                        )
                                    }
                                }
                            }
                            null -> Unit
                        }
                    }
                }
            }
        }
        }

        val statusBanner: @Composable () -> Unit = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp, start = 16.dp, end = 16.dp)
                    .heightIn(min = 32.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (statusLabel != null) {
                    FrostedGlassSurface(
                        backdropLayer = null,
                        offsetFromLayer = Offset.Zero,
                        shape = FrostedTokens.ToastShape,
                        tintColor = FrostedTokens.DarkToastBg,
                    ) {
                        Row(
                            modifier = Modifier.padding(
                                horizontal = if (isExpanded) 18.dp else 16.dp,
                                vertical = if (isExpanded) 10.dp else 8.dp,
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            when (statusLabel) {
                                "Preparing image…" -> CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp,
                                )
                                "Captured" -> Box(
                                    modifier = Modifier.size(20.dp).clip(CircleShape).background(Color(0xFF28C76F)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                                }
                            }
                            Text(statusLabel, color = Color.White, fontSize = if (isExpanded) 14.sp else 13.sp)
                        }
                    }
                }
            }
        }

        if (isExpanded) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding(),
            ) {
                Box(modifier = Modifier.align(Alignment.Center)) {
                    previewBox()
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 24.dp),
                ) {
                    statusBanner()
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    autoShutterPill(Modifier)
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0x88000000))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        flashControls()
                    }
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 20.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    fusionToggle()
                    hdrToggle()
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 24.dp, top = 72.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ShutterButton(
                        onClick = {
                            openMenu = null
                            viewModel.onShutterPressed()
                        },
                        enabled = canCapture,
                    )
                    Box(
                        modifier = Modifier.size(72.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        trayControl(Modifier)
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black)
                        .statusBarsPadding()
                        .height(56.dp)
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    flashControls()
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .width(1.5.dp)
                            .height(18.dp)
                            .background(Color.White.copy(alpha = 0.35f)),
                    )
                    fusionToggle()
                    hdrToggle()
                }

                previewBox()

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color.Black)
                        .navigationBarsPadding(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    statusBanner()

                    Spacer(Modifier.weight(0.85f))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp),
                    ) {
                        trayControl(Modifier.align(Alignment.CenterStart))
                        ShutterButton(
                            onClick = {
                                openMenu = null
                                viewModel.onShutterPressed()
                            },
                            enabled = canCapture,
                            modifier = Modifier.align(Alignment.Center),
                        )
                        autoShutterPill(Modifier.align(Alignment.CenterEnd))
                    }

                    Spacer(Modifier.weight(1.15f))
                }
            }
        }
    }
}

private const val TRAY_CARD_ANIM_MS = 260

@Composable
private fun TrayStack(
    pages: List<PendingPage>,
    pendingCapture: Boolean,
    modifier: Modifier = Modifier,
) {
    val visiblePages = remember(pages) { pages.takeLast(3).reversed() } // depth 0 = newest on top
    var previousVisible by remember { mutableStateOf(visiblePages) }
    var exitingPages by remember { mutableStateOf<List<PendingPage>>(emptyList()) }
    var initialized by remember { mutableStateOf(false) }

    val newlyAddedIds = remember(visiblePages) {
        if (!initialized) {
            emptySet()
        } else {
            val prevIds = previousVisible.mapTo(HashSet()) { it.id }
            visiblePages.filter { it.id !in prevIds }.mapTo(HashSet()) { it.id }
        }
    }

    LaunchedEffect(visiblePages) {
        if (initialized) {
            val visibleIds = visiblePages.mapTo(HashSet()) { it.id }
            val pageIds = pages.mapTo(HashSet()) { it.id }
            val newlyEvicted = previousVisible.filter { old ->
                old.id !in visibleIds && old.id in pageIds
            }
            if (newlyEvicted.isNotEmpty()) {
                val existingExitIds = exitingPages.mapTo(HashSet()) { it.id }
                exitingPages = exitingPages + newlyEvicted.filter { it.id !in existingExitIds }
            }
        }
        previousVisible = visiblePages
        initialized = true
    }

    val totalCount = pages.size + if (pendingCapture) 1 else 0

    Box(modifier = modifier.size(64.dp, 80.dp)) {
        // Exiting bottom card(s) animate down + fade out before leaving composition.
        exitingPages.forEach { exitingPage ->
            key("exit_${exitingPage.id}") {
                LaunchedEffect(exitingPage.id) {
                    delay(TRAY_CARD_ANIM_MS.toLong())
                    exitingPages = exitingPages.filterNot { it.id == exitingPage.id }
                }
                TrayStackCard(
                    page = exitingPage,
                    depth = 3,
                    animateDropIn = false,
                )
            }
        }

        // Render bottom-to-top so depth 0 sits cleanly on top.
        for (depth in visiblePages.lastIndex downTo 0) {
            val page = visiblePages[depth]
            key(page.id) {
                TrayStackCard(
                    page = page,
                    depth = depth,
                    animateDropIn = depth == 0 && page.id in newlyAddedIds,
                )
            }
        }

        if (totalCount > 0) {
            val badgeScale by animateFloatAsState(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                label = "trayBadgeScale",
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(22.dp)
                    .graphicsLayer {
                        scaleX = badgeScale
                        scaleY = badgeScale
                    }
                    .clip(CircleShape)
                    .background(DesignAccent),
                contentAlignment = Alignment.Center,
            ) {
                Text(totalCount.toString(), color = Color(0xFF0A2A30), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun TrayStackCard(
    page: PendingPage,
    depth: Int,
    animateDropIn: Boolean,
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val dropProgress = remember { Animatable(if (animateDropIn) 0f else 1f) }
    LaunchedEffect(animateDropIn) {
        if (animateDropIn && dropProgress.value < 1f) {
            dropProgress.animateTo(1f, tween(durationMillis = TRAY_CARD_ANIM_MS, easing = FastOutSlowInEasing))
        }
    }

    val targetOffsetDp = when (depth) {
        0 -> 0f
        1 -> 4f
        2 -> 8f
        else -> 18f
    }
    val targetOffsetXDp = when (depth) {
        0 -> 0f
        1 -> 4f
        2 -> 8f
        else -> 10f
    }
    val targetScale = when (depth) {
        0 -> 1.0f
        1 -> 0.94f
        2 -> 0.88f
        else -> 0.76f
    }
    val targetAlpha = if (depth >= 3) 0f else 1f
    val targetDim = when (depth) {
        0 -> 0f
        1 -> 0.16f
        2 -> 0.30f
        else -> 0.45f
    }

    val animSpec = tween<Float>(durationMillis = TRAY_CARD_ANIM_MS, easing = FastOutSlowInEasing)
    val offsetX by animateFloatAsState(targetOffsetXDp, animSpec, label = "trayX")
    val offsetY by animateFloatAsState(targetOffsetDp, animSpec, label = "trayY")
    val scale by animateFloatAsState(targetScale, animSpec, label = "trayScale")
    val alpha by animateFloatAsState(targetAlpha, animSpec, label = "trayAlpha")
    val dimAlpha by animateFloatAsState(targetDim, animSpec, label = "trayDim")

    val request = remember(page.id, page.file) {
        ImageRequest.Builder(context)
            .data(page.file)
            .size(128)
            .memoryCacheKey("tray_${page.id}")
            .build()
    }

    Box(
        modifier = Modifier
            .size(52.dp, 68.dp)
            .graphicsLayer {
                val p = dropProgress.value
                val enterY = (1f - p) * with(density) { (-10.dp).toPx() }
                val enterScale = 1f + (1f - p) * 0.22f
                translationX = with(density) { offsetX.dp.toPx() }
                translationY = with(density) { offsetY.dp.toPx() } + enterY
                scaleX = scale * enterScale
                scaleY = scale * enterScale
                this.alpha = alpha * p
            }
            .clip(RoundedCornerShape(4.dp))
            .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(4.dp))
            .background(Color(0xFF1F2228)),
    ) {
        if (StagedImageIO.isStagedRgba(page.file)) {
            val thumbBitmap by produceState<Bitmap?>(initialValue = null, page.file, page.rotationDegrees) {
                value = withContext(Dispatchers.IO) {
                    StagedImageIO.decodeStagedSampled(page.file, 192)?.let { decoded ->
                        val rotated = rotateBitmapByDegrees(decoded, page.rotationDegrees)
                        if (rotated !== decoded) decoded.recycle()
                        rotated
                    }
                }
            }
            thumbBitmap?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (dimAlpha > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = dimAlpha)),
            )
        }
    }
}

@Composable
private fun EnhanceModeFilmstrip(
    selected: EnhanceMode,
    onSelected: (EnhanceMode) -> Unit,
    previewView: Camera2PreviewView,
    modifier: Modifier = Modifier,
) {
    val swatches = rememberLiveEnhanceSwatches(previewView)
    Row(modifier = modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (mode in EnhanceMode.entries.sortedBy(EnhanceMode::displayOrder)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier
                        .size(64.dp, 84.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .then(
                            if (mode == selected) {
                                Modifier.background(CaptureSelection)
                            } else {
                                Modifier
                            },
                        )
                        .padding(if (mode == selected) 2.dp else 0.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(mode.swatchColor())
                        .semantics {
                            contentDescription = mode.label()
                            stateDescription = if (mode == selected) "Selected" else "Not selected"
                            this.selected = mode == selected
                        }
                        .clickable(role = Role.Button) { onSelected(mode) },
                ) {
                    swatches[mode]?.let { bitmap ->
                        Image(
                            bitmap = bitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    mode.label(),
                    color = if (mode == selected) CaptureSelection else Color.White.copy(alpha = 0.6f),
                    fontSize = 10.sp,
                )
            }
        }
    }
}

/**
 * Periodically (every [SWATCH_REFRESH_MS]) grabs a snapshot of the live
 * preview via [Camera2PreviewView.bitmap] and runs each [EnhanceMode] through
 * native `applyEnhance` on a small downscaled copy — real filter previews
 * instead of static swatch colors. Throttled and tiny (not per-frame, not
 * full resolution). This composable only exists while the filter menu is
 * open, so closing it cancels sampling and native work. Aim for 10fps while
 * visible rather than the former always-running 1.25fps strip.
 */
@Composable
private fun rememberLiveEnhanceSwatches(previewView: Camera2PreviewView): Map<EnhanceMode, ImageBitmap> {
    var swatches by remember { mutableStateOf<Map<EnhanceMode, ImageBitmap>>(emptyMap()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(previewView, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                val startedAt = SystemClock.elapsedRealtime()
                val snapshot = previewView.bitmap // owned TextureView snapshot; must be read on Main
                if (snapshot != null) {
                    swatches = withContext(Dispatchers.Default) {
                        val scale = SWATCH_SRC_LONG_EDGE.toFloat() / maxOf(snapshot.width, snapshot.height)
                        val small = Bitmap.createScaledBitmap(
                            snapshot,
                            (snapshot.width * scale).toInt().coerceAtLeast(1),
                            (snapshot.height * scale).toInt().coerceAtLeast(1),
                            true,
                        )
                        try {
                            EnhanceMode.entries.associateWith { mode ->
                                val copy = small.copy(Bitmap.Config.ARGB_8888, true)
                                if (mode != EnhanceMode.ORIGINAL) NativeImaging.applyEnhance(copy, mode.nativeValue)
                                copy.asImageBitmap()
                            }
                        } finally {
                            if (small !== snapshot) small.recycle()
                            snapshot.recycle()
                        }
                    }
                }
                delay((SWATCH_REFRESH_MS - (SystemClock.elapsedRealtime() - startedAt)).coerceAtLeast(1L))
            }
        }
    }
    return swatches
}

private const val SWATCH_SRC_LONG_EDGE = 160
private const val SWATCH_REFRESH_MS = 100L

// A small-in-frame quad means the perspective warp has to upscale a smaller source region to
// reach the same output size — the smaller the page sits in the frame, the softer the corrected
// result comes out. Nudging the user to fill the frame more keeps the warp closer to 1:1.
private const val MOVE_CLOSER_AREA_FRACTION = 0.5f

private fun isTooSmallInFrame(frame: DetectedFrameQuad): Boolean {
    val q = frame.quad
    fun dist(a: PointF, b: PointF) = hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()
    val width = maxOf(dist(q.topLeft, q.topRight), dist(q.bottomLeft, q.bottomRight))
    val height = maxOf(dist(q.topLeft, q.bottomLeft), dist(q.topRight, q.bottomRight))
    val frameArea = frame.analysisWidth.toFloat() * frame.analysisHeight.toFloat()
    return (width * height) < MOVE_CLOSER_AREA_FRACTION * frameArea
}

@Composable
private fun TranslucentPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    contentDescription: String? = null,
    stateDescription: String? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(100.dp))
            .background(if (selected) CaptureSelection else Color.White.copy(alpha = 0.12f))
            .semantics {
                contentDescription?.let { this.contentDescription = it }
                stateDescription?.let { this.stateDescription = it }
                this.selected = selected
            }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        content = content,
    )
}

@Composable
private fun TranslucentIconButton(
    icon: ImageVector,
    contentDescription: String,
    stateDescription: String? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TranslucentIconButton(
        painter = rememberVectorPainter(icon),
        contentDescription = contentDescription,
        stateDescription = stateDescription,
        selected = selected,
        enabled = enabled,
        onClick = onClick,
        modifier = modifier,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TranslucentIconButton(
    painter: Painter,
    contentDescription: String,
    tooltipLabel: String = contentDescription,
    stateDescription: String? = null,
    selected: Boolean = false,
    tint: Color = Color.White,
    iconSize: Dp = 24.dp,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RsTooltipBox(tooltip = tooltipLabel, modifier = modifier) { onLongClick ->
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .semantics {
                    this.contentDescription = contentDescription
                    stateDescription?.let { this.stateDescription = it }
                    this.selected = selected
                }
                .combinedClickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                    onLongClick = onLongClick,
                )
                .alpha(if (enabled) 1f else 0.45f),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painter, contentDescription = null, modifier = Modifier.size(iconSize), tint = tint)
        }
    }
}

private val RsActiveYellow = Color(0xFFFFCB0C)

// Native optical sizes matched to Samsung Camera's 40dp quick_setting / 34dp indicator drawables.
private val RsCameraIconSize = 24.dp
private val RsFlashActiveIconSize = 24.dp
private val RsFilterIconSize = 24.dp
private val RsResolutionIconSize = 32.dp
private val RsResolutionPillIconSize = 28.dp
private val RsResolutionFallbackTextSize = 15.sp

private val SamsungSecFontFamily = FontFamily(
    Font(DeviceFontFamilyName("sec"), weight = FontWeight.SemiBold),
)

private fun resolutionIconRes(label: String?): Int? = when (label) {
    "2M" -> CoreUiR.drawable.ic_rs_resolution_2m
    "10M" -> CoreUiR.drawable.ic_rs_resolution_10m
    "12M" -> CoreUiR.drawable.ic_rs_resolution_12m
    "24M" -> CoreUiR.drawable.ic_rs_resolution_24m
    "40M" -> CoreUiR.drawable.ic_rs_resolution_40m
    "50M" -> CoreUiR.drawable.ic_rs_resolution_50m
    else -> null
}

@Composable
private fun ResolutionLabelIcon(
    label: String?,
    tint: Color,
    size: Dp = RsResolutionIconSize,
) {
    val iconRes = resolutionIconRes(label)
    if (iconRes != null) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(size),
            tint = tint,
        )
    } else {
        Text(
            text = label ?: "…",
            color = tint,
            fontSize = RsResolutionFallbackTextSize,
            fontFamily = SamsungSecFontFamily,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.3).sp,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CaptureModeToggle(
    icon: ImageVector,
    contentDescription: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    // Availability can change during camera handoffs or queue throttling. Keep the saved
    // setting visible even then; disabled controls must not look like an off setting.
    val tint = when {
        !enabled && checked -> RsActiveYellow.copy(alpha = 0.55f)
        !enabled -> Color.White.copy(alpha = 0.45f)
        checked -> RsActiveYellow
        else -> Color.White
    }
    RsTooltipBox(tooltip = contentDescription) { onLongClick ->
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .semantics {
                    this.contentDescription = contentDescription
                    stateDescription = if (checked) "On" else "Off"
                    toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
                }
                .combinedClickable(
                    enabled = enabled,
                    role = Role.Switch,
                    onClick = { onCheckedChange(!checked) },
                    onLongClick = onLongClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(RsCameraIconSize), tint = tint)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FilterMenuButton(
    expanded: Boolean,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RsTooltipBox(tooltip = "Filter", modifier = modifier) { onLongClick ->
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .semantics {
                    contentDescription = "Filters"
                    stateDescription = if (expanded) "Expanded" else "Collapsed"
                    selected = expanded
                }
                .combinedClickable(
                    role = Role.Button,
                    onClick = onClick,
                    onLongClick = onLongClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_rs_filter),
                contentDescription = null,
                modifier = Modifier.size(RsFilterIconSize),
                tint = if (active) RsActiveYellow else Color.Unspecified,
            )
        }
    }
}

@Composable
private fun ShutterButton(onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    val haptic = LocalHapticFeedback.current
    Box(
        modifier = modifier
            .size(72.dp)
            .alpha(if (enabled) 1f else 0.4f) // queue-depth throttle (SPEC.md §5) made visible, not silently inert
            .clip(CircleShape)
            .background(Color.White)
            .clickable(enabled = enabled, onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            }),
    )
}

@Composable
private fun PermissionRationale(onRequestPermission: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Camera permission is required to scan documents.")
            Spacer(Modifier.height(16.dp))
            Button(onClick = onRequestPermission) { Text("Grant permission") }
        }
    }
}

private fun EnhanceMode.label(): String = when (this) {
    EnhanceMode.ORIGINAL -> "Original"
    EnhanceMode.MAGIC_COLOR -> "Document Color"
    EnhanceMode.GRAYSCALE -> "Grayscale"
    EnhanceMode.BLACK_AND_WHITE -> "B&W"
    EnhanceMode.CLEAN_DOCUMENT -> "Clean Document"
}

private fun EnhanceMode.swatchColor(): Color = when (this) {
    EnhanceMode.ORIGINAL -> Color(0xFFEFEADF)
    EnhanceMode.MAGIC_COLOR -> Color(0xFFF5E6B8)
    EnhanceMode.GRAYSCALE -> Color(0xFFB8B8B0)
    EnhanceMode.BLACK_AND_WHITE -> Color(0xFFEDEDED)
    EnhanceMode.CLEAN_DOCUMENT -> Color(0xFFF8F8F8)
}

private val DesignAccent = Color(0xFF22CDE5)
private val CaptureSelection = Color(0xFFFBCC00)
private val CaptureInk = Color(0xFF171717)
