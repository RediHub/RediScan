package com.redisense.rediscan.feature.capture

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject

internal data class OriginalCaptureFormat(val extension: String, val mimeType: String)

internal fun originalCaptureFormat(header: ByteArray, count: Int): OriginalCaptureFormat {
    require(count in 0..header.size)
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    if (count >= png.size && png.indices.all { header[it] == png[it] })
        return OriginalCaptureFormat("png", "image/png")
    if (count >= 3 && header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() && header[2] == 0xff.toByte())
        return OriginalCaptureFormat("jpg", "image/jpeg")
    error("Original capture is not a supported PNG or JPEG image")
}

/** Copy encoded camera/staging bytes exactly; no bitmap decode, resizing or re-encoding. */
internal fun copyOriginalCaptureBytes(
    input: InputStream,
    output: OutputStream,
    header: ByteArray,
    count: Int,
    checkCancelled: () -> Unit = {},
): Long {
    require(count in 0..header.size)
    checkCancelled()
    output.write(header, 0, count)
    var copied = count.toLong()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        checkCancelled()
        val read = input.read(buffer)
        if (read < 0) break
        if (read == 0) continue
        output.write(buffer, 0, read)
        copied += read
    }
    checkCancelled()
    return copied
}

data class OriginalCaptureExport(val uri: Uri, val mimeType: String, val name: String, val savedToDownloads: Boolean)

/** Explicit review action only. Public original remains available after the staging file is deleted. */
class OriginalCaptureExporter @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun prepare(source: File): OriginalCaptureExport = withContext(Dispatchers.IO) {
        val workContext = currentCoroutineContext()
        workContext.ensureActive()
        val expectedBytes = source.length()
        source.inputStream().use { input ->
            val header = ByteArray(12)
            var count = 0
            while (count < header.size) {
                val read = input.read(header, count, header.size - count)
                if (read < 0) break
                count += read
            }
            val format = originalCaptureFormat(header, count)
            val name = "RediScan_original_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}.${format.extension}"
            fun copy(output: OutputStream) {
                val copied = copyOriginalCaptureBytes(input, output, header, count) { workContext.ensureActive() }
                check(copied == expectedBytes) { "Original capture changed during export" }
            }
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, format.mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/RediScan/Originals")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)) {
                    "Could not create original in Downloads"
                }
                var complete = false
                try {
                    checkNotNull(resolver.openOutputStream(uri, "w")) { "Could not write original" }.use { copy(it) }
                    workContext.ensureActive()
                    check(resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) == 1) {
                        "Could not publish original in Downloads"
                    }
                    complete = true
                    OriginalCaptureExport(uri, format.mimeType, name, savedToDownloads = true)
                } finally {
                    if (!complete) runCatching { resolver.delete(uri, null, null) }
                }
            } else {
                // Older Android uses the existing FileProvider. Scope expiration
                // to this export folder; never remove camera/session staging.
                val directory = File(context.cacheDir, "exports/originals")
                check(directory.isDirectory || directory.mkdirs()) { "Could not create original export folder" }
                val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
                directory.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
                val file = File(directory, name)
                var complete = false
                try {
                    file.outputStream().use { copy(it) }
                    workContext.ensureActive()
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    complete = true
                    OriginalCaptureExport(uri, format.mimeType, name, savedToDownloads = false)
                } finally {
                    if (!complete) file.delete()
                }
            }
        }
    }
}
