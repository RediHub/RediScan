package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface PendingRemoteDeleteDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: PendingRemoteDeleteEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entities: List<PendingRemoteDeleteEntity>)

    @Query("SELECT * FROM PendingRemoteDelete ORDER BY createdAt ASC")
    suspend fun getAll(): List<PendingRemoteDeleteEntity>

    @Query("DELETE FROM PendingRemoteDelete WHERE path = :path AND createdAt = :createdAt")
    suspend fun deleteByPath(path: String, createdAt: Long)

    @Query("DELETE FROM PendingRemoteDelete")
    suspend fun deleteAll()
}
