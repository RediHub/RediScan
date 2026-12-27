package com.redisense.rediscan.feature.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DevicesFold
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.TabletAndroid
import com.redisense.rediscan.core.data.DeviceFormFactor
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redisense.rediscan.core.ui.RsCollapsingScaffold
import com.redisense.rediscan.core.ui.RsTokens
import com.redisense.rediscan.core.ui.R as CoreUiR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesScreen(
    onNavigateBack: () -> Unit,
    viewModel: DevicesViewModel = hiltViewModel(),
) {
    val rows by viewModel.rows.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    var pendingDelete by remember { mutableStateOf<DeviceUiRow?>(null) }

    RsCollapsingScaffold(
        title = "Devices",
        navigationIcon = {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_rs_back),
                    contentDescription = "Back",
                    tint = RsTokens.TextPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        },
    ) {
        if (rows.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text("No devices seen yet — connect a cloud to sync across devices.", color = RsTokens.TextSecondary)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
            ) {
                items(rows, key = { it.id }) { row ->
                    DeviceRow(
                        row = row,
                        onLongClick = if (row.isThisDevice) null else {
                            {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                pendingDelete = row
                            }
                        },
                    )
                    Spacer(Modifier.height(10.dp))
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remove device?") },
            text = { Text("Remove \"${target.displayName}\" from your devices list? Its synced scans stay safe.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteDevice(target.id)
                        pendingDelete = null
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeviceRow(
    row: DeviceUiRow,
    onLongClick: (() -> Unit)? = null,
) {
    val rowModifier = if (row.isThisDevice) {
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(RsTokens.CardCornerRadius))
            .background(RsTokens.PrimaryContainer, RoundedCornerShape(RsTokens.CardCornerRadius))
            .border(1.dp, RsTokens.PrimaryBlue, RoundedCornerShape(RsTokens.CardCornerRadius))
            .padding(16.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(RsTokens.CardCornerRadius))
            .background(RsTokens.CardSurface, RoundedCornerShape(RsTokens.CardCornerRadius))
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(onClick = {}, onLongClick = onLongClick)
                } else {
                    Modifier
                },
            )
            .padding(16.dp)
    }
    Row(rowModifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (row.isThisDevice) MaterialTheme.colorScheme.primary.copy(alpha = 0.3f) else MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val deviceIcon = when (row.formFactor) {
                DeviceFormFactor.FOLDABLE -> Icons.Filled.DevicesFold
                DeviceFormFactor.TABLET -> Icons.Filled.TabletAndroid
                DeviceFormFactor.PHONE -> Icons.Filled.PhoneAndroid
            }
            Icon(
                deviceIcon,
                contentDescription = null,
                tint = if (row.isThisDevice) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(
                row.displayName,
                style = MaterialTheme.typography.bodyMedium,
                color = if (row.isThisDevice) MaterialTheme.colorScheme.onPrimaryContainer else canvasForeground(MaterialTheme.colorScheme.onSurface),
            )
            Text(
                row.statusLine,
                style = MaterialTheme.typography.bodySmall,
                color = if (row.isThisDevice) MaterialTheme.colorScheme.onPrimaryContainer else canvasForeground(MaterialTheme.colorScheme.onSurfaceVariant),
            )
        }
    }
}
