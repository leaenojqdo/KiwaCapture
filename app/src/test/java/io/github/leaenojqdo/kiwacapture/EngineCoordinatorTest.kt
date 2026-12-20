package io.github.leaenojqdo.kiwacapture

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.leaenojqdo.kiwacapture.data.local.KiwaCaptureDatabase
import io.github.leaenojqdo.kiwacapture.data.repository.ChannelRepository
import io.github.leaenojqdo.kiwacapture.data.repository.RecordingHistoryRepository
import io.github.leaenojqdo.kiwacapture.data.repository.SettingsRepository
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelConfig
import io.github.leaenojqdo.kiwacapture.domain.model.StagedFileEntry
import io.github.leaenojqdo.kiwacapture.domain.model.SupportedSite
import io.github.leaenojqdo.kiwacapture.engine.EngineBackend
import io.github.leaenojqdo.kiwacapture.engine.EngineFactory
import io.github.leaenojqdo.kiwacapture.engine.EngineUnavailableException
import io.github.leaenojqdo.kiwacapture.security.EngineSecrets
import io.github.leaenojqdo.kiwacapture.security.SecretStore
import io.github.leaenojqdo.kiwacapture.service.EngineCoordinator
import io.github.leaenojqdo.kiwacapture.service.EngineLifecycleState
import io.github.leaenojqdo.kiwacapture.storage.StagingDirectories
import io.github.leaenojqdo.kiwacapture.storage.StagingFileExporter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EngineCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: KiwaCaptureDatabase
    private lateinit var staging: StagingDirectories
    private lateinit var secretStore: SecretStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, KiwaCaptureDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        staging = StagingDirectories(tempFolder.newFolder("staging")).apply { ensureExists() }
        secretStore = object : SecretStore {
            private var stored = EngineSecrets(cookies = "session=supersecretcookie", stripchatPdKey = "pdsecretkey")
            override fun loadSecrets() = stored
            override fun saveSecrets(secrets: EngineSecrets) { stored = secrets }
            override fun clearSecrets() { stored = EngineSecrets() }
            override fun hasCookies() = stored.cookies.isNotBlank()
            override fun hasStripchatPdKey() = stored.stripchatPdKey.isNotBlank()
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `missing AAR transitions lifecycle to UNAVAILABLE cleanly`() = runTest {
        val coordinator = createCoordinator {
            throw EngineUnavailableException("KiwaCaptureEngine.aar missing")
        }
        val res = coordinator.startEngine()
        assertTrue(res.isFailure)
        assertEquals(EngineLifecycleState.UNAVAILABLE, coordinator.state.value.lifecycle)
    }

    @Test
    fun `engine lifecycle handles add, update, disable, discard recovery, redaction, and close`() = runTest {
        val recordedCalls = mutableListOf<String>()
        var deletedRecoveryArgs: Triple<String, Long, Long>? = null
        val exactModAt = 1734567890987654321L

        val fakeBackend = object : EngineBackend {
            override fun start() { recordedCalls += "start" }
            override fun addChannel(channelJson: String) { recordedCalls += "add" }
            override fun updateChannel(channelJson: String) { recordedCalls += "update" }
            override fun setChannelEnabled(channelId: String, enabled: Boolean) {
                recordedCalls += "enabled:$channelId:$enabled"
            }
            override fun startRecording(channelId: String) { recordedCalls += "startRec:$channelId" }
            override fun stopRecording(channelId: String) { recordedCalls += "stopRec:$channelId" }
            override fun removeChannel(channelId: String) { recordedCalls += "remove:$channelId" }
            override fun getSnapshotJson() =
                """{"version":1,"channels":[{"id":"chaturbate__demo","site":"chaturbate","username":"demo","status":"offline","online":false,"paused":false,"finalizing":false}]}"""
            override fun drainEventsJson() =
                """[{"version":1,"type":"log","channel":{"id":"chaturbate__demo","site":"chaturbate","username":"demo","status":"offline","online":false,"paused":false,"finalizing":false,"logs":["token=abc123 session=supersecretcookie"]}}]"""
            override fun getCompletedFilesJson() = """{"version":1,"files":[]}"""
            override fun deleteCompletedFile(name: String, expectedSize: Long, expectedModifiedAt: Long) {}
            override fun getRecoveryFilesJson() =
                """{"version":1,"files":[{"name":"interrupted.ts","size":512,"modified_at":$exactModAt}]}"""
            override fun deleteRecoveryFile(name: String, expectedSize: Long, expectedModifiedAt: Long) {
                deletedRecoveryArgs = Triple(name, expectedSize, expectedModifiedAt)
            }
            override fun close() { recordedCalls += "close" }
        }

        val coordinator = createCoordinator { fakeBackend }
        assertTrue(coordinator.startEngine().isSuccess)
        assertEquals(EngineLifecycleState.RUNNING, coordinator.state.value.lifecycle)

        val channel = ChannelConfig(
            id = "chaturbate__demo",
            site = SupportedSite.CHATURBATE,
            username = "demo",
            enabled = true,
            resolution = 720,
            framerate = 30,
            maxDurationMinutes = 20,
            maxFilesizeMb = 0,
            createdAtEpochSec = 1700000000L
        )
        assertTrue(coordinator.addChannel(channel).isSuccess)
        assertTrue(coordinator.updateChannel(channel.copy(resolution = 1080)).isSuccess)
        assertTrue(coordinator.setChannelEnabled("chaturbate__demo", false).isSuccess)

        val recoveryEntry = StagedFileEntry("interrupted.ts", 512L, exactModAt, isRecovery = true)
        assertTrue(coordinator.discardRecoveryFile(recoveryEntry).isSuccess)
        assertEquals(Triple("interrupted.ts", 512L, exactModAt), deletedRecoveryArgs)

        assertTrue(coordinator.removeChannel("chaturbate__demo").isSuccess)
        assertTrue(coordinator.stopEngine().isSuccess)
        assertEquals(EngineLifecycleState.STOPPED, coordinator.state.value.lifecycle)

        assertTrue(recordedCalls.contains("start"))
        assertTrue(recordedCalls.contains("add"))
        assertTrue(recordedCalls.contains("update"))
        assertTrue(recordedCalls.contains("enabled:chaturbate__demo:false"))
        assertTrue(recordedCalls.contains("remove:chaturbate__demo"))
        assertTrue(recordedCalls.contains("close"))
        assertTrue(
            coordinator.state.value.activeLogs.none {
                it.message.contains("supersecretcookie") || it.message.contains("pdsecretkey")
            }
        )
    }

    private fun createCoordinator(factory: EngineFactory): EngineCoordinator {
        return EngineCoordinator(
            context = context,
            channelRepository = ChannelRepository(db.channelDao()),
            recordingHistoryRepository = RecordingHistoryRepository(db.recordingDao()),
            settingsRepository = SettingsRepository(context),
            secretStore = secretStore,
            staging = staging,
            exporter = StagingFileExporter(context, staging),
            engineFactory = factory,
            pollIntervalMs = 60_000L
        )
    }
}
