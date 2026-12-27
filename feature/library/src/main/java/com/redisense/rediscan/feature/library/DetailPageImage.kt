package com.redisense.rediscan.feature.library

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import coil3.compose.AsyncImage
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.size.Precision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sqrt

private data class DetailRegionFrame(val region: ViewerRegion, val bitmap: Bitmap)

/** Screen preview plus a native-detail visible crop; never decode an entire 50MP bitmap. */
@Composable
internal fun DetailPageImage(
    uri: Uri?,
    sourceWidth: Int,
    sourceHeight: Int,
    imageSize: IntSize,
    viewportSize: IntSize,
    zoom: Float,
    pan: Offset,
    active: Boolean,
    previewUri: Uri? = null,
) {
    val context = LocalContext.current
    val decoder by produceState<ViewerRegionDecoder?>(initialValue = null, uri, active) {
        value = null
        if (active && uri != null) {
            var opened: ViewerRegionDecoder? = null
            try {
                // Assign before leaving the dispatcher so cancellation cannot strand a decoder.
                withContext(Dispatchers.IO) { opened = ViewerRegionDecoder.open(context, uri) }
                value = opened
                awaitCancellation()
            } finally {
                value = null
                withContext(NonCancellable + Dispatchers.IO) { opened?.close() }
            }
        }
    }
    var regionFailed by remember(uri, decoder) { mutableStateOf(false) }
    var detailFrame by remember(uri, decoder) { mutableStateOf<DetailRegionFrame?>(null) }
    val fittedScale = decoder?.let {
        min(imageSize.width.toFloat() / it.width, imageSize.height.toFloat() / it.height)
    } ?: 0f
    val requestedRegion = if (active && !regionFailed && decoder != null) viewerRegion(
        decoder!!.width, decoder!!.height,
        decoder!!.width * fittedScale, decoder!!.height * fittedScale,
        viewportSize.width.toFloat(), viewportSize.height.toFloat(), zoom, pan.x, pan.y,
    ) else null
    val latestRegion by rememberUpdatedState(requestedRegion)

    LaunchedEffect(uri, decoder) {
        val currentDecoder = decoder ?: return@LaunchedEffect
        snapshotFlow { latestRegion }.collectLatest { region ->
            if (region == null) {
                detailFrame = null
            } else {
                // Retain the last crop while fingers move; replace after a brief settling period.
                delay(80)
                val bitmap = withContext(Dispatchers.IO) { currentDecoder.decode(region) }
                if (bitmap == null) {
                    detailFrame = null
                    regionFailed = true
                } else {
                    detailFrame = DetailRegionFrame(region, bitmap)
                }
            }
        }
    }

    // Supply explicit pixels: layout constraints alone ignore graphicsLayer's zoom transform.
    // Two decoded pixels per fitted screen pixel improve fine ink before any pinch gesture.
    // Unsupported region/EXIF paths increase this target in stable integer zoom steps instead.
    // Adjacent pages use the same fitted resolution as the current page. Activating
    // a page must not throw away its prefetched image and start another request.
    val factor = if (!active || (decoder != null && !regionFailed)) 2f else
        (ceil(zoom.toDouble()).toFloat() * 2f).coerceIn(2f, 10f)
    val nativeWidth = decoder?.width ?: sourceWidth
    val nativeHeight = decoder?.height ?: sourceHeight
    val wantedWidth = min(nativeWidth.takeIf { it > 0 }?.toFloat() ?: Float.MAX_VALUE,
        imageSize.width * factor).coerceAtLeast(1f)
    val wantedHeight = min(nativeHeight.takeIf { it > 0 }?.toFloat() ?: Float.MAX_VALUE,
        imageSize.height * factor).coerceAtLeast(1f)
    val budgetScale = min(1f, min(4096f / maxOf(wantedWidth, wantedHeight),
        sqrt(8_000_000f / (wantedWidth * wantedHeight))))
    val target = IntSize((wantedWidth * budgetScale).toInt().coerceAtLeast(1),
        (wantedHeight * budgetScale).toInt().coerceAtLeast(1))
    val request = remember(context, uri, previewUri, target) {
        ImageRequest.Builder(context).data(uri ?: previewUri).size(target.width, target.height)
            .precision(Precision.EXACT).build()
    }
    val thumbnail = rememberAsyncImagePainter(previewUri)
    var lastPreview by remember(uri, previewUri) { mutableStateOf<Painter?>(null) }
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    Box(Modifier.fillMaxSize()) {
        AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
            placeholder = lastPreview ?: thumbnail,
            error = lastPreview ?: thumbnail,
            fallback = thumbnail,
            onSuccess = { lastPreview = it.painter })
        val frame = detailFrame
        val currentDecoder = decoder
        if (frame != null && currentDecoder != null && active) {
            Canvas(Modifier.fillMaxSize()) {
                // Match Coil's fit/letterboxing even if a restored row has missing dimensions.
                val fit = min(size.width / currentDecoder.width, size.height / currentDecoder.height)
                val left = (size.width - currentDecoder.width * fit) / 2f
                val top = (size.height - currentDecoder.height * fit) / 2f
                val r = frame.region
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawBitmap(frame.bitmap, null,
                        RectF(left + r.left * fit, top + r.top * fit,
                            left + r.right * fit, top + r.bottom * fit), paint)
                }
            }
        }
    }
    // Published bitmaps are released by GC, rather than recycled while a render frame uses them.
}
