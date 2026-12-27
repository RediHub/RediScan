package com.redisense.rediscan.feature.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.redisense.rediscan.core.data.ImageImportBannerSnapshot
import com.redisense.rediscan.core.data.ImageImportTracker
import com.redisense.rediscan.core.data.ProgressNotifications
import com.redisense.rediscan.core.imaging.Quad
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton

internal inline fun <T> resolveImportQuad(
    skipCornerDetection: Boolean,
    fullFrame: () -> T,
    detect: () -> T?,
): T = if (skipCornerDetection) fullFrame() else (detect() ?: fullFrame())

/**
 * App-scoped owner of background image-import staging & Still edge detection so pressing Back or
 * minimizing the app never cancels preparation.
 */
@Singleton
class ImageImportSessionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val stillDocumentDetector: StillDocumentDetector,
    private val imageImportTracker: ImageImportTracker,
) {
    class ActiveSession(
        val sessionId: String,
        val uris: List<String>,
        val folderId: String?,
        val destDocId: String?,
        val pdfIndexes: List<String>,
        val skipCornerDetection: Boolean = false,
    ) {
        val pages = MutableStateFlow<List<PendingPage>>(emptyList())
        val loading = MutableStateFlow(true)
        val prepareProgress = MutableStateFlow(0 to 0)
        val error = MutableStateFlow<String?>(null)
        @Volatile var job: Job? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionLock = Any()
    @Volatile private var activeSession: ActiveSession? = null

    init {
        imageImportTracker.registerCancelHandler { sessionId ->
            discardSession(sessionId)
        }
    }

    fun getSession(sessionId: String): ActiveSession? =
        activeSession?.takeIf { it.sessionId == sessionId }

    fun startPreparation(
        sessionId: String,
        uris: List<String>,
        folderId: String?,
        destDocId: String?,
        pdfIndexes: List<String>,
        skipCornerDetection: Boolean = false,
    ) {
        val previous = synchronized(sessionLock) {
            val old = activeSession
            val next = ActiveSession(sessionId, uris, folderId, destDocId, pdfIndexes, skipCornerDetection)
            activeSession = next
            old
        }
        if (previous != null) {
            previous.job?.cancel()
            scope.launch {
                deleteImportReviewDraftDirectory(context.cacheDir, previous.sessionId)
                cleanupSharedImportFiles(previous.uris)
            }
        }

        val session = activeSession ?: return
        val pdfSet = pdfIndexes.mapNotNull(String::toIntOrNull).toSet()
        val parsedUris = uris.map(Uri::parse)
        val imageEntries = parsedUris.withIndex().filter { (index, uri) ->
            index !in pdfSet && !isPdf(uri)
        }
        val sessionDir = importReviewDraftDirectory(context.cacheDir, sessionId)

        session.prepareProgress.value = 0 to imageEntries.size
        ProgressNotifications.cancelImportReadyForReview(context)
        ProgressNotifications.notifyImportPreparing(context, 0, imageEntries.size)
        imageImportTracker.update(
            ImageImportBannerSnapshot.Preparing(
                sessionId = sessionId,
                uris = uris,
                folderId = folderId,
                destDocId = destDocId,
                pdfIndexes = pdfIndexes,
                current = 0,
                total = imageEntries.size,
            ),
        )

        session.job = scope.launch {
            try {
                check(sessionDir.mkdirs() || sessionDir.isDirectory) { "Could not create import draft folder" }
                val prepared = mutableListOf<PendingPage>()
                for ((done, entry) in imageEntries.withIndex()) {
                    val (index, uri) = entry
                    val staged = File(sessionDir, "upright_$index.jpg").takeIf { it.isFile && it.length() > 0 }
                        ?: stageUpright(sessionDir, uri, index)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(staged.path, bounds)
                    check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Could not read image ${displayName(uri)}" }
                    val quad = resolveImportQuad(
                        skipCornerDetection = skipCornerDetection,
                        fullFrame = { Quad.fullFrame(bounds.outWidth, bounds.outHeight) },
                        detect = { stillDocumentDetector.detect(staged, bounds.outWidth) },
                    )
                    prepared += PendingPage(index.toString(), staged, bounds.outWidth, bounds.outHeight, quad)
                    session.prepareProgress.value = (done + 1) to imageEntries.size
                    if (activeSession === session) {
                        ProgressNotifications.notifyImportPreparing(context, done + 1, imageEntries.size)
                        imageImportTracker.update(
                            ImageImportBannerSnapshot.Preparing(
                                sessionId = sessionId,
                                uris = uris,
                                folderId = folderId,
                                destDocId = destDocId,
                                pdfIndexes = pdfIndexes,
                                current = done + 1,
                                total = imageEntries.size,
                            ),
                        )
                    }
                }
                session.pages.value = prepared
                session.loading.value = false
                if (activeSession === session) {
                    ProgressNotifications.cancelImportPreparing(context)
                    imageImportTracker.update(
                        ImageImportBannerSnapshot.Ready(
                            sessionId = sessionId,
                            uris = uris,
                            folderId = folderId,
                            destDocId = destDocId,
                            pdfIndexes = pdfIndexes,
                            pageCount = prepared.size,
                        ),
                    )
                    if (!imageImportTracker.appInForeground) {
                        ProgressNotifications.notifyImportReadyForReview(context, sessionId, prepared.size)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                val msg = "This image batch is too large to prepare on this device. Try fewer or smaller images."
                session.error.value = msg
                session.loading.value = false
                if (activeSession === session) {
                    imageImportTracker.update(
                        ImageImportBannerSnapshot.Failed(sessionId, uris, folderId, destDocId, pdfIndexes, msg),
                    )
                }
            } catch (e: Exception) {
                val msg = e.message ?: "Could not prepare imported images"
                session.error.value = msg
                session.loading.value = false
                if (activeSession === session) {
                    imageImportTracker.update(
                        ImageImportBannerSnapshot.Failed(sessionId, uris, folderId, destDocId, pdfIndexes, msg),
                    )
                }
            } finally {
                if (activeSession === session) {
                    ProgressNotifications.cancelImportPreparing(context)
                }
            }
        }
    }

    fun markSavedAndClear(sessionId: String) {
        synchronized(sessionLock) {
            if (activeSession?.sessionId == sessionId) {
                activeSession = null
                imageImportTracker.update(null)
            }
        }
        ProgressNotifications.cancelImportReadyForReview(context)
    }

    fun discardSession(sessionId: String) {
        val removed = synchronized(sessionLock) {
            if (activeSession?.sessionId == sessionId) {
                val s = activeSession
                activeSession = null
                imageImportTracker.update(null)
                s
            } else {
                null
            }
        }
        removed?.job?.cancel()
        ProgressNotifications.cancelImportReadyForReview(context)
        scope.launch {
            deleteImportReviewDraftDirectory(context.cacheDir, sessionId)
            removed?.let { cleanupSharedImportFiles(it.uris) }
        }
    }

    private fun cleanupSharedImportFiles(uris: List<String>) {
        val sharedDir = File(context.cacheDir, "shared_imports").canonicalFile
        for (uriString in uris) {
            val uri = Uri.parse(uriString)
            if (uri.scheme != "file") continue
            val file = uri.path?.let(::File)?.canonicalFile ?: continue
            if (file.path.startsWith(sharedDir.path + File.separator)) {
                file.delete()
            }
        }
    }

    fun stageUpright(sessionDir: File, uri: Uri, index: Int): File {
        val original = File(sessionDir, "source_$index")
        var bitmap: Bitmap? = null
        try {
            if (!original.isFile || original.length() == 0L) {
                val input = context.contentResolver.openInputStream(uri) ?: error("Could not open ${displayName(uri)}")
                val sourceTemp = File.createTempFile("source_$index-", ".part", sessionDir)
                try {
                    input.use { stream ->
                        FileOutputStream(sourceTemp).use { out ->
                            val buf = ByteArray(64 * 1024)
                            var copied = 0L
                            while (true) {
                                val read = stream.read(buf)
                                if (read < 0) break
                                copied += read
                                check(copied <= MAX_STAGED_IMAGE_BYTES) { "Image exceeds maximum allowed size" }
                                out.write(buf, 0, read)
                            }
                            out.fd.sync()
                        }
                    }
                    atomicReplace(sourceTemp, original)
                } finally {
                    sourceTemp.delete()
                }
            }
            val decoded = decodeUpright(original).also { bitmap = it }
            val target = File(sessionDir, "upright_$index.jpg")
            val outputTemp = File.createTempFile("upright_$index-", ".part", sessionDir)
            try {
                FileOutputStream(outputTemp).use { out ->
                    check(decoded.compress(Bitmap.CompressFormat.JPEG, 98, out)) { "Could not stage ${displayName(uri)}" }
                    out.fd.sync()
                }
                atomicReplace(outputTemp, target)
            } finally {
                outputTemp.delete()
            }
            return target
        } finally {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            original.delete()
        }
    }

    private companion object {
        const val MAX_STAGED_IMAGE_BYTES = 100L * 1024 * 1024
    }

    fun isPdf(uri: Uri): Boolean {
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return mime.equals("application/pdf", ignoreCase = true) ||
            uri.lastPathSegment?.endsWith(".pdf", true) == true ||
            displayName(uri).endsWith(".pdf", ignoreCase = true)
    }

    fun displayName(uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "image"

    private fun decodeUpright(file: File): Bitmap {
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
            }
        }
        val source = BitmapFactory.decodeFile(file.path)
            ?: error("Unsupported or damaged image")
        val orientation = ExifInterface(file.path).getAttributeInt(
            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL,
        )
        val transform = exifTransform(orientation, source.width, source.height)
        if (transform == null) return source
        return try {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, transform, true)
                .also { if (it !== source) source.recycle() }
        } catch (e: Exception) {
            source.recycle()
            throw e
        }
    }

    private fun exifTransform(orientation: Int, width: Int, height: Int): Matrix? {
        if (orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED) return null
        val values = when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> floatArrayOf(-1f, 0f, width.toFloat(), 0f, 1f, 0f, 0f, 0f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> floatArrayOf(-1f, 0f, width.toFloat(), 0f, -1f, height.toFloat(), 0f, 0f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> floatArrayOf(1f, 0f, 0f, 0f, -1f, height.toFloat(), 0f, 0f, 1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
            ExifInterface.ORIENTATION_ROTATE_90 -> floatArrayOf(0f, -1f, height.toFloat(), 1f, 0f, 0f, 0f, 0f, 1f)
            ExifInterface.ORIENTATION_TRANSVERSE -> floatArrayOf(0f, -1f, height.toFloat(), -1f, 0f, width.toFloat(), 0f, 0f, 1f)
            ExifInterface.ORIENTATION_ROTATE_270 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, width.toFloat(), 0f, 0f, 1f)
            else -> return null
        }
        return Matrix().apply { setValues(values) }
    }

    internal fun atomicReplace(temp: File, target: File) {
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
