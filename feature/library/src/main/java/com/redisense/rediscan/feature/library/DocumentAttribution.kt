package com.redisense.rediscan.feature.library

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.redisense.rediscan.core.data.DocumentEntity
import com.redisense.rediscan.core.data.PageEntity
import com.redisense.rediscan.core.data.ScanLibraryRepository
import com.redisense.rediscan.core.data.resolveDeviceDisplayName
import com.redisense.rediscan.core.sync.Hlc
import com.redisense.rediscan.core.ui.RsBottomDialog
import com.redisense.rediscan.core.ui.RsTokens
import java.text.DateFormat
import java.util.Date

data class DocumentDetailsUiState(
    val name: String,
    val pageCount: Int,
    val sizeBytes: Long,
    val createdAtMillis: Long,
    val createdByDevice: String?,
    val modifiedAtMillis: Long,
    val modifiedByDevice: String?,
    val deletedAtMillis: Long? = null,
    val deletedByDevice: String? = null,
)

/**
 * Extracts `deviceId` from an HLC string. Supports the canonical `millis|counter|dev`
 * format used by [Hlc] as well as `millis:counter:dev`.
 */
internal fun hlcDeviceId(hlc: String?): String? {
    val raw = hlc?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    runCatching { return Hlc.parse(raw).dev }.getOrNull()
    val parts = raw.split(":", limit = 3)
    if (parts.size == 3 && parts[2].isNotBlank()) return parts[2]
    return null
}

internal fun parseHlcSafe(hlc: String?): Hlc? {
    val raw = hlc?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching { Hlc.parse(raw) }.getOrNull()
}

internal fun resolveAttributionDeviceName(
    deviceId: String?,
    peerNamesById: Map<String, String>,
    localDeviceId: String,
    localDeviceName: String,
): String? {
    val id = deviceId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (id == localDeviceId) return localDeviceName
    return peerNamesById[id]?.takeIf { it.isNotBlank() }
}

internal fun formatDeviceTimeLine(baseTimeLine: String, deviceName: String?): String {
    val name = deviceName?.trim()?.takeIf { it.isNotEmpty() } ?: return baseTimeLine
    return "$baseTimeLine · $name"
}

internal fun formatDetailsTimestamp(millis: Long, deviceName: String?): String {
    val dateStr = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))
    return if (!deviceName.isNullOrBlank()) "$dateStr · $deviceName" else dateStr
}

internal fun latestHlcAcross(doc: DocumentEntity, pages: List<PageEntity>): Hlc? {
    val nonOcrCandidates = buildList {
        add(doc.hlcName)
        add(doc.hlcParentId)
        add(doc.hlcRank)
        add(doc.hlcDeleted)
        for (p in pages) {
            add(p.hlcDocId)
            add(p.hlcBlobHash)
            add(p.hlcRank)
            add(p.hlcMode)
            add(p.hlcDeleted)
        }
    }
    return nonOcrCandidates.mapNotNull(::parseHlcSafe).maxOrNull()
        ?: pages.mapNotNull { parseHlcSafe(it.hlcOcrHash) }.maxOrNull()
}

internal suspend fun loadDocumentDetailsState(
    docId: String,
    repository: ScanLibraryRepository,
    peerNamesById: Map<String, String>,
    context: Context,
): DocumentDetailsUiState? {
    val doc = repository.getDocumentById(docId) ?: return null
    val allPages = repository.getDocumentPagesAnyState(docId)
    val livePages = allPages.filter { !it.deleted }
    val localId = repository.localDeviceId()
    val localName = resolveDeviceDisplayName(context)

    val earliestOpHlc = repository.getEarliestOpHlcForEntity(docId)
    val createdHlc = parseHlcSafe(earliestOpHlc) ?: parseHlcSafe(doc.hlcName)
    val createdBy = resolveAttributionDeviceName(
        deviceId = createdHlc?.dev ?: hlcDeviceId(doc.hlcName),
        peerNamesById = peerNamesById,
        localDeviceId = localId,
        localDeviceName = localName,
    )

    val latestHlc = latestHlcAcross(doc, allPages)
    val modifiedBy = resolveAttributionDeviceName(
        deviceId = latestHlc?.dev,
        peerNamesById = peerNamesById,
        localDeviceId = localId,
        localDeviceName = localName,
    )

    val deletedHlc = if (doc.deleted) parseHlcSafe(doc.hlcDeleted) else null
    val deletedBy = if (doc.deleted) {
        resolveAttributionDeviceName(
            deviceId = hlcDeviceId(doc.hlcDeleted),
            peerNamesById = peerNamesById,
            localDeviceId = localId,
            localDeviceName = localName,
        )
    } else {
        null
    }

    return DocumentDetailsUiState(
        name = doc.name,
        pageCount = livePages.size,
        sizeBytes = livePages.sumOf { it.sizeBytes },
        createdAtMillis = doc.createdAt,
        createdByDevice = createdBy,
        modifiedAtMillis = maxOf(doc.modifiedAt, latestHlc?.millis ?: 0L),
        modifiedByDevice = modifiedBy,
        deletedAtMillis = deletedHlc?.millis,
        deletedByDevice = deletedBy,
    )
}

@Composable
internal fun DocumentDetailsDialog(
    details: DocumentDetailsUiState,
    onDismiss: () -> Unit,
) {
    RsBottomDialog(
        title = "Details",
        onDismissRequest = onDismiss,
        confirmLabel = "Done",
        onConfirm = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DetailsFieldRow("Name", details.name)
            DetailsFieldRow(
                "Size",
                "${details.pageCount} ${if (details.pageCount == 1) "page" else "pages"} · ${formatSize(details.sizeBytes)}",
            )
            DetailsFieldRow("Created", formatDetailsTimestamp(details.createdAtMillis, details.createdByDevice))
            DetailsFieldRow("Last modified", formatDetailsTimestamp(details.modifiedAtMillis, details.modifiedByDevice))
            if (details.deletedAtMillis != null || details.deletedByDevice != null) {
                val deletedText = if (details.deletedAtMillis != null) {
                    formatDetailsTimestamp(details.deletedAtMillis, details.deletedByDevice)
                } else {
                    details.deletedByDevice ?: "Unknown"
                }
                DetailsFieldRow("Deleted", deletedText)
            }
        }
    }
}

@Composable
private fun DetailsFieldRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = RsTokens.TextSecondary,
            modifier = Modifier.weight(0.36f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = RsTokens.TextPrimary,
            modifier = Modifier.weight(0.64f),
        )
    }
}
