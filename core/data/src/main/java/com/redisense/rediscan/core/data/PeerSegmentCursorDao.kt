package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Query

@Dao
interface PeerSegmentCursorDao {
    @Query(
        """
        INSERT INTO PeerSegmentCursor (deviceId, lastSeenSeq) VALUES (:deviceId, :seq)
        ON CONFLICT(deviceId) DO UPDATE SET lastSeenSeq = MAX(lastSeenSeq, :seq)
        """,
    )
    suspend fun upsertIfHigher(deviceId: String, seq: Long)

    @Query("SELECT * FROM PeerSegmentCursor")
    suspend fun getAll(): List<PeerSegmentCursorEntity>
}
