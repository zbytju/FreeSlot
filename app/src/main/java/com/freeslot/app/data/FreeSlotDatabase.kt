package com.freeslot.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import com.freeslot.app.engine.ManualRuleInput
import com.freeslot.app.engine.OverrideEffect
import com.freeslot.app.engine.OverrideRuleInput
import com.freeslot.app.engine.SlotStatus
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "manual_events")
data class ManualEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val date: String?, // YYYY-MM-DD for one-time, null for weekly repeating
    val repeatDaysMask: Int, // bit 0 = Mon .. bit 6 = Sun
    val startMin: Int,
    val endMin: Int,
    val status: String, // "BUSY" or "TENTATIVE"
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toRuleInput(): ManualRuleInput = ManualRuleInput(
        id = id,
        title = title,
        date = date,
        repeatDaysMask = repeatDaysMask,
        startMin = startMin,
        endMin = endMin,
        status = if (status == SlotStatus.TENTATIVE.name) SlotStatus.TENTATIVE else SlotStatus.BUSY,
        enabled = enabled,
    )
}

@Entity(tableName = "override_rules")
data class OverrideRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val date: String, // YYYY-MM-DD
    val startMin: Int,
    val endMin: Int,
    val effect: String, // FORCE_BUSY / FORCE_TENTATIVE / FORCE_FREE
    val label: String,
    val createdAt: Long = System.currentTimeMillis(),
) {
    fun toRuleInput(): OverrideRuleInput = OverrideRuleInput(
        id = id,
        date = date,
        startMin = startMin,
        endMin = endMin,
        effect = runCatching { OverrideEffect.valueOf(effect) }.getOrDefault(OverrideEffect.FORCE_BUSY),
        label = label,
        createdAt = createdAt,
    )
}

@Entity(tableName = "sync_history")
data class SyncHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long = System.currentTimeMillis(),
    val success: Boolean,
    val blockCount: Int,
    val triggerSource: String,
    val message: String,
)

@Dao
interface ManualEventDao {
    @Query("SELECT * FROM manual_events ORDER BY enabled DESC, date IS NULL ASC, date ASC, startMin ASC")
    fun observeAll(): Flow<List<ManualEventEntity>>

    @Query("SELECT * FROM manual_events WHERE enabled = 1")
    suspend fun getAllEnabled(): List<ManualEventEntity>

    @Upsert
    suspend fun upsert(event: ManualEventEntity): Long

    @Query("UPDATE manual_events SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("DELETE FROM manual_events WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface OverrideRuleDao {
    @Query("SELECT * FROM override_rules ORDER BY date ASC, startMin ASC, createdAt DESC")
    fun observeAll(): Flow<List<OverrideRuleEntity>>

    @Query("SELECT * FROM override_rules WHERE date >= :minDate ORDER BY createdAt ASC")
    suspend fun getFromDate(minDate: String): List<OverrideRuleEntity>

    @Upsert
    suspend fun upsert(rule: OverrideRuleEntity): Long

    @Query("DELETE FROM override_rules WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM override_rules WHERE date < :beforeDate")
    suspend fun pruneExpired(beforeDate: String)
}

@Dao
interface SyncHistoryDao {
    @Query("SELECT * FROM sync_history ORDER BY timestampMs DESC LIMIT 30")
    fun observeRecent(): Flow<List<SyncHistoryEntity>>

    @Upsert
    suspend fun insert(entry: SyncHistoryEntity)

    @Query("DELETE FROM sync_history WHERE id NOT IN (SELECT id FROM sync_history ORDER BY timestampMs DESC LIMIT 40)")
    suspend fun trimOld()
}

@Database(
    entities = [ManualEventEntity::class, OverrideRuleEntity::class, SyncHistoryEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class FreeSlotDatabase : RoomDatabase() {
    abstract fun manualEventDao(): ManualEventDao
    abstract fun overrideRuleDao(): OverrideRuleDao
    abstract fun syncHistoryDao(): SyncHistoryDao

    companion object {
        @Volatile
        private var INSTANCE: FreeSlotDatabase? = null

        fun getInstance(context: Context): FreeSlotDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    FreeSlotDatabase::class.java,
                    "freeslot.db",
                ).build().also { INSTANCE = it }
            }
        }
    }
}
