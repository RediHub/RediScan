package com.redisense.rediscan.core.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface TombstoneDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: TombstoneEntity)

    /** Bulk id set, not per-id lookups — [OpLogApplier.applyState] checks this once per pass, not once per entity. */
    @Query("SELECT entityId FROM Tombstone")
    suspend fun getAllIds(): List<String>
}
