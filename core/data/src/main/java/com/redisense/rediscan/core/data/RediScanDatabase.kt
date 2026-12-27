package com.redisense.rediscan.core.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.AutoMigration

@Database(
    entities = [
        FolderEntity::class, DocumentEntity::class, PageEntity::class,
        OpLogEntity::class, PeerCursorEntity::class, RemoteIndexEntity::class,
        MetaEntity::class, TombstoneEntity::class, UploadSessionEntity::class,
        PeerSegmentCursorEntity::class, SignatureEntity::class, SignaturePlacementEntity::class,
        PeerDeviceEntity::class, ImportCheckpointEntity::class, PendingRemoteDeleteEntity::class,
        PendingRemoteMoveEntity::class, PendingRemoteTrashEntity::class,
    ],
    // Preserve the entire existing library/op-log while adding the image format column and RemoteIndex reverse index.
    version = 20,
    autoMigrations = [AutoMigration(from = 18, to = 19)],
    exportSchema = true,
)
abstract class RediScanDatabase : RoomDatabase() {
    abstract fun folderDao(): FolderDao
    abstract fun documentDao(): DocumentDao
    abstract fun pageDao(): PageDao
    abstract fun remoteIndexDao(): RemoteIndexDao
    abstract fun metaDao(): MetaDao
    abstract fun opLogDao(): OpLogDao
    abstract fun uploadSessionDao(): UploadSessionDao
    abstract fun peerCursorDao(): PeerCursorDao
    abstract fun pageFtsDao(): PageFtsDao
    abstract fun peerSegmentCursorDao(): PeerSegmentCursorDao
    abstract fun signatureDao(): SignatureDao
    abstract fun signaturePlacementDao(): SignaturePlacementDao
    abstract fun peerDeviceDao(): PeerDeviceDao
    abstract fun importCheckpointDao(): ImportCheckpointDao
    abstract fun pendingRemoteDeleteDao(): PendingRemoteDeleteDao
    abstract fun pendingRemoteMoveDao(): PendingRemoteMoveDao
    abstract fun pendingRemoteTrashDao(): PendingRemoteTrashDao
    // TombstoneEntity has been in the schema since it was first declared (see the entities list
    // above) — exposing its Dao needs no version bump, the table already exists.
    abstract fun tombstoneDao(): TombstoneDao
}
