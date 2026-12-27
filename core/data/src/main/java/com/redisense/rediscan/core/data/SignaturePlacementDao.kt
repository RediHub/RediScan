package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SignaturePlacementDao {
    @Query("SELECT * FROM SignaturePlacement WHERE pageId = :pageId AND deleted = 0")
    fun observeForPage(pageId: String): Flow<List<SignaturePlacementEntity>>

    @Query("SELECT * FROM SignaturePlacement WHERE signatureId = :signatureId AND deleted = 0")
    suspend fun forSignature(signatureId: String): List<SignaturePlacementEntity>

    @Query("SELECT * FROM SignaturePlacement WHERE id = :id")
    suspend fun getById(id: String): SignaturePlacementEntity?

    @Query("SELECT * FROM SignaturePlacement")
    suspend fun getAllRaw(): List<SignaturePlacementEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(placement: SignaturePlacementEntity)
}
