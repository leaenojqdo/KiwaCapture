package io.github.leaenojqdo.kiwacapture.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.github.leaenojqdo.kiwacapture.R
import io.github.leaenojqdo.kiwacapture.data.repository.AppSettings
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelConfig
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelRuntimeState
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelVisualStatus
import io.github.leaenojqdo.kiwacapture.domain.model.SupportedSite
import io.github.leaenojqdo.kiwacapture.engine.StripchatBrowserRequestContext
import io.github.leaenojqdo.kiwacapture.ui.KiwaUiState
import io.github.leaenojqdo.kiwacapture.ui.components.GlassPanel
import io.github.leaenojqdo.kiwacapture.ui.components.StatusPill
import io.github.leaenojqdo.kiwacapture.ui.theme.LocalAeroPalette

@Composable
fun ChannelsScreen(
    uiState: KiwaUiState,
    onAddChannel: (SupportedSite, String, Int, Int, Int, Int, Boolean, (String?) -> Unit) -> Unit,
    onUpdateChannel: (ChannelConfig, Int, Int, Int, Int, (String?) -> Unit) -> Unit,
    onToggleEnabled: (String, Boolean) -> Unit,
    onRemoveChannel: (String) -> Unit,
    stripchatCookies: String = "",
    onRecoverStripchat: (String, String, String, List<String>, String, StripchatBrowserRequestContext, (Result<Unit>) -> Unit) -> Unit = { _, _, _, _, _, _, cb ->
        cb(Result.failure(UnsupportedOperationException("Recuperación no configurada.")))
    },
    modifier: Modifier = Modifier
) {
    val palette = LocalAeroPalette.current
    var showAddDialog by remember { mutableStateOf(false) }
    var editingChannel by remember { mutableStateOf<ChannelConfig?>(null) }
    var deletingChannel by remember { mutableStateOf<ChannelConfig?>(null) }
    var recoveringChannel by remember { mutableStateOf<ChannelConfig?>(null) }
    var siteFilter by remember { mutableStateOf<SupportedSite?>(null) }

    val filtered = remember(uiState.channels, siteFilter) {
        if (siteFilter == null) uiState.channels else uiState.channels.filter { it.site == siteFilter }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAddDialog = true },
                containerColor = palette.accentAqua,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("add_channel_fab")
            ) {
                Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.action_add_channel))
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    text = stringResource(R.string.nav_channels),
                    style = MaterialTheme.typography.headlineSmall,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = siteFilter == null,
                        onClick = { siteFilter = null },
                        label = { Text("Todos (${uiState.channels.size})") },
                        modifier = Modifier.testTag("filter_site_all")
                    )
                    FilterChip(
                        selected = siteFilter == SupportedSite.CHATURBATE,
                        onClick = { siteFilter = SupportedSite.CHATURBATE },
                        label = { Text("Chaturbate") },
                        modifier = Modifier.testTag("filter_site_chaturbate")
                    )
                    FilterChip(
                        selected = siteFilter == SupportedSite.STRIPCHAT,
                        onClick = { siteFilter = SupportedSite.STRIPCHAT },
                        label = { Text("Stripchat") },
                        modifier = Modifier.testTag("filter_site_stripchat")
                    )
                }
            }

            if (filtered.isEmpty()) {
                item {
                    GlassPanel(modifier = Modifier.fillMaxWidth(), contentPadding = 24.dp) {
                        Icon(
                            imageVector = Icons.Outlined.LiveTv,
                            contentDescription = null,
                            tint = palette.accentAqua,
                            modifier = Modifier.size(32.dp)
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "No hay canales configurados",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.textPrimary
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Añade un canal de Chaturbate o Stripchat para empezar a monitorizar y grabar segmentos.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                    }
                }
            } else {
                items(filtered, key = { it.id }) { channel ->
                    val runtime = uiState.coordinator.runtimeChannels[channel.id]
                    val isFinalizing = uiState.coordinator.finalizingChannelIds.contains(channel.id) ||
                        runtime?.finalizing == true
                    ChannelCard(
                        channel = channel,
                        runtime = runtime,
                        isFinalizing = isFinalizing,
                        onToggleEnabled = { onToggleEnabled(channel.id, !channel.enabled) },
                        onEdit = { editingChannel = channel },
                        onDelete = { deletingChannel = channel },
                        onRecoverStripchat = if (channel.site == SupportedSite.STRIPCHAT) {
                            { recoveringChannel = channel }
                        } else {
                            null
                        }
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        ChannelEditorDialog(
            existing = null,
            defaults = uiState.settings,
            onDismiss = { showAddDialog = false },
            onSaveNew = { site, user, res, fps, maxDur, maxSize, enabled, cb ->
                onAddChannel(site, user, res, fps, maxDur, maxSize, enabled) { err ->
                    if (err == null) showAddDialog = false
                    cb(err)
                }
            },
            onSaveEdit = { _, _, _, _, _, cb -> cb(null) }
        )
    }

    editingChannel?.let { current ->
        ChannelEditorDialog(
            existing = current,
            defaults = uiState.settings,
            onDismiss = { editingChannel = null },
            onSaveNew = { _, _, _, _, _, _, _, cb -> cb(null) },
            onSaveEdit = { ch, res, fps, maxDur, maxSize, cb ->
                onUpdateChannel(ch, res, fps, maxDur, maxSize) { err ->
                    if (err == null) editingChannel = null
                    cb(err)
                }
            }
        )
    }

    deletingChannel?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingChannel = null },
            title = { Text("Eliminar canal") },
            text = { Text("¿Eliminar ${target.id}? Los archivos ya finalizados en staging o exportados se conservarán.") },
            confirmButton = {
                Button(
                    onClick = {
                        onRemoveChannel(target.id)
                        deletingChannel = null
                    },
                    modifier = Modifier.testTag("confirm_delete_channel_button")
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingChannel = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    recoveringChannel?.let { target ->
        StripchatBrowserRecoveryDialog(
            channel = target,
            stripchatDomain = uiState.settings.stripchatDomain,
            stripchatUserAgent = uiState.settings.stripchatUserAgent,
            stripchatCookies = stripchatCookies,
            onDismiss = { recoveringChannel = null },
            onSubmitRecovery = { playlistUrl, resources, title, requestContext, onResult ->
                onRecoverStripchat(target.id, target.username, playlistUrl, resources, title, requestContext, onResult)
            }
        )
    }
}

@Composable
private fun ChannelCard(
    channel: ChannelConfig,
    runtime: ChannelRuntimeState?,
    isFinalizing: Boolean,
    onToggleEnabled: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onRecoverStripchat: (() -> Unit)? = null
) {
    val palette = LocalAeroPalette.current
    val status = when {
        isFinalizing -> ChannelVisualStatus.FINALIZING
        runtime != null -> runtime.status
        channel.enabled -> ChannelVisualStatus.OFFLINE
        else -> ChannelVisualStatus.PAUSED
    }

    val (statusLabel, statusColor) = when (status) {
        ChannelVisualStatus.RECORDING -> stringResource(R.string.status_recording) to palette.accentCoral
        ChannelVisualStatus.MONITORING -> stringResource(R.string.status_monitoring) to palette.accentAqua
        ChannelVisualStatus.FINALIZING -> stringResource(R.string.status_finalizing) to palette.accentAmber
        ChannelVisualStatus.PAUSED -> stringResource(R.string.status_paused) to palette.textSecondary
        ChannelVisualStatus.RECOVERED -> stringResource(R.string.status_recovered) to palette.accentAmber
        ChannelVisualStatus.ERROR -> stringResource(R.string.status_error) to palette.accentCoral
        ChannelVisualStatus.OFFLINE -> stringResource(R.string.status_offline) to palette.textSecondary
    }

    val thumbUrl = runtime?.liveThumbnailUrl?.takeIf { it.isNotBlank() }
        ?: runtime?.summaryCardImage?.takeIf { it.isNotBlank() }
        ?: channel.summaryCardImage.takeIf { it.isNotBlank() }

    GlassPanel(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("channel_card_${channel.id}"),
        contentPadding = 14.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(width = 86.dp, height = 54.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.backdropTop),
                contentAlignment = Alignment.Center
            ) {
                if (thumbUrl != null) {
                    AsyncImage(
                        model = thumbUrl,
                        contentDescription = stringResource(R.string.cd_channel_thumbnail, channel.username),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.LiveTv,
                        contentDescription = stringResource(R.string.cd_channel_thumbnail, channel.username),
                        tint = palette.textSecondary.copy(alpha = 0.6f)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = channel.username,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    StatusPill(
                        label = channel.site.displayName,
                        accent = if (channel.site == SupportedSite.STRIPCHAT) palette.accentAmber else palette.accentSky,
                        showDot = false
                    )
                }
                Spacer(Modifier.height(4.dp))
                StatusPill(label = statusLabel, accent = statusColor)
            }
        }

        val title = runtime?.roomTitle?.takeIf { it.isNotBlank() } ?: channel.roomTitle
        if (title.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val segText = if (channel.maxDurationMinutes == 0) "sin límite" else "${channel.maxDurationMinutes}m"
                val sizeText = if (channel.maxFilesizeMb == 0) "" else " · ${channel.maxFilesizeMb}MB"
                Text(
                    text = "${channel.resolution}p · ${channel.framerate}fps · seg $segText$sizeText",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary
                )
                if (runtime != null && (runtime.viewers > 0 || runtime.durationLabel.isNotBlank())) {
                    Spacer(Modifier.height(2.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (runtime.viewers > 0) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Outlined.Visibility,
                                    contentDescription = "Espectadores",
                                    tint = palette.accentAqua,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = " ${runtime.viewers}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.textPrimary
                                )
                            }
                        }
                        if (runtime.durationLabel.isNotBlank()) {
                            Text(
                                text = "${runtime.durationLabel} (${runtime.fileSizeLabel})",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.accentCoral
                            )
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onRecoverStripchat != null) {
                    IconButton(
                        onClick = onRecoverStripchat,
                        modifier = Modifier.testTag("recover_channel_${channel.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Language,
                            contentDescription = stringResource(R.string.cd_stripchat_recovery, channel.username),
                            tint = palette.accentSky
                        )
                    }
                }
                IconButton(
                    onClick = onToggleEnabled,
                    enabled = !isFinalizing,
                    modifier = Modifier.testTag("toggle_channel_${channel.id}")
                ) {
                    Icon(
                        imageVector = if (channel.enabled) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        contentDescription = if (channel.enabled) {
                            stringResource(R.string.action_pause)
                        } else {
                            stringResource(R.string.action_resume)
                        },
                        tint = if (channel.enabled) palette.accentAmber else palette.accentMint
                    )
                }
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.testTag("edit_channel_${channel.id}")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = stringResource(R.string.action_edit),
                        tint = palette.textPrimary
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_channel_${channel.id}")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = palette.accentCoral
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelEditorDialog(
    existing: ChannelConfig?,
    defaults: AppSettings,
    onDismiss: () -> Unit,
    onSaveNew: (SupportedSite, String, Int, Int, Int, Int, Boolean, (String?) -> Unit) -> Unit,
    onSaveEdit: (ChannelConfig, Int, Int, Int, Int, (String?) -> Unit) -> Unit
) {
    val isEdit = existing != null
    var site by remember { mutableStateOf(existing?.site ?: SupportedSite.CHATURBATE) }
    var username by remember { mutableStateOf(existing?.username ?: "") }
    var resolutionText by remember { mutableStateOf((existing?.resolution ?: defaults.resolution).toString()) }
    var framerateText by remember { mutableStateOf((existing?.framerate ?: defaults.framerate).toString()) }
    var maxDurationMin by remember { mutableIntStateOf(existing?.maxDurationMinutes ?: defaults.defaultMaxDurationMinutes) }
    var maxDurationText by remember { mutableStateOf(maxDurationMin.toString()) }
    var maxFilesizeText by remember { mutableStateOf((existing?.maxFilesizeMb ?: defaults.defaultMaxFilesizeMb).toString()) }
    var enabled by remember { mutableStateOf(existing?.enabled ?: true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val presets = listOf(5, 10, 20, 30, 60, 0)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isEdit) "Editar ${existing.id}" else stringResource(R.string.action_add_channel)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!isEdit) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = site == SupportedSite.CHATURBATE,
                            onClick = { site = SupportedSite.CHATURBATE },
                            label = { Text("Chaturbate") },
                            modifier = Modifier.testTag("dialog_site_chaturbate")
                        )
                        FilterChip(
                            selected = site == SupportedSite.STRIPCHAT,
                            onClick = { site = SupportedSite.STRIPCHAT },
                            label = { Text("Stripchat") },
                            modifier = Modifier.testTag("dialog_site_stripchat")
                        )
                    }
                    OutlinedTextField(
                        value = username,
                        onValueChange = {
                            username = it
                            errorMessage = null
                        },
                        label = { Text("Usuario") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("channel_username_input")
                    )
                } else {
                    Text(
                        text = "Sitio y usuario fijos para preservar el identificador interno. Para cambiarlos, elimina y crea uno nuevo.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = resolutionText,
                        onValueChange = { resolutionText = it },
                        label = { Text("Resolución (p)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = framerateText,
                        onValueChange = { framerateText = it },
                        label = { Text("FPS") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                Text("Duración de segmento (min, 0 = sin límite)", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    presets.forEach { preset ->
                        FilterChip(
                            selected = maxDurationText == preset.toString(),
                            onClick = {
                                maxDurationMin = preset
                                maxDurationText = preset.toString()
                            },
                            label = { Text(if (preset == 0) "Off" else "${preset}m") }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = maxDurationText,
                        onValueChange = { maxDurationText = it },
                        label = { Text("Minutos") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = maxFilesizeText,
                        onValueChange = { maxFilesizeText = it },
                        label = { Text("Máx MB (0=off)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                if (!isEdit) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Habilitado al guardar", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = enabled, onCheckedChange = { enabled = it })
                    }
                }

                errorMessage?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val res = resolutionText.toIntOrNull() ?: -1
                    val fps = framerateText.toIntOrNull() ?: -1
                    val dur = maxDurationText.toIntOrNull() ?: -1
                    val size = maxFilesizeText.toIntOrNull() ?: -1
                    if (existing == null) {
                        onSaveNew(site, username, res, fps, dur, size, enabled) { err -> errorMessage = err }
                    } else {
                        onSaveEdit(existing, res, fps, dur, size) { err -> errorMessage = err }
                    }
                },
                modifier = Modifier.testTag("save_channel_button")
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
