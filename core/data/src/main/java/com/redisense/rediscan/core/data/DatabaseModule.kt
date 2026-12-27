package com.redisense.rediscan.core.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * SPEC.md §9's `PageFts` FTS5 table — Room has no `@Fts5` annotation
 * (only `@Fts3`/`@Fts4`), so it's created via raw SQL, not Room's normal
 * entity-driven schema.
 *
 * Confirmed live: `onCreate` alone is NOT reliable across
 * `fallbackToDestructiveMigration`'s wipe-and-recreate — a device that hit a
 * version bump (not a true first install) came up with every normal table
 * intact but no `PageFts`, crashing on the very first search keystroke
 * ("no such table: PageFts"). `onOpen` runs on every single open regardless
 * of how the schema got there, so the create is duplicated there too, both
 * made idempotent (`IF NOT EXISTS`) since onCreate+onOpen can both fire for
 * the same underlying file lifecycle.
 */
private class PageFtsCallback : RoomDatabase.Callback() {
    override fun onCreate(connection: SQLiteConnection) = createPageFtsTable(connection)
    override fun onOpen(connection: SQLiteConnection) = createPageFtsTable(connection)

    private fun createPageFtsTable(connection: SQLiteConnection) {
        connection.execSQL(
            "CREATE VIRTUAL TABLE IF NOT EXISTS PageFts USING fts5(pageId UNINDEXED, docId UNINDEXED, text, tokenize='unicode61 remove_diacritics 2')",
        )
    }
}

/**
 * First real Hilt `@Module` in this codebase — every other injectable class
 * to date is a plain `@Inject constructor`, but `RoomDatabase.Builder`/DAO
 * instances aren't directly constructable that way.
 */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    internal val MIGRATION_19_20 = object : Migration(19, 20) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_RemoteIndex_provider_remoteId` ON `RemoteIndex` (`provider`, `remoteId`)",
            )
        }
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): RediScanDatabase =
        Room.databaseBuilder(context, RediScanDatabase::class.java, "rediscan.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING) // SPEC.md §4
            // SPEC.md §9 line 54: guarantees FTS5 is actually present — Room's
            // platform-default driver's SQLite build isn't guaranteed to have it.
            .setDriver(BundledSQLiteDriver())
            .addCallback(PageFtsCallback())
            .addMigrations(MIGRATION_19_20)
            .build()

    @Provides
    fun provideFolderDao(db: RediScanDatabase): FolderDao = db.folderDao()

    @Provides
    fun provideDocumentDao(db: RediScanDatabase): DocumentDao = db.documentDao()

    @Provides
    fun providePageDao(db: RediScanDatabase): PageDao = db.pageDao()

    @Provides
    fun provideRemoteIndexDao(db: RediScanDatabase): RemoteIndexDao = db.remoteIndexDao()

    @Provides
    fun provideMetaDao(db: RediScanDatabase): MetaDao = db.metaDao()

    @Provides
    fun provideOpLogDao(db: RediScanDatabase): OpLogDao = db.opLogDao()

    @Provides
    fun provideUploadSessionDao(db: RediScanDatabase): UploadSessionDao = db.uploadSessionDao()

    @Provides
    fun providePeerCursorDao(db: RediScanDatabase): PeerCursorDao = db.peerCursorDao()

    @Provides
    fun providePageFtsDao(db: RediScanDatabase): PageFtsDao = db.pageFtsDao()

    @Provides
    fun providePeerSegmentCursorDao(db: RediScanDatabase): PeerSegmentCursorDao = db.peerSegmentCursorDao()

    @Provides
    fun provideSignatureDao(db: RediScanDatabase): SignatureDao = db.signatureDao()

    @Provides
    fun provideSignaturePlacementDao(db: RediScanDatabase): SignaturePlacementDao = db.signaturePlacementDao()

    @Provides
    fun providePeerDeviceDao(db: RediScanDatabase): PeerDeviceDao = db.peerDeviceDao()

    @Provides
    fun provideImportCheckpointDao(db: RediScanDatabase): ImportCheckpointDao = db.importCheckpointDao()

    @Provides
    fun providePendingRemoteDeleteDao(db: RediScanDatabase): PendingRemoteDeleteDao = db.pendingRemoteDeleteDao()

    @Provides
    fun providePendingRemoteMoveDao(db: RediScanDatabase): PendingRemoteMoveDao = db.pendingRemoteMoveDao()

    @Provides
    fun providePendingRemoteTrashDao(db: RediScanDatabase): PendingRemoteTrashDao = db.pendingRemoteTrashDao()

    @Provides
    fun provideTombstoneDao(db: RediScanDatabase): TombstoneDao = db.tombstoneDao()
}
