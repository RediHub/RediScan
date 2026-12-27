package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** SPEC.md §11 — this device's own sync cursor/lastHlc state. Single row per device (only ever this device's own id). */
@Dao
interface MetaDao {
    @Query("SELECT * FROM Meta WHERE deviceId = :deviceId")
    suspend fun get(deviceId: String): MetaEntity?

    @Query("SELECT * FROM Meta WHERE deviceId = :deviceId")
    fun observe(deviceId: String): Flow<MetaEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MetaEntity)

    @Query("UPDATE Meta SET pausedReason = :reason WHERE deviceId = :deviceId")
    suspend fun setPausedReason(deviceId: String, reason: String?)

    @Query("UPDATE Meta SET oemBatteryCardDismissed = 1 WHERE deviceId = :deviceId")
    suspend fun setOemBatteryCardDismissed(deviceId: String)

    @Query("UPDATE Meta SET pausedUntil = :pausedUntil WHERE deviceId = :deviceId")
    suspend fun setPausedUntil(deviceId: String, pausedUntil: Long?)
}
