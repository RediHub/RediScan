package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PeerDeviceDao {
    @Query(
        """
        INSERT INTO PeerDevice (deviceId, displayName, isThisDevice, lastSeenAtMillis) VALUES (:deviceId, :displayName, :isThisDevice, :lastSeenAtMillis)
        ON CONFLICT(deviceId) DO UPDATE SET displayName = :displayName, isThisDevice = :isThisDevice, lastSeenAtMillis = :lastSeenAtMillis
        """,
    )
    suspend fun upsert(deviceId: String, displayName: String, isThisDevice: Boolean, lastSeenAtMillis: Long)

    @Query("SELECT * FROM PeerDevice ORDER BY isThisDevice DESC, lastSeenAtMillis DESC")
    fun observeAll(): Flow<List<PeerDeviceEntity>>

    @Query("DELETE FROM PeerDevice WHERE deviceId = :deviceId")
    suspend fun deleteById(deviceId: String)
}
