package com.example.data.db

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.data.model.CategorySummary
import com.example.data.model.Channel
import com.example.data.model.FavoriteCategory
import com.example.data.model.Playlist
import com.example.data.stalker.StalkerFavorite
import com.example.data.stalker.StalkerItemKind
import com.example.data.stalker.StalkerMediaType
import com.example.data.stalker.StalkerPortal
import java.io.InputStream

data class FavoriteToggleResult(
    val isFavorite: Boolean,
    val logoUrl: String?
)

/**
 * Persistent app registry & Favorites store (`zentv.db`) paired with App-Cache playlist storage
 * ([PlaylistCacheHelper] in `cacheDir/zentv_playlist_cache.db`).
 *
 * - Full playlists, categories, and FTS4 search index are cached inside `cacheDir` (without logo files).
 * - Favorite channels (and their logo URLs) + favorite categories remain permanently saved in `zentv.db`.
 */
class ZenDatabaseHelper(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DATABASE_NAME,
    null,
    DATABASE_VERSION
) {

    private val appContext = context.applicationContext
    val playlistCache: PlaylistCacheHelper = PlaylistCacheHelper(appContext)

    @Volatile
    private var legacyChannelsChecked = false

    companion object {
        private const val DATABASE_NAME = "zentv.db"
        private const val DATABASE_VERSION = 8

        private const val TABLE_PLAYLISTS = "playlists"
        private const val TABLE_FAVORITE_CHANNELS = "favorite_channels"
        private const val TABLE_FAVORITE_CATEGORIES = "favorite_categories"
        private const val TABLE_STALKER_PORTALS = "stalker_portals"
        private const val TABLE_STALKER_FAVORITES = "stalker_favorites"
        private const val LEGACY_TABLE_CHANNELS = "channels"

        private const val COL_P_ID = "id"
        private const val COL_P_NAME = "name"
        private const val COL_P_SOURCE_TYPE = "source_type"
        private const val COL_P_SOURCE_PATH = "source_path"
        private const val COL_P_CHANNEL_COUNT = "channel_count"
        private const val COL_P_CREATED_AT = "created_at"

        private const val COL_C_ID = "id"
        private const val COL_C_PLAYLIST_ID = "playlist_id"
        private const val COL_C_PLAYLIST_NAME = "playlist_name"
        private const val COL_C_CHANNEL_NUMBER = "channel_number"
        private const val COL_C_NAME = "name"
        private const val COL_C_LOGO_URL = "logo_url"
        private const val COL_C_GROUP_TITLE = "group_title"
        private const val COL_C_STREAM_URL = "stream_url"
        private const val COL_C_CREATED_AT = "created_at"

        private const val COL_FC_ID = "id"
        private const val COL_FC_PLAYLIST_ID = "playlist_id"
        private const val COL_FC_PLAYLIST_NAME = "playlist_name"
        private const val COL_FC_CATEGORY_NAME = "category_name"
        private const val COL_FC_IS_ALL_CHANNELS = "is_all_channels"
        private const val COL_FC_CHANNEL_COUNT = "channel_count"
        private const val COL_FC_CREATED_AT = "created_at"

        @Volatile
        private var instance: ZenDatabaseHelper? = null

        fun getInstance(context: Context): ZenDatabaseHelper {
            return instance ?: synchronized(this) {
                instance ?: ZenDatabaseHelper(context.applicationContext).also { instance = it }
            }
        }

        /**
         * Builds a safe FTS4 prefix query string like `bein* sports*`.
         * Returns null when there are zero searchable alphanumeric tokens (falls back to LIKE safely).
         */
        fun buildFtsMatchQuery(rawQuery: String): String? {
            val sb = StringBuilder(rawQuery.length + 8)
            var inToken = false
            for (i in rawQuery.indices) {
                val c = rawQuery[i]
                if (c.isLetterOrDigit()) {
                    sb.append(c.lowercaseChar())
                    inToken = true
                } else if (inToken) {
                    sb.append("* ")
                    inToken = false
                }
            }
            if (inToken) {
                sb.append('*')
            } else if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') {
                sb.setLength(sb.length - 1)
            }
            return if (sb.isEmpty()) null else sb.toString()
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        try {
            db.rawQuery("PRAGMA synchronous = NORMAL", null).close()
            db.rawQuery("PRAGMA cache_size = -1000", null).close()
            db.rawQuery("PRAGMA mmap_size = 0", null).close()
            db.rawQuery("PRAGMA temp_store = MEMORY", null).close()
        } catch (_: Exception) {}
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PLAYLISTS (
                $COL_P_ID TEXT PRIMARY KEY,
                $COL_P_NAME TEXT NOT NULL,
                $COL_P_SOURCE_TYPE TEXT NOT NULL,
                $COL_P_SOURCE_PATH TEXT NOT NULL,
                $COL_P_CHANNEL_COUNT INTEGER NOT NULL DEFAULT 0,
                $COL_P_CREATED_AT INTEGER NOT NULL
            )
            """.trimIndent()
        )
        createFavoriteChannelsTable(db)
        createFavoriteCategoriesTable(db)
        createStalkerPortalsTable(db)
        createStalkerFavoritesTable(db)
        legacyChannelsChecked = true
    }

    private fun createFavoriteChannelsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_FAVORITE_CHANNELS (
                $COL_C_ID TEXT PRIMARY KEY,
                $COL_C_PLAYLIST_ID TEXT NOT NULL,
                $COL_C_PLAYLIST_NAME TEXT NOT NULL,
                $COL_C_CHANNEL_NUMBER INTEGER NOT NULL DEFAULT 0,
                $COL_C_NAME TEXT NOT NULL,
                $COL_C_LOGO_URL TEXT,
                $COL_C_GROUP_TITLE TEXT NOT NULL DEFAULT '',
                $COL_C_STREAM_URL TEXT NOT NULL,
                $COL_C_CREATED_AT INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_fav_ch_order ON $TABLE_FAVORITE_CHANNELS ($COL_C_CHANNEL_NUMBER, $COL_C_PLAYLIST_NAME)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_fav_ch_playlist ON $TABLE_FAVORITE_CHANNELS ($COL_C_PLAYLIST_ID)")
    }

    private fun createFavoriteCategoriesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_FAVORITE_CATEGORIES (
                $COL_FC_ID TEXT PRIMARY KEY,
                $COL_FC_PLAYLIST_ID TEXT NOT NULL,
                $COL_FC_PLAYLIST_NAME TEXT NOT NULL,
                $COL_FC_CATEGORY_NAME TEXT NOT NULL,
                $COL_FC_IS_ALL_CHANNELS INTEGER NOT NULL DEFAULT 0,
                $COL_FC_CHANNEL_COUNT INTEGER NOT NULL DEFAULT 0,
                $COL_FC_CREATED_AT INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_fc_playlist ON $TABLE_FAVORITE_CATEGORIES ($COL_FC_PLAYLIST_ID)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 3) {
            createFavoriteCategoriesTable(db)
        }
        if (oldVersion < 7) {
            createFavoriteChannelsTable(db)
            if (tableExists(db, LEGACY_TABLE_CHANNELS)) {
                db.execSQL(
                    """
                    INSERT OR REPLACE INTO $TABLE_FAVORITE_CHANNELS (
                        $COL_C_ID, $COL_C_PLAYLIST_ID, $COL_C_PLAYLIST_NAME,
                        $COL_C_CHANNEL_NUMBER, $COL_C_NAME, $COL_C_LOGO_URL,
                        $COL_C_GROUP_TITLE, $COL_C_STREAM_URL, $COL_C_CREATED_AT
                    )
                    SELECT $COL_C_ID, $COL_C_PLAYLIST_ID, $COL_C_PLAYLIST_NAME,
                           $COL_C_CHANNEL_NUMBER, $COL_C_NAME, $COL_C_LOGO_URL,
                           $COL_C_GROUP_TITLE, $COL_C_STREAM_URL, 0
                    FROM $LEGACY_TABLE_CHANNELS
                    WHERE is_favorite = 1
                    """.trimIndent()
                )
            }
        }
        if (oldVersion < 8) {
            createStalkerPortalsTable(db)
            createStalkerFavoritesTable(db)
        }
    }

    private fun createStalkerPortalsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_STALKER_PORTALS (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                portal_url TEXT NOT NULL,
                endpoint_url TEXT,
                mac_address TEXT NOT NULL,
                serial_number TEXT NOT NULL,
                device_id TEXT NOT NULL,
                last_token TEXT,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    private fun createStalkerFavoritesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_STALKER_FAVORITES (
                id TEXT PRIMARY KEY,
                portal_id TEXT NOT NULL,
                portal_name TEXT NOT NULL,
                media_type TEXT NOT NULL,
                item_kind TEXT NOT NULL,
                item_id TEXT NOT NULL,
                category_id TEXT NOT NULL DEFAULT '',
                parent_id TEXT NOT NULL DEFAULT '',
                name TEXT NOT NULL,
                cmd TEXT NOT NULL DEFAULT '',
                parent_cmd TEXT NOT NULL DEFAULT '',
                series_number INTEGER NOT NULL DEFAULT 0,
                logo_url TEXT,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_sf_portal ON $TABLE_STALKER_FAVORITES (portal_id)")
    }

    private fun ensureLegacyChannelsMigrated() {
        if (legacyChannelsChecked) return
        synchronized(this) {
            if (legacyChannelsChecked) return
            val db = writableDatabase
            if (tableExists(db, LEGACY_TABLE_CHANNELS)) {
                val favIds = getFavoriteChannelIdsLocked(db)
                playlistCache.migrateLegacyChannelsChunked(db, favIds)
                db.execSQL("DROP TABLE IF EXISTS channels_fts")
                db.execSQL("DROP TABLE IF EXISTS playlist_categories")
                db.execSQL("DROP TABLE IF EXISTS $LEGACY_TABLE_CHANNELS")
                try {
                    db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).close()
                } catch (_: Exception) {}
            }
            legacyChannelsChecked = true
        }
    }

    private fun tableExists(db: SQLiteDatabase, tableName: String): Boolean {
        val cursor = db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name=? LIMIT 1",
            arrayOf(tableName)
        )
        return cursor.use { it.moveToFirst() }
    }

    /**
     * Streams an M3U InputStream directly into App-Cache SQLite (`cacheDir/zentv_playlist_cache.db`)
     * without caching any channel logos, and registers the playlist in `zentv.db`.
     */
    fun insertPlaylistStreaming(
        playlistId: String,
        name: String,
        sourceType: String,
        sourcePath: String,
        inputStream: InputStream
    ): Playlist {
        ensureLegacyChannelsMigrated()
        val createdAt = System.currentTimeMillis()
        val db = writableDatabase
        val existingFavIds = getFavoriteChannelIdsLocked(db)

        val totalInserted = playlistCache.cachePlaylistStreaming(
            playlistId = playlistId,
            playlistName = name,
            inputStream = inputStream,
            existingFavoriteIds = existingFavIds
        )

        val cv = ContentValues().apply {
            put(COL_P_ID, playlistId)
            put(COL_P_NAME, name)
            put(COL_P_SOURCE_TYPE, sourceType)
            put(COL_P_SOURCE_PATH, sourcePath)
            put(COL_P_CHANNEL_COUNT, totalInserted)
            put(COL_P_CREATED_AT, createdAt)
        }
        db.insertWithOnConflict(TABLE_PLAYLISTS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)

        return Playlist(
            id = playlistId,
            name = name,
            sourceType = sourceType,
            sourcePath = sourcePath,
            channelCount = totalInserted,
            createdAt = createdAt
        )
    }

    fun insertPlaylist(playlist: Playlist, channels: List<Channel>) {
        ensureLegacyChannelsMigrated()
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val cv = ContentValues().apply {
                put(COL_P_ID, playlist.id)
                put(COL_P_NAME, playlist.name)
                put(COL_P_SOURCE_TYPE, playlist.sourceType)
                put(COL_P_SOURCE_PATH, playlist.sourcePath)
                put(COL_P_CHANNEL_COUNT, channels.size)
                put(COL_P_CREATED_AT, playlist.createdAt)
            }
            db.insertWithOnConflict(TABLE_PLAYLISTS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)

            db.delete(TABLE_FAVORITE_CHANNELS, "$COL_C_PLAYLIST_ID = ?", arrayOf(playlist.id))
            for ((index, ch) in channels.withIndex()) {
                if (ch.isFavorite) {
                    val order = if (ch.sortOrder > 0L) ch.sortOrder else (index + 1L)
                    insertFavoriteChannelLocked(db, ch.copy(sortOrder = order))
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        playlistCache.cachePlaylistChannels(playlist.id, channels)
    }

    fun getPlaylists(): List<Playlist> {
        ensureLegacyChannelsMigrated()
        val list = mutableListOf<Playlist>()
        val db = readableDatabase
        val cursor = db.query(
            TABLE_PLAYLISTS,
            null,
            null,
            null,
            null,
            null,
            "$COL_P_CREATED_AT DESC"
        )
        cursor.use {
            val idIdx = it.getColumnIndexOrThrow(COL_P_ID)
            val nameIdx = it.getColumnIndexOrThrow(COL_P_NAME)
            val typeIdx = it.getColumnIndexOrThrow(COL_P_SOURCE_TYPE)
            val pathIdx = it.getColumnIndexOrThrow(COL_P_SOURCE_PATH)
            val countIdx = it.getColumnIndexOrThrow(COL_P_CHANNEL_COUNT)
            val timeIdx = it.getColumnIndexOrThrow(COL_P_CREATED_AT)

            while (it.moveToNext()) {
                list.add(
                    Playlist(
                        id = it.getString(idIdx),
                        name = it.getString(nameIdx),
                        sourceType = it.getString(typeIdx),
                        sourcePath = it.getString(pathIdx),
                        channelCount = it.getInt(countIdx),
                        createdAt = it.getLong(timeIdx)
                    )
                )
            }
        }
        return list
    }

    fun getPlaylistById(playlistId: String): Playlist? {
        ensureLegacyChannelsMigrated()
        val db = readableDatabase
        val cursor = db.query(
            TABLE_PLAYLISTS,
            null,
            "$COL_P_ID = ?",
            arrayOf(playlistId),
            null,
            null,
            null,
            "1"
        )
        cursor.use {
            if (!it.moveToFirst()) return null
            return Playlist(
                id = it.getString(it.getColumnIndexOrThrow(COL_P_ID)),
                name = it.getString(it.getColumnIndexOrThrow(COL_P_NAME)),
                sourceType = it.getString(it.getColumnIndexOrThrow(COL_P_SOURCE_TYPE)),
                sourcePath = it.getString(it.getColumnIndexOrThrow(COL_P_SOURCE_PATH)),
                channelCount = it.getInt(it.getColumnIndexOrThrow(COL_P_CHANNEL_COUNT)),
                createdAt = it.getLong(it.getColumnIndexOrThrow(COL_P_CREATED_AT))
            )
        }
    }

    /**
     * Deletes playlist metadata, cached categories/channels, and returns any removed favorite logo URLs
     * so callers can evict their cached logo files cleanly.
     */
    fun deletePlaylist(playlistId: String): List<String> {
        ensureLegacyChannelsMigrated()
        val removedLogos = mutableListOf<String>()
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val logoCursor = db.query(
                TABLE_FAVORITE_CHANNELS,
                arrayOf(COL_C_LOGO_URL),
                "$COL_C_PLAYLIST_ID = ? AND $COL_C_LOGO_URL IS NOT NULL",
                arrayOf(playlistId),
                null,
                null,
                null
            )
            logoCursor.use { c ->
                while (c.moveToNext()) {
                    val u = c.getString(0)
                    if (!u.isNullOrBlank()) removedLogos.add(u)
                }
            }
            db.delete(TABLE_FAVORITE_CHANNELS, "$COL_C_PLAYLIST_ID = ?", arrayOf(playlistId))
            db.delete(TABLE_PLAYLISTS, "$COL_P_ID = ?", arrayOf(playlistId))
            db.delete(TABLE_FAVORITE_CATEGORIES, "$COL_FC_PLAYLIST_ID = ?", arrayOf(playlistId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        playlistCache.deletePlaylistCache(playlistId)
        return removedLogos
    }

    fun renamePlaylist(playlistId: String, newName: String) {
        ensureLegacyChannelsMigrated()
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val cv = ContentValues().apply { put(COL_P_NAME, trimmed) }
            db.update(TABLE_PLAYLISTS, cv, "$COL_P_ID = ?", arrayOf(playlistId))

            val cvFavCh = ContentValues().apply { put(COL_C_PLAYLIST_NAME, trimmed) }
            db.update(TABLE_FAVORITE_CHANNELS, cvFavCh, "$COL_C_PLAYLIST_ID = ?", arrayOf(playlistId))

            val cvFc = ContentValues().apply { put(COL_FC_PLAYLIST_NAME, trimmed) }
            db.update(TABLE_FAVORITE_CATEGORIES, cvFc, "$COL_FC_PLAYLIST_ID = ?", arrayOf(playlistId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        playlistCache.renamePlaylistInCache(playlistId, trimmed)
    }

    fun hasCachedPlaylist(playlistId: String): Boolean {
        ensureLegacyChannelsMigrated()
        return playlistCache.hasCachedChannels(playlistId)
    }

    fun getCategories(playlistId: String): List<CategorySummary> {
        ensureLegacyChannelsMigrated()
        return playlistCache.getCategories(playlistId)
    }

    fun getChannelCount(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null
    ): Int {
        ensureLegacyChannelsMigrated()
        return playlistCache.getChannelCount(playlistId, category, searchQuery)
    }

    fun getChannelCountCapped(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null,
        cap: Int = 10000
    ): Int {
        ensureLegacyChannelsMigrated()
        return playlistCache.getChannelCountCapped(playlistId, category, searchQuery, cap)
    }

    fun getChannelsAfterKey(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null,
        afterSortOrder: Long,
        limit: Int
    ): List<Channel> {
        ensureLegacyChannelsMigrated()
        return playlistCache.getChannelsAfterKey(playlistId, category, searchQuery, afterSortOrder, limit)
    }

    fun getChannelsBeforeKey(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null,
        beforeSortOrder: Long,
        limit: Int
    ): List<Channel> {
        ensureLegacyChannelsMigrated()
        return playlistCache.getChannelsBeforeKey(playlistId, category, searchQuery, beforeSortOrder, limit)
    }

    fun getChannelsPage(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null,
        limit: Int,
        offset: Int
    ): List<Channel> {
        ensureLegacyChannelsMigrated()
        return playlistCache.getChannelsPage(playlistId, category, searchQuery, limit, offset)
    }

    fun getChannels(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null
    ): List<Channel> {
        ensureLegacyChannelsMigrated()
        return playlistCache.getChannels(playlistId, category, searchQuery)
    }

    fun getFavorites(): List<Channel> {
        ensureLegacyChannelsMigrated()
        val list = mutableListOf<Channel>()
        val db = readableDatabase
        val cursor = db.query(
            TABLE_FAVORITE_CHANNELS,
            arrayOf(
                COL_C_ID,
                COL_C_PLAYLIST_ID,
                COL_C_PLAYLIST_NAME,
                COL_C_CHANNEL_NUMBER,
                COL_C_NAME,
                COL_C_LOGO_URL,
                COL_C_GROUP_TITLE,
                COL_C_STREAM_URL
            ),
            null,
            null,
            null,
            null,
            "$COL_C_CHANNEL_NUMBER ASC, $COL_C_PLAYLIST_NAME ASC"
        )
        cursor.use { c ->
            readFavoriteChannelsFromCursor(c, list)
        }
        return list
    }

    fun toggleFavorite(channelId: String): Boolean = toggleFavoriteWithLogo(channelId).isFavorite

    /**
     * Toggles favorite state and returns both the new boolean state and the channel's logo URL
     * so callers can load & cache the logo exclusively when added to Favorites (and evict on removal).
     */
    fun toggleFavoriteWithLogo(channelId: String): FavoriteToggleResult {
        ensureLegacyChannelsMigrated()
        val db = writableDatabase
        var existingLogo: String? = null
        var wasFavorite = false

        val favCursor = db.query(
            TABLE_FAVORITE_CHANNELS,
            arrayOf(COL_C_LOGO_URL),
            "$COL_C_ID = ?",
            arrayOf(channelId),
            null,
            null,
            null,
            "1"
        )
        favCursor.use {
            if (it.moveToFirst()) {
                wasFavorite = true
                existingLogo = it.getString(0)
            }
        }

        val newState = !wasFavorite
        if (newState) {
            val fullChannel = playlistCache.getChannelByIdFull(channelId)
            existingLogo = fullChannel?.logoUrl
            if (fullChannel != null) {
                db.beginTransaction()
                try {
                    insertFavoriteChannelLocked(db, fullChannel.copy(isFavorite = true))
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        } else {
            db.delete(TABLE_FAVORITE_CHANNELS, "$COL_C_ID = ?", arrayOf(channelId))
        }

        playlistCache.setFavoriteInCache(channelId, newState)
        return FavoriteToggleResult(newState, existingLogo)
    }

    fun setFavorite(channelId: String, isFavorite: Boolean) {
        ensureLegacyChannelsMigrated()
        val db = writableDatabase
        if (isFavorite) {
            val fullChannel = playlistCache.getChannelByIdFull(channelId)
            if (fullChannel != null) {
                insertFavoriteChannelLocked(db, fullChannel.copy(isFavorite = true))
            }
        } else {
            db.delete(TABLE_FAVORITE_CHANNELS, "$COL_C_ID = ?", arrayOf(channelId))
        }
        playlistCache.setFavoriteInCache(channelId, isFavorite)
    }

    private fun insertFavoriteChannelLocked(db: SQLiteDatabase, channel: Channel) {
        val cv = ContentValues().apply {
            put(COL_C_ID, channel.id)
            put(COL_C_PLAYLIST_ID, channel.playlistId)
            put(COL_C_PLAYLIST_NAME, channel.playlistName)
            put(COL_C_CHANNEL_NUMBER, channel.sortOrder)
            put(COL_C_NAME, channel.name)
            if (channel.logoUrl != null) put(COL_C_LOGO_URL, channel.logoUrl) else putNull(COL_C_LOGO_URL)
            put(COL_C_GROUP_TITLE, channel.groupTitle)
            put(COL_C_STREAM_URL, channel.streamUrl)
            put(COL_C_CREATED_AT, System.currentTimeMillis())
        }
        db.insertWithOnConflict(TABLE_FAVORITE_CHANNELS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun getFavoriteChannelIdsLocked(db: SQLiteDatabase): Set<String> {
        val ids = HashSet<String>()
        val cursor = db.query(
            TABLE_FAVORITE_CHANNELS,
            arrayOf(COL_C_ID),
            null,
            null,
            null,
            null,
            null
        )
        cursor.use {
            while (it.moveToNext()) {
                ids.add(it.getString(0))
            }
        }
        return ids
    }

    fun buildFavoriteCategoryId(playlistId: String, categoryName: String, isAllChannels: Boolean): String {
        return if (isAllChannels) "${playlistId}::__ALL__" else "${playlistId}::$categoryName"
    }

    fun toggleFavoriteCategory(
        playlistId: String,
        playlistName: String,
        categoryName: String,
        isAllChannels: Boolean,
        channelCount: Int
    ): Boolean {
        val id = buildFavoriteCategoryId(playlistId, categoryName, isAllChannels)
        val db = writableDatabase
        var isNowFavorite = false
        db.beginTransaction()
        try {
            val cursor = db.query(
                TABLE_FAVORITE_CATEGORIES,
                arrayOf(COL_FC_ID),
                "$COL_FC_ID = ?",
                arrayOf(id),
                null,
                null,
                null
            )
            val exists = cursor.use { it.moveToFirst() }
            if (exists) {
                db.delete(TABLE_FAVORITE_CATEGORIES, "$COL_FC_ID = ?", arrayOf(id))
                isNowFavorite = false
            } else {
                val cv = ContentValues().apply {
                    put(COL_FC_ID, id)
                    put(COL_FC_PLAYLIST_ID, playlistId)
                    put(COL_FC_PLAYLIST_NAME, playlistName)
                    put(COL_FC_CATEGORY_NAME, if (isAllChannels) "" else categoryName)
                    put(COL_FC_IS_ALL_CHANNELS, if (isAllChannels) 1 else 0)
                    put(COL_FC_CHANNEL_COUNT, channelCount)
                    put(COL_FC_CREATED_AT, System.currentTimeMillis())
                }
                db.insertWithOnConflict(TABLE_FAVORITE_CATEGORIES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                isNowFavorite = true
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return isNowFavorite
    }

    fun removeFavoriteCategory(favoriteCategoryId: String) {
        val db = writableDatabase
        db.delete(TABLE_FAVORITE_CATEGORIES, "$COL_FC_ID = ?", arrayOf(favoriteCategoryId))
    }

    fun getFavoriteCategoryIds(playlistId: String): Set<String> {
        val ids = HashSet<String>()
        val db = readableDatabase
        val cursor = db.query(
            TABLE_FAVORITE_CATEGORIES,
            arrayOf(COL_FC_ID),
            "$COL_FC_PLAYLIST_ID = ?",
            arrayOf(playlistId),
            null,
            null,
            null
        )
        cursor.use {
            while (it.moveToNext()) {
                ids.add(it.getString(0))
            }
        }
        return ids
    }

    fun getFavoriteCategories(): List<FavoriteCategory> {
        val list = mutableListOf<FavoriteCategory>()
        val db = readableDatabase
        val cursor = db.query(
            TABLE_FAVORITE_CATEGORIES,
            null,
            null,
            null,
            null,
            null,
            "$COL_FC_CREATED_AT DESC"
        )
        cursor.use {
            val idIdx = it.getColumnIndexOrThrow(COL_FC_ID)
            val pIdIdx = it.getColumnIndexOrThrow(COL_FC_PLAYLIST_ID)
            val pNameIdx = it.getColumnIndexOrThrow(COL_FC_PLAYLIST_NAME)
            val catIdx = it.getColumnIndexOrThrow(COL_FC_CATEGORY_NAME)
            val allIdx = it.getColumnIndexOrThrow(COL_FC_IS_ALL_CHANNELS)
            val countIdx = it.getColumnIndexOrThrow(COL_FC_CHANNEL_COUNT)
            val timeIdx = it.getColumnIndexOrThrow(COL_FC_CREATED_AT)

            while (it.moveToNext()) {
                list.add(
                    FavoriteCategory(
                        id = it.getString(idIdx),
                        playlistId = it.getString(pIdIdx),
                        playlistName = it.getString(pNameIdx),
                        categoryName = it.getString(catIdx),
                        isAllChannels = it.getInt(allIdx) == 1,
                        channelCount = it.getInt(countIdx),
                        createdAt = it.getLong(timeIdx)
                    )
                )
            }
        }
        return list
    }

    private fun readFavoriteChannelsFromCursor(cursor: Cursor, outList: MutableList<Channel>) {
        val idIdx = cursor.getColumnIndexOrThrow(COL_C_ID)
        val pIdIdx = cursor.getColumnIndexOrThrow(COL_C_PLAYLIST_ID)
        val pNameIdx = cursor.getColumnIndexOrThrow(COL_C_PLAYLIST_NAME)
        val orderIdx = cursor.getColumnIndexOrThrow(COL_C_CHANNEL_NUMBER)
        val nameIdx = cursor.getColumnIndexOrThrow(COL_C_NAME)
        val logoIdx = cursor.getColumnIndexOrThrow(COL_C_LOGO_URL)
        val groupIdx = cursor.getColumnIndexOrThrow(COL_C_GROUP_TITLE)
        val urlIdx = cursor.getColumnIndexOrThrow(COL_C_STREAM_URL)

        while (cursor.moveToNext()) {
            outList.add(
                Channel(
                    id = cursor.getString(idIdx),
                    playlistId = cursor.getString(pIdIdx),
                    playlistName = cursor.getString(pNameIdx),
                    name = cursor.getString(nameIdx),
                    logoUrl = cursor.getString(logoIdx),
                    groupTitle = cursor.getString(groupIdx),
                    streamUrl = cursor.getString(urlIdx),
                    isFavorite = true,
                    sortOrder = cursor.getLong(orderIdx)
                )
            )
        }
    }

    // ==========================================
    // STALKER PORTALS & STALKER FAVORITES
    // ==========================================

    fun insertStalkerPortal(portal: StalkerPortal) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put("id", portal.id)
            put("name", portal.name)
            put("portal_url", portal.portalUrl)
            if (portal.endpointUrl != null) put("endpoint_url", portal.endpointUrl) else putNull("endpoint_url")
            put("mac_address", portal.macAddress)
            put("serial_number", portal.serialNumber)
            put("device_id", portal.deviceId)
            if (portal.lastToken != null) put("last_token", portal.lastToken) else putNull("last_token")
            put("created_at", portal.createdAt)
        }
        db.insertWithOnConflict(TABLE_STALKER_PORTALS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun updateStalkerPortalSession(portalId: String, endpointUrl: String?, token: String?) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            if (!endpointUrl.isNullOrBlank()) put("endpoint_url", endpointUrl)
            if (token != null) put("last_token", token)
        }
        if (cv.size() > 0) {
            db.update(TABLE_STALKER_PORTALS, cv, "id = ?", arrayOf(portalId))
        }
    }

    fun renameStalkerPortal(portalId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val cv = ContentValues().apply { put("name", trimmed) }
            db.update(TABLE_STALKER_PORTALS, cv, "id = ?", arrayOf(portalId))
            val cvFav = ContentValues().apply { put("portal_name", trimmed) }
            db.update(TABLE_STALKER_FAVORITES, cvFav, "portal_id = ?", arrayOf(portalId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteStalkerPortal(portalId: String): List<String> {
        val removedLogos = mutableListOf<String>()
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val cursor = db.query(
                TABLE_STALKER_FAVORITES,
                arrayOf("logo_url"),
                "portal_id = ? AND logo_url IS NOT NULL",
                arrayOf(portalId),
                null,
                null,
                null
            )
            cursor.use {
                while (it.moveToNext()) {
                    it.getString(0)?.takeIf { u -> u.isNotBlank() }?.let { u -> removedLogos.add(u) }
                }
            }
            db.delete(TABLE_STALKER_FAVORITES, "portal_id = ?", arrayOf(portalId))
            db.delete(TABLE_STALKER_PORTALS, "id = ?", arrayOf(portalId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        playlistCache.clearStalkerPortalCache(portalId)
        return removedLogos
    }

    fun getStalkerPortals(): List<StalkerPortal> {
        val list = mutableListOf<StalkerPortal>()
        val db = readableDatabase
        val cursor = db.query(
            TABLE_STALKER_PORTALS,
            null,
            null,
            null,
            null,
            null,
            "created_at DESC"
        )
        cursor.use {
            while (it.moveToNext()) {
                list.add(readStalkerPortal(it))
            }
        }
        return list
    }

    fun getStalkerPortalById(portalId: String): StalkerPortal? {
        val db = readableDatabase
        val cursor = db.query(
            TABLE_STALKER_PORTALS,
            null,
            "id = ?",
            arrayOf(portalId),
            null,
            null,
            null,
            "1"
        )
        return cursor.use {
            if (it.moveToFirst()) readStalkerPortal(it) else null
        }
    }

    private fun readStalkerPortal(c: Cursor): StalkerPortal {
        return StalkerPortal(
            id = c.getString(c.getColumnIndexOrThrow("id")),
            name = c.getString(c.getColumnIndexOrThrow("name")),
            portalUrl = c.getString(c.getColumnIndexOrThrow("portal_url")),
            endpointUrl = c.getString(c.getColumnIndexOrThrow("endpoint_url")),
            macAddress = c.getString(c.getColumnIndexOrThrow("mac_address")),
            serialNumber = c.getString(c.getColumnIndexOrThrow("serial_number")),
            deviceId = c.getString(c.getColumnIndexOrThrow("device_id")),
            lastToken = c.getString(c.getColumnIndexOrThrow("last_token")),
            createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
        )
    }

    fun buildStalkerFavoriteId(
        portalId: String,
        mediaType: StalkerMediaType,
        itemKind: StalkerItemKind,
        itemId: String
    ): String = "stk::${portalId}::${mediaType.name}::${itemKind.name}::$itemId"

    fun toggleStalkerFavorite(
        portal: StalkerPortal,
        mediaType: StalkerMediaType,
        itemKind: StalkerItemKind,
        itemId: String,
        categoryId: String,
        parentId: String,
        name: String,
        cmd: String,
        parentCmd: String,
        seriesNumber: Int,
        logoUrl: String?
    ): FavoriteToggleResult {
        val favId = buildStalkerFavoriteId(portal.id, mediaType, itemKind, itemId)
        val db = writableDatabase
        var wasFav = false
        var existingLogo: String? = logoUrl

        val cursor = db.query(
            TABLE_STALKER_FAVORITES,
            arrayOf("logo_url"),
            "id = ?",
            arrayOf(favId),
            null,
            null,
            null,
            "1"
        )
        cursor.use {
            if (it.moveToFirst()) {
                wasFav = true
                existingLogo = it.getString(0) ?: logoUrl
            }
        }

        val nowFav = !wasFav
        if (nowFav) {
            val cv = ContentValues().apply {
                put("id", favId)
                put("portal_id", portal.id)
                put("portal_name", portal.name)
                put("media_type", mediaType.name)
                put("item_kind", itemKind.name)
                put("item_id", itemId)
                put("category_id", categoryId)
                put("parent_id", parentId)
                put("name", name)
                put("cmd", cmd)
                put("parent_cmd", parentCmd)
                put("series_number", seriesNumber)
                if (!logoUrl.isNullOrBlank()) put("logo_url", logoUrl) else putNull("logo_url")
                put("created_at", System.currentTimeMillis())
            }
            db.insertWithOnConflict(TABLE_STALKER_FAVORITES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        } else {
            db.delete(TABLE_STALKER_FAVORITES, "id = ?", arrayOf(favId))
        }
        return FavoriteToggleResult(nowFav, existingLogo)
    }

    fun removeStalkerFavorite(favoriteId: String): String? {
        val db = writableDatabase
        var logo: String? = null
        val cursor = db.query(
            TABLE_STALKER_FAVORITES,
            arrayOf("logo_url"),
            "id = ?",
            arrayOf(favoriteId),
            null,
            null,
            null,
            "1"
        )
        cursor.use {
            if (it.moveToFirst()) {
                logo = it.getString(0)
            }
        }
        db.delete(TABLE_STALKER_FAVORITES, "id = ?", arrayOf(favoriteId))
        return logo
    }

    fun getStalkerFavoriteIds(portalId: String): Set<String> {
        val ids = HashSet<String>()
        val db = readableDatabase
        val cursor = db.query(
            TABLE_STALKER_FAVORITES,
            arrayOf("id"),
            "portal_id = ?",
            arrayOf(portalId),
            null,
            null,
            null
        )
        cursor.use {
            while (it.moveToNext()) {
                ids.add(it.getString(0))
            }
        }
        return ids
    }

    fun getStalkerFavorites(): List<StalkerFavorite> {
        val list = mutableListOf<StalkerFavorite>()
        val db = readableDatabase
        val cursor = db.query(
            TABLE_STALKER_FAVORITES,
            null,
            null,
            null,
            null,
            null,
            "created_at DESC"
        )
        cursor.use {
            val idIdx = it.getColumnIndexOrThrow("id")
            val pIdIdx = it.getColumnIndexOrThrow("portal_id")
            val pNameIdx = it.getColumnIndexOrThrow("portal_name")
            val mtIdx = it.getColumnIndexOrThrow("media_type")
            val kindIdx = it.getColumnIndexOrThrow("item_kind")
            val itemIdIdx = it.getColumnIndexOrThrow("item_id")
            val catIdx = it.getColumnIndexOrThrow("category_id")
            val parentIdx = it.getColumnIndexOrThrow("parent_id")
            val nameIdx = it.getColumnIndexOrThrow("name")
            val cmdIdx = it.getColumnIndexOrThrow("cmd")
            val pCmdIdx = it.getColumnIndexOrThrow("parent_cmd")
            val serIdx = it.getColumnIndexOrThrow("series_number")
            val logoIdx = it.getColumnIndexOrThrow("logo_url")
            val timeIdx = it.getColumnIndexOrThrow("created_at")

            while (it.moveToNext()) {
                val mt = try {
                    StalkerMediaType.valueOf(it.getString(mtIdx))
                } catch (_: Exception) {
                    StalkerMediaType.ITV
                }
                val kind = try {
                    StalkerItemKind.valueOf(it.getString(kindIdx))
                } catch (_: Exception) {
                    StalkerItemKind.CHANNEL
                }
                list.add(
                    StalkerFavorite(
                        id = it.getString(idIdx),
                        portalId = it.getString(pIdIdx),
                        portalName = it.getString(pNameIdx),
                        mediaType = mt,
                        itemKind = kind,
                        itemId = it.getString(itemIdIdx),
                        categoryId = it.getString(catIdx),
                        parentId = it.getString(parentIdx),
                        name = it.getString(nameIdx),
                        cmd = it.getString(cmdIdx),
                        parentCmd = it.getString(pCmdIdx),
                        seriesNumber = it.getInt(serIdx),
                        logoUrl = it.getString(logoIdx),
                        createdAt = it.getLong(timeIdx)
                    )
                )
            }
        }
        return list
    }
}
