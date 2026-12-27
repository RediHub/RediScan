package com.redisense.rediscan.feature.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.PointF
import android.net.Uri
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.redisense.rediscan.core.imaging.NativeImaging
import com.redisense.rediscan.core.imaging.Quad
import com.redisense.rediscan.core.imaging.EnhanceMode
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.inject.Inject

private const val MISSING_DRAFT_ERROR =
    "A reviewed image draft is missing. Restore it before saving, or cancel and restart the import."

internal inline fun <T> selectInitialImportPages(
    sessionPages: List<T>?,
    deletedPageIds: Set<String>,
    crossinline idOf: (T) -> String,
    crossinline isValidFile: (T) -> Boolean,
    restoredPages: () -> List<T>,
): List<T> = sessionPages
    ?.filter { idOf(it) !in deletedPageIds && isValidFile(it) }
    ?.takeIf { it.isNotEmpty() }
    ?: restoredPages()

internal fun findMissingImportDraftIds(
    reviewPrepared: Boolean,
    handoffPending: Boolean,
    sourceIndices: IntRange,
    pdfIndexes: Set<Int>,
    deletedPageIds: Set<String>,
    presentPageIds: Set<String>,
): Set<String> {
    if (!reviewPrepared || handoffPending) return emptySet()
    val expected = sourceIndices
        .filter { it !in pdfIndexes && it.toString() !in deletedPageIds }
        .map { it.toString() }
        .toSet()
    return expected - presentPageIds
}

internal fun isFullFrameQuad(
    tlX: Float, tlY: Float,
    trX: Float, trY: Float,
    brX: Float, brY: Float,
    blX: Float, blY: Float,
    width: Int,
    height: Int,
    tolerancePx: Float = 1f,
): Boolean {
    if (width <= 0 || height <= 0) return false
    val maxX = (width - 1).coerceAtLeast(0).toFloat()
    val maxY = (height - 1).coerceAtLeast(0).toFloat()
    val rightOk = (kotlin.math.abs(trX - maxX) <= tolerancePx || kotlin.math.abs(trX - width.toFloat()) <= tolerancePx) &&
        (kotlin.math.abs(brX - maxX) <= tolerancePx || kotlin.math.abs(brX - width.toFloat()) <= tolerancePx)
    val bottomOk = (kotlin.math.abs(brY - maxY) <= tolerancePx || kotlin.math.abs(brY - height.toFloat()) <= tolerancePx) &&
        (kotlin.math.abs(blY - maxY) <= tolerancePx || kotlin.math.abs(blY - height.toFloat()) <= tolerancePx)
    return kotlin.math.abs(tlX) <= tolerancePx &&
        kotlin.math.abs(tlY) <= tolerancePx &&
        kotlin.math.abs(trY) <= tolerancePx &&
        kotlin.math.abs(blX) <= tolerancePx &&
        rightOk &&
        bottomOk
}

internal fun isFullFrameQuad(quad: Quad, width: Int, height: Int, tolerancePx: Float = 1f): Boolean =
    isFullFrameQuad(
        quad.topLeft.x, quad.topLeft.y,
        quad.topRight.x, quad.topRight.y,
        quad.bottomRight.x, quad.bottomRight.y,
        quad.bottomLeft.x, quad.bottomLeft.y,
        width, height, tolerancePx,
    )

/** Image pages stay as owned cache drafts until the user explicitly saves the review. */
@HiltViewModel
class ImportedImageReviewViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val stillDocumentDetector: StillDocumentDetector,
    private val sessionManager: ImageImportSessionManager,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val sourceUris = checkNotNull(savedStateHandle.get<Array<String>>("uris"))
        .map(Uri::parse)
    private val pdfIndexes = savedStateHandle.get<Array<String>>("pdfIndexes")
        ?.mapNotNull(String::toIntOrNull)?.toSet()
        ?: sourceUris.indices.filterTo(mutableSetOf()) { isPdf(sourceUris[it]) }
    private val sessionId = runCatching {
        UUID.fromString(savedStateHandle.get<String>("sessionId"))
    }.getOrElse { UUID.randomUUID() }.toString()
    private val sessionDir = importReviewDraftDirectory(context.cacheDir, sessionId)
    private val managedSession = sessionManager.getSession(sessionId)
    private val skipCornerDetection = savedStateHandle.get<Boolean>("skipCornerDetection") == true ||
        managedSession?.skipCornerDetection == true
    private val reviewPrepared = savedStateHandle.get<Boolean>("reviewPrepared") == true
    private val deletedPageIds = savedStateHandle.get<Array<String>>("deletedPageIds")?.toMutableSet() ?: mutableSetOf()
    private val restoredHandoffUris = savedStateHandle.get<Array<String>>("handoffUris")?.toList()
    private val restoredHandoffEnhanceMode = savedStateHandle.get<Int>("handoffEnhanceMode")
    private val handoffPending = savedStateHandle.get<Boolean>("handoffPending") == true && restoredHandoffUris != null
    private val invalidHandoff = savedStateHandle.get<Boolean>("handoffPending") == true && restoredHandoffUris == null

    private val _pages = MutableStateFlow(
        selectInitialImportPages(
            sessionPages = managedSession?.pages?.value,
            deletedPageIds = deletedPageIds,
            idOf = { it.id },
            isValidFile = { it.file.isFile },
            restoredPages = ::restorePages,
        ),
    )
    val pages: StateFlow<List<PendingPage>> = _pages.asStateFlow()
    private val _missingDrafts = MutableStateFlow(findMissingDraftIds())
    val missingDrafts: StateFlow<Set<String>> = _missingDrafts.asStateFlow()
    private val _activeIndex = MutableStateFlow(savedStateHandle["activeIndex"] ?: 0)
    val activeIndex: StateFlow<Int> = _activeIndex.asStateFlow()
    private val _loading = MutableStateFlow(!reviewPrepared && sourceUris.isNotEmpty())
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private val _prepareProgress = MutableStateFlow(0 to 0)
    val prepareProgress: StateFlow<Pair<Int, Int>> = _prepareProgress.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()
    private val _saveProgress = MutableStateFlow<Float?>(null)
    val saveProgress: StateFlow<Float?> = _saveProgress.asStateFlow()
    private val _operationBusy = MutableStateFlow(false)
    val operationBusy: StateFlow<Boolean> = _operationBusy.asStateFlow()
    private val _maskRevision = MutableStateFlow(0)
    val maskRevision: StateFlow<Int> = _maskRevision.asStateFlow()
    private val _handoffUris = MutableStateFlow(restoredHandoffUris)
    val handoffUris: StateFlow<List<String>?> = _handoffUris.asStateFlow()
    private val _enhanceMode = MutableStateFlow(
        savedStateHandle.get<Int>("enhanceMode")?.let { value -> EnhanceMode.entries.firstOrNull { it.nativeValue == value } }
            ?: EnhanceMode.CLEAN_DOCUMENT,
    )
    val enhanceMode: StateFlow<EnhanceMode> = _enhanceMode.asStateFlow()
    val handoffEnhanceMode: EnhanceMode
        get() = restoredHandoffEnhanceMode?.let { value -> EnhanceMode.entries.firstOrNull { it.nativeValue == value } }
            ?: _enhanceMode.value
    private val _error = MutableStateFlow<String?>(
        when {
            _missingDrafts.value.isNotEmpty() -> MISSING_DRAFT_ERROR
            invalidHandoff -> "The saved import handoff was incomplete. Review and save again."
            else -> null
        },
    )
    val error: StateFlow<String?> = _error.asStateFlow()
    private var handedOff = handoffPending
    private var approvedHandoffFiles: Collection<File> = emptyList()

    init {
        if (invalidHandoff) savedStateHandle["handoffPending"] = false
        if (managedSession != null && !handoffPending) {
            viewModelScope.launch {
                managedSession.pages.collect { sessionPages ->
                    val filtered = sessionPages.filter { it.id !in deletedPageIds }
                    if (filtered.isNotEmpty() || _pages.value.isEmpty()) {
                        updatePages(filtered, syncSession = false)
                    }
                }
            }
            viewModelScope.launch {
                managedSession.loading.collect { isLoading ->
                    _loading.value = isLoading
                    if (!isLoading) savedStateHandle["reviewPrepared"] = true
                }
            }
            viewModelScope.launch {
                managedSession.prepareProgress.collect { _prepareProgress.value = it }
            }
            viewModelScope.launch {
                managedSession.error.collect { err ->
                    if (err != null) _error.value = err
                }
            }
        } else if (!handoffPending && !reviewPrepared && sourceUris.indices.any { it !in pdfIndexes }) {
            prepareImages()
        } else {
            _loading.value = false
        }
    }

    fun setCropMode(mode: CropMode) {
        if (editsLocked()) return
        updatePages(_pages.value.mapIndexed { i,p -> if(i==_activeIndex.value) p.copy(cropMode=mode) else p })
    }

    fun selectPage(index: Int) {
        if (editsLocked()) return
        _activeIndex.value = index.coerceIn(0, _pages.value.lastIndex.coerceAtLeast(0))
        savedStateHandle["activeIndex"] = _activeIndex.value
    }

    fun selectEnhanceMode(mode: EnhanceMode) {
        if (editsLocked()) return
        _enhanceMode.value = mode
        savedStateHandle["enhanceMode"] = mode.nativeValue
    }

    fun updateQuad(quad: Quad) {
        if (editsLocked()) return
        val index = _activeIndex.value
        val current = _pages.value.getOrNull(index) ?: return
        val bounded = constrainCropQuad(current.quad, quad, current.width, current.height)
        updatePages(_pages.value.toMutableList().apply { this[index] = current.copy(quad = bounded) })
    }

    fun selectAll() {
        if (editsLocked()) return
        _pages.value.getOrNull(_activeIndex.value)?.let { updateQuad(Quad.fullFrame(it.width, it.height)) }
    }

    fun redetect() {
        if (editsLocked()) return
        val page = _pages.value.getOrNull(_activeIndex.value) ?: return
        _operationBusy.value = true
        viewModelScope.launch {
            try {
                val unrotatedW = if (page.rotationDegrees % 180 == 0) page.width else page.height
                val unrotatedH = if (page.rotationDegrees % 180 == 0) page.height else page.width
                val rawQuad = withContext(Dispatchers.IO) { stillDocumentDetector.detect(page.file, unrotatedW) }
                val quad = rawQuad?.let { rotateQuadCw(it, unrotatedW, unrotatedH, page.rotationDegrees) }
                if (quad == null) _error.value = "No document edges found. Adjust the crop or select the full image."
                else {
                    val currentIndex = _pages.value.indexOfFirst { it.id == page.id && it.file == page.file }
                    if (currentIndex >= 0) {
                        val current = _pages.value[currentIndex]
                        val bounded = constrainCropQuad(current.quad, quad, current.width, current.height)
                        updatePages(_pages.value.toMutableList().apply { this[currentIndex] = current.copy(quad = bounded) })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                _error.value = "This image is too large to detect on this device. Try a smaller image."
            } catch (e: Exception) {
                _error.value = e.message ?: "Could not detect document edges"
            } finally {
                _operationBusy.value = false
            }
        }
    }

    fun rotate() = rotateBy(90)

    fun rotateLeft() = rotateBy(-90)

    private fun rotateBy(degrees: Int) {
        if (editsLocked()) return
        val index = _activeIndex.value
        val page = _pages.value.getOrNull(index) ?: return
        val step = if (degrees < 0) 270 else 90
        val nextRotation = (page.rotationDegrees + step) % 360
        val nextQuad = if (degrees < 0) rotateQuad90Ccw(page.quad, page.width) else rotateQuad90Cw(page.quad, page.height)
        updatePages(_pages.value.toMutableList().apply {
            this[index] = page.copy(
                width = page.height,
                height = page.width,
                quad = nextQuad,
                rotationDegrees = nextRotation,
            )
        })
    }

    fun deleteActive() {
        if (editsLocked()) return
        val index = _activeIndex.value
        val page = _pages.value.getOrNull(index) ?: return
        deletedPageIds += page.id
        savedStateHandle["deletedPageIds"] = deletedPageIds.toTypedArray()
        updatePages(_pages.value.filterNot { it.id == page.id })
        page.file.delete()
        selectPage(index.coerceAtMost(_pages.value.lastIndex.coerceAtLeast(0)))
    }

    /** Crop all kept images to reviewed drafts and return the original URI order with substitutions. */
    fun save() {
        if (editsLocked() || _operationBusy.value || _missingDrafts.value.isNotEmpty()) return
        _saving.value = true
        _saveProgress.value = 0f
        _error.value = null
        val reviewed = _pages.value.toList()
        viewModelScope.launch {
            try {
                val replacements = withContext(Dispatchers.IO) {
                    check(sessionDir.mkdirs() || sessionDir.isDirectory) { "Could not create import draft folder" }
                    val total = reviewed.size.coerceAtLeast(1)
                    reviewed.withIndex().associate { (done, page) ->
                        val file = writeReviewedDraft(page)
                        _saveProgress.value = (done + 1).toFloat() / total
                        page.id.toInt() to file
                    }
                }
                val result = mergeReviewedImportUris(
                    originalUris = sourceUris.map(Uri::toString),
                    pdfIndexes = pdfIndexes,
                    approvedImageUris = replacements.mapValues { Uri.fromFile(it.value).toString() },
                )
                // Save a replayable handoff before deleting review inputs. If the process is
                // recreated between Save and ImportViewModel enqueue, the UI resumes this handoff.
                savedStateHandle["handoffPending"] = true
                savedStateHandle["handoffUris"] = result.toTypedArray()
                savedStateHandle["handoffEnhanceMode"] = _enhanceMode.value.nativeValue
                handedOff = true
                approvedHandoffFiles = replacements.values
                _saveProgress.value = 1f
                sessionManager.markSavedAndClear(sessionId)
                _handoffUris.value = result
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                _saveProgress.value = null
                _error.value = "This image batch is too large to prepare on this device. Try fewer or smaller images."
            } catch (e: Exception) {
                _saveProgress.value = null
                _error.value = e.message ?: "Could not prepare cropped images"
            } finally {
                _saving.value = false
            }
        }
    }

    fun retry() {
        if (_loading.value || _saving.value || _operationBusy.value || handoffPending) return
        _error.value = null
        if (_missingDrafts.value.isNotEmpty()) restoreMissingDrafts()
        else prepareImages(force = true)
    }

    private fun restoreMissingDrafts() {
        if (_loading.value || _saving.value || _operationBusy.value) return
        val toRestore = _missingDrafts.value.toList()
        if (toRestore.isEmpty()) return
        _loading.value = true
        _prepareProgress.value = 0 to toRestore.size
        viewModelScope.launch {
            try {
                val recovered = withContext(Dispatchers.IO) {
                    check(sessionDir.mkdirs() || sessionDir.isDirectory) { "Could not create import draft folder" }
                    toRestore.withIndex().mapNotNull { (done, id) ->
                        if (id in deletedPageIds) {
                            _prepareProgress.value = (done + 1) to toRestore.size
                            return@mapNotNull null
                        }
                        val index = id.toIntOrNull() ?: run {
                            _prepareProgress.value = (done + 1) to toRestore.size
                            return@mapNotNull null
                        }
                        val uri = sourceUris.getOrNull(index) ?: error("The original image is no longer available")
                        check(index !in pdfIndexes) { "The missing review item is not an image" }
                        val staged = stageUpright(uri, index)
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(staged.path, bounds)
                        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Could not restore ${displayName(uri)}" }
                        val quad = resolveImportQuad(
                            skipCornerDetection = skipCornerDetection,
                            fullFrame = { Quad.fullFrame(bounds.outWidth, bounds.outHeight) },
                            detect = { stillDocumentDetector.detect(staged, bounds.outWidth) },
                        )
                        _prepareProgress.value = (done + 1) to toRestore.size
                        PendingPage(id, staged, bounds.outWidth, bounds.outHeight, quad)
                    }
                }
                updatePages((_pages.value + recovered).sortedBy { it.id.toInt() })
                val unresolved = toRestore.toSet() - recovered.map { it.id }.toSet() - deletedPageIds
                _missingDrafts.value = unresolved
                _error.value = if (unresolved.isNotEmpty()) "A missing image could not be restored. Cancel and restart the import." else
                    "The missing image was restored from its original. Review its crop before saving."
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                _error.value = "This image is too large to restore on this device. Cancel and restart the import."
            } catch (e: Exception) {
                _error.value = e.message ?: "Could not restore the missing image"
            } finally {
                _loading.value = false
            }
        }
    }

    private fun editsLocked(): Boolean = _saving.value || _operationBusy.value || _handoffUris.value != null

    private fun prepareImages(force: Boolean = false) {
        _loading.value = true
        viewModelScope.launch {
            try {
                val prepared = withContext(Dispatchers.IO) {
                    check(sessionDir.mkdirs() || sessionDir.isDirectory) { "Could not create import draft folder" }
                    val imageIndices = sourceUris.withIndex().filter { (index, uri) ->
                        !isPdf(uri) && index.toString() !in deletedPageIds
                    }
                    _prepareProgress.value = 0 to imageIndices.size
                    val result = mutableListOf<PendingPage>()
                    for ((done, entry) in imageIndices.withIndex()) {
                        val (index, uri) = entry
                        val file = if (!force) File(sessionDir, "upright_$index.jpg").takeIf { it.isFile && it.length() > 0 }
                            else null
                        val staged = file ?: stageUpright(uri, index)
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(staged.path, bounds)
                        check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Could not read image ${displayName(uri)}" }
                        val quad = resolveImportQuad(
                            skipCornerDetection = skipCornerDetection,
                            fullFrame = { Quad.fullFrame(bounds.outWidth, bounds.outHeight) },
                            detect = { stillDocumentDetector.detect(staged, bounds.outWidth) },
                        )
                        result += PendingPage(index.toString(), staged, bounds.outWidth, bounds.outHeight, quad)
                        _prepareProgress.value = (done + 1) to imageIndices.size
                    }
                    result
                }
                updatePages(prepared)
                savedStateHandle["reviewPrepared"] = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                _error.value = "This image batch is too large to prepare on this device. Try fewer or smaller images."
            } catch (e: Exception) {
                _error.value = e.message ?: "Could not prepare imported images"
            } finally {
                _loading.value = false
            }
        }
    }

    private fun stageUpright(uri: Uri, index: Int): File = sessionManager.stageUpright(sessionDir, uri, index)

    private fun writeReviewedDraft(page: PendingPage): File {
        val sourceName = displayName(sourceUris[page.id.toInt()])
            .substringAfterLast('/').substringBeforeLast('.', "image")
            .map { if (it == '/' || it == '\\' || it.code < 0x20) '_' else it }
            .joinToString("").take(120).ifBlank { "image" }
        // Keep the display-name stem used by MediaImporter.defaultName. The per-page
        // subdirectory gives repeated source names distinct, independently-owned files.
        val outputDir = File(sessionDir, "image_${page.id}")
        check(outputDir.mkdirs() || outputDir.isDirectory) { "Could not create crop draft folder" }
        val target = File(outputDir, "$sourceName.jpg")
        if (page.cropMode == CropMode.FOUR_POINT &&
            page.rotationDegrees == 0 &&
            isFullFrameQuad(page.quad, page.width, page.height) &&
            page.file.isFile
        ) {
            val temp = File.createTempFile("crop_", ".part", outputDir)
            try {
                FileInputStream(page.file).use { input ->
                    FileOutputStream(temp).use { out ->
                        input.copyTo(out)
                        out.fd.sync()
                    }
                }
                sessionManager.atomicReplace(temp, target)
            } finally {
                temp.delete()
            }
            return target
        }

        val decoded = BitmapFactory.decodeFile(page.file.path)?.ensureArgb8888()
            ?: error("Could not decode ${displayName(sourceUris[page.id.toInt()])}")
        val source = rotateBitmapByDegrees(decoded, page.rotationDegrees)
        if (source !== decoded) decoded.recycle()
        var output: Bitmap? = null
        try {
            if (page.cropMode == CropMode.MASK) output = V2Masks.crop(context, page.file, source, page.quad, page.rotationDegrees)
            else {
                val size = page.quad.outputSize(page.width, page.height)
                output = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                check(NativeImaging.warpBitmap(source, output, page.quad.toFloatArray())) { "Could not crop ${displayName(sourceUris[page.id.toInt()])}" }
            }
            val temp = File.createTempFile("crop_", ".part", outputDir)
            try {
                FileOutputStream(temp).use { out ->
                    check(output.compress(Bitmap.CompressFormat.JPEG, 98, out)) { "Could not save crop" }
                    out.fd.sync()
                }
                sessionManager.atomicReplace(temp, target)
            } finally {
                temp.delete()
            }
            return target
        } finally {
            source.recycle()
            output?.recycle()
        }
    }

    private fun rotateLosslessly(page: PendingPage, degrees: Int = 90): PendingPage {
        val source = BitmapFactory.decodeFile(page.file.path)?.ensureArgb8888() ?: error("Could not decode image")
        var rotated: Bitmap? = null
        try {
            rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
            val target = File(sessionDir, "upright_${page.id}_rotated_${UUID.randomUUID()}.png")
            val temp = File.createTempFile("rotate_${page.id}-", ".part", sessionDir)
            try {
                FileOutputStream(temp).use { out ->
                    check(rotated.compress(Bitmap.CompressFormat.PNG, 100, out)) { "Could not save rotation" }
                    out.fd.sync()
                }
                sessionManager.atomicReplace(temp, target)
            } catch (e: Exception) {
                target.delete()
                throw e
            } finally {
                temp.delete()
            }
            val nextQuad = if (degrees < 0) rotateQuad90Ccw(page.quad, page.width) else rotateQuad90Cw(page.quad, page.height)
            return page.copy(file = target, width = rotated.width, height = rotated.height, quad = nextQuad)
        } finally {
            source.recycle()
            rotated?.recycle()
        }
    }

    private fun Bitmap.ensureArgb8888(): Bitmap {
        if (config == Bitmap.Config.ARGB_8888) return this
        val converted = copy(Bitmap.Config.ARGB_8888, false) ?: error("Could not convert image pixels")
        recycle()
        return converted
    }

    private fun isPdf(uri: Uri): Boolean = sessionManager.isPdf(uri)

    private fun displayName(uri: Uri): String = sessionManager.displayName(uri)

    private fun updatePages(value: List<PendingPage>, syncSession: Boolean = true) {
        _pages.value = value
        if (reviewPrepared || managedSession?.loading?.value == false) {
            val missing = findMissingDraftIds()
            _missingDrafts.value = missing
            if (missing.isEmpty() && _error.value == MISSING_DRAFT_ERROR) {
                _error.value = null
            }
        }
        if (syncSession && managedSession != null) {
            managedSession.pages.value = value
        }
        savedStateHandle["pageCropModes"] = value.map { it.cropMode.name }.toTypedArray()
        savedStateHandle["pageRotations"] = value.map { it.rotationDegrees }.toIntArray()
        savedStateHandle["pagePaths"] = value.map { it.file.path }.toTypedArray()
        savedStateHandle["pageIds"] = value.map { it.id }.toTypedArray()
        savedStateHandle["pageWidths"] = value.map { it.width }.toIntArray()
        savedStateHandle["pageHeights"] = value.map { it.height }.toIntArray()
        savedStateHandle["pageQuads"] = value.flatMap { page ->
            Quad.CornerId.entries.flatMap { id -> val p = page.quad.corner(id); listOf(p.x, p.y) }
        }.toFloatArray()
        savedStateHandle["sessionId"] = sessionId
    }

    private fun findMissingDraftIds(): Set<String> = findMissingImportDraftIds(
        reviewPrepared = reviewPrepared,
        handoffPending = handoffPending,
        sourceIndices = sourceUris.indices,
        pdfIndexes = pdfIndexes,
        deletedPageIds = deletedPageIds,
        presentPageIds = _pages.value.map { it.id }.toSet(),
    )

    private fun restorePages(): List<PendingPage> {
        val paths = savedStateHandle.get<Array<String>>("pagePaths") ?: return emptyList()
        val ids = savedStateHandle.get<Array<String>>("pageIds") ?: return emptyList()
        val widths = savedStateHandle.get<IntArray>("pageWidths") ?: return emptyList()
        val heights = savedStateHandle.get<IntArray>("pageHeights") ?: return emptyList()
        val quads = savedStateHandle.get<FloatArray>("pageQuads") ?: return emptyList()
        val rotations = savedStateHandle.get<IntArray>("pageRotations")
        if (paths.size != ids.size || ids.size != widths.size || ids.size != heights.size || quads.size != ids.size * 8) return emptyList()
        return paths.indices.mapNotNull { i ->
            if (ids[i] in deletedPageIds) return@mapNotNull null
            val file = File(paths[i])
            if (!file.isFile || widths[i] <= 0 || heights[i] <= 0) return@mapNotNull null
            val points = (0..3).map { j -> PointF(quads[i * 8 + j * 2], quads[i * 8 + j * 2 + 1]) }
            PendingPage(ids[i], file, widths[i], heights[i], Quad(points[0], points[1], points[2], points[3]), runCatching { CropMode.valueOf(savedStateHandle.get<Array<String>>("pageCropModes")?.getOrNull(i) ?: "FOUR_POINT") }.getOrDefault(CropMode.FOUR_POINT), rotations?.getOrNull(i) ?: 0)
        }
    }

    override fun onCleared() {
        val jobs = viewModelScope.coroutineContext[Job]
        jobs?.cancel()
        if (handedOff && approvedHandoffFiles.isNotEmpty()) {
            val filesToKeep = approvedHandoffFiles
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                jobs?.join()
                runCatching { pruneImportReviewDrafts(context.cacheDir, sessionId, filesToKeep) }
                    .onFailure { Log.w("ImageImportReview", "Could not prune old review drafts", it) }
            }
        } else if (!handedOff && managedSession == null) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                jobs?.join()
                deleteImportReviewDraftDirectory(context.cacheDir, sessionId)
            }
        }
        super.onCleared()
    }
}
