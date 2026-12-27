package com.redisense.rediscan.feature.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.redisense.rediscan.core.data.BlobFetcher
import com.redisense.rediscan.core.data.PageEntity
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.imaging.SignatureCompositor
import com.redisense.rediscan.core.imaging.SignaturePlacementTransform
import kotlinx.coroutines.flow.first
import java.io.ByteArrayOutputStream

private const val JPEG_QUALITY = 92

/**
 * Shared by [PdfExporter] and [ImageExporter] — returns a composited mutable ARGB_8888 [Bitmap]
 * when [page] has at least one resolvable signature placement, or `null` when no signatures apply
 * (allowing callers to skip decoding or encode directly once with no intermediate JPEG pass).
 *
 * Caller owns recycling the returned [Bitmap].
 */
internal suspend fun flattenSignaturesToBitmapOrNull(
    repository: ScanLibraryRepository,
    signatureBlobFetcher: BlobFetcher,
    page: PageEntity,
    rawBytes: ByteArray,
): Bitmap? {
    val placements = repository.observePlacementsForPage(page.id).first()
    if (placements.isEmpty()) return null
    val options = BitmapFactory.Options().apply {
        inMutable = true
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val pageBitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, options) ?: return null
    val resolved = mutableListOf<Pair<SignaturePlacementTransform, Bitmap>>()
    var composited: Bitmap? = null
    return try {
        for (placement in placements) {
            val signature = repository.getSignature(placement.signatureId) ?: continue
            val sigBytes = repository.resolveSignatureBytesOrNull(signature)
                ?: signatureBlobFetcher.fetchSignatureIfNeeded(signature)
                ?: continue
            val sigBitmap = BitmapFactory.decodeByteArray(sigBytes, 0, sigBytes.size) ?: continue
            resolved += SignaturePlacementTransform(
                placement.centerXNorm,
                placement.centerYNorm,
                placement.scale,
                placement.rotationDegrees,
            ) to sigBitmap
        }
        if (resolved.isEmpty()) {
            pageBitmap.recycle()
            return null
        }
        composited = SignatureCompositor.composite(pageBitmap, resolved)
        if (composited !== pageBitmap && !pageBitmap.isRecycled) pageBitmap.recycle()
        composited
    } catch (t: Throwable) {
        if (composited != null && composited !== pageBitmap && !composited.isRecycled) composited.recycle()
        if (!pageBitmap.isRecycled) pageBitmap.recycle()
        throw t
    } finally {
        resolved.forEach { if (!it.second.isRecycled) it.second.recycle() }
    }
}
