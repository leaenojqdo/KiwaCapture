package io.github.leaenojqdo.kiwacapture

import android.app.Application
import androidx.room.Room
import io.github.leaenojqdo.kiwacapture.data.local.KiwaCaptureDatabase
import io.github.leaenojqdo.kiwacapture.data.repository.ChannelRepository
import io.github.leaenojqdo.kiwacapture.data.repository.RecordingHistoryRepository
import io.github.leaenojqdo.kiwacapture.data.repository.SettingsRepository
import io.github.leaenojqdo.kiwacapture.notifications.RecordingNotificationManager
import io.github.leaenojqdo.kiwacapture.security.KeystoreSecretStore
import io.github.leaenojqdo.kiwacapture.security.AccountSessionRepository
import io.github.leaenojqdo.kiwacapture.service.EngineCoordinator
import io.github.leaenojqdo.kiwacapture.storage.StagingDirectories
import io.github.leaenojqdo.kiwacapture.storage.StagingFileExporter

class KiwaCaptureApp : Application() {
    lateinit var database: KiwaCaptureDatabase
        private set
    lateinit var channelRepository: ChannelRepository
        private set
    lateinit var recordingHistoryRepository: RecordingHistoryRepository
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var secretStore: KeystoreSecretStore
        private set
    lateinit var accountSessionRepository: AccountSessionRepository
        private set
    lateinit var stagingDirectories: StagingDirectories
        private set
    lateinit var fileExporter: StagingFileExporter
        private set
    lateinit var engineCoordinator: EngineCoordinator
        private set

    override fun onCreate() {
        super.onCreate()
        RecordingNotificationManager.ensureChannels(this)

        database = Room.databaseBuilder(
            applicationContext,
            KiwaCaptureDatabase::class.java,
            "kiwacapture.db"
        ).build()

        channelRepository = ChannelRepository(database.channelDao())
        recordingHistoryRepository = RecordingHistoryRepository(database.recordingDao())
        settingsRepository = SettingsRepository(applicationContext)
        secretStore = KeystoreSecretStore(applicationContext)
        accountSessionRepository = AccountSessionRepository()
        stagingDirectories = StagingDirectories.forContext(applicationContext).also { it.ensureExists() }
        fileExporter = StagingFileExporter(applicationContext, stagingDirectories)
        engineCoordinator = EngineCoordinator(
            context = applicationContext,
            channelRepository = channelRepository,
            recordingHistoryRepository = recordingHistoryRepository,
            settingsRepository = settingsRepository,
            secretStore = secretStore,
            staging = stagingDirectories,
            exporter = fileExporter,
            accountSessionRepository = accountSessionRepository
        )
    }
}
