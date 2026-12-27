package com.redisense.rediscan.feature.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.redisense.rediscan.core.ui.FrostedDropdownMenu
import com.redisense.rediscan.core.ui.FrostedFloatingPillBar
import com.redisense.rediscan.core.ui.FrostedMenuItem
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.R as CoreUiR
import com.redisense.rediscan.core.ui.rsPressScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignaturePlacementScreen(
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SignaturePlacementViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RsTokens.OledBlack)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(RsTokens.ActionBarHeight)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onDone) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_back),
                    contentDescription = "Cancel",
                    tint = RsTokens.TextPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                "Place signature",
                fontFamily = RsTokens.SecFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 20.sp,
                color = RsTokens.TextPrimary,
                modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
            IconButton(onClick = { viewModel.delete(onDone) }) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_trash),
                    contentDescription = "Delete",
                    tint = RsTokens.ErrorRed,
                    modifier = Modifier.size(22.dp),
                )
            }
            val saveInteraction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .height(38.dp)
                    .rsPressScale(saveInteraction)
                    .clip(CircleShape)
                    .background(RsTokens.PrimaryBlue)
                    .clickable(interactionSource = saveInteraction, indication = null) { viewModel.save(onDone) }
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "Save",
                    fontFamily = RsTokens.SecFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = Color.White,
                )
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), contentAlignment = Alignment.Center) {
            when (val current = state) {
                is PlacementUiState.Loading -> CircularProgressIndicator(color = RsTokens.PrimaryBlue)
                is PlacementUiState.Ready -> PlacementEditor(current, viewModel::updateTransform, viewModel::updateRotation)
            }
        }
    }
}

/** One page-space gesture owner prevents a resize/rotate handle from also moving the signature. */
@Composable
internal fun PlacementEditor(
    state: PlacementUiState.Ready,
    onTransformChanged: (PlacementTransformUi) -> Unit,
    onRotationChanged: (Float) -> Unit = { onTransformChanged(state.transform.withSignatureRotation(it)) },
) {
    val undo = remember { mutableStateListOf<PlacementTransformUi>() }
    val redo = remember { mutableStateListOf<PlacementTransformUi>() }
    val currentTransform by rememberUpdatedState(state.transform)
    val currentOnChange by rememberUpdatedState(onTransformChanged)
    val currentOnRotation by rememberUpdatedState(onRotationChanged)
    var showPlacementMenu by remember { mutableStateOf(false) }
    fun record(before: PlacementTransformUi, after: PlacementTransformUi) {
        if (before != after) {
            undo.add(before)
            if (undo.size > 50) undo.removeAt(0)
            redo.clear()
        }
    }
    fun edit(next: PlacementTransformUi) {
        if (next != state.transform) {
            undo.add(state.transform)
            redo.clear()
            onTransformChanged(next)
        }
    }
    fun rotateTo(degrees: Float) {
        val before = currentTransform
        if (before.rotationDegrees != degrees) {
            undo.add(before)
            redo.clear()
            currentOnRotation(degrees)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Text("Drag signature to move · Drag corners to resize · Use the top circle to rotate",
            color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            var outerSize by remember { mutableStateOf(IntSize.Zero) }
            var pageSize by remember { mutableStateOf(IntSize.Zero) }
            val radius = with(LocalDensity.current) { 24.dp.toPx() }
            val density = LocalDensity.current
            val accent = MaterialTheme.colorScheme.primary
            var activeControl by remember { mutableStateOf<SignatureControl?>(null) }
            Box(Modifier.fillMaxSize().onSizeChanged { outerSize = it }.pointerInput(state.signatureUri, radius) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    if (state.signatureUri == null || pageSize.width == 0) return@awaitEachGesture
                    val origin = Offset((outerSize.width - pageSize.width) / 2f, (outerSize.height - pageSize.height) / 2f)
                    val first = down.position - origin
                    val start = currentTransform
                    val control = hitSignatureControl(first, start, pageSize, state.signatureAspect, radius)
                        ?: return@awaitEachGesture
                    activeControl = control
                    down.consume()
                    var anchor = start
                    var anchorPoint = first
                    var wasMulti = false
                    var moved = false
                    var lastApplied = start
                    try {
                        do {
                            val event = awaitPointerEvent()
                            val primary = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!primary.pressed) break
                            val position = primary.position - origin
                            val multi = event.changes.count { it.pressed } > 1 && control == SignatureControl.MOVE
                            val next = if (multi) {
                                val t = currentTransform
                                val pan = event.calculatePan()
                                t.copy(centerXNorm = (t.centerXNorm + pan.x / pageSize.width).coerceIn(0f, 1f),
                                    centerYNorm = (t.centerYNorm + pan.y / pageSize.height).coerceIn(0f, 1f),
                                    scale = (t.scale * event.calculateZoom()).coerceIn(0.2f, 5f),
                                    rotationDegrees = t.rotationDegrees + event.calculateRotation())
                            } else {
                                if (wasMulti) { anchor = currentTransform; anchorPoint = primary.previousPosition - origin }
                                dragSignature(anchor, control, anchorPoint, position, pageSize, state.signatureAspect)
                            }
                            if (multi || moved || (position - first).getDistance() > viewConfiguration.touchSlop) {
                                if (control == SignatureControl.ROTATE) currentOnRotation(next.rotationDegrees)
                                else currentOnChange(next)
                                lastApplied = next
                                moved = true
                                if (multi) { anchor = next; anchorPoint = position }
                            }
                            wasMulti = multi
                            event.changes.forEach { it.consume() }
                        } while (true)
                    } finally {
                        activeControl = null
                        record(start, lastApplied)
                    }
                }
            }, contentAlignment = Alignment.Center) {
                Box(Modifier.padding(32.dp).aspectRatio(state.pageAspect).onSizeChanged { pageSize = it }) {
                    AsyncImage(state.pageUri, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    if (state.signatureUri != null && pageSize.width > 0) {
                        val base = signatureBaseSize(pageSize, state.signatureAspect)
                        Box(Modifier.align(Alignment.Center).size(with(density) { base.x.toDp() }, with(density) { base.y.toDp() })
                            .graphicsLayer {
                                scaleX = state.transform.scale; scaleY = state.transform.scale
                                rotationZ = state.transform.rotationDegrees
                                translationX = (state.transform.centerXNorm - 0.5f) * pageSize.width
                                translationY = (state.transform.centerYNorm - 0.5f) * pageSize.height
                            }) {
                            AsyncImage(state.signatureUri, "Signature", modifier = Modifier.fillMaxSize())
                        }
                        Canvas(Modifier.fillMaxSize().testTag("signature-placement-page").semantics {
                            contentDescription = "Signature placement controls"
                            customActions = listOf(
                                CustomAccessibilityAction("Move signature left") { edit(state.transform.copy(centerXNorm = (state.transform.centerXNorm - .02f).coerceAtLeast(0f))); true },
                                CustomAccessibilityAction("Move signature right") { edit(state.transform.copy(centerXNorm = (state.transform.centerXNorm + .02f).coerceAtMost(1f))); true },
                                CustomAccessibilityAction("Move signature up") { edit(state.transform.copy(centerYNorm = (state.transform.centerYNorm - .02f).coerceAtLeast(0f))); true },
                                CustomAccessibilityAction("Move signature down") { edit(state.transform.copy(centerYNorm = (state.transform.centerYNorm + .02f).coerceAtMost(1f))); true },
                            )
                        }) {
                            val corners = listOf(SignatureControl.TOP_LEFT, SignatureControl.TOP_RIGHT,
                                SignatureControl.BOTTOM_RIGHT, SignatureControl.BOTTOM_LEFT)
                            val points = corners.map { signatureControlPoint(it, state.transform, pageSize, state.signatureAspect, radius) }
                            val outline = Path().apply {
                                moveTo(points[0].x, points[0].y)
                                points.drop(1).forEach { lineTo(it.x, it.y) }; close()
                            }
                            drawPath(outline, Color.Black, style = Stroke(3.dp.toPx()))
                            drawPath(outline, Color.White, style = Stroke(1.dp.toPx()))
                            val rotate = signatureControlPoint(SignatureControl.ROTATE, state.transform, pageSize, state.signatureAspect, radius)
                            val top = (points[0] + points[1]) / 2f
                            drawLine(Color.Black, top, rotate, 3.dp.toPx())
                            drawLine(Color.White, top, rotate, 1.dp.toPx())
                            (corners + SignatureControl.ROTATE).forEach { control ->
                                val point = signatureControlPoint(control, state.transform, pageSize, state.signatureAspect, radius)
                                drawCircle(if (activeControl == control) accent else Color.White, 8.dp.toPx(), point)
                                drawCircle(Color.Black, 8.dp.toPx(), point, style = Stroke(1.5.dp.toPx()))
                            }
                        }
                    }
                }
            }
        }
        FrostedFloatingPillBar(
            backdropLayer = null,
            offsetFromLayer = Offset.Zero,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { redo.add(state.transform); onTransformChanged(undo.removeAt(undo.lastIndex)) }, enabled = undo.isNotEmpty()) {
                    Icon(Icons.AutoMirrored.Filled.Undo, "Undo signature adjustment", tint = if (undo.isNotEmpty()) Color.White else Color.Gray)
                }
                IconButton(onClick = { undo.add(state.transform); onTransformChanged(redo.removeAt(redo.lastIndex)) }, enabled = redo.isNotEmpty()) {
                    Icon(Icons.AutoMirrored.Filled.Redo, "Redo signature adjustment", tint = if (redo.isNotEmpty()) Color.White else Color.Gray)
                }
                IconButton(onClick = { edit(state.transform.copy(scale = (state.transform.scale / 1.1f).coerceAtLeast(0.2f))) }) {
                    Icon(Icons.Filled.Remove, "Make signature smaller", tint = Color.White)
                }
                IconButton(onClick = { edit(state.transform.copy(scale = (state.transform.scale * 1.1f).coerceAtMost(5f))) }) {
                    Icon(Icons.Filled.Add, "Make signature larger", tint = Color.White)
                }
                IconButton(onClick = { rotateTo(currentTransform.rotationDegrees + 90f) }) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_rs_rotate_right),
                        contentDescription = "Rotate signature 90 degrees",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                }
                var menuAnchorBounds by remember { mutableStateOf(Rect.Zero) }
                Box(modifier = Modifier.onGloballyPositioned { menuAnchorBounds = it.boundsInRoot() }) {
                    IconButton(onClick = { showPlacementMenu = true }) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_rs_more),
                            contentDescription = "More signature options",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    FrostedDropdownMenu(
                        expanded = showPlacementMenu,
                        onDismissRequest = { showPlacementMenu = false },
                        anchorBoundsInRoot = menuAnchorBounds,
                        items = listOf(
                            FrostedMenuItem(
                                label = "Reset placement",
                                onClick = { edit(PlacementTransformUi()) },
                            ),
                        ),
                    )
                }
            }
        }
    }
}
