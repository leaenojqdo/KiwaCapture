package io.github.leaenojqdo.kiwacapture.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.leaenojqdo.kiwacapture.R
import io.github.leaenojqdo.kiwacapture.data.local.RecordingRecordEntity
import io.github.leaenojqdo.kiwacapture.domain.model.ExportStatus
import io.github.leaenojqdo.kiwacapture.domain.model.StagedFileEntry
import io.github.leaenojqdo.kiwacapture.ui.KiwaUiState
import io.github.leaenojqdo.kiwacapture.ui.components.GlassPanel
import io.github.leaenojqdo.kiwacapture.ui.components.StatusPill
import io.github.leaenojqdo.kiwacapture.ui.components.formatBytes
import io.github.leaenojqdo.kiwacapture.ui.components.formatEpochMillis
import io.github.leaenojqdo.kiwacapture.ui.theme.LocalAeroPalette

@Composable
fun RecordingsScreen(
    uiState: KiwaUiState,
    onExportFile: (StagedFileEntry) -> Unit,
    onExportAll: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalAeroPalette.current
    val context = LocalContext.current
    val pending = uiState.coordinator.completedStagedFiles
    val exporting = uiState.coordinator.exportingFileNames

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 840.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.nav_recordings),
                    style = MaterialTheme.typography.headlineSmall,
                    color = palette.textPrimary
                )
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag("refresh_recordings_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.action_refresh),
                        tint = palette.textPrimary
                    )
                }
            }
            Text(
                text = "Solo los segmentos cerrados en completed/ pueden exportarse. Se verifica tamaño y SHA-256 antes de borrar el origen.",
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary
            )
        }

        if (pending.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Pendientes de exportar (${pending.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary
                    )
                    Button(
                        onClick = onExportAll,
                        modifier = Modifier.testTag("export_all_completed_button")
                    ) {
                        Text(stringResource(R.string.action_export_all))
                    }
                }
            }
            items(pending, key = { "pending_${it.name}_${it.modifiedAtNanos}" }) { entry ->
                val isExporting = exporting.contains(entry.name)
                GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = 14.dp) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${formatBytes(entry.sizeBytes)} · ${formatEpochMillis(entry.modifiedAtNanos / 1_000_000L)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            label = if (isExporting) {
                                stringResource(R.string.export_status_exporting)
                            } else {
                                stringResource(R.string.export_status_pending)
                            },
                            accent = palette.accentAqua
                        )
                        Button(
                            onClick = { onExportFile(entry) },
                            enabled = !isExporting,
                            modifier = Modifier.testTag("export_completed_${entry.name}")
                        ) {
                            Icon(Icons.Outlined.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.action_export))
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "Historial de exportaciones (${uiState.recordings.size})",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        if (uiState.recordings.isEmpty() && pending.isEmpty()) {
            item {
                GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = 24.dp) {
                    Icon(Icons.Outlined.VideoLibrary, contentDescription = null, tint = palette.accentAqua, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.height(8.dp))
                    Text("Sin grabaciones finalizadas", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Cuando el motor cierre un segmento y termine de escribirlo aparecerá aquí listo para verificación y exportación.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
            }
        } else {
            items(uiState.recordings, key = { it.recordKey }) { rec ->
                RecordingHistoryCard(
                    record = rec,
                    onOpen = { uriStr ->
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(Uri.parse(uriStr), "video/*")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(intent)
                        }
                    },
                    onShare = { uriStr ->
                        runCatching {
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "video/*"
                                putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(intent, rec.fileName))
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun RecordingHistoryCard(
    record: RecordingRecordEntity,
    onOpen: (String) -> Unit,
    onShare: (String) -> Unit
) {
    val palette = LocalAeroPalette.current
    val status = runCatching { ExportStatus.valueOf(record.exportStatus) }.getOrDefault(ExportStatus.PENDING)
    val (label, accent) = when (status) {
        ExportStatus.VERIFIED -> stringResource(R.string.export_status_verified) to palette.accentMint
        ExportStatus.EXPORTING -> stringResource(R.string.export_status_exporting) to palette.accentSky
        ExportStatus.FAILED -> stringResource(R.string.export_status_failed) to palette.accentCoral
        ExportStatus.DISCARDED -> stringResource(R.string.export_status_discarded) to palette.textSecondary
        ExportStatus.PENDING -> stringResource(R.string.export_status_pending) to palette.accentAmber
    }

    GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = 14.dp) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (status == ExportStatus.VERIFIED) Icons.Outlined.CheckCircle else Icons.Outlined.VideoLibrary,
                contentDescription = null,
                tint = accent
            )
            Text(
                text = record.fileName,
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = buildString {
                if (!record.username.isNullOrBlank()) append("${record.username} · ")
                append("${formatBytes(record.sizeBytes)} · ${formatEpochMillis(record.recordedAtMillis)}")
            },
            style = MaterialTheme.typography.labelSmall,
            color = palette.textSecondary
        )
        Text(
            text = record.destinationLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!record.sha256.isNullOrBlank()) {
            Text(
                text = "SHA-256: ${record.sha256.take(16)}…",
                style = MaterialTheme.typography.labelSmall,
                color = palette.accentMint
            )
        }
        if (!record.lastError.isNullOrBlank()) {
            Text(
                text = record.lastError,
                style = MaterialTheme.typography.labelSmall,
                color = palette.accentCoral
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusPill(label = label, accent = accent)
            if (!record.destinationUri.isNullOrBlank() && status == ExportStatus.VERIFIED) {
                Row {
                    IconButton(onClick = { onOpen(record.destinationUri) }) {
                        Icon(
                            Icons.Outlined.PlayCircleOutline,
                            contentDescription = stringResource(R.string.action_open),
                            tint = palette.accentAqua
                        )
                    }
                    IconButton(onClick = { onShare(record.destinationUri) }) {
                        Icon(
                            Icons.Outlined.Share,
                            contentDescription = stringResource(R.string.action_share),
                            tint = palette.textPrimary
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun RecoveryScreen(
    uiState: KiwaUiState,
    onExportRecovery: (StagedFileEntry) -> Unit,
    onDiscardRecovery: (StagedFileEntry) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalAeroPalette.current
    val items = uiState.coordinator.recoveryStagedFiles
    val exporting = uiState.coordinator.exportingFileNames
    var confirmDiscard by remember { mutableStateOf<StagedFileEntry?>(null) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 840.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.nav_recovery),
                    style = MaterialTheme.typography.headlineSmall,
                    color = palette.textPrimary
                )
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.testTag("refresh_recovery_button")
                ) {
                    Icon(
                        Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.action_refresh),
                        tint = palette.textPrimary
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            GlassPanel(
                modifier = Modifier.fillMaxWidth(),
                tintOverride = palette.accentAmber.copy(alpha = 0.16f),
                borderOverride = palette.accentAmber.copy(alpha = 0.5f)
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = palette.accentAmber)
                    Text(
                        text = "Estos archivos se movieron a recovery/ tras un cierre inesperado. Nunca se presentan como grabaciones completadas ni se borran automáticamente.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
            }
        }

        if (items.isEmpty()) {
            item {
                GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = 24.dp) {
                    Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = palette.accentMint, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.height(8.dp))
                    Text("No hay grabaciones interrumpidas", style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "El directorio recovery/ está vacío.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
            }
        } else {
            items(items, key = { "recovery_${it.name}_${it.modifiedAtNanos}" }) { entry ->
                val isExporting = exporting.contains(entry.name)
                GlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    tintOverride = palette.accentAmber.copy(alpha = 0.14f),
                    borderOverride = palette.accentAmber.copy(alpha = 0.45f)
                ) {
                    StatusPill(label = "Interrumpido / Recuperado", accent = palette.accentAmber)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${formatBytes(entry.sizeBytes)} · ${formatEpochMillis(entry.modifiedAtNanos / 1_000_000L)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { onExportRecovery(entry) },
                            enabled = !isExporting,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.accentAmber,
                                contentColor = MaterialTheme.colorScheme.background
                            ),
                            modifier = Modifier.testTag("export_recovery_${entry.name}")
                        ) {
                            Icon(Icons.Outlined.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(if (isExporting) "Exportando…" else stringResource(R.string.action_export))
                        }
                        OutlinedButton(
                            onClick = { confirmDiscard = entry },
                            enabled = !isExporting,
                            modifier = Modifier.testTag("discard_recovery_${entry.name}")
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.action_discard))
                        }
                    }
                }
            }
        }
    }

    confirmDiscard?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDiscard = null },
            title = { Text("Descartar archivo recuperado") },
            text = { Text("Esta acción eliminará permanentemente '${target.name}' (${formatBytes(target.sizeBytes)}) de recovery/. ¿Confirmas que deseas descartarlo?") },
            confirmButton = {
                Button(
                    onClick = {
                        onDiscardRecovery(target)
                        confirmDiscard = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentCoral),
                    modifier = Modifier.testTag("confirm_discard_recovery_button")
                ) {
                    Text(stringResource(R.string.action_discard))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}
