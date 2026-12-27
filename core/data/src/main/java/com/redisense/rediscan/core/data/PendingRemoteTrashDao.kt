package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface PendingRemoteTrashDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: PendingRemoteTrashEntity)

    @Query("SELECT * FROM PendingRemoteTrash ORDER BY createdAt ASC")
    suspend fun getAll(): List<PendingRemoteTrashEntity>

    @Query("DELETE FROM PendingRemoteTrash WHERE path = :path AND createdAt = :createdAt")
    suspend fun deleteByPath(path: String, createdAt: Long)

    @Query("DELETE FROM PendingRemoteTrash")
    suspend fun deleteAll()
}
