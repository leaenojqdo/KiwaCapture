package io.github.leaenojqdo.kiwacapture.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.leaenojqdo.kiwacapture.KiwaCaptureApp
import io.github.leaenojqdo.kiwacapture.data.local.RecordingRecordEntity
import io.github.leaenojqdo.kiwacapture.data.repository.AppSettings
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelConfig
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelIdentity
import io.github.leaenojqdo.kiwacapture.domain.model.StagedFileEntry
import io.github.leaenojqdo.kiwacapture.domain.model.SupportedSite
import io.github.leaenojqdo.kiwacapture.engine.StripchatBrowserRequestContext
import io.github.leaenojqdo.kiwacapture.engine.EngineJsonCodec
import io.github.leaenojqdo.kiwacapture.security.AccountPlatform
import io.github.leaenojqdo.kiwacapture.security.EngineSecrets
import io.github.leaenojqdo.kiwacapture.service.BatteryOptimizationHelper
import io.github.leaenojqdo.kiwacapture.service.EngineCoordinatorSnapshot
import io.github.leaenojqdo.kiwacapture.service.RecordingForegroundService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SecretsStatusUi(
    val hasChaturbateCookies: Boolean = false,
    val hasStripchatCookies: Boolean = false,
    val hasStripchatPdKey: Boolean = false,
    val revision: Long = 0L
) {
    val hasCookies: Boolean get() = hasChaturbateCookies
}

data class KiwaUiState(
    val channels: List<ChannelConfig> = emptyList(),
    val recordings: List<RecordingRecordEntity> = emptyList(),
    val recoveryHistory: List<RecordingRecordEntity> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val coordinator: EngineCoordinatorSnapshot = EngineCoordinatorSnapshot(),
    val secretsStatus: SecretsStatusUi = SecretsStatusUi(),
    val batteryUnrestricted: Boolean = false
)

class KiwaCaptureViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as KiwaCaptureApp
    private val coordinator = app.engineCoordinator
    private val channelRepo = app.channelRepository
    private val historyRepo = app.recordingHistoryRepository
    private val settingsRepo = app.settingsRepository
    private val secretStore = app.secretStore
    private val accountSessions = app.accountSessionRepository

    private var secretsRevision = 0L
    private val _secretsStatus = MutableStateFlow(readSecretsStatus())
    private val _batteryUnrestricted = MutableStateFlow(
        BatteryOptimizationHelper.isIgnoringOptimizations(application)
    )
    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    val uiState: StateFlow<KiwaUiState> = combine(
        combine(
            channelRepo.channelsFlow,
            historyRepo.completedRecordsFlow,
            historyRepo.recoveryRecordsFlow
        ) { ch, rec, rcv -> Triple(ch, rec, rcv) },
        settingsRepo.settingsFlow,
        coordinator.state,
        _secretsStatus,
        _batteryUnrestricted
    ) { (channels, recordings, recoveryHistory), settings, coordSnap, secrets, batteryOk ->
        KiwaUiState(
            channels = channels,
            recordings = recordings,
            recoveryHistory = recoveryHistory,
            settings = settings,
            coordinator = coordSnap,
            secretsStatus = secrets,
            batteryUnrestricted = batteryOk
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = KiwaUiState(
            batteryUnrestricted = BatteryOptimizationHelper.isIgnoringOptimizations(application)
        )
    )

    private fun readSecretsStatus(): SecretsStatusUi = SecretsStatusUi(
        hasChaturbateCookies = secretStore.hasChaturbateCookies(),
        hasStripchatCookies = secretStore.hasStripchatCookies(),
        hasStripchatPdKey = secretStore.hasStripchatPdKey(),
        revision = secretsRevision
    )

    fun startService() {
        val result = RecordingForegroundService.startService(app)
        if (result.isFailure) {
            _snackbarMessage.value = "No se pudo iniciar el servicio: ${result.exceptionOrNull()?.message}"
        }
    }

    fun stopService() {
        RecordingForegroundService.stopService(app)
    }

    fun refreshBatteryStatus() {
        _batteryUnrestricted.value = BatteryOptimizationHelper.isIgnoringOptimizations(app)
    }

    fun refreshAccountSessions() {
        viewModelScope.launch {
            updateAccountSessions()
                .onFailure {
                    _snackbarMessage.value =
                        "La sesión queda guardada en WebView, pero este motor no puede recibirla todavía."
                }
        }
    }

    private suspend fun updateAccountSessions(): Result<Unit> {
        val channelUsernames = channelRepo.getAll()
            .groupBy { it.site.wireName }
            .mapValues { (_, channels) -> channels.map { it.username } }
        val snapshot = runCatching {
            withContext(Dispatchers.IO) {
                accountSessions.flush()
                accountSessions.snapshotForGo(channelUsernames)
            }
        }.getOrElse { return Result.failure(it) }
        val sessions = snapshot.bySite.takeIf { snapshot.supported }.orEmpty()
        return coordinator.updateBrowserSessions(EngineJsonCodec.encodeBrowserSessions(sessions))
    }

    fun accountSelectiveDeleteSupported(): Boolean =
        runCatching { accountSessions.selectiveDeletionSupported() }.getOrDefault(false)

    fun accountCookieInfoSupported(): Boolean =
        runCatching { accountSessions.cookieInfoSupported() }.getOrDefault(false)

    fun deleteAccountSession(platform: AccountPlatform) {
        viewModelScope.launch {
            if (!accountSessions.selectiveDeletionSupported()) {
                _snackbarMessage.value = "Este WebView no permite borrar datos por sitio de forma fiable."
                return@launch
            }
            val deleted = runCatching { accountSessions.deleteSite(platform) }.getOrDefault(false)
            if (!deleted) {
                _snackbarMessage.value = "No se pudo confirmar el borrado selectivo; no se borraron datos globales."
                return@launch
            }
            val syncResult = updateAccountSessions()
            _snackbarMessage.value = if (syncResult.isSuccess) {
                "Datos del sitio eliminados. Los datos de dominios auxiliares compartidos pueden permanecer."
            } else {
                "Datos WebView eliminados, pero el motor activo no confirmó la retirada de su snapshot temporal. Detén el servicio para descartarlo."
            }
        }
    }

    fun refreshStaging() {
        viewModelScope.launch {
            coordinator.refreshStagingNow()
        }
    }

    fun addChannel(
        site: SupportedSite,
        username: String,
        resolution: Int,
        framerate: Int,
        maxDurationMinutes: Int,
        maxFilesizeMb: Int,
        enabled: Boolean,
        onResult: (String?) -> Unit
    ) {
        viewModelScope.launch {
            val config = ChannelConfig(
                id = ChannelIdentity.buildId(site, username),
                site = site,
                username = username.trim(),
                enabled = enabled,
                resolution = resolution,
                framerate = framerate,
                maxDurationMinutes = maxDurationMinutes,
                maxFilesizeMb = maxFilesizeMb,
                createdAtEpochSec = System.currentTimeMillis() / 1000L
            )
            coordinator.addChannel(config).fold(
                onSuccess = {
                    if (accountSessions.cookieInfoSupported()) updateAccountSessions()
                    _snackbarMessage.value = "Canal añadido: ${config.id}"
                    onResult(null)
                },
                onFailure = { onResult(it.message ?: "Error añadiendo canal") }
            )
        }
    }

    fun updateChannel(
        existing: ChannelConfig,
        resolution: Int,
        framerate: Int,
        maxDurationMinutes: Int,
        maxFilesizeMb: Int,
        onResult: (String?) -> Unit
    ) {
        viewModelScope.launch {
            val updated = existing.copy(
                resolution = resolution,
                framerate = framerate,
                maxDurationMinutes = maxDurationMinutes,
                maxFilesizeMb = maxFilesizeMb
            )
            coordinator.updateChannel(updated).fold(
                onSuccess = {
                    if (accountSessions.cookieInfoSupported()) updateAccountSessions()
                    _snackbarMessage.value = "Canal actualizado: ${updated.id}"
                    onResult(null)
                },
                onFailure = { onResult(it.message ?: "Error actualizando canal") }
            )
        }
    }

    fun setChannelEnabled(channelId: String, enabled: Boolean) {
        viewModelScope.launch {
            coordinator.setChannelEnabled(channelId, enabled).onFailure {
                _snackbarMessage.value = it.message ?: "No se pudo cambiar el estado del canal."
            }
        }
    }

    fun removeChannel(channelId: String) {
        viewModelScope.launch {
            coordinator.removeChannel(channelId).fold(
                onSuccess = {
                    if (accountSessions.cookieInfoSupported()) updateAccountSessions()
                    _snackbarMessage.value = "Canal eliminado: $channelId"
                },
                onFailure = { _snackbarMessage.value = it.message ?: "Error eliminando canal" }
            )
        }
    }

    fun submitStripchatRecovery(
        channelId: String,
        username: String,
        playlistUrl: String,
        resourceUrls: List<String>,
        pageTitle: String,
        requestContext: StripchatBrowserRequestContext?,
        onResult: (Result<Unit>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = coordinator.submitStripchatBrowserRecovery(
                channelId = channelId,
                username = username,
                playlistUrl = playlistUrl,
                resourceUrls = resourceUrls,
                pageTitle = pageTitle,
                requestContext = requestContext
            )
            result.fold(
                onSuccess = {
                    _snackbarMessage.value =
                        "Solicitud aceptada por el bridge para $username. Falta confirmar que el motor capture el canal."
                },
                onFailure = {
                    _snackbarMessage.value = it.message ?: "No se pudo enviar la recuperación."
                }
            )
            onResult(result)
        }
    }

    fun exportStagedFile(entry: StagedFileEntry) {
        viewModelScope.launch {
            coordinator.exportStagedFile(entry).fold(
                onSuccess = { _snackbarMessage.value = "Exportado y verificado: ${entry.name}" },
                onFailure = { _snackbarMessage.value = "Error al exportar (origen conservado): ${it.message}" }
            )
        }
    }

    fun exportAllPendingCompleted() {
        viewModelScope.launch {
            val pending = uiState.value.coordinator.completedStagedFiles
            for (file in pending) {
                coordinator.exportStagedFile(file)
            }
            if (pending.isNotEmpty()) {
                _snackbarMessage.value = "Procesando exportación de ${pending.size} archivo(s)…"
            }
        }
    }

    fun discardRecoveryFile(entry: StagedFileEntry) {
        viewModelScope.launch {
            coordinator.discardRecoveryFile(entry).fold(
                onSuccess = { _snackbarMessage.value = "Archivo recuperado descartado." },
                onFailure = { _snackbarMessage.value = it.message ?: "Error descartando archivo." }
            )
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            settingsRepo.update(transform)
        }
    }

    fun saveSafFolder(uri: Uri, label: String) {
        viewModelScope.launch {
            settingsRepo.update {
                it.copy(
                    customSafTreeUri = uri.toString(),
                    customSafTreeLabel = label
                )
            }
            _snackbarMessage.value = "Carpeta personalizada guardada: $label"
        }
    }

    fun resetToDefaultFolder() {
        viewModelScope.launch {
            settingsRepo.update {
                it.copy(customSafTreeUri = "", customSafTreeLabel = "")
            }
            _snackbarMessage.value = "Destino restablecido a Movies/KiwaCapture."
        }
    }

    fun saveSecrets(
        chaturbateCookies: String,
        stripchatCookies: String,
        stripchatPdKey: String
    ) {
        val current = secretStore.loadSecrets()
        secretStore.saveSecrets(
            EngineSecrets(
                cookies = chaturbateCookies.trim().ifBlank { current.cookies },
                stripchatCookies = stripchatCookies.trim().ifBlank { current.stripchatCookies },
                stripchatPdKey = stripchatPdKey.trim().ifBlank { current.stripchatPdKey }
            )
        )
        secretsRevision++
        _secretsStatus.value = readSecretsStatus()
        _snackbarMessage.value = "Credenciales cifradas por servicio guardadas con Android Keystore."
    }

    /** Returns the encrypted Stripchat profile in memory only for seeding the isolated recovery WebView. */
    fun stripchatCookiesForRecovery(): String = secretStore.loadSecrets().stripchatCookies

    fun clearSecrets() {
        secretStore.clearSecrets()
        secretsRevision++
        _secretsStatus.value = SecretsStatusUi(revision = secretsRevision)
        _snackbarMessage.value = "Credenciales cifradas eliminadas."
    }

    fun exportLogs(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                app.contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use {
                    it.write(coordinator.exportLogsText())
                } ?: error("No se pudo abrir el destino para guardar los registros.")
            }.onSuccess {
                _snackbarMessage.value = "Registros de diagnóstico exportados."
            }.onFailure { error ->
                _snackbarMessage.value = "No se pudieron exportar los registros: ${error.message}"
            }
        }
    }

    fun clearLogs() {
        coordinator.clearLogs()
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }
}
