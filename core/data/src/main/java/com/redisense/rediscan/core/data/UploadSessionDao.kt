package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface UploadSessionDao {
    @Query("SELECT * FROM UploadSession WHERE provider = :provider AND path = :path")
    suspend fun getByPath(provider: String, path: String): UploadSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: UploadSessionEntity)

    @Query("DELETE FROM UploadSession WHERE provider = :provider AND path = :path")
    suspend fun deleteByPath(provider: String, path: String)
}
