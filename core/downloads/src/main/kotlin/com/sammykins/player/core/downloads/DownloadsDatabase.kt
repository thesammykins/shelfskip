package com.sammykins.player.core.downloads

import android.content.Context
import androidx.room3.AutoMigration
import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.Transaction
import androidx.sqlite.driver.AndroidSQLiteDriver
import com.sammykins.player.model.DownloadQuality
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Open one engine per process, shared by the app and its download jobs. */
fun openDownloads(
    context: Context,
    limit: suspend () -> Long? = { null },
    source: OriginalSource,
): DownloadEngine {
    val app = context.applicationContext
    val db =
        Room
            .databaseBuilder<DownloadsDatabase>(app, app.noBackupFilesDir.resolve("downloads.db").absolutePath)
            .setDriver(AndroidSQLiteDriver())
            .build()
    return DownloadEngine(RoomDownloadStore(db.downloads()), source, limit) { app.downloadDirectory(it) }
}

@Database(
    entities = [DownloadRow::class],
    version = 4,
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4),
    ],
)
internal abstract class DownloadsDatabase : RoomDatabase() {
    abstract fun downloads(): DownloadsDao
}

@Entity(tableName = "downloads")
internal data class DownloadRow(
    @PrimaryKey(autoGenerate = true) val id: Int,
    val serverId: String,
    val partId: String,
    val size: Long,
    val cardUuid: String?,
    val title: String,
    val metadataJson: String,
    val poster: ByteArray?,
    val failure: DownloadFailure?,
    @ColumnInfo(defaultValue = "0") val batch: Boolean = false,
    @ColumnInfo(defaultValue = "'Original'") val quality: DownloadQuality = DownloadQuality.Original,
    val convertedBytes: Long? = null,
    @ColumnInfo(defaultValue = "0") val paused: Boolean = false,
) {
    fun toStored() =
        StoredDownload(
            id,
            OriginalPart(serverId, partId, size, quality),
            cardUuid?.let(DownloadVolume::Card) ?: DownloadVolume.Internal,
            OfflineSnapshot(title, metadataJson, poster),
            failure,
            batch,
            convertedBytes,
            paused,
        )
}

@Dao
internal interface DownloadsDao {
    @Insert
    suspend fun insert(row: DownloadRow): Long

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun get(id: Int): DownloadRow?

    @Query("SELECT * FROM downloads WHERE serverId = :serverId ORDER BY id")
    fun rows(serverId: String): Flow<List<DownloadRow>>

    // A batch checks the queue between episodes. Only the transfer itself needs the full snapshot.
    @Query(
        "SELECT id, serverId, partId, size, cardUuid, title, metadataJson, NULL AS poster, " +
            "failure, batch, quality, convertedBytes, paused " +
            "FROM downloads WHERE :batchOnly = 0 OR batch = 1 ORDER BY id",
    )
    suspend fun queue(batchOnly: Boolean): List<DownloadRow>

    @Transaction
    suspend fun updateMetadata(changes: List<MetadataChange>) {
        for (change in changes) updateMetadata(change.id, change.before, change.after)
    }

    @Query("UPDATE downloads SET metadataJson = :after WHERE id = :id AND metadataJson = :before")
    suspend fun updateMetadata(
        id: Int,
        before: String,
        after: String,
    )

    @Query(
        "SELECT * FROM downloads WHERE id != :id AND serverId = :server AND partId = :part AND size = :size AND quality = :quality",
    )
    suspend fun otherCopies(
        id: Int,
        server: String,
        part: String,
        size: Long,
        quality: DownloadQuality,
    ): List<DownloadRow>

    @Query(
        "UPDATE downloads SET partId = :partId, size = :size, title = :title, metadataJson = :metadata, convertedBytes = NULL WHERE id = :id",
    )
    suspend fun replace(
        id: Int,
        partId: String,
        size: Long,
        title: String,
        metadata: String,
    )

    @Query("UPDATE downloads SET convertedBytes = :bytes WHERE id = :id")
    suspend fun converted(
        id: Int,
        bytes: Long,
    )

    @Query("UPDATE downloads SET failure = :reason WHERE id = :id")
    suspend fun failure(
        id: Int,
        reason: DownloadFailure?,
    )

    @Query("UPDATE downloads SET batch = :member WHERE id = :id")
    suspend fun batch(
        id: Int,
        member: Boolean,
    )

    @Query("UPDATE downloads SET paused = :paused WHERE id = :id")
    suspend fun pause(
        id: Int,
        paused: Boolean,
    )

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun delete(id: Int)
}

private class RoomDownloadStore(
    private val dao: DownloadsDao,
) : DownloadStore {
    override suspend fun insert(row: StoredDownload): Int =
        Math.toIntExact(
            dao.insert(
                DownloadRow(
                    row.id,
                    row.part.serverId,
                    row.part.partId,
                    row.part.size,
                    (row.volume as? DownloadVolume.Card)?.uuid,
                    row.snapshot.title,
                    row.snapshot.metadataJson,
                    row.snapshot.poster,
                    row.failure,
                    row.batch,
                    row.part.quality,
                ),
            ),
        )

    override suspend fun get(id: Int): StoredDownload? = dao.get(id)?.toStored()

    override fun rows(serverId: String): Flow<List<StoredDownload>> =
        dao.rows(serverId).map { rows -> rows.map(DownloadRow::toStored) }

    override suspend fun queue(batchOnly: Boolean): List<StoredDownload> =
        dao.queue(batchOnly).map(DownloadRow::toStored)

    override suspend fun updateMetadata(changes: List<MetadataChange>) = dao.updateMetadata(changes)

    override suspend fun otherCopies(
        id: Int,
        part: OriginalPart,
    ): List<StoredDownload> =
        dao.otherCopies(id, part.serverId, part.partId, part.size, part.quality).map(DownloadRow::toStored)

    override suspend fun replace(
        id: Int,
        replacement: Replacement,
    ) = with(replacement) {
        dao.replace(id, part.partId, part.size, snapshot.title, snapshot.metadataJson)
    }

    override suspend fun converted(
        id: Int,
        bytes: Long,
    ) = dao.converted(id, bytes)

    override suspend fun failure(
        id: Int,
        reason: DownloadFailure?,
    ) = dao.failure(id, reason)

    override suspend fun batch(
        id: Int,
        member: Boolean,
    ) = dao.batch(id, member)

    override suspend fun pause(
        id: Int,
        paused: Boolean,
    ) = dao.pause(id, paused)

    override suspend fun delete(id: Int) = dao.delete(id)
}
