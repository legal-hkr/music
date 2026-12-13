package sh.hnet.music.data

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackDao {
    @Query("SELECT documentUri, size, lastModified FROM track WHERE folderUri = :folderUri")
    suspend fun trackStates(folderUri: String): List<FileState>

    @Query("SELECT documentUri, size, lastModified FROM skipped_file WHERE folderUri = :folderUri")
    suspend fun skippedStates(folderUri: String): List<FileState>

    @Upsert
    suspend fun upsertTracks(tracks: List<Track>)

    @Query("SELECT documentUri, folderCover_uri, folderCover_size, folderCover_lastModified FROM track WHERE folderUri = :folderUri")
    suspend fun folderCovers(folderUri: String): List<TrackFolderCover>

    @Query("UPDATE track SET folderCover_uri = :uri, folderCover_size = :size, folderCover_lastModified = :lastModified WHERE documentUri = :documentUri")
    suspend fun setFolderCover(documentUri: String, uri: String?, size: Long?, lastModified: Long?)

    /** Folder covers found, replaced or gone for tracks that didn't change themselves. */
    @Transaction
    suspend fun setFolderCovers(changes: Map<String, FolderCover?>) {
        changes.forEach { (documentUri, cover) -> setFolderCover(documentUri, cover?.uri, cover?.size, cover?.lastModified) }
    }

    @Upsert
    suspend fun upsertSkipped(files: List<SkippedFile>)

    @Query("DELETE FROM track WHERE documentUri IN (:uris)")
    suspend fun deleteTracks(uris: List<String>)

    @Query("DELETE FROM skipped_file WHERE documentUri IN (:uris)")
    suspend fun deleteSkipped(uris: List<String>)

    @Query("DELETE FROM track WHERE folderUri = :folderUri")
    suspend fun deleteTracksOfFolder(folderUri: String)

    @Query("DELETE FROM skipped_file WHERE folderUri = :folderUri")
    suspend fun deleteSkippedOfFolder(folderUri: String)

    /** One batch of scan results: a file is in exactly one of the two tables. */
    @Transaction
    suspend fun applyResults(tracks: List<Track>, skipped: List<SkippedFile>) {
        if (tracks.isNotEmpty()) {
            upsertTracks(tracks)
            deleteSkipped(tracks.map { it.documentUri })
        }
        if (skipped.isNotEmpty()) {
            upsertSkipped(skipped)
            // A track that no longer reads leaves the library, its play count with it
            val uris = skipped.map { it.documentUri }
            deleteTracks(uris)
            deletePlayCounts(uris)
        }
    }

    /** After the parser learned a format: files it couldn't read before are read again by the next scan. */
    @Query("DELETE FROM skipped_file WHERE reason = 'UNSUPPORTED'")
    suspend fun forgetUnsupported()

    @Query("DELETE FROM play_count WHERE documentUri IN (:uris)")
    suspend fun deletePlayCounts(uris: List<String>)

    /** Files skipped for want of a decoder: read again when the phone's decoders change. */
    @Query("SELECT documentUri FROM skipped_file WHERE reason = 'NO_DECODER'")
    suspend fun urisSkippedForDecoder(): List<String>

    /** Tracks in the given formats (AudioCodec names). */
    @Query("SELECT documentUri FROM track WHERE codec IN (:codecs)")
    suspend fun urisOfCodecs(codecs: List<String>): List<String>

    @Query("DELETE FROM play_count WHERE documentUri IN (SELECT documentUri FROM track WHERE folderUri = :folderUri)")
    suspend fun deletePlayCountsOfFolder(folderUri: String)

    /** One more listen of [documentUri] (at least half of it in one play). */
    @Query("INSERT INTO play_count (documentUri, count) VALUES (:documentUri, 1) ON CONFLICT (documentUri) DO UPDATE SET count = count + 1")
    suspend fun countPlay(documentUri: String)

    @Query("SELECT * FROM play_count")
    fun observePlayCounts(): Flow<List<PlayCount>>

    @Query("SELECT * FROM play_count")
    suspend fun playCounts(): List<PlayCount>

    @Query("DELETE FROM play_count")
    suspend fun deleteAllPlayCounts()

    @Upsert
    suspend fun upsertPlayCounts(counts: List<PlayCount>)

    /** Every count back to zero; returns what they were, for Undo. */
    @Transaction
    suspend fun resetPlayCounts(): List<PlayCount> {
        val before = playCounts()
        deleteAllPlayCounts()
        return before
    }

    /** Files gone from the folder; [uris] in chunks well below SQLite's variable limit. */
    @Transaction
    suspend fun removeFiles(uris: List<String>) {
        uris.chunked(500).forEach {
            deleteTracks(it)
            deleteSkipped(it)
            deletePlayCounts(it)
        }
    }

    @Transaction
    suspend fun removeFolder(folderUri: String) {
        // Before the tracks, which say which counts are the folder's
        deletePlayCountsOfFolder(folderUri)
        deleteTracksOfFolder(folderUri)
        deleteSkippedOfFolder(folderUri)
    }

    @Query(
        "SELECT documentUri, folderUri, relativePath, title, artists, album, albumArtists, trackNumber, " +
            "discNumber, year, durationMs, compilation, titleSort, artistSort, albumSort, albumArtistSort, " +
            "lastModified, size, hasEmbeddedCover, trackGainDb, trackPeak, albumGainDb, albumPeak, " +
            "folderCover_uri, folderCover_size, folderCover_lastModified, genres FROM track",
    )
    fun observeLibrary(): Flow<List<LibraryTrack>>

    @Query(
        "SELECT documentUri, folderUri, relativePath, title, artists, album, albumArtists, trackNumber, " +
            "discNumber, year, durationMs, compilation, titleSort, artistSort, albumSort, albumArtistSort, " +
            "lastModified, size, hasEmbeddedCover, trackGainDb, trackPeak, albumGainDb, albumPeak, " +
            "folderCover_uri, folderCover_size, folderCover_lastModified, genres FROM track WHERE documentUri IN (:uris)",
    )
    suspend fun libraryTracks(uris: List<String>): List<LibraryTrack>

    /**
     * Which of [uris] are in the index (visible or behind a folder that lost access), or wait for a decoder (GH #8):
     * a playlist entry of such a file waits for it rather than being matched to another file.
     */
    @Query("SELECT documentUri FROM (SELECT documentUri FROM track UNION ALL SELECT documentUri FROM skipped_file WHERE reason = 'NO_DECODER') WHERE documentUri IN (:uris)")
    suspend fun existing(uris: List<String>): List<String>

    @Query("SELECT * FROM track WHERE documentUri = :documentUri")
    fun observeTrack(documentUri: String): Flow<Track?>


    @Query("SELECT * FROM skipped_file WHERE folderUri = :folderUri ORDER BY relativePath COLLATE NOCASE")
    fun observeSkipped(folderUri: String): Flow<List<SkippedFile>>

    /** Tracks per folder, without those shorter than [minMs] (0: none are). Unknown lengths (0) always count. */
    @Query("SELECT folderUri, COUNT(*) AS count FROM track WHERE durationMs <= 0 OR durationMs >= :minMs GROUP BY folderUri")
    fun observeTrackCounts(minMs: Long): Flow<List<FolderCount>>

    /** Tracks left out for being shorter than [minMs], per folder. */
    @Query("SELECT folderUri, COUNT(*) AS count FROM track WHERE durationMs > 0 AND durationMs < :minMs GROUP BY folderUri")
    fun observeShortCounts(minMs: Long): Flow<List<FolderCount>>

    /** One folder's tracks left out for being shorter than [minMs]. */
    @Query("SELECT documentUri, relativePath, durationMs FROM track WHERE folderUri = :folderUri AND durationMs > 0 AND durationMs < :minMs ORDER BY relativePath COLLATE NOCASE")
    fun observeShort(folderUri: String, minMs: Long): Flow<List<ShortFile>>

    @Query("SELECT folderUri, COUNT(*) AS count FROM skipped_file GROUP BY folderUri")
    fun observeSkippedCounts(): Flow<List<FolderCount>>
}

/** A track left out of the library for being short (Settings › Music folders › Skip short files). */
data class ShortFile(val documentUri: String, val relativePath: String, val durationMs: Long)
