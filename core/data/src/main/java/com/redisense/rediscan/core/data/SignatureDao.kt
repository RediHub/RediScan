package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SignatureDao {
    @Query("SELECT * FROM Signature WHERE deleted = 0 ORDER BY id")
    fun observeAll(): Flow<List<SignatureEntity>>

    @Query("SELECT * FROM Signature WHERE deleted = 0")
    suspend fun allNonDeleted(): List<SignatureEntity>

    @Query("SELECT * FROM Signature WHERE id = :id")
    suspend fun getById(id: String): SignatureEntity?

    @Query("SELECT * FROM Signature")
    suspend fun getAllRaw(): List<SignatureEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(signature: SignatureEntity)

    // Small, eager, unconditional blob push — same shape as PageDao.pendingOcrSidecars, not
    // PageDao.pendingBlobs' I4-gated one (a signature library is small, no need to be lazy).
    @Query("SELECT * FROM Signature WHERE blobUploaded = 0")
    suspend fun pendingBlobs(): List<SignatureEntity>

    @Query("UPDATE Signature SET blobUploaded = 1 WHERE id = :id AND blobHash = :blobHash")
    suspend fun markBlobUploaded(id: String, blobHash: String)

    // Provider switch, mirrors PageDao.resetBlobUploadedForAllLocal.
    @Query("UPDATE Signature SET blobUploaded = 0 WHERE blobHash != ''")
    suspend fun resetBlobUploadedForAllLocal()
}
