package io.github.leaenojqdo.kiwacapture.data.repository

import io.github.leaenojqdo.kiwacapture.data.local.ChannelDao
import io.github.leaenojqdo.kiwacapture.data.local.ChannelEntity
import io.github.leaenojqdo.kiwacapture.data.local.RecordingDao
import io.github.leaenojqdo.kiwacapture.data.local.RecordingRecordEntity
import io.github.leaenojqdo.kiwacapture.domain.model.ChannelConfig
import io.github.leaenojqdo.kiwacapture.domain.model.SupportedSite
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class ChannelRepository(private val dao: ChannelDao) {
    val channelsFlow: Flow<List<ChannelConfig>> = dao.observeAll().map { rows ->
        rows.map { it.toDomain() }
    }

    suspend fun getAll(): List<ChannelConfig> = dao.getAll().map { it.toDomain() }

    suspend fun getById(id: String): ChannelConfig? = dao.getById(id)?.toDomain()

    suspend fun upsert(channel: ChannelConfig) {
        dao.upsert(channel.toEntity())
    }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        dao.updateEnabled(id, enabled)
    }

    suspend fun delete(id: String) {
        dao.deleteById(id)
    }

    private fun ChannelEntity.toDomain(): ChannelConfig = ChannelConfig(
        id = id,
        site = SupportedSite.normalize(site),
        username = username,
        enabled = enabled,
        resolution = resolution,
        framerate = framerate,
        maxDurationMinutes = maxDurationMinutes,
        maxFilesizeMb = maxFilesizeMb,
        createdAtEpochSec = createdAtEpochSec,
        roomTitle = roomTitle,
        gender = gender,
        summaryCardImage = summaryCardImage,
        lastStreamedAtEpochSec = lastStreamedAtEpochSec
    )

    private fun ChannelConfig.toEntity(): ChannelEntity = ChannelEntity(
        id = id,
        site = site.wireName,
        username = username,
        enabled = enabled,
        resolution = resolution,
        framerate = framerate,
        maxDurationMinutes = maxDurationMinutes,
        maxFilesizeMb = maxFilesizeMb,
        createdAtEpochSec = createdAtEpochSec,
        roomTitle = roomTitle,
        gender = gender,
        summaryCardImage = summaryCardImage,
        lastStreamedAtEpochSec = lastStreamedAtEpochSec
    )
}

class RecordingHistoryRepository(private val dao: RecordingDao) {
    val allRecordsFlow: Flow<List<RecordingRecordEntity>> = dao.observeAll()
    val completedRecordsFlow: Flow<List<RecordingRecordEntity>> = dao.observeByRecovery(false)
    val recoveryRecordsFlow: Flow<List<RecordingRecordEntity>> = dao.observeByRecovery(true)

    suspend fun upsert(record: RecordingRecordEntity) {
        dao.upsert(record)
    }

    suspend fun delete(recordKey: String) {
        dao.deleteByKey(recordKey)
    }
}
