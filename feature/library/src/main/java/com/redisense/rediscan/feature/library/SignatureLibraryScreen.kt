package com.redisense.rediscan.feature.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.redisense.rediscan.core.ui.RsBottomDialog
import com.redisense.rediscan.core.ui.RsCollapsingScaffold
import com.redisense.rediscan.core.ui.RsInsetDivider
import com.redisense.rediscan.core.ui.RsSwitch
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.RsTooltipIconButton
import com.redisense.rediscan.core.ui.R as CoreUiR
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redisense.rediscan.core.data.SignatureEntity
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignatureLibraryScreen(
    onNavigateBack: () -> Unit,
    onNavigateToDraw: () -> Unit,
    modifier: Modifier = Modifier,
    // Non-null = reached from a page's "add signature" action — tapping a row (or finishing a
    // draw/import) routes to that page's placement editor instead of just staying on this list.
    onPicked: ((signatureId: String) -> Unit)? = null,
    viewModel: SignatureLibraryViewModel = hiltViewModel(),
) {
    val signatures by viewModel.signatures.collectAsStateWithLifecycle()
    var importUri by remember { mutableStateOf<Uri?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> importUri = uri }

    RsCollapsingScaffold(
        title = "Signatures",
        modifier = modifier,
        navigationIcon = {
            RsTooltipIconButton(tooltip = "Back", onClick = onNavigateBack) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_back),
                    contentDescription = null,
                    tint = RsTokens.TextPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        },
        actions = {
            RsTooltipIconButton(tooltip = "Add signature", onClick = onNavigateToDraw) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_add_signature),
                    contentDescription = null,
                    tint = RsTokens.TextPrimary,
                    modifier = Modifier.size(24.dp),
                )
            }
            RsTooltipIconButton(tooltip = "Import signature", onClick = { importLauncher.launch("image/*") }) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_import),
                    contentDescription = null,
                    tint = RsTokens.TextPrimary,
                    modifier = Modifier.size(24.dp),
                )
            }
        },
    ) {
        if (signatures.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "No saved signatures yet",
                    fontFamily = RsTokens.SecFontFamily,
                    color = RsTokens.TextSecondary,
                    fontSize = 15.sp,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
            ) {
                itemsIndexed(signatures, key = { _, it -> it.id }) { index, signature ->
                    val shape = when {
                        signatures.size == 1 -> RoundedCornerShape(RsTokens.CardCornerRadius)
                        index == 0 -> RoundedCornerShape(topStart = RsTokens.CardCornerRadius, topEnd = RsTokens.CardCornerRadius)
                        index == signatures.lastIndex -> RoundedCornerShape(bottomStart = RsTokens.CardCornerRadius, bottomEnd = RsTokens.CardCornerRadius)
                        else -> androidx.compose.ui.graphics.RectangleShape
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(RsTokens.CardSurface)
                            .then(onPicked?.let { picked -> Modifier.clickable { picked(signature.id) } } ?: Modifier),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            SignatureThumbnail(signature, viewModel)
                            Text(
                                text = signature.name,
                                fontFamily = RsTokens.SecFontFamily,
                                fontWeight = FontWeight.Medium,
                                fontSize = 16.sp,
                                color = RsTokens.TextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            RsTooltipIconButton(tooltip = "Delete", onClick = { viewModel.delete(signature.id) }) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_rs_trash),
                                    contentDescription = null,
                                    tint = RsTokens.ErrorRed,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                        if (index < signatures.lastIndex) {
                            RsInsetDivider(startIndent = 18.dp, endIndent = 18.dp)
                        }
                    }
                }
            }
        }
    }

    importUri?.let { uri ->
        ImportSignatureDialog(
            uri = uri,
            existingCount = signatures.size,
            onDismiss = { importUri = null },
            onSave = { name, pngBytes ->
                viewModel.createSignature(name, pngBytes) { created -> onPicked?.invoke(created.id) }
                importUri = null
            },
        )
    }
}

@Composable
private fun SignatureThumbnail(signature: SignatureEntity, viewModel: SignatureLibraryViewModel) {
    val bitmapState = produceState<Bitmap?>(initialValue = null, signature.id, signature.blobHash) {
        value = withContext(Dispatchers.IO) {
            val bytes = viewModel.resolveBytes(signature) ?: return@withContext null
            decodeBoundedBitmap(bytes, maxDim = 256)
        }
    }
    val bitmap = bitmapState.value
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(48.dp).background(Color.White), // signature PNG is transparent — white backing keeps ink visible in dark theme
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ImportSignatureDialog(
    uri: Uri,
    existingCount: Int,
    onDismiss: () -> Unit,
    onSave: (name: String, pngBytes: ByteArray) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("Signature ${existingCount + 1}") }
    var removeWhiteBackground by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    val rawBitmapState = produceState<Bitmap?>(initialValue = null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val read = stream.read(buf)
                        if (read < 0) break
                        total += read
                        if (total > 25L * 1024 * 1024) return@use null
                        out.write(buf, 0, read)
                    }
                    out.toByteArray()
                } ?: return@withContext null
                decodeBoundedBitmap(bytes, maxDim = MAX_SIGNATURE_IMPORT_DIM)
            }.getOrNull()
        }
    }

    RsBottomDialog(
        title = "Import signature",
        onDismissRequest = onDismiss,
        confirmLabel = "Save",
        confirmEnabled = rawBitmapState.value != null && !saving,
        onConfirm = {
            val bitmap = rawBitmapState.value ?: return@RsBottomDialog
            if (saving) return@RsBottomDialog
            saving = true
            scope.launch {
                val bytes = withContext(Dispatchers.IO) {
                    try {
                        val processed = if (removeWhiteBackground) stripWhiteBackground(bitmap) else bitmap
                        try {
                            val out = ByteArrayOutputStream()
                            processed.compress(Bitmap.CompressFormat.PNG, 100, out)
                            out.toByteArray()
                        } finally {
                            if (processed !== bitmap && !processed.isRecycled) processed.recycle()
                        }
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                }
                saving = false
                if (bytes != null) onSave(name, bytes)
            }
        },
    ) {
        rawBitmapState.value?.let { bitmap ->
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .size(96.dp)
                    .align(Alignment.CenterHorizontally)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White),
            )
        }
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "Remove white background",
                fontFamily = RsTokens.SecFontFamily,
                fontSize = 15.sp,
                color = RsTokens.TextPrimary,
            )
            RsSwitch(checked = removeWhiteBackground, onCheckedChange = { removeWhiteBackground = it })
        }
    }
}

private const val MAX_SIGNATURE_IMPORT_DIM = 2048

private fun decodeBoundedBitmap(bytes: ByteArray, maxDim: Int): Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxDim) {
            sample *= 2
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    } catch (_: OutOfMemoryError) {
        null
    }
}

/**
 * Naive per-pixel luminance threshold, not real background matting/segmentation — good enough
 * for "a signature photographed on plain white paper," the common case, without a CV dependency.
 */
private fun stripWhiteBackground(source: Bitmap, threshold: Int = 235): Bitmap {
    val bitmap = source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    for (i in pixels.indices) {
        val p = pixels[i]
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        if (r >= threshold && g >= threshold && b >= threshold) {
            pixels[i] = p and 0x00FFFFFF // alpha = 0, keep RGB
        }
    }
    bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return bitmap
}
