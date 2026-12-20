package io.github.leaenojqdo.kiwacapture.data.local

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "channels")
data class ChannelEntity(
    @PrimaryKey val id: String,
    val site: String,
    val username: String,
    val enabled: Boolean,
    val resolution: Int,
    val framerate: Int,
    val maxDurationMinutes: Int,
    val maxFilesizeMb: Int,
    val createdAtEpochSec: Long,
    val roomTitle: String = "",
    val gender: String = "",
    val summaryCardImage: String = "",
    val lastStreamedAtEpochSec: Long = 0L
)

@Entity(tableName = "recordings")
data class RecordingRecordEntity(
    @PrimaryKey val recordKey: String,
    val fileName: String,
    val channelId: String?,
    val site: String?,
    val username: String?,
    val sizeBytes: Long,
    val modifiedAtNanos: Long,
    val durationLabel: String = "",
    val isRecovery: Boolean,
    val exportStatus: String,
    val destinationLabel: String,
    val destinationUri: String?,
    val sha256: String?,
    val recordedAtMillis: Long,
    val lastError: String? = null
)

@Dao
interface ChannelDao {
    @Query("SELECT * FROM channels ORDER BY createdAtEpochSec DESC")
    fun observeAll(): Flow<List<ChannelEntity>>

    @Query("SELECT * FROM channels ORDER BY createdAtEpochSec DESC")
    suspend fun getAll(): List<ChannelEntity>

    @Query("SELECT * FROM channels WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ChannelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ChannelEntity)

    @Query("UPDATE channels SET enabled = :enabled WHERE id = :id")
    suspend fun updateEnabled(id: String, enabled: Boolean)

    @Query("DELETE FROM channels WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface RecordingDao {
    @Query("SELECT * FROM recordings ORDER BY recordedAtMillis DESC")
    fun observeAll(): Flow<List<RecordingRecordEntity>>

    @Query("SELECT * FROM recordings WHERE isRecovery = :isRecovery ORDER BY recordedAtMillis DESC")
    fun observeByRecovery(isRecovery: Boolean): Flow<List<RecordingRecordEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: RecordingRecordEntity)

    @Query("DELETE FROM recordings WHERE recordKey = :recordKey")
    suspend fun deleteByKey(recordKey: String)
}

@Database(
    entities = [ChannelEntity::class, RecordingRecordEntity::class],
    version = 1,
    exportSchema = false
)
abstract class KiwaCaptureDatabase : RoomDatabase() {
    abstract fun channelDao(): ChannelDao
    abstract fun recordingDao(): RecordingDao
}
