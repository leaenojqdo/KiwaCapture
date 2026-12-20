package io.github.leaenojqdo.kiwacapture.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.leaenojqdo.kiwacapture.R
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelVisualStatus
import io.github.leaenojqdo.kiwacapture.domain.model.ExportStatus
import io.github.leaenojqdo.kiwacapture.service.EngineLifecycleState
import io.github.leaenojqdo.kiwacapture.ui.KiwaUiState
import io.github.leaenojqdo.kiwacapture.ui.components.GlassPanel
import io.github.leaenojqdo.kiwacapture.ui.components.StatusPill
import io.github.leaenojqdo.kiwacapture.ui.components.formatBytes
import io.github.leaenojqdo.kiwacapture.ui.components.formatEpochMillis
import io.github.leaenojqdo.kiwacapture.ui.theme.LocalAeroPalette

@Composable
fun DashboardScreen(
    uiState: KiwaUiState,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onOpenChannels: () -> Unit,
    onOpenRecovery: () -> Unit,
    onOpenRecordings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalAeroPalette.current
    val coord = uiState.coordinator
    val enabledCount = uiState.channels.count { it.enabled }
    val activeCount = coord.runtimeChannels.values.count { !it.paused && !it.finalizing }
    val recordingCount = coord.runtimeChannels.values.count { it.status == ChannelVisualStatus.RECORDING }
    val recentCompleted = uiState.recordings.filter { it.exportStatus == ExportStatus.VERIFIED.name }.take(4)

    val (lifecycleLabel, lifecycleColor) = when (coord.lifecycle) {
        EngineLifecycleState.RUNNING -> stringResource(R.string.engine_running) to palette.accentMint
        EngineLifecycleState.STARTING -> stringResource(R.string.engine_starting) to palette.accentSky
        EngineLifecycleState.STOPPING -> stringResource(R.string.engine_stopping) to palette.accentAmber
        EngineLifecycleState.UNAVAILABLE -> stringResource(R.string.engine_unavailable) to palette.accentAmber
        EngineLifecycleState.ERROR -> stringResource(R.string.engine_error) to palette.accentCoral
        EngineLifecycleState.STOPPED -> stringResource(R.string.engine_stopped) to palette.textSecondary
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 840.dp),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Image(
                    painter = painterResource(R.drawable.kiwacapture_icon_1797748873334),
                    contentDescription = stringResource(R.string.cd_app_logo),
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.dp, palette.glassBorderTop, RoundedCornerShape(14.dp))
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineSmall,
                        color = palette.textPrimary
                    )
                    Text(
                        text = stringResource(R.string.app_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
                StatusPill(label = lifecycleLabel, accent = lifecycleColor)
            }
        }

        // Hero engine control card
        item {
            GlassPanel(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 26.dp,
                contentPadding = 18.dp
            ) {
                Text(
                    text = "Motor Go integrado",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (coord.bridgeStatus.runtimeClassFound) {
                        "Enlace activo: ${coord.bridgeStatus.resolvedClassName}"
                    } else {
                        stringResource(R.string.engine_aar_missing_hint)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
                if (!coord.lastError.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = coord.lastError,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.accentAmber
                    )
                }
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val isBusy = coord.lifecycle == EngineLifecycleState.STARTING ||
                        coord.lifecycle == EngineLifecycleState.STOPPING
                    val isRunning = coord.lifecycle == EngineLifecycleState.RUNNING

                    Button(
                        onClick = if (isRunning) onStopService else onStartService,
                        enabled = !isBusy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isRunning) palette.accentCoral else palette.accentAqua,
                            contentColor = if (isRunning) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("engine_toggle_button")
                    ) {
                        Icon(
                            imageVector = if (isRunning) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                            contentDescription = stringResource(R.string.cd_engine_toggle),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(
                            text = if (isRunning) {
                                stringResource(R.string.engine_stop_action)
                            } else {
                                stringResource(R.string.engine_start_action)
                            }
                        )
                    }

                    OutlinedButton(
                        onClick = onOpenChannels,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("dashboard_channels_button")
                    ) {
                        Text(stringResource(R.string.nav_channels))
                    }
                }
            }
        }

        // KPI grid
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricGlassCard(
                    label = "Habilitados",
                    value = enabledCount.toString(),
                    accent = palette.accentSky,
                    modifier = Modifier.weight(1f)
                )
                MetricGlassCard(
                    label = "Activos",
                    value = activeCount.toString(),
                    accent = palette.accentAqua,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricGlassCard(
                    label = "Grabando",
                    value = recordingCount.toString(),
                    accent = palette.accentCoral,
                    modifier = Modifier.weight(1f)
                )
                MetricGlassCard(
                    label = "Staging usado",
                    value = formatBytes(coord.stagingUsageBytes),
                    accent = palette.accentMint,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Recovery alert banner
        if (coord.recoveryStagedFiles.isNotEmpty()) {
            item {
                GlassPanel(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dashboard_recovery_alert"),
                    tintOverride = palette.accentAmber.copy(alpha = 0.2f),
                    borderOverride = palette.accentAmber.copy(alpha = 0.65f),
                    onClick = onOpenRecovery
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = "Grabaciones recuperadas",
                            tint = palette.accentAmber
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${coord.recoveryStagedFiles.size} grabación(es) interrumpida(s)",
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.textPrimary
                            )
                            Text(
                                text = "Pulsa para exportarlas o descartarlas con confirmación.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                        }
                    }
                }
            }
        }

        // Battery optimization reminder banner
        if (!uiState.batteryUnrestricted) {
            item {
                GlassPanel(
                    modifier = Modifier.fillMaxWidth(),
                    tintOverride = palette.accentSky.copy(alpha = 0.14f),
                    borderOverride = palette.accentSky.copy(alpha = 0.4f)
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = "Aviso de batería",
                            tint = palette.accentSky
                        )
                        Text(
                            text = stringResource(R.string.battery_explanation),
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                    }
                }
            }
        }

        // Destination card
        item {
            GlassPanel(
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenRecordings
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = "Carpeta de exportación",
                        tint = palette.accentAqua
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Destino de exportación",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.textPrimary
                        )
                        Text(
                            text = uiState.settings.customSafTreeLabel.ifBlank {
                                stringResource(R.string.storage_default_label)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    StatusPill(
                        label = "${coord.completedStagedFiles.size} pend.",
                        accent = if (coord.completedStagedFiles.isEmpty()) palette.accentMint else palette.accentAmber,
                        showDot = false
                    )
                }
            }
        }

        // Recent completed recordings
        item {
            Text(
                text = "Últimas grabaciones verificadas",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        if (recentCompleted.isEmpty()) {
            item {
                GlassPanel(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "Aún no hay grabaciones exportadas y verificadas.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
            }
        } else {
            items(recentCompleted, key = { it.recordKey }) { rec ->
                GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = 14.dp) {
                    Text(
                        text = rec.fileName,
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${formatBytes(rec.sizeBytes)} · ${formatEpochMillis(rec.recordedAtMillis)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricGlassCard(
    label: String,
    value: String,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    val palette = LocalAeroPalette.current
    GlassPanel(modifier = modifier, contentPadding = 14.dp, cornerRadius = 20.dp) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.textSecondary,
            maxLines = 1
        )
    }
}
