package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PointF
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import com.redisense.rediscan.core.data.CaptureMultiFrameMode
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import coil3.compose.AsyncImage
import com.redisense.rediscan.core.imaging.NativeImaging
import com.redisense.rediscan.core.imaging.Quad
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.redisense.rediscan.core.ui.FrostedDropdownMenu
import com.redisense.rediscan.core.ui.RsTooltipBox
import com.redisense.rediscan.core.ui.FrostedFloatingPillBar
import com.redisense.rediscan.core.ui.FrostedMenuItem
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.R as CoreUiR
import com.redisense.rediscan.core.ui.rsPressScale
import com.redisense.rediscan.core.imaging.EnhanceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.atan2
import kotlin.math.roundToInt

private sealed interface ActiveDragTarget {
    data class Corner(val id: Quad.CornerId) : ActiveDragTarget
    data class Edge(val first: Quad.CornerId, val second: Quad.CornerId) : ActiveDragTarget
}

private val DesignAccent = RsTokens.PrimaryBlue

/** (corner A, corner B, isHorizontalEdge) for each of the 4 sides — corner order doesn't matter, only which pair moves together. */
private val EDGE_HANDLES = listOf(
    Triple(Quad.CornerId.TOP_LEFT, Quad.CornerId.TOP_RIGHT, true),
    Triple(Quad.CornerId.TOP_RIGHT, Quad.CornerId.BOTTOM_RIGHT, false),
    Triple(Quad.CornerId.BOTTOM_RIGHT, Quad.CornerId.BOTTOM_LEFT, true),
    Triple(Quad.CornerId.BOTTOM_LEFT, Quad.CornerId.TOP_LEFT, false),
)

/**
 * Multi-page review after "Done" — the most-used repair tool in the app
 * (SPEC.md §5, DESIGN_PROMPT.md §3), and also the "preview before saving"
 * step: every [pages] entry is still its untouched raw photo (nothing is
 * warped/committed until [onSaveAll]), so the main editor shows it full-size
 * with the auto-detected crop dimmed out around it. Unlike a one-page-at-a-
 * time wizard, all captured pages stay visible and browsable via the bottom
 * filmstrip — tapping one switches which page the corner handles above edit
 * — and there is exactly one Save action, which commits the whole batch at
 * once (matches reference scanner apps' "capture many, edit, Save PDF"
 * flow more closely than a per-photo save-and-advance ever did).
 */
@Composable
fun CaptureReviewScreen(
    pages: List<PendingPage>,
    activeIndex: Int,
    onSelectPage: (Int) -> Unit,
    onQuadChanged: (Quad) -> Unit,
    onSaveAll: () -> Unit,
    onDeleteActive: () -> Unit,
    onRetakeActive: () -> Unit,
    onRotateActive: () -> Unit,
    onRotateLeftActive: (() -> Unit)? = null,
    onSelectAllActive: () -> Unit,
    onRedetectActive: () -> Unit,
    onBackToCamera: () -> Unit,
    modifier: Modifier = Modifier,
    exportingOriginal: Boolean = false,
    reviewTitle: String? = null,
    backLabel: String = "Keep scanning",
    backDescription: String = "Back to camera",
    showBackAction: Boolean = true,
    saveLabel: String = "Save",
    showRetakeAction: Boolean = true,
    saving: Boolean = false,
    saveProgress: Float? = null,
    saveCompleted: Boolean = false,
    backEnabled: Boolean = true,
    saveEnabled: Boolean = true,
    enhanceMode: EnhanceMode? = null,
    onEnhanceModeSelected: ((EnhanceMode) -> Unit)? = null,
    processing: Boolean = false,
    processingMessage: String? = null,
    onCropModeChanged: (CropMode) -> Unit = {},
    maskRevision: Int = 0,
) {
    val density = LocalDensity.current
    val hapticFeedback = LocalHapticFeedback.current
    val activePage = pages.getOrNull(activeIndex)
    val latestActivePage by androidx.compose.runtime.rememberUpdatedState(activePage)
    val maskContext = androidx.compose.ui.platform.LocalContext.current

    var showFilterPreview by remember { mutableStateOf(false) }

    val basePreviewCache = remember { androidx.compose.runtime.mutableStateMapOf<Pair<String, Int>, Bitmap>() }
    val filterPreviewCache = remember { androidx.compose.runtime.mutableStateMapOf<Triple<String, Int, EnhanceMode>, Bitmap>() }

    suspend fun getOrDecodeBase(page: PendingPage): Bitmap? {
        val key = page.id to page.rotationDegrees
        basePreviewCache[key]?.let { return it }
        val decoded = withContext(Dispatchers.IO) {
            val raw = decodeSampledBitmap(page.file, maxDimension = 1200) ?: return@withContext null
            val rotated = rotateBitmapByDegrees(raw, page.rotationDegrees)
            if (rotated !== raw) raw.recycle()
            rotated
        } ?: return null
        if (basePreviewCache.size >= 7) {
            basePreviewCache.keys.firstOrNull { it.first != page.id }?.let { basePreviewCache.remove(it) }
        }
        basePreviewCache[key] = decoded
        return decoded
    }

    var displayedFrame by remember { mutableStateOf<DisplayedReviewFrame?>(null) }

    // Atomic frame swap: image + filter + mask + crop quad update together in one state assignment
    // when switching carousel pages, eliminating async desync flicker.
    LaunchedEffect(activePage?.id, activePage?.rotationDegrees, activePage?.cropMode, enhanceMode, showFilterPreview, maskRevision) {
        val page = activePage
        if (page == null) {
            displayedFrame = null
            return@LaunchedEffect
        }
        val base = getOrDecodeBase(page)
        if (base == null) {
            displayedFrame = null
            return@LaunchedEffect
        }
        val shown = if (showFilterPreview && enhanceMode != null && enhanceMode != EnhanceMode.ORIGINAL) {
            val fKey = Triple(page.id, page.rotationDegrees, enhanceMode)
            filterPreviewCache[fKey] ?: withContext(Dispatchers.Default) {
                val copy = base.copy(Bitmap.Config.ARGB_8888, true)
                if (NativeImaging.applyEnhance(copy, enhanceMode.nativeValue)) copy else base
            }.also {
                if (filterPreviewCache.size >= 16) {
                    filterPreviewCache.keys.firstOrNull { it.first != page.id }?.let { filterPreviewCache.remove(it) }
                }
                filterPreviewCache[fKey] = it
            }
        } else {
            base
        }
        val maskBmp = if (page.cropMode == CropMode.MASK) {
            withContext(Dispatchers.IO) { V2Masks.preview(maskContext, page.file, page.rotationDegrees) }
        } else {
            null
        }
        val current = latestActivePage?.takeIf { it.id == page.id } ?: page
        displayedFrame = DisplayedReviewFrame(
            pageId = page.id,
            rotationDegrees = page.rotationDegrees,
            width = current.width,
            height = current.height,
            quad = current.quad,
            cropMode = current.cropMode,
            bitmap = shown,
            maskBitmap = maskBmp,
            enhanceMode = enhanceMode,
        )
    }

    // Pre-decode adjacent carousel pages so scrubbing left/right is instantaneous.
    LaunchedEffect(activeIndex, pages.size) {
        for (neighborIdx in listOf(activeIndex - 1, activeIndex + 1)) {
            val neighbor = pages.getOrNull(neighborIdx) ?: continue
            val key = neighbor.id to neighbor.rotationDegrees
            if (!basePreviewCache.containsKey(key)) {
                runCatching { getOrDecodeBase(neighbor) }
            }
        }
    }

    // Pre-warm remaining filter previews for the active page so toggling preview ON is instant.
    LaunchedEffect(displayedFrame?.pageId, displayedFrame?.rotationDegrees, enhanceMode) {
        val frame = displayedFrame ?: return@LaunchedEffect
        if (enhanceMode == null) return@LaunchedEffect
        val base = basePreviewCache[frame.pageId to frame.rotationDegrees] ?: return@LaunchedEffect
        for (mode in EnhanceMode.entries) {
            if (mode == EnhanceMode.ORIGINAL) continue
            val fKey = Triple(frame.pageId, frame.rotationDegrees, mode)
            if (filterPreviewCache.containsKey(fKey)) continue
            val rendered = withContext(Dispatchers.Default) {
                val copy = base.copy(Bitmap.Config.ARGB_8888, true)
                if (NativeImaging.applyEnhance(copy, mode.nativeValue)) copy else base
            }
            filterPreviewCache[fKey] = rendered
        }
    }

    val renderFrame = displayedFrame
    val shownBitmap = renderFrame?.bitmap
    val maskPreview = renderFrame?.maskBitmap
    val isShowingCurrentPage = activePage != null && renderFrame != null &&
        renderFrame.pageId == activePage.id && renderFrame.rotationDegrees == activePage.rotationDegrees
    val renderWidth = if (isShowingCurrentPage) activePage!!.width else (renderFrame?.width ?: activePage?.width ?: 1)
    val renderHeight = if (isShowingCurrentPage) activePage!!.height else (renderFrame?.height ?: activePage?.height ?: 1)
    val renderQuad = if (isShowingCurrentPage) activePage!!.quad else (renderFrame?.quad ?: activePage?.quad)
    val renderCropMode = if (isShowingCurrentPage) activePage!!.cropMode else (renderFrame?.cropMode ?: activePage?.cropMode)
    val maskReady = renderCropMode != CropMode.MASK || maskPreview != null

    var activeDragTarget by remember(activePage?.id) { mutableStateOf<ActiveDragTarget?>(null) }

    val modeAndFilterControls: @Composable () -> Unit = {
        if (activePage != null) {
            val isMaskMode = activePage.cropMode == CropMode.MASK
            val nextMode = if (isMaskMode) CropMode.FOUR_POINT else CropMode.MASK
            TranslucentIconButton(
                painter = painterResource(
                    if (isMaskMode) CoreUiR.drawable.ic_rs_crop_mask else CoreUiR.drawable.ic_rs_crop_4point,
                ),
                contentDescription = if (isMaskMode) "Switch to 4-point crop" else "Switch to Mask crop",
                tooltipLabel = if (isMaskMode) "Mask crop" else "4-point crop",
                onClick = { onCropModeChanged(nextMode) },
                diameter = 40.dp,
                enabled = !saving && !exportingOriginal,
                tint = if (isMaskMode) RsTokens.PrimaryBlue else Color.White,
            )
        }
        if (enhanceMode != null && onEnhanceModeSelected != null) {
            TranslucentIconButton(
                painter = painterResource(
                    if (showFilterPreview) CoreUiR.drawable.ic_rs_preview_on else CoreUiR.drawable.ic_rs_preview_off,
                ),
                contentDescription = if (showFilterPreview) "Show original" else "Preview filter",
                tooltipLabel = if (showFilterPreview) "Show original" else "Preview filter",
                onClick = { showFilterPreview = !showFilterPreview },
                diameter = 40.dp,
                enabled = !saving && !exportingOriginal,
                tint = if (showFilterPreview) RsTokens.PrimaryBlueHigh else Color.White,
            )
            ReviewEnhanceModeSelector(
                selected = enhanceMode,
                onSelected = onEnhanceModeSelected,
                enabled = !saving && !exportingOriginal,
            )
        }
    }

    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val cropCanvas: @Composable (Modifier) -> Unit = { canvasModifier ->
        Box(
            modifier = canvasModifier
                // Reserve handle space inside this viewport instead of pushing
                // handle centers away from their actual quad landmarks.
                .testTag("Crop preview")
                .onSizeChanged { boxSize = it }
                .clipToBounds(),
        ) {
            if (renderFrame != null && shownBitmap != null && renderQuad != null && boxSize.width > 0 && boxSize.height > 0) {
                val gutterPx = cropPreviewGutter(boxSize.width.toFloat(), boxSize.height.toFloat(),
                    with(density) { 24.dp.roundToPx().toFloat() })
                val fit = cropPreviewFitRect(
                    boxWidth = boxSize.width.toFloat(),
                    boxHeight = boxSize.height.toFloat(),
                    contentWidth = renderWidth.toFloat(),
                    contentHeight = renderHeight.toFloat(),
                    gutterPx = gutterPx,
                )
                val scaleToFullRes = renderWidth / fit.width

                val corners = Quad.CornerId.entries
                val screenPoints: Map<Quad.CornerId, Offset> = corners.associateWith { id ->
                    val p = renderQuad.corner(id)
                    Offset(fit.left + p.x / scaleToFullRes, fit.top + p.y / scaleToFullRes)
                }

                Image(
                    bitmap = shownBitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(with(density) { gutterPx.toDp() }),
                )

                val tl = screenPoints.getValue(Quad.CornerId.TOP_LEFT)
                val tr = screenPoints.getValue(Quad.CornerId.TOP_RIGHT)
                val br = screenPoints.getValue(Quad.CornerId.BOTTOM_RIGHT)
                val bl = screenPoints.getValue(Quad.CornerId.BOTTOM_LEFT)
                val quadPath = Path().apply {
                    moveTo(tl.x, tl.y)
                    lineTo(tr.x, tr.y)
                    lineTo(br.x, br.y)
                    lineTo(bl.x, bl.y)
                    close()
                }

                val isDetectingQuad = activePage?.detectingQuad == true
                androidx.compose.animation.AnimatedVisibility(
                    visible = !isDetectingQuad,
                    enter = fadeIn(tween(180)),
                    exit = ExitTransition.None,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                // Dim everything OUTSIDE the detected quad so the user can
                // see the full raw photo alongside exactly what was
                // auto-cropped, instead of only ever seeing the already-
                // cropped result. EvenOdd cancels out the overlapping
                // region between the full-screen rect and the quad,
                // leaving just the "outside the quad" area filled.
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val dimPath = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(Offset.Zero, size))
                        addPath(quadPath)
                    }
                    if (renderCropMode == CropMode.MASK) {
                        maskPreview?.let { mask -> drawImage(mask.asImageBitmap(),
                            dstOffset = IntOffset(fit.left.roundToInt(), fit.top.roundToInt()),
                            dstSize = IntSize(fit.width.roundToInt(), fit.height.roundToInt())) }
                    } else drawPath(path = dimPath, color = Color.Black.copy(alpha = 0.6f))

                    // Dashed quad outline connecting the 4 corners (Design
                    // §4, sec-corner) — z-ordered above the dim, below the
                    // handles (drawn next) so the handles stay on top/clickable.
                    if (renderCropMode != CropMode.MASK) drawPath(
                        path = quadPath,
                        color = DesignAccent,
                        style = Stroke(
                            width = 2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f),
                        ),
                    )
                }

                for (id in if (renderCropMode == CropMode.MASK) emptyList() else corners) {
                    val screenPoint = screenPoints.getValue(id)
                    val handleRadiusPx = with(density) { 22.dp.toPx() }
                    CornerHandle(
                        onDragStart = { activeDragTarget = ActiveDragTarget.Corner(id) },
                        onDrag = { dragAmount ->
                            val fullResDelta = Offset(
                                dragAmount.x * scaleToFullRes,
                                dragAmount.y * scaleToFullRes,
                            )
                            val current = renderQuad.corner(id)
                            val updated = PointF(
                                (current.x + fullResDelta.x).coerceIn(0f, renderWidth.toFloat()),
                                (current.y + fullResDelta.y).coerceIn(0f, renderHeight.toFloat()),
                            )
                            onQuadChanged(renderQuad.withCorner(id, updated))
                        },
                        onDragEnd = { activeDragTarget = null },
                        modifier = Modifier.offset {
                            IntOffset(
                                (screenPoint.x - handleRadiusPx).roundToInt(),
                                (screenPoint.y - handleRadiusPx).roundToInt(),
                            )
                        }.testTag("Crop corner ${id.name}"),
                    )
                }

                for (edge in if (renderCropMode == CropMode.MASK) emptyList() else EDGE_HANDLES) {
                    val pointA = screenPoints.getValue(edge.first)
                    val pointB = screenPoints.getValue(edge.second)
                    val midpoint = Offset((pointA.x + pointB.x) / 2f, (pointA.y + pointB.y) / 2f)
                    val angleDegrees = Math.toDegrees(atan2((pointB.y - pointA.y).toDouble(), (pointB.x - pointA.x).toDouble())).toFloat()
                    val edgeHandleRadiusPx = with(density) { 24.dp.toPx() }
                    var activeEdgeSnap by remember(activePage?.id, edge.first, edge.second) { mutableStateOf<EdgeSnapSession?>(null) }
                    var rawNormalOffset by remember(activePage?.id, edge.first, edge.second) { mutableStateOf(0f) }
                    var lastSnapCandidate by remember(activePage?.id, edge.first, edge.second) { mutableStateOf<Float?>(null) }
                    EdgeHandle(
                        horizontal = edge.third,
                        angleDegrees = angleDegrees,
                        onDragStart = {
                            activeDragTarget = ActiveDragTarget.Edge(edge.first, edge.second)
                            rawNormalOffset = 0f
                            lastSnapCandidate = null
                            val page = activePage
                            val quadNow = renderQuad
                            activeEdgeSnap = if (page != null) {
                                EdgeSnapHelper.prepareSession(
                                    bitmap = shownBitmap,
                                    maskAlpha = V2Masks.cachedAlphaIfPresent(page.file, page.rotationDegrees),
                                    renderQuad = quadNow,
                                    edgeFirst = edge.first,
                                    edgeSecond = edge.second,
                                    renderWidth = renderWidth,
                                    renderHeight = renderHeight,
                                )
                            } else null
                        },
                        onDrag = { dragAmount ->
                            val fullResDelta = Offset(
                                dragAmount.x * scaleToFullRes,
                                dragAmount.y * scaleToFullRes,
                            )
                            val session = activeEdgeSnap
                            if (session != null && session.candidatesFullRes.isNotEmpty()) {
                                val deltaNormal = fullResDelta.x * session.normalX + fullResDelta.y * session.normalY
                                rawNormalOffset += deltaNormal
                                val snapThreshFull = with(density) { 14.dp.toPx() } * scaleToFullRes
                                val snapped = findEdgeSnapTarget(
                                    rawOffsetPx = rawNormalOffset,
                                    candidatesPx = session.candidatesFullRes,
                                    snapThresholdPx = snapThreshFull,
                                )
                                if (snapped != null && snapped != lastSnapCandidate) {
                                    hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                lastSnapCandidate = snapped
                                val eff = snapped ?: rawNormalOffset
                                var quad = session.baseQuad
                                for (id in listOf(edge.first, edge.second)) {
                                    val basePt = session.baseQuad.corner(id)
                                    val updated = PointF(
                                        (basePt.x + eff * session.normalX).coerceIn(0f, renderWidth.toFloat()),
                                        (basePt.y + eff * session.normalY).coerceIn(0f, renderHeight.toFloat()),
                                    )
                                    quad = quad.withCorner(id, updated)
                                }
                                onQuadChanged(quad)
                            } else {
                                var quad = checkNotNull(renderQuad)
                                for (id in listOf(edge.first, edge.second)) {
                                    val current = quad.corner(id)
                                    val updated = PointF(
                                        (current.x + fullResDelta.x).coerceIn(0f, renderWidth.toFloat()),
                                        (current.y + fullResDelta.y).coerceIn(0f, renderHeight.toFloat()),
                                    )
                                    quad = quad.withCorner(id, updated)
                                }
                                onQuadChanged(quad)
                            }
                        },
                        onDragEnd = {
                            activeDragTarget = null
                            activeEdgeSnap = null
                            lastSnapCandidate = null
                        },
                        modifier = Modifier.offset {
                            IntOffset(
                                (midpoint.x - edgeHandleRadiusPx).roundToInt(),
                                (midpoint.y - edgeHandleRadiusPx).roundToInt(),
                            )
                        }.testTag("Crop edge ${edge.first.name}"),
                    )
                }

                activeDragTarget?.let { target ->
                    val screenPoint = when (target) {
                        is ActiveDragTarget.Corner -> screenPoints.getValue(target.id)
                        is ActiveDragTarget.Edge -> {
                            val a = screenPoints.getValue(target.first)
                            val b = screenPoints.getValue(target.second)
                            Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
                        }
                    }
                    val edgeAngleDegrees = when (target) {
                        is ActiveDragTarget.Corner -> 0f
                        is ActiveDragTarget.Edge -> {
                            val a = screenPoints.getValue(target.first)
                            val b = screenPoints.getValue(target.second)
                            Math.toDegrees(atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())).toFloat()
                        }
                    }
                    val loupeDiameter = 104.dp
                    val loupeDiameterPx = with(density) { loupeDiameter.toPx() }
                    val marginPx = with(density) { 28.dp.toPx() }
                    val above = screenPoint.y - loupeDiameterPx - marginPx

                    var loupeLeft: Float
                    var loupeTop: Float
                    if (above >= 0f) {
                        loupeLeft = screenPoint.x - loupeDiameterPx / 2f
                        loupeTop = above
                    } else {
                        val toRight = screenPoint.x < boxSize.width / 2f
                        loupeLeft = if (toRight) screenPoint.x + marginPx else screenPoint.x - loupeDiameterPx - marginPx
                        loupeTop = screenPoint.y - loupeDiameterPx / 2f
                    }
                    loupeLeft = loupeLeft.coerceIn(0f, (boxSize.width - loupeDiameterPx).coerceAtLeast(0f))
                    loupeTop = loupeTop.coerceIn(0f, (boxSize.height - loupeDiameterPx).coerceAtLeast(0f))

                    val bitmapPoint = Offset(
                        (screenPoint.x - fit.left) * (shownBitmap.width / fit.width),
                        (screenPoint.y - fit.top) * (shownBitmap.height / fit.height),
                    )
                    val bmpScaleX = shownBitmap.width.toFloat() / renderWidth
                    val bmpScaleY = shownBitmap.height.toFloat() / renderHeight
                    val quadBitmapPoints = listOf(
                        renderQuad.topLeft,
                        renderQuad.topRight,
                        renderQuad.bottomRight,
                        renderQuad.bottomLeft,
                    ).map { Offset(it.x * bmpScaleX, it.y * bmpScaleY) }

                    MagnifierLoupe(
                        sourceBitmap = shownBitmap,
                        focalPoint = bitmapPoint,
                        diameter = loupeDiameter,
                        zoom = 2.0f,
                        quadBitmapPoints = quadBitmapPoints,
                        isCorner = target is ActiveDragTarget.Corner,
                        edgeAngleDegrees = edgeAngleDegrees,
                        modifier = Modifier.offset {
                            IntOffset(loupeLeft.roundToInt(), loupeTop.roundToInt())
                        },
                    )
                }
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = isDetectingQuad,
                    enter = fadeIn(tween(160)),
                    exit = fadeOut(tween(150)),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .background(Color(0xCC141518), CircleShape)
                            .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 1.75.dp,
                            color = Color.White,
                        )
                        Text(
                            text = "Detecting edges…",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        )
                    }
                }
            } else {
                Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (processing || activePage != null) CircularProgressIndicator(color = DesignAccent)
                    Text(
                        if (processing || activePage != null) "Preparing image…" else processingMessage ?: "No images to review",
                        modifier = Modifier.padding(top = 12.dp), color = Color.White,
                    )
                }
            }
        }
    }

    val backInteraction = remember { MutableInteractionSource() }
    val saveInteraction = remember { MutableInteractionSource() }
    val canSave = saveEnabled && maskReady && !processing && activePage != null && !saving && !exportingOriginal

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(RsTokens.OledBlack)
            .navigationBarsPadding(),
    ) {
        val isExpanded = maxWidth >= 600.dp
        if (isExpanded) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding(),
            ) {
                Column(
                    modifier = Modifier
                        .width(264.dp)
                        .fillMaxHeight()
                        .background(Color(0xFF101114))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TranslucentIconButton(
                            painter = painterResource(CoreUiR.drawable.ic_rs_back),
                            contentDescription = backDescription,
                            onClick = onBackToCamera,
                            diameter = 38.dp,
                            enabled = backEnabled,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            reviewTitle ?: if (activePage != null) "Page ${activeIndex + 1} of ${pages.size}" else "Crop review",
                            color = RsTokens.TextPrimary,
                            fontFamily = RsTokens.SecFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            maxLines = 1,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.Start),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        modeAndFilterControls()
                    }

                    val railListState = rememberLazyListState()
                    val railHaptics = LocalHapticFeedback.current
                    val railScope = rememberCoroutineScope()
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        val topPad = maxHeight * 0.22f
                        val bottomPad = maxHeight * 0.45f
                        val centeredIndex by remember(pages.size, activeIndex) {
                            derivedStateOf {
                                val info = railListState.layoutInfo
                                if (info.visibleItemsInfo.isEmpty()) return@derivedStateOf activeIndex
                                info.visibleItemsInfo
                                    .filter { it.index in pages.indices }
                                    .minByOrNull { kotlin.math.abs(it.offset) }
                                    ?.index ?: activeIndex
                            }
                        }
                        LaunchedEffect(centeredIndex) {
                            if (centeredIndex != activeIndex && centeredIndex in pages.indices) {
                                railHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectPage(centeredIndex)
                            }
                        }
                        LaunchedEffect(activeIndex, pages.size) {
                            if (activeIndex != centeredIndex && activeIndex in pages.indices) {
                                railListState.animateScrollToItem(activeIndex)
                            }
                        }
                        LazyColumn(
                            state = railListState,
                            flingBehavior = rememberSnapFlingBehavior(railListState),
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            contentPadding = PaddingValues(top = topPad, bottom = bottomPad),
                        ) {
                            itemsIndexed(pages, key = { _, page -> page.id }) { index, page ->
                                val isSelected = index == activeIndex
                                val cardScale = if (isSelected) 1.0f else 0.92f
                                val cardAlpha = if (isSelected) 1.0f else 0.65f
                                FilmstripThumbnail(
                                    page = page,
                                    selected = isSelected,
                                    onClick = { railScope.launch { railListState.animateScrollToItem(index) } },
                                    modifier = Modifier
                                        .width(188.dp)
                                        .aspectRatio(3f / 4f)
                                        .graphicsLayer {
                                            scaleX = cardScale
                                            scaleY = cardScale
                                            alpha = cardAlpha
                                        }
                                        .semantics { contentDescription = "Page ${index + 1}" },
                                )
                            }
                            if (processing) item(key = "preparing-capture") {
                                Column(
                                    modifier = Modifier
                                        .width(188.dp)
                                        .aspectRatio(3f / 4f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                        .semantics { contentDescription = "Processing capture" },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(24.dp), color = DesignAccent, strokeWidth = 2.dp)
                                    Text("Preparing…", color = Color.White, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (showRetakeAction) {
                            ReviewActionButton(painter = painterResource(CoreUiR.drawable.ic_rs_retake), label = "Retake", onClick = onRetakeActive, modifier = Modifier.weight(1f), enabled = activePage != null && !saving && !processing)
                        }
                        ReviewActionButton(painter = painterResource(CoreUiR.drawable.ic_rs_rotate_right), label = "Rotate", onClick = onRotateActive, modifier = Modifier.weight(1f), enabled = activePage != null && !saving)
                        ReviewActionButton(icon = Icons.Filled.CropFree, label = "All", onClick = onSelectAllActive, modifier = Modifier.weight(1f), enabled = activePage != null && !saving)
                        ReviewActionButton(icon = Icons.Filled.Refresh, label = "Detect", onClick = onRedetectActive, modifier = Modifier.weight(1f), enabled = activePage != null && !saving)
                        ReviewActionButton(painter = painterResource(CoreUiR.drawable.ic_rs_trash), label = "Delete", onClick = onDeleteActive, modifier = Modifier.weight(1f), tint = RsTokens.ErrorRed, enabled = activePage != null && !saving)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (showBackAction) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp)
                                    .rsPressScale(backInteraction)
                                    .clip(CircleShape)
                                    .border(1.dp, Color.White.copy(alpha = 0.38f), CircleShape)
                                    .clickable(interactionSource = backInteraction, indication = null, enabled = backEnabled, onClick = onBackToCamera)
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    backLabel,
                                    color = Color.White.copy(alpha = if (backEnabled) 0.9f else 0.4f),
                                    fontFamily = RsTokens.SecFontFamily,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                )
                            }
                        }
                        ReviewSaveButton(
                            label = saveLabel,
                            saving = saving,
                            saveProgress = saveProgress,
                            saveCompleted = saveCompleted,
                            enabled = canSave,
                            activeHighlight = saveEnabled && maskReady && !processing && activePage != null,
                            interactionSource = saveInteraction,
                            onClick = onSaveAll,
                            height = 44.dp,
                            horizontalPadding = 10.dp,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(Color(0xFF222226)),
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(12.dp),
                ) {
                    if (renderCropMode == CropMode.MASK) Text(
                        if (maskReady) "Visible outline · straightened" else "Preparing mask… Choose 4-point if unavailable.",
                        color = Color.White, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp),
                    )
                    cropCanvas(Modifier.weight(1f).fillMaxWidth())
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TranslucentIconButton(
                        painter = painterResource(CoreUiR.drawable.ic_rs_back),
                        contentDescription = backDescription,
                        onClick = onBackToCamera,
                        diameter = 40.dp,
                        enabled = backEnabled,
                    )
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            reviewTitle ?: if (activePage != null) "Page ${activeIndex + 1} of ${pages.size}" else "Crop review",
                            color = RsTokens.TextPrimary,
                            fontFamily = RsTokens.SecFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        modeAndFilterControls()
                    }
                }

                if (renderCropMode == CropMode.MASK) Text(
                    if (maskReady) "Visible outline · straightened" else "Preparing mask… Choose 4-point if unavailable.",
                    color = Color.White, fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally),
                )

                cropCanvas(Modifier.weight(1f).fillMaxWidth())

                // Floating frosted pill action bar.
                FrostedFloatingPillBar(
                    backdropLayer = null,
                    offsetFromLayer = Offset.Zero,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        if (showRetakeAction) ReviewActionButton(painter = painterResource(CoreUiR.drawable.ic_rs_retake), label = "Retake", onClick = onRetakeActive, modifier = Modifier.weight(1f), enabled = activePage != null && !saving && !processing)
                        ReviewActionButton(painter = painterResource(CoreUiR.drawable.ic_rs_rotate_right), label = "Rotate", onClick = onRotateActive, modifier = Modifier.weight(1f), enabled = activePage != null && !saving)
                        ReviewActionButton(icon = Icons.Filled.CropFree, label = "Select all", onClick = onSelectAllActive, modifier = Modifier.weight(1f), enabled = activePage != null && !saving)
                        ReviewActionButton(icon = Icons.Filled.Refresh, label = "Re-detect", onClick = onRedetectActive, modifier = Modifier.weight(1f), enabled = activePage != null && !saving)
                        ReviewActionButton(painter = painterResource(CoreUiR.drawable.ic_rs_trash), label = "Delete", onClick = onDeleteActive, modifier = Modifier.weight(1f), tint = RsTokens.ErrorRed, enabled = activePage != null && !saving)
                    }
                }

                FilmstripCarousel(
                    pages = pages,
                    activeIndex = activeIndex,
                    onSelectPage = onSelectPage,
                    processing = processing,
                    modifier = Modifier.fillMaxWidth().height(112.5.dp),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = if (showBackAction) Arrangement.SpaceBetween else Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showBackAction) {
                        Box(
                            modifier = Modifier
                                .height(48.dp)
                                .rsPressScale(backInteraction)
                                .clip(CircleShape)
                                .border(1.dp, Color.White.copy(alpha = 0.38f), CircleShape)
                                .clickable(interactionSource = backInteraction, indication = null, enabled = backEnabled, onClick = onBackToCamera)
                                .padding(horizontal = 20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                backLabel,
                                color = Color.White.copy(alpha = if (backEnabled) 0.9f else 0.4f),
                                fontFamily = RsTokens.SecFontFamily,
                                fontWeight = FontWeight.Medium,
                                fontSize = 14.sp,
                            )
                        }
                    }
                    ReviewSaveButton(
                        label = saveLabel,
                        saving = saving,
                        saveProgress = saveProgress,
                        saveCompleted = saveCompleted,
                        enabled = canSave,
                        activeHighlight = saveEnabled && maskReady && !processing && activePage != null,
                        interactionSource = saveInteraction,
                        onClick = onSaveAll,
                        height = 48.dp,
                        horizontalPadding = 28.dp,
                        fontSize = 15.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReviewEnhanceModeSelector(selected: EnhanceMode, onSelected: (EnhanceMode) -> Unit, enabled: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    var anchorBounds by remember { mutableStateOf(Rect.Zero) }
    LaunchedEffect(enabled) { if (!enabled) expanded = false }
    Box(modifier = Modifier.onGloballyPositioned { anchorBounds = it.boundsInRoot() }) {
        TranslucentIconButton(
            painter = painterResource(CoreUiR.drawable.ic_rs_filter),
            contentDescription = "Filter: ${selected.reviewLabel()}",
            tooltipLabel = "Filter",
            onClick = { expanded = true },
            diameter = 40.dp,
            enabled = enabled,
            tint = Color.Unspecified,
            modifier = Modifier.semantics {
                stateDescription = "Selected filter: ${selected.reviewLabel()}"
            },
        )
        FrostedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            anchorBoundsInRoot = anchorBounds,
            items = EnhanceMode.entries.sortedBy(EnhanceMode::displayOrder).map { mode ->
                FrostedMenuItem(
                    label = mode.reviewLabel(),
                    selected = mode == selected,
                    enabled = enabled,
                    onClick = { onSelected(mode) },
                )
            },
        )
    }
}

private fun EnhanceMode.reviewLabel(): String = when (this) {
    EnhanceMode.ORIGINAL -> "Original"
    EnhanceMode.CLEAN_DOCUMENT -> "Clean Document"
    EnhanceMode.MAGIC_COLOR -> "Magic Color"
    EnhanceMode.GRAYSCALE -> "Grayscale"
    EnhanceMode.BLACK_AND_WHITE -> "Black & White"
}

@Composable
private fun ReviewActionButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Color.White, enabled: Boolean = true) {
    ReviewActionButton(
        painter = rememberVectorPainter(icon),
        label = label,
        onClick = onClick,
        modifier = modifier,
        tint = tint,
        enabled = enabled,
    )
}

@Composable
private fun ReviewActionButton(painter: Painter, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Color.White, enabled: Boolean = true) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier.clickable(enabled = enabled, onClick = onClick).padding(4.dp)) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.1f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painter, contentDescription = label, tint = tint.copy(alpha = if (enabled) tint.alpha else 0.35f))
        }
        Text(
            label,
            color = tint.copy(alpha = 0.85f),
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
            overflow = androidx.compose.ui.text.style.TextOverflow.Clip,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun TranslucentIconButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, diameter: Dp, modifier: Modifier = Modifier, enabled: Boolean = true) {
    TranslucentIconButton(
        painter = rememberVectorPainter(icon),
        contentDescription = contentDescription,
        onClick = onClick,
        diameter = diameter,
        modifier = modifier,
        enabled = enabled,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TranslucentIconButton(
    painter: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    diameter: Dp,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.White,
    tooltipLabel: String = contentDescription,
) {
    RsTooltipBox(tooltip = tooltipLabel, modifier = modifier) { onLongClick ->
        Box(
            modifier = Modifier
                .size(diameter)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.12f))
                .combinedClickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                    onLongClick = onLongClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painter,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.alpha(if (enabled) 1f else 0.45f),
            )
        }
    }
}

/**
 * A centered, swipeable carousel — the standard "symmetric contentPadding +
 * snap-to-start fling behavior" trick: with side padding equal to
 * (viewport - itemWidth) / 2, snapping an item's start to the content
 * area's start is mathematically the same as centering it. Selection
 * (reported via [onSelectPage]) tracks whichever item is nearest the
 * viewport's center continuously during a drag, not just once it settles —
 * matches "image keeps changing as you drag," with a haptic tick per page
 * crossed.
 */
@Composable
private fun FilmstripCarousel(
    pages: List<PendingPage>,
    activeIndex: Int,
    onSelectPage: (Int) -> Unit,
    modifier: Modifier = Modifier,
    processing: Boolean = false,
) {
    val itemWidth = 72.dp
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()

    BoxWithConstraints(modifier = modifier) {
        val sidePadding = ((maxWidth - itemWidth) / 2).coerceAtLeast(0.dp)

        // Nearest-to-center item, recomputed from live scroll geometry —
        // this is what makes selection track continuously during a drag
        // instead of only on fling-settle.
        val centerIndex by remember(pages.size, activeIndex) {
            derivedStateOf {
                val info = listState.layoutInfo
                if (info.visibleItemsInfo.isEmpty()) return@derivedStateOf activeIndex
                val viewportCenter = (info.viewportStartOffset + info.viewportEndOffset) / 2
                info.visibleItemsInfo.filter { it.index in pages.indices }
                    .minByOrNull { kotlin.math.abs((it.offset + it.size / 2) - viewportCenter) }?.index ?: activeIndex
            }
        }

        LaunchedEffect(centerIndex) {
            if (centerIndex != activeIndex && centerIndex in pages.indices) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSelectPage(centerIndex)
            }
        }

        // Programmatic correction for activeIndex changes that DIDN'T come
        // from this carousel's own scroll (Retake/Delete/Rotate changing
        // the active page directly) — guarded by the centerIndex check
        // above so it never fights an in-progress user drag.
        LaunchedEffect(activeIndex, pages.size) {
            if (activeIndex != centerIndex && activeIndex in pages.indices) {
                listState.animateScrollToItem(activeIndex)
            }
        }

        LazyRow(
            state = listState,
            flingBehavior = rememberSnapFlingBehavior(listState),
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            contentPadding = PaddingValues(horizontal = sidePadding, vertical = 9.dp),
        ) {
            itemsIndexed(pages, key = { _, page -> page.id }) { index, page ->
                FilmstripThumbnail(
                    page = page,
                    selected = index == activeIndex,
                    onClick = { coroutineScope.launch { listState.animateScrollToItem(index) } },
                    modifier = Modifier.width(itemWidth).fillMaxHeight().semantics { contentDescription = "Page ${index + 1}" },
                )
            }
            if (processing) item(key = "preparing-capture") {
                Column(
                    modifier = Modifier.width(itemWidth).fillMaxHeight()
                        .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
                        .semantics { contentDescription = "Processing capture" },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), color = DesignAccent, strokeWidth = 2.dp)
                    Text("Preparing…", color = Color.White, fontSize = 10.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}

@Composable
private fun FilmstripThumbnail(page: PendingPage, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val thumbShape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .clip(thumbShape)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) RsTokens.TextPrimary else Color.White.copy(alpha = 0.22f),
                shape = thumbShape,
            )
            .clickable(onClick = onClick),
    ) {
        val baseThumb by produceState<Bitmap?>(initialValue = null, page.file) {
            value = withContext(Dispatchers.IO) { decodeSampledBitmap(page.file, maxDimension = 600) }
        }
        val displayThumb = remember(baseThumb, page.rotationDegrees) {
            baseThumb?.let { rotateBitmapByDegrees(it, page.rotationDegrees) }
        }
        if (displayThumb != null) {
            Image(
                bitmap = displayThumb.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // ponytail: an outline over the raw thumbnail, not a true warped
        // crop render (that would mean a native warp pass per thumbnail on
        // every quad edit) — accurate enough to show what will be kept,
        // upgrade to real cropped thumbnails if that's ever not enough.
        Canvas(modifier = Modifier.fillMaxSize()) {
            val sx = this.size.width / page.width
            val sy = this.size.height / page.height
            val q = page.quad
            val path = Path().apply {
                moveTo(q.topLeft.x * sx, q.topLeft.y * sy)
                lineTo(q.topRight.x * sx, q.topRight.y * sy)
                lineTo(q.bottomRight.x * sx, q.bottomRight.y * sy)
                lineTo(q.bottomLeft.x * sx, q.bottomLeft.y * sy)
                close()
            }
            drawPath(path, color = DesignAccent, style = Stroke(width = 1.5.dp.toPx()))
        }
    }
}

private data class DisplayedReviewFrame(
    val pageId: String,
    val rotationDegrees: Int,
    val width: Int,
    val height: Int,
    val quad: Quad,
    val cropMode: CropMode,
    val bitmap: Bitmap,
    val maskBitmap: Bitmap?,
    val enhanceMode: EnhanceMode?,
)

private fun decodeSampledBitmap(file: File, maxDimension: Int): Bitmap? =
    if (file.isFile) StagedImageIO.decodeStagedSampled(file, maxDimension) else null

@Composable
private fun ReviewSaveButton(
    label: String,
    saving: Boolean,
    saveProgress: Float?,
    saveCompleted: Boolean,
    enabled: Boolean,
    activeHighlight: Boolean,
    interactionSource: MutableInteractionSource,
    onClick: () -> Unit,
    height: androidx.compose.ui.unit.Dp,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    fontSize: androidx.compose.ui.unit.TextUnit,
    modifier: Modifier = Modifier,
) {
    val showRing = saving || saveCompleted
    val targetProgress = when {
        saveCompleted -> 1f
        saving -> (saveProgress ?: 0f).coerceIn(0f, 1f)
        else -> 0f
    }
    val animatedProgress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = tween(220),
        label = "saveRingProgress",
    )
    val trackPath = remember { Path() }
    val segmentPath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }

    Box(
        modifier = modifier
            .height(height)
            .rsPressScale(interactionSource)
            .clip(CircleShape)
            .background(RsTokens.PrimaryBlue.copy(alpha = if (activeHighlight || showRing) 1f else 0.35f))
            .drawWithContent {
                drawContent()
                if (showRing) {
                    val strokePx = 1.75.dp.toPx()
                    val inset = strokePx / 2f
                    val w = size.width
                    val h = size.height
                    val r = ((h - strokePx) / 2f).coerceAtLeast(1f)
                    if (w > r * 2f + strokePx) {
                        trackPath.reset()
                        trackPath.moveTo(w / 2f, inset)
                        trackPath.lineTo(w - r - inset, inset)
                        trackPath.arcTo(
                            rect = androidx.compose.ui.geometry.Rect(w - 2f * r - inset, inset, w - inset, h - inset),
                            startAngleDegrees = -90f,
                            sweepAngleDegrees = 180f,
                            forceMoveTo = false,
                        )
                        trackPath.lineTo(r + inset, h - inset)
                        trackPath.arcTo(
                            rect = androidx.compose.ui.geometry.Rect(inset, inset, inset + 2f * r, h - inset),
                            startAngleDegrees = 90f,
                            sweepAngleDegrees = 180f,
                            forceMoveTo = false,
                        )
                        trackPath.close()

                        drawPath(
                            path = trackPath,
                            color = Color.White.copy(alpha = 0.18f),
                            style = Stroke(width = strokePx),
                        )
                        if (animatedProgress > 0f) {
                            pathMeasure.setPath(trackPath, forceClosed = true)
                            segmentPath.reset()
                            pathMeasure.getSegment(
                                startDistance = 0f,
                                stopDistance = pathMeasure.length * animatedProgress,
                                destination = segmentPath,
                                startWithMoveTo = true,
                            )
                            drawPath(
                                path = segmentPath,
                                color = Color.White,
                                style = Stroke(width = strokePx, cap = StrokeCap.Round),
                            )
                        }
                    }
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = horizontalPadding),
        contentAlignment = Alignment.Center,
    ) {
        if (saveCompleted) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = "Saved",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        } else {
            Text(
                if (saving) "Processing" else label,
                color = Color.White,
                fontFamily = RsTokens.SecFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = fontSize,
                maxLines = 1,
            )
        }
    }
}
