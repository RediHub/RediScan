package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface PendingRemoteMoveDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: PendingRemoteMoveEntity)

    @Query("SELECT * FROM PendingRemoteMove ORDER BY createdAt ASC")
    suspend fun getAll(): List<PendingRemoteMoveEntity>

    @Query("DELETE FROM PendingRemoteMove WHERE fromPath = :fromPath AND createdAt = :createdAt")
    suspend fun deleteByFromPath(fromPath: String, createdAt: Long)

    @Query("DELETE FROM PendingRemoteMove")
    suspend fun deleteAll()
}
