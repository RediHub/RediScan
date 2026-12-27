package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface PeerCursorDao {
    @Query("SELECT lastSeq FROM PeerCursor WHERE deviceId = :deviceId")
    suspend fun getLastSeq(deviceId: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(cursor: PeerCursorEntity)
}
