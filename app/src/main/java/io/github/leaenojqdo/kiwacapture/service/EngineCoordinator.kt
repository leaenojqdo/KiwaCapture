package io.github.leaenojqdo.kiwacapture.service

import android.content.Context
import android.net.Uri
import io.github.leaenojqdo.kiwacapture.data.local.RecordingRecordEntity
import io.github.leaenojqdo.kiwacapture.data.repository.AppSettings
import io.github.leaenojqdo.kiwacapture.data.repository.ChannelRepository
import io.github.leaenojqdo.kiwacapture.data.repository.RecordingHistoryRepository
import io.github.leaenojqdo.kiwacapture.data.repository.SettingsRepository
import io.github.leaenojqdo.kiwacapture.domain.model.ActivityLogItem
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelConfig
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelIdentity
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelRuntimeState
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelVisualStatus
import io.github.leaenojqdo.kiwacapture.domain.model.ExportStatus
import io.github.leaenojqdo.kiwacapture.domain.model.LogSeverity
import io.github.leaenojqdo.kiwacapture.domain.model.StagedFileEntry
import io.github.leaenojqdo.kiwacapture.engine.EngineBackend
import io.github.leaenojqdo.kiwacapture.engine.EngineBridgeStatus
import io.github.leaenojqdo.kiwacapture.engine.EngineFactory
import io.github.leaenojqdo.kiwacapture.engine.EngineInitConfig
import io.github.leaenojqdo.kiwacapture.engine.EngineJsonCodec
import io.github.leaenojqdo.kiwacapture.engine.StripchatBrowserRequestContext
import io.github.leaenojqdo.kiwacapture.engine.EngineUnavailableException
import io.github.leaenojqdo.kiwacapture.engine.GomobileEngineFactory
import io.github.leaenojqdo.kiwacapture.notifications.RecordingNotificationManager
import io.github.leaenojqdo.kiwacapture.security.LogRedactor
import io.github.leaenojqdo.kiwacapture.security.AccountSessionRepository
import io.github.leaenojqdo.kiwacapture.security.SecretStore
import io.github.leaenojqdo.kiwacapture.storage.ExportTarget
import io.github.leaenojqdo.kiwacapture.storage.StagingDirectories
import io.github.leaenojqdo.kiwacapture.storage.StagingFileExporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

enum class EngineLifecycleState {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    UNAVAILABLE,
    ERROR
}

data class EngineCoordinatorSnapshot(
    val lifecycle: EngineLifecycleState = EngineLifecycleState.STOPPED,
    val bridgeStatus: EngineBridgeStatus = EngineBridgeStatus(false, false, null),
    val lastError: String? = null,
    val runtimeChannels: Map<String, ChannelRuntimeState> = emptyMap(),
    val finalizingChannelIds: Set<String> = emptySet(),
    val completedStagedFiles: List<StagedFileEntry> = emptyList(),
    val recoveryStagedFiles: List<StagedFileEntry> = emptyList(),
    val stagingUsageBytes: Long = 0L,
    val activeLogs: List<ActivityLogItem> = emptyList(),
    val exportingFileNames: Set<String> = emptySet()
)

/**
 * Single process-wide owner of the Go engine instance. All blocking Go calls
 * (`newEngine`, `start`, `stopRecording`, `setChannelEnabled(false)`, `close`)
 * run strictly on [Dispatchers.IO] behind [engineMutex].
 */
class EngineCoordinator(
    private val context: Context,
    private val channelRepository: ChannelRepository,
    private val recordingHistoryRepository: RecordingHistoryRepository,
    private val settingsRepository: SettingsRepository,
    private val secretStore: SecretStore,
    private val staging: StagingDirectories,
    private val exporter: StagingFileExporter,
    private val engineFactory: EngineFactory = GomobileEngineFactory,
    private val accountSessionRepository: AccountSessionRepository? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS
) {
    private val engineMutex = Mutex()
    private val activityLogFile: File
        get() = File(context.filesDir, "activity.log")
    private val logFileLock = Any()
    private val initialLogs = loadPersistedLogs()
    private val logIdGen = AtomicLong((initialLogs.maxOfOrNull { it.id } ?: 0L) + 1L)

    @Volatile
    private var activeEngine: EngineBackend? = null
    private var pollJob: Job? = null
    private var activeSecretsForRedaction: List<String> = emptyList()

    private val _state = MutableStateFlow(
        EngineCoordinatorSnapshot(
            bridgeStatus = if (engineFactory is GomobileEngineFactory) {
                GomobileEngineFactory.probe()
            } else {
                EngineBridgeStatus(aarBundledAtBuild = true, runtimeClassFound = true, resolvedClassName = "injected")
            },
            activeLogs = initialLogs
        )
    )
    val state: StateFlow<EngineCoordinatorSnapshot> = _state.asStateFlow()

    init {
        staging.ensureExists()
        scope.launch { refreshLocalStagingFiles() }
    }

    suspend fun startEngine(): Result<Unit> = engineMutex.withLock {
        withContext(Dispatchers.IO) {
            if (activeEngine != null && _state.value.lifecycle == EngineLifecycleState.RUNNING) {
                return@withContext Result.success(Unit)
            }
            _state.update { it.copy(lifecycle = EngineLifecycleState.STARTING, lastError = null) }
            var candidateEngine: EngineBackend? = null
            try {
                staging.ensureExists()
                val settings = settingsRepository.current()
                val secrets = secretStore.loadSecrets()
                val storedChannels = channelRepository.getAll()
                val channelUsernames = storedChannels
                    .groupBy { it.site.wireName }
                    .mapValues { (_, channels) -> channels.map { it.username } }
                val browserSessionSnapshot = runCatching {
                    accountSessionRepository?.snapshotForGo(channelUsernames)
                }.getOrNull()
                activeSecretsForRedaction = listOf(
                    secrets.cookies,
                    secrets.stripchatCookies,
                    secrets.stripchatPdKey
                ).filter { it.isNotBlank() }

                val initConfig = EngineInitConfig(
                    recordingRoot = staging.rootDir.absolutePath,
                    domain = settings.chaturbateDomain,
                    intervalMinutes = settings.intervalMinutes,
                    framerate = settings.framerate,
                    resolution = settings.resolution,
                    cookies = secrets.cookies,
                    userAgent = settings.userAgent,
                    chaturbateCookies = secrets.chaturbateCookies,
                    chaturbateUserAgent = settings.chaturbateUserAgent,
                    stripchatCookies = secrets.stripchatCookies,
                    stripchatUserAgent = settings.stripchatUserAgent,
                    stripchatDomain = settings.stripchatDomain,
                    debug = settings.debugMode,
                    stripchatPdKey = secrets.stripchatPdKey,
                    notifyStreamOnline = settings.notifyStreamOnline,
                    browserSessions = browserSessionSnapshot
                        ?.takeIf { it.supported }
                        ?.bySite
                        .orEmpty()
                )

                val engine = engineFactory.create(EngineJsonCodec.encodeEngineConfig(initConfig))
                candidateEngine = engine
                if (browserSessionSnapshot?.supported == true && !engine.supportsBrowserSessions()) {
                    appendLog(
                        null,
                        LogSeverity.WARNING,
                        "El AAR actual no admite sesiones WebView; las capturas conservarán el fallback legacy."
                    )
                }
                for (ch in storedChannels) {
                    runCatching {
                        engine.addChannel(EngineJsonCodec.encodeChannelConfig(ch, includePaused = true))
                    }.onFailure { err ->
                        appendLog(ch.id, LogSeverity.ERROR, "Error al cargar canal ${ch.id}: ${err.message}")
                    }
                }
                engine.start()
                activeEngine = engine

                _state.update {
                    it.copy(
                        lifecycle = EngineLifecycleState.RUNNING,
                        lastError = null
                    )
                }
                appendLog(null, LogSeverity.INFO, "Motor Go iniciado en ${staging.rootDir.name}.")
                syncSnapshotLocked(engine)
                syncStagedFilesLocked(engine, settings)
                startPollingLoop()
                Result.success(Unit)
            } catch (ex: EngineUnavailableException) {
                pollJob?.cancel()
                pollJob = null
                val failedEngine = activeEngine ?: candidateEngine
                activeEngine = null
                candidateEngine = null
                activeSecretsForRedaction = emptyList()
                runCatching { failedEngine?.close() }
                _state.update {
                    it.copy(
                        lifecycle = EngineLifecycleState.UNAVAILABLE,
                        lastError = ex.message
                    )
                }
                appendLog(null, LogSeverity.WARNING, ex.message ?: "KiwaCaptureEngine.aar no disponible.")
                Result.failure(ex)
            } catch (ex: Throwable) {
                pollJob?.cancel()
                pollJob = null
                val failedEngine = activeEngine ?: candidateEngine
                activeEngine = null
                candidateEngine = null
                activeSecretsForRedaction = emptyList()
                runCatching { failedEngine?.close() }
                _state.update {
                    it.copy(
                        lifecycle = EngineLifecycleState.ERROR,
                        lastError = ex.message ?: "No se pudo iniciar el motor Go."
                    )
                }
                appendLog(null, LogSeverity.ERROR, "Fallo al iniciar motor: ${ex.message}")
                Result.failure(ex)
            }
        }
    }

    suspend fun updateBrowserSessions(sessionsJson: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            engineMutex.withLock {
                val engine = activeEngine ?: return@withLock Result.success(Unit)
                if (!engine.supportsBrowserSessions()) {
                    return@withLock Result.failure(
                        UnsupportedOperationException("El AAR del motor no admite sesiones WebView.")
                    )
                }
                runCatching { engine.updateBrowserSessionCookiesJson(sessionsJson) }
            }
        }

    suspend fun stopEngine(): Result<Unit> = engineMutex.withLock {
        withContext(Dispatchers.IO) {
            pollJob?.cancel()
            pollJob = null
            val engine = activeEngine ?: run {
                _state.update { it.copy(lifecycle = EngineLifecycleState.STOPPED) }
                return@withContext Result.success(Unit)
            }
            _state.update { it.copy(lifecycle = EngineLifecycleState.STOPPING) }
            appendLog(null, LogSeverity.INFO, "Deteniendo motor y esperando finalización de segmentos…")
            val result = runCatching {
                engine.close()
            }
            activeEngine = null
            activeSecretsForRedaction = emptyList()
            _state.update {
                it.copy(
                    lifecycle = if (result.isSuccess) EngineLifecycleState.STOPPED else EngineLifecycleState.ERROR,
                    runtimeChannels = emptyMap(),
                    finalizingChannelIds = emptySet(),
                    lastError = result.exceptionOrNull()?.message
                )
            }
            refreshLocalStagingFiles()
            if (result.isSuccess) {
                appendLog(null, LogSeverity.INFO, "Motor cerrado correctamente.")
            } else {
                appendLog(null, LogSeverity.ERROR, "Error cerrando motor: ${result.exceptionOrNull()?.message}")
            }
            result
        }
    }

    suspend fun addChannel(config: ChannelConfig): Result<Unit> = withContext(Dispatchers.IO) {
        val existingIds = channelRepository.getAll().map { it.id }.toSet()
        val error = ChannelIdentity.validateChannelInput(
            siteRaw = config.site.wireName,
            usernameRaw = config.username,
            resolution = config.resolution,
            framerate = config.framerate,
            maxDurationMinutes = config.maxDurationMinutes,
            maxFilesizeMb = config.maxFilesizeMb,
            existingIds = existingIds,
            isEdit = false
        )
        if (error != null) return@withContext Result.failure(IllegalArgumentException(error))

        val cleanUsername = ChannelIdentity.sanitizeUsername(config.site, config.username)
        val normalized = config.copy(
            id = ChannelIdentity.buildId(config.site, cleanUsername),
            username = cleanUsername,
            createdAtEpochSec = if (config.createdAtEpochSec > 0L) config.createdAtEpochSec else System.currentTimeMillis() / 1000L
        )
        channelRepository.upsert(normalized)

        engineMutex.withLock {
            val engine = activeEngine
            if (engine != null) {
                runCatching {
                    engine.addChannel(EngineJsonCodec.encodeChannelConfig(normalized, includePaused = true))
                    syncSnapshotLocked(engine)
                }.onFailure { err ->
                    appendLog(normalized.id, LogSeverity.ERROR, "No se pudo añadir al motor activo: ${err.message}")
                    return@withContext Result.failure(err)
                }
            }
        }
        appendLog(normalized.id, LogSeverity.INFO, "Canal añadido: ${normalized.id}")
        Result.success(Unit)
    }

    suspend fun updateChannel(updated: ChannelConfig): Result<Unit> = withContext(Dispatchers.IO) {
        val error = ChannelIdentity.validateChannelInput(
            siteRaw = updated.site.wireName,
            usernameRaw = updated.username,
            resolution = updated.resolution,
            framerate = updated.framerate,
            maxDurationMinutes = updated.maxDurationMinutes,
            maxFilesizeMb = updated.maxFilesizeMb,
            isEdit = true
        )
        if (error != null) return@withContext Result.failure(IllegalArgumentException(error))

        channelRepository.upsert(updated)
        engineMutex.withLock {
            val engine = activeEngine
            if (engine != null) {
                _state.update { it.copy(finalizingChannelIds = it.finalizingChannelIds + updated.id) }
                try {
                    engine.updateChannel(EngineJsonCodec.encodeChannelConfig(updated, includePaused = true))
                    syncSnapshotLocked(engine)
                } catch (ex: Throwable) {
                    appendLog(updated.id, LogSeverity.ERROR, "Error actualizando canal: ${ex.message}")
                    return@withContext Result.failure(ex)
                } finally {
                    _state.update { it.copy(finalizingChannelIds = it.finalizingChannelIds - updated.id) }
                }
            }
        }
        appendLog(updated.id, LogSeverity.INFO, "Configuración actualizada: ${updated.id}")
        Result.success(Unit)
    }

    suspend fun setChannelEnabled(channelId: String, enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        if (!enabled) {
            // Mark finalizing immediately so UI does not pretend stop completed before Go finishes flushing.
            _state.update { it.copy(finalizingChannelIds = it.finalizingChannelIds + channelId) }
        }
        try {
            val engineResult = engineMutex.withLock {
                val engine = activeEngine
                if (engine != null) {
                    runCatching {
                        engine.setChannelEnabled(channelId, enabled)
                        syncSnapshotLocked(engine)
                        syncStagedFilesLocked(engine, settingsRepository.current())
                    }
                } else {
                    Result.success(Unit)
                }
            }
            if (engineResult.isFailure) {
                val err = engineResult.exceptionOrNull()
                appendLog(channelId, LogSeverity.ERROR, "No se pudo cambiar estado: ${err?.message}")
                return@withContext engineResult
            }
            channelRepository.setEnabled(channelId, enabled)
            appendLog(
                channelId,
                LogSeverity.INFO,
                if (enabled) "Canal habilitado: $channelId" else "Canal pausado y segmento finalizado: $channelId"
            )
            Result.success(Unit)
        } finally {
            _state.update { it.copy(finalizingChannelIds = it.finalizingChannelIds - channelId) }
        }
    }

    suspend fun removeChannel(channelId: String): Result<Unit> = withContext(Dispatchers.IO) {
        _state.update { it.copy(finalizingChannelIds = it.finalizingChannelIds + channelId) }
        try {
            val engineResult = engineMutex.withLock {
                val engine = activeEngine
                if (engine != null) {
                    runCatching {
                        engine.removeChannel(channelId)
                        syncSnapshotLocked(engine)
                    }
                } else {
                    Result.success(Unit)
                }
            }
            if (engineResult.isFailure) {
                val err = engineResult.exceptionOrNull()
                appendLog(channelId, LogSeverity.ERROR, "No se pudo retirar el canal del motor; se conserva en la biblioteca: ${err?.message}")
                return@withContext Result.failure(err ?: IllegalStateException("No se pudo retirar el canal del motor."))
            }
            channelRepository.delete(channelId)
            _state.update { snap ->
                snap.copy(runtimeChannels = snap.runtimeChannels - channelId)
            }
            appendLog(channelId, LogSeverity.INFO, "Canal eliminado: $channelId")
            Result.success(Unit)
        } finally {
            _state.update { it.copy(finalizingChannelIds = it.finalizingChannelIds - channelId) }
        }
    }

    suspend fun exportStagedFile(entry: StagedFileEntry): Result<Unit> = withContext(Dispatchers.IO) {
        if (_state.value.exportingFileNames.contains(entry.name)) {
            return@withContext Result.success(Unit)
        }
        val settings = settingsRepository.current()
        val target = resolveExportTarget(settings)
        val recordKey = "${if (entry.isRecovery) "rec" else "cmp"}:${entry.name}:${entry.modifiedAtNanos}"
        val parsedUsername = ChannelIdentity.parseUsernameFromFile(entry.name)

        _state.update { it.copy(exportingFileNames = it.exportingFileNames + entry.name) }
        recordingHistoryRepository.upsert(
            RecordingRecordEntity(
                recordKey = recordKey,
                fileName = entry.name,
                channelId = null,
                site = null,
                username = parsedUsername,
                sizeBytes = entry.sizeBytes,
                modifiedAtNanos = entry.modifiedAtNanos,
                isRecovery = entry.isRecovery,
                exportStatus = ExportStatus.EXPORTING.name,
                destinationLabel = destinationLabel(target),
                destinationUri = null,
                sha256 = null,
                recordedAtMillis = entry.modifiedAtNanos / 1_000_000L
            )
        )

        try {
            val result = exporter.exportAndVerify(entry, target) { name, size, modAt ->
                // Serialize deletion with engine calls and shutdown. The Go handle must
                // never be used concurrently with close() or another engine operation.
                engineMutex.withLock {
                    val engine = activeEngine
                    if (engine != null) {
                        if (entry.isRecovery) {
                            engine.deleteRecoveryFile(name, size, modAt)
                        } else {
                            engine.deleteCompletedFile(name, size, modAt)
                        }
                    } else {
                        // Fallback exact-metadata local delete when engine is stopped.
                        deleteExactLocalFile(entry, name, size, modAt)
                    }
                }
            }

            result.fold(
                onSuccess = { outcome ->
                    recordingHistoryRepository.upsert(
                        RecordingRecordEntity(
                            recordKey = recordKey,
                            fileName = outcome.fileName,
                            channelId = null,
                            site = null,
                            username = parsedUsername,
                            sizeBytes = outcome.bytesCopied,
                            modifiedAtNanos = entry.modifiedAtNanos,
                            isRecovery = entry.isRecovery,
                            exportStatus = ExportStatus.VERIFIED.name,
                            destinationLabel = outcome.destinationLabel,
                            destinationUri = outcome.destinationUri.toString(),
                            sha256 = outcome.sha256,
                            recordedAtMillis = System.currentTimeMillis()
                        )
                    )
                    appendLog(
                        null,
                        LogSeverity.INFO,
                        if (outcome.fileName != entry.name) {
                            "Remux MKV + exportación verificada (SHA-256 ok): ${entry.name} → ${outcome.fileName}"
                        } else {
                            "Exportación verificada (SHA-256 ok): ${entry.name} → ${outcome.destinationLabel}"
                        }
                    )
                    refreshLocalStagingFiles()
                    Result.success(Unit)
                },
                onFailure = { err ->
                    recordingHistoryRepository.upsert(
                        RecordingRecordEntity(
                            recordKey = recordKey,
                            fileName = entry.name,
                            channelId = null,
                            site = null,
                            username = parsedUsername,
                            sizeBytes = entry.sizeBytes,
                            modifiedAtNanos = entry.modifiedAtNanos,
                            isRecovery = entry.isRecovery,
                            exportStatus = ExportStatus.FAILED.name,
                            destinationLabel = destinationLabel(target),
                            destinationUri = null,
                            sha256 = null,
                            recordedAtMillis = System.currentTimeMillis(),
                            lastError = err.message
                        )
                    )
                    appendLog(
                        null,
                        LogSeverity.ERROR,
                        "Fallo de exportación (origen conservado): ${entry.name} — ${err.message}"
                    )
                    refreshLocalStagingFiles()
                    Result.failure(err)
                }
            )
        } finally {
            _state.update { it.copy(exportingFileNames = it.exportingFileNames - entry.name) }
        }
    }

    suspend fun discardRecoveryFile(entry: StagedFileEntry): Result<Unit> = withContext(Dispatchers.IO) {
        if (!entry.isRecovery) {
            return@withContext Result.failure(IllegalArgumentException("Solo se pueden descartar archivos recuperados."))
        }
        val result = runCatching {
            engineMutex.withLock {
                val engine = activeEngine
                if (engine != null) {
                    engine.deleteRecoveryFile(entry.name, entry.sizeBytes, entry.modifiedAtNanos)
                } else {
                    deleteExactLocalFile(entry, entry.name, entry.sizeBytes, entry.modifiedAtNanos)
                }
            }
            val recordKey = "rec:${entry.name}:${entry.modifiedAtNanos}"
            recordingHistoryRepository.upsert(
                RecordingRecordEntity(
                    recordKey = recordKey,
                    fileName = entry.name,
                    channelId = null,
                    site = null,
                    username = ChannelIdentity.parseUsernameFromFile(entry.name),
                    sizeBytes = entry.sizeBytes,
                    modifiedAtNanos = entry.modifiedAtNanos,
                    isRecovery = true,
                    exportStatus = ExportStatus.DISCARDED.name,
                    destinationLabel = "Descartado por usuario",
                    destinationUri = null,
                    sha256 = null,
                    recordedAtMillis = System.currentTimeMillis()
                )
            )
        }
        if (result.isSuccess) {
            appendLog(null, LogSeverity.WARNING, "Archivo recuperado descartado: ${entry.name}")
        } else {
            appendLog(null, LogSeverity.ERROR, "Error descartando archivo recuperado: ${result.exceptionOrNull()?.message}")
        }
        refreshLocalStagingFiles()
        result
    }

    suspend fun refreshStagingNow() = withContext(Dispatchers.IO) {
        val settings = settingsRepository.current()
        engineMutex.withLock {
            val engine = activeEngine
            if (engine != null) {
                syncStagedFilesLocked(engine, settings)
            } else {
                refreshLocalStagingFiles()
            }
        }
    }

    suspend fun submitStripchatBrowserRecovery(
        channelId: String,
        username: String,
        playlistUrl: String,
        resourceUrls: List<String>,
        pageTitle: String = "",
        requestContext: StripchatBrowserRequestContext? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            val engine = activeEngine
                ?: return@withContext Result.failure(
                    IllegalStateException("Inicia primero el servicio para enviar la recuperación al motor Go.")
                )
            if (!engine.supportsBrowserRecovery()) {
                return@withContext Result.failure(
                    UnsupportedOperationException(
                        "Este KiwaCaptureEngine.aar no incluye SubmitBrowserRecoveryJSON; recompila el AAR desde el motor actualizado."
                    )
                )
            }
            val payloadJson = EngineJsonCodec.encodeBrowserRecovery(
                channelId = channelId,
                username = username,
                playlistUrl = playlistUrl,
                resourceUrls = resourceUrls,
                pageTitle = pageTitle,
                requestContext = requestContext
            )
            runCatching {
                engine.submitBrowserRecoveryJson(payloadJson)
            }.onSuccess {
                appendLog(
                    channelId,
                    LogSeverity.INFO,
                    "Solicitud de recuperación Stripchat aceptada por el bridge (${resourceUrls.size} URLs). Pendiente de que el motor capture el canal."
                )
            }.onFailure { err ->
                appendLog(channelId, LogSeverity.ERROR, "Fallo enviando recuperación Stripchat: ${err.message}")
            }
        }
    }

    fun clearLogs() {
        synchronized(logFileLock) {
            runCatching { activityLogFile.delete() }
        }
        _state.update { it.copy(activeLogs = emptyList()) }
    }

    /** Returns a support-friendly text export. Secrets are redacted before persistence. */
    fun exportLogsText(): String {
        val snapshot = _state.value.activeLogs
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        return buildString {
            appendLine("KiwaCapture diagnostic log")
            appendLine("Events: ${snapshot.size}")
            appendLine("Sensitive values are redacted automatically.")
            appendLine()
            snapshot.forEach { item ->
                append(formatter.format(Date(item.timestampMillis)))
                append(" [").append(item.severity.name).append("]")
                item.channelId?.let { append(" [").append(it).append("]") }
                append(" ").appendLine(item.message)
            }
        }
    }

    private fun loadPersistedLogs(): List<ActivityLogItem> = synchronized(logFileLock) {
        runCatching {
            if (!activityLogFile.isFile) return@synchronized emptyList()
            activityLogFile.readLines(Charsets.UTF_8).mapNotNull { line ->
                val parts = line.split('|', limit = 4)
                if (parts.size != 4) return@mapNotNull null
                val timestamp = parts[0].toLongOrNull() ?: return@mapNotNull null
                val severity = runCatching { LogSeverity.valueOf(parts[1]) }.getOrNull()
                    ?: return@mapNotNull null
                val decoder = Base64.getUrlDecoder()
                val channel = parts[2].takeIf { it != "-" }?.let {
                    runCatching { String(decoder.decode(it), Charsets.UTF_8) }.getOrNull()
                }
                val message = runCatching { String(decoder.decode(parts[3]), Charsets.UTF_8) }.getOrNull()
                    ?: return@mapNotNull null
                ActivityLogItem(timestamp, timestamp, channel, severity, message)
            }.takeLast(MAX_LOG_ITEMS).mapIndexed { index, item -> item.copy(id = index.toLong() + 1L) }
        }.getOrDefault(emptyList())
    }

    private fun persistLogs(logs: List<ActivityLogItem>) = synchronized(logFileLock) {
        runCatching {
            val encoder = Base64.getUrlEncoder().withoutPadding()
            val content = logs.joinToString(separator = "\n", postfix = if (logs.isEmpty()) "" else "\n") { item ->
                val channel = item.channelId?.let {
                    encoder.encodeToString(it.toByteArray(Charsets.UTF_8))
                } ?: "-"
                val message = encoder.encodeToString(item.message.toByteArray(Charsets.UTF_8))
                "${item.timestampMillis}|${item.severity.name}|$channel|$message"
            }
            val temp = File(context.filesDir, "activity.log.tmp")
            temp.writeText(content, Charsets.UTF_8)
            if (!temp.renameTo(activityLogFile)) {
                activityLogFile.writeText(content, Charsets.UTF_8)
                temp.delete()
            }
        }
    }

    private fun startPollingLoop() {
        pollJob?.cancel()
        pollJob = scope.launch {
            var tick = 0
            while (isActive) {
                delay(pollIntervalMs)
                tick++
                val shouldFullSync = tick % 5 == 0
                engineMutex.withLock {
                    val engine = activeEngine ?: return@withLock
                    val drainedCount = drainEventsLocked(engine)
                    if (shouldFullSync || drainedCount >= 64) {
                        syncSnapshotLocked(engine)
                        syncStagedFilesLocked(engine, settingsRepository.current())
                    }
                }
                val snap = _state.value
                if (snap.lifecycle == EngineLifecycleState.RUNNING) {
                    val monitoring = snap.runtimeChannels.values.count { !it.paused && !it.finalizing }
                    val recording = snap.runtimeChannels.values.count { it.status == ChannelVisualStatus.RECORDING }
                    RecordingNotificationManager.updateServiceNotification(
                        context = context,
                        monitoringCount = monitoring,
                        recordingCount = recording,
                        isStopping = false
                    )
                }
            }
        }
    }

    private fun drainEventsLocked(engine: EngineBackend): Int {
        val events = runCatching {
            EngineJsonCodec.decodeEvents(engine.drainEventsJson())
        }.getOrElse { return 0 }

        for (event in events) {
            val ch = event.channel
            if (ch != null) {
                if (event.type == "channel_removed") {
                    _state.update { it.copy(runtimeChannels = it.runtimeChannels - ch.id) }
                } else {
                    _state.update { it.copy(runtimeChannels = it.runtimeChannels + (ch.id to ch)) }
                    val lastLine = ch.recentLogs.lastOrNull()
                    if (!lastLine.isNullOrBlank() && event.type == "log") {
                        appendLog(ch.id, classifySeverity(lastLine), lastLine)
                    }
                }
            }
            if (event.type == "notification" && !event.title.isNullOrBlank()) {
                RecordingNotificationManager.postAlert(
                    context = context,
                    title = event.title,
                    message = LogRedactor.redact(event.message.orEmpty(), activeSecretsForRedaction)
                )
            }
        }
        return events.size
    }

    private fun syncSnapshotLocked(engine: EngineBackend) {
        val envelope = runCatching {
            EngineJsonCodec.decodeSnapshot(engine.getSnapshotJson())
        }.getOrNull() ?: return
        val map = envelope.channels.associateBy { it.id }
        _state.update {
            it.copy(
                runtimeChannels = map,
                stagingUsageBytes = staging.totalStagingBytes()
            )
        }
    }

    private suspend fun syncStagedFilesLocked(engine: EngineBackend, settings: AppSettings) {
        val completed = runCatching {
            EngineJsonCodec.decodeStagedFiles(engine.getCompletedFilesJson(), isRecovery = false).files
        }.getOrDefault(emptyList())
        val recovery = runCatching {
            EngineJsonCodec.decodeStagedFiles(engine.getRecoveryFilesJson(), isRecovery = true).files
        }.getOrDefault(emptyList())

        _state.update {
            it.copy(
                completedStagedFiles = completed,
                recoveryStagedFiles = recovery,
                stagingUsageBytes = staging.totalStagingBytes()
            )
        }

        if (settings.autoExportCompleted) {
            for (file in completed) {
                if (!_state.value.exportingFileNames.contains(file.name)) {
                    scope.launch { exportStagedFile(file) }
                }
            }
        }
    }

    private fun refreshLocalStagingFiles() {
        val completed = listDirRegularFiles(staging.completedDir, isRecovery = false)
        val recovery = listDirRegularFiles(staging.recoveryDir, isRecovery = true)
        _state.update {
            it.copy(
                completedStagedFiles = completed,
                recoveryStagedFiles = recovery,
                stagingUsageBytes = staging.totalStagingBytes()
            )
        }
    }

    private fun listDirRegularFiles(dir: File, isRecovery: Boolean): List<StagedFileEntry> {
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile }
            ?.sortedBy { it.lastModified() }
            ?.map {
                StagedFileEntry(
                    name = it.name,
                    sizeBytes = it.length(),
                    modifiedAtNanos = it.lastModified() * 1_000_000L,
                    isRecovery = isRecovery
                )
            }
            .orEmpty()
    }

    private fun deleteExactLocalFile(entry: StagedFileEntry, name: String, size: Long, modAtNanos: Long) {
        val target = staging.resolveSafeFile(entry.copy(name = name))
        if (!target.exists() || !target.isFile) {
            throw IllegalStateException("El archivo no existe: $name")
        }
        val actualSize = target.length()
        val actualModAt = target.lastModified() * 1_000_000L
        if (actualSize != size || (modAtNanos > 0L && actualModAt != modAtNanos)) {
            throw IllegalStateException("El archivo cambió tras listarse; se cancela la eliminación.")
        }
        if (!target.delete()) {
            throw IllegalStateException("No se pudo eliminar $name de staging.")
        }
    }

    private fun resolveExportTarget(settings: AppSettings): ExportTarget {
        if (settings.customSafTreeUri.isNotBlank()) {
            val uri = runCatching { Uri.parse(settings.customSafTreeUri) }.getOrNull()
            if (uri != null) {
                return ExportTarget.SafTree(
                    treeUri = uri,
                    displayLabel = settings.customSafTreeLabel.ifBlank { "Carpeta SAF" }
                )
            }
        }
        return ExportTarget.DefaultMediaStore
    }

    private fun destinationLabel(target: ExportTarget): String {
        return when (target) {
            ExportTarget.DefaultMediaStore -> StagingFileExporter.DEFAULT_RELATIVE_PATH
            is ExportTarget.SafTree -> target.displayLabel
        }
    }

    private fun classifySeverity(message: String): LogSeverity {
        return when {
            message.contains("[ERROR]", ignoreCase = true) ||
                message.contains("failed", ignoreCase = true) ||
                message.contains("falló", ignoreCase = true) ||
                message.contains("TLS verification", ignoreCase = true) ||
                message.contains("DNS resolution", ignoreCase = true) ||
                message.contains("MOUFLON decryption failed", ignoreCase = true) -> LogSeverity.ERROR
            message.contains("WARN", ignoreCase = true) ||
                message.contains("HTTP 401", ignoreCase = true) ||
                message.contains("HTTP 403", ignoreCase = true) ||
                message.contains("HTTP 429", ignoreCase = true) ||
                message.contains("HTTP 5xx", ignoreCase = true) ||
                message.contains("Cloudflare", ignoreCase = true) ||
                message.contains("timed out", ignoreCase = true) ||
                message.contains("recuperad", ignoreCase = true) -> LogSeverity.WARNING
            else -> LogSeverity.INFO
        }
    }

    private fun appendLog(channelId: String?, severity: LogSeverity, rawMessage: String) {
        val safeMessage = LogRedactor.redact(rawMessage, activeSecretsForRedaction)
        val item = ActivityLogItem(
            id = logIdGen.getAndIncrement(),
            timestampMillis = System.currentTimeMillis(),
            channelId = channelId,
            severity = severity,
            message = safeMessage
        )
        _state.update { snap ->
            val next = (snap.activeLogs + item).takeLast(MAX_LOG_ITEMS)
            persistLogs(next)
            snap.copy(activeLogs = next)
        }
    }

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 2000L
        const val MAX_LOG_ITEMS = 300
    }
}
