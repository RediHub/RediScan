package com.redisense.rediscan.feature.library

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.redisense.rediscan.core.ui.FrostedFloatingPillBar
import com.redisense.rediscan.core.ui.RsBottomDialog
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.R as CoreUiR
import com.redisense.rediscan.core.ui.rsPressScale
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/** Finger-drawn signature capture — confirmed no freehand-drawing canvas exists anywhere else in this codebase, this is new. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignatureDrawScreen(
    onSaved: (signatureId: String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SignatureLibraryViewModel = hiltViewModel(),
) {
    var strokes by remember { mutableStateOf(listOf<List<Offset>>()) }
    var currentStroke by remember { mutableStateOf(listOf<Offset>()) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var showNameDialog by remember { mutableStateOf(false) }
    var signatureCount by remember { mutableIntStateOf(0) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RsTokens.OledBlack)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(RsTokens.ActionBarHeight)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onCancel) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_back),
                    contentDescription = "Cancel",
                    tint = RsTokens.TextPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                "Draw signature",
                fontFamily = RsTokens.SecFontFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 20.sp,
                color = RsTokens.TextPrimary,
                modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
            val saveInteraction = remember { MutableInteractionSource() }
            val canSave = strokes.isNotEmpty()
            Box(
                modifier = Modifier
                    .height(38.dp)
                    .rsPressScale(saveInteraction)
                    .clip(CircleShape)
                    .background(RsTokens.PrimaryBlue.copy(alpha = if (canSave) 1f else 0.35f))
                    .clickable(interactionSource = saveInteraction, indication = null, enabled = canSave) {
                        showNameDialog = true
                    }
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

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(16.dp)
                .clip(RoundedCornerShape(RsTokens.CardCornerRadius))
                .background(Color.White)
                .onSizeChanged { canvasSize = it }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset -> currentStroke = listOf(offset) },
                        onDragEnd = { strokes = strokes + listOf(currentStroke); currentStroke = emptyList() },
                        onDragCancel = { strokes = strokes + listOf(currentStroke); currentStroke = emptyList() },
                        onDrag = { change, _ -> currentStroke = currentStroke + change.position },
                    )
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                for (stroke in strokes + listOf(currentStroke)) {
                    if (stroke.size < 2) continue
                    val path = Path().apply {
                        moveTo(stroke.first().x, stroke.first().y)
                        for (point in stroke.drop(1)) lineTo(point.x, point.y)
                    }
                    drawPath(path, color = Color.Black, style = Stroke(width = 8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }

        FrostedFloatingPillBar(
            backdropLayer = null,
            offsetFromLayer = Offset.Zero,
            shape = CircleShape,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 24.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Undo",
                    fontFamily = RsTokens.SecFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    color = if (strokes.isNotEmpty()) RsTokens.TextPrimary else RsTokens.TextSecondary.copy(alpha = 0.45f),
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(enabled = strokes.isNotEmpty()) { strokes = strokes.dropLast(1) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
                IconButton(
                    onClick = { strokes = emptyList(); currentStroke = emptyList() },
                    enabled = strokes.isNotEmpty(),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_rs_trash),
                        contentDescription = "Clear",
                        tint = if (strokes.isNotEmpty()) RsTokens.ErrorRed else RsTokens.TextSecondary.copy(alpha = 0.45f),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }

    if (showNameDialog) {
        var name by remember { mutableStateOf("Signature ${signatureCount + 1}") }
        RsBottomDialog(
            title = "Name this signature",
            onDismissRequest = { showNameDialog = false },
            confirmLabel = "Save",
            onConfirm = {
                showNameDialog = false
                val pngBytes = renderStrokesToPng(strokes, canvasSize)
                if (pngBytes != null) {
                    viewModel.createSignature(name, pngBytes) { onSaved(it.id) }
                }
            },
        ) {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
    }
}

private fun renderStrokesToPng(strokes: List<List<Offset>>, canvasSize: IntSize): ByteArray? {
    if (canvasSize.width <= 0 || canvasSize.height <= 0) return null
    val allPoints = strokes.flatten()
    if (allPoints.isEmpty()) return null

    val padding = 24f
    val minX = max(0f, allPoints.minOf { it.x } - padding)
    val minY = max(0f, allPoints.minOf { it.y } - padding)
    val maxX = min(canvasSize.width.toFloat(), allPoints.maxOf { it.x } + padding)
    val maxY = min(canvasSize.height.toFloat(), allPoints.maxOf { it.y } + padding)
    val cropWidth = (maxX - minX).toInt().coerceAtLeast(1)
    val cropHeight = (maxY - minY).toInt().coerceAtLeast(1)

    val bitmap = Bitmap.createBitmap(cropWidth, cropHeight, Bitmap.Config.ARGB_8888) // transparent background — no eraseColor
    val canvas = AndroidCanvas(bitmap)
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        style = AndroidPaint.Style.STROKE
        strokeWidth = 8f
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    for (stroke in strokes) {
        if (stroke.size < 2) continue
        val path = AndroidPath().apply {
            moveTo(stroke.first().x - minX, stroke.first().y - minY)
            for (point in stroke.drop(1)) lineTo(point.x - minX, point.y - minY)
        }
        canvas.drawPath(path, paint)
    }

    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    bitmap.recycle()
    return out.toByteArray()
}
