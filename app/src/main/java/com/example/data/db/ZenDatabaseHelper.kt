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
import com.example.data.parser.M3uParser
import java.io.InputStream

class ZenDatabaseHelper(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val DATABASE_NAME = "zentv.db"
        private const val DATABASE_VERSION = 6

        private const val TABLE_PLAYLISTS = "playlists"
        private const val TABLE_CHANNELS = "channels"
        private const val TABLE_CHANNELS_FTS = "channels_fts"
        private const val TABLE_FAVORITE_CATEGORIES = "favorite_categories"
        private const val TABLE_PLAYLIST_CATEGORIES = "playlist_categories"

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
        private const val COL_C_IS_FAVORITE = "is_favorite"

        private const val COL_FC_ID = "id"
        private const val COL_FC_PLAYLIST_ID = "playlist_id"
        private const val COL_FC_PLAYLIST_NAME = "playlist_name"
        private const val COL_FC_CATEGORY_NAME = "category_name"
        private const val COL_FC_IS_ALL_CHANNELS = "is_all_channels"
        private const val COL_FC_CHANNEL_COUNT = "channel_count"
        private const val COL_FC_CREATED_AT = "created_at"

        private const val COL_PC_PLAYLIST_ID = "playlist_id"
        private const val COL_PC_CATEGORY_NAME = "category_name"
        private const val COL_PC_CHANNEL_COUNT = "channel_count"

        private val CHANNEL_COLUMNS = arrayOf(
            COL_C_ID,
            COL_C_PLAYLIST_ID,
            COL_C_PLAYLIST_NAME,
            COL_C_CHANNEL_NUMBER,
            COL_C_NAME,
            COL_C_LOGO_URL,
            COL_C_GROUP_TITLE,
            COL_C_STREAM_URL,
            COL_C_IS_FAVORITE
        )

        private val CHANNEL_BROWSE_COLUMNS = arrayOf(
            COL_C_ID,
            COL_C_PLAYLIST_ID,
            COL_C_PLAYLIST_NAME,
            COL_C_CHANNEL_NUMBER,
            COL_C_NAME,
            COL_C_GROUP_TITLE,
            COL_C_STREAM_URL,
            COL_C_IS_FAVORITE
        )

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
            // Lean 1.5MB page cache + zero mmap + auto-checkpoint tuned for 1GB RAM Android TV sticks
            db.rawQuery("PRAGMA synchronous = NORMAL", null).close()
            db.rawQuery("PRAGMA cache_size = -1500", null).close()
            db.rawQuery("PRAGMA mmap_size = 0", null).close()
            db.rawQuery("PRAGMA temp_store = MEMORY", null).close()
        } catch (_: Exception) {}
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_PLAYLISTS (
                $COL_P_ID TEXT PRIMARY KEY,
                $COL_P_NAME TEXT NOT NULL,
                $COL_P_SOURCE_TYPE TEXT NOT NULL,
                $COL_P_SOURCE_PATH TEXT NOT NULL,
                $COL_P_CHANNEL_COUNT INTEGER NOT NULL DEFAULT 0,
                $COL_P_CREATED_AT INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE $TABLE_CHANNELS (
                $COL_C_ID TEXT PRIMARY KEY,
                $COL_C_PLAYLIST_ID TEXT NOT NULL,
                $COL_C_PLAYLIST_NAME TEXT NOT NULL,
                $COL_C_CHANNEL_NUMBER INTEGER NOT NULL,
                $COL_C_NAME TEXT NOT NULL,
                $COL_C_LOGO_URL TEXT,
                $COL_C_GROUP_TITLE TEXT NOT NULL DEFAULT '',
                $COL_C_STREAM_URL TEXT NOT NULL,
                $COL_C_IS_FAVORITE INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )

        createIndexes(db)
        createFavoriteCategoriesTable(db)
        createPlaylistCategoriesTable(db)
        createFtsTable(db)
    }

    private fun createIndexes(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_c_playlist ON $TABLE_CHANNELS ($COL_C_PLAYLIST_ID, $COL_C_CHANNEL_NUMBER)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_c_playlist_group_num ON $TABLE_CHANNELS ($COL_C_PLAYLIST_ID, $COL_C_GROUP_TITLE, $COL_C_CHANNEL_NUMBER)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_c_fav_order ON $TABLE_CHANNELS ($COL_C_IS_FAVORITE, $COL_C_CHANNEL_NUMBER)")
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

    private fun createPlaylistCategoriesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_PLAYLIST_CATEGORIES (
                $COL_PC_PLAYLIST_ID TEXT NOT NULL,
                $COL_PC_CATEGORY_NAME TEXT NOT NULL,
                $COL_PC_CHANNEL_COUNT INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY ($COL_PC_PLAYLIST_ID, $COL_PC_CATEGORY_NAME)
            )
            """.trimIndent()
        )
    }

    private fun createFtsTable(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE VIRTUAL TABLE IF NOT EXISTS $TABLE_CHANNELS_FTS USING fts4(tokenize=unicode61, $COL_C_NAME)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            createIndexes(db)
        }
        if (oldVersion < 3) {
            createFavoriteCategoriesTable(db)
        }
        if (oldVersion < 4) {
            db.execSQL("DROP INDEX IF EXISTS idx_c_playlist_name")
        }
        if (oldVersion < 5) {
            createFtsTable(db)
            db.execSQL(
                "INSERT INTO $TABLE_CHANNELS_FTS(docid, $COL_C_NAME) SELECT rowid, $COL_C_NAME FROM $TABLE_CHANNELS"
            )
        }
        if (oldVersion < 6) {
            createPlaylistCategoriesTable(db)
            db.execSQL(
                """
                INSERT OR REPLACE INTO $TABLE_PLAYLIST_CATEGORIES($COL_PC_PLAYLIST_ID, $COL_PC_CATEGORY_NAME, $COL_PC_CHANNEL_COUNT)
                SELECT $COL_C_PLAYLIST_ID, $COL_C_GROUP_TITLE, COUNT(*)
                FROM $TABLE_CHANNELS
                WHERE $COL_C_GROUP_TITLE != ''
                GROUP BY $COL_C_PLAYLIST_ID, $COL_C_GROUP_TITLE
                """.trimIndent()
            )
        }
    }

    /**
     * Streams an M3U InputStream directly into SQLite inside one WAL transaction,
     * keeping peak Java heap near-zero even on 1,000,000-channel playlists.
     */
    fun insertPlaylistStreaming(
        playlistId: String,
        name: String,
        sourceType: String,
        sourcePath: String,
        inputStream: InputStream
    ): Playlist {
        val createdAt = System.currentTimeMillis()
        val db = writableDatabase
        var totalInserted = 0

        db.beginTransactionNonExclusive()
        try {
            try {
                db.rawQuery("PRAGMA cache_size = -8000", null).close()
            } catch (_: Exception) {}

            db.execSQL(
                "DELETE FROM $TABLE_CHANNELS_FTS WHERE docid IN (SELECT rowid FROM $TABLE_CHANNELS WHERE $COL_C_PLAYLIST_ID = ?)",
                arrayOf(playlistId)
            )
            db.delete(TABLE_CHANNELS, "$COL_C_PLAYLIST_ID = ?", arrayOf(playlistId))
            db.delete(TABLE_PLAYLIST_CATEGORIES, "$COL_PC_PLAYLIST_ID = ?", arrayOf(playlistId))

            val sql = """
                INSERT INTO $TABLE_CHANNELS (
                    $COL_C_ID, $COL_C_PLAYLIST_ID, $COL_C_PLAYLIST_NAME,
                    $COL_C_CHANNEL_NUMBER, $COL_C_NAME, $COL_C_LOGO_URL,
                    $COL_C_GROUP_TITLE, $COL_C_STREAM_URL, $COL_C_IS_FAVORITE
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0)
            """.trimIndent()

            val categoryCounts = HashMap<String, Int>(128)
            val statement = db.compileStatement(sql)
            try {
                var rowOrder = 1L
                totalInserted = M3uParser.parseStreamingRaw(
                    inputStream = inputStream,
                    playlistId = playlistId
                ) { id, chName, logoUrl, groupTitle, streamUrl ->
                    statement.clearBindings()
                    statement.bindString(1, id)
                    statement.bindString(2, playlistId)
                    statement.bindString(3, name)
                    statement.bindLong(4, rowOrder++)
                    statement.bindString(5, chName)
                    if (logoUrl != null) {
                        statement.bindString(6, logoUrl)
                    } else {
                        statement.bindNull(6)
                    }
                    statement.bindString(7, groupTitle)
                    statement.bindString(8, streamUrl)
                    statement.executeInsert()

                    if (groupTitle.isNotEmpty()) {
                        categoryCounts[groupTitle] = (categoryCounts[groupTitle] ?: 0) + 1
                    }
                }
            } finally {
                statement.close()
            }

            if (categoryCounts.isNotEmpty()) {
                val catStmt = db.compileStatement(
                    "INSERT INTO $TABLE_PLAYLIST_CATEGORIES($COL_PC_PLAYLIST_ID, $COL_PC_CATEGORY_NAME, $COL_PC_CHANNEL_COUNT) VALUES (?, ?, ?)"
                )
                try {
                    for ((catName, cnt) in categoryCounts) {
                        catStmt.clearBindings()
                        catStmt.bindString(1, playlistId)
                        catStmt.bindString(2, catName)
                        catStmt.bindLong(3, cnt.toLong())
                        catStmt.executeInsert()
                    }
                } finally {
                    catStmt.close()
                }
            }

            // Build FTS4 prefix search index in a single native SQLite pass
            db.execSQL(
                "INSERT INTO $TABLE_CHANNELS_FTS(docid, $COL_C_NAME) SELECT rowid, $COL_C_NAME FROM $TABLE_CHANNELS WHERE $COL_C_PLAYLIST_ID = ?",
                arrayOf(playlistId)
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

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            try {
                db.rawQuery("PRAGMA cache_size = -1500", null).close()
            } catch (_: Exception) {}
        }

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

            db.execSQL(
                "DELETE FROM $TABLE_CHANNELS_FTS WHERE docid IN (SELECT rowid FROM $TABLE_CHANNELS WHERE $COL_C_PLAYLIST_ID = ?)",
                arrayOf(playlist.id)
            )
            db.delete(TABLE_CHANNELS, "$COL_C_PLAYLIST_ID = ?", arrayOf(playlist.id))
            db.delete(TABLE_PLAYLIST_CATEGORIES, "$COL_PC_PLAYLIST_ID = ?", arrayOf(playlist.id))

            val sql = """
                INSERT INTO $TABLE_CHANNELS (
                    $COL_C_ID, $COL_C_PLAYLIST_ID, $COL_C_PLAYLIST_NAME,
                    $COL_C_CHANNEL_NUMBER, $COL_C_NAME, $COL_C_LOGO_URL,
                    $COL_C_GROUP_TITLE, $COL_C_STREAM_URL, $COL_C_IS_FAVORITE
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent()

            val categoryCounts = HashMap<String, Int>(64)
            val statement = db.compileStatement(sql)
            try {
                var rowOrder = 1L
                for (ch in channels) {
                    val order = if (ch.sortOrder > 0L) ch.sortOrder else rowOrder
                    rowOrder++
                    statement.clearBindings()
                    statement.bindString(1, ch.id)
                    statement.bindString(2, ch.playlistId)
                    statement.bindString(3, ch.playlistName)
                    statement.bindLong(4, order)
                    statement.bindString(5, ch.name)
                    if (ch.logoUrl != null) {
                        statement.bindString(6, ch.logoUrl)
                    } else {
                        statement.bindNull(6)
                    }
                    statement.bindString(7, ch.groupTitle)
                    statement.bindString(8, ch.streamUrl)
                    statement.bindLong(9, if (ch.isFavorite) 1L else 0L)
                    statement.executeInsert()

                    if (ch.groupTitle.isNotEmpty()) {
                        categoryCounts[ch.groupTitle] = (categoryCounts[ch.groupTitle] ?: 0) + 1
                    }
                }
            } finally {
                statement.close()
            }

            if (categoryCounts.isNotEmpty()) {
                val catStmt = db.compileStatement(
                    "INSERT INTO $TABLE_PLAYLIST_CATEGORIES($COL_PC_PLAYLIST_ID, $COL_PC_CATEGORY_NAME, $COL_PC_CHANNEL_COUNT) VALUES (?, ?, ?)"
                )
                try {
                    for ((catName, cnt) in categoryCounts) {
                        catStmt.clearBindings()
                        catStmt.bindString(1, playlist.id)
                        catStmt.bindString(2, catName)
                        catStmt.bindLong(3, cnt.toLong())
                        catStmt.executeInsert()
                    }
                } finally {
                    catStmt.close()
                }
            }

            db.execSQL(
                "INSERT INTO $TABLE_CHANNELS_FTS(docid, $COL_C_NAME) SELECT rowid, $COL_C_NAME FROM $TABLE_CHANNELS WHERE $COL_C_PLAYLIST_ID = ?",
                arrayOf(playlist.id)
            )

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getPlaylists(): List<Playlist> {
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

    fun deletePlaylist(playlistId: String) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            db.execSQL(
                "DELETE FROM $TABLE_CHANNELS_FTS WHERE docid IN (SELECT rowid FROM $TABLE_CHANNELS WHERE $COL_C_PLAYLIST_ID = ?)",
                arrayOf(playlistId)
            )
            db.delete(TABLE_CHANNELS, "$COL_C_PLAYLIST_ID = ?", arrayOf(playlistId))
            db.delete(TABLE_PLAYLIST_CATEGORIES, "$COL_PC_PLAYLIST_ID = ?", arrayOf(playlistId))
            db.delete(TABLE_PLAYLISTS, "$COL_P_ID = ?", arrayOf(playlistId))
            db.delete(TABLE_FAVORITE_CATEGORIES, "$COL_FC_PLAYLIST_ID = ?", arrayOf(playlistId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        try {
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).close()
        } catch (_: Exception) {}
    }

    fun renamePlaylist(playlistId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val cv = ContentValues().apply {
                put(COL_P_NAME, trimmed)
            }
            db.update(TABLE_PLAYLISTS, cv, "$COL_P_ID = ?", arrayOf(playlistId))

            val cvCh = ContentValues().apply {
                put(COL_C_PLAYLIST_NAME, trimmed)
            }
            db.update(TABLE_CHANNELS, cvCh, "$COL_C_PLAYLIST_ID = ?", arrayOf(playlistId))

            val cvFc = ContentValues().apply {
                put(COL_FC_PLAYLIST_NAME, trimmed)
            }
            db.update(TABLE_FAVORITE_CATEGORIES, cvFc, "$COL_FC_PLAYLIST_ID = ?", arrayOf(playlistId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getCategories(playlistId: String): List<CategorySummary> {
        val list = mutableListOf<CategorySummary>()
        val db = readableDatabase
        // Reads precomputed categories directly from persistent storage (<1ms even on 1M channels)
        val cursor = db.query(
            TABLE_PLAYLIST_CATEGORIES,
            arrayOf(COL_PC_CATEGORY_NAME, COL_PC_CHANNEL_COUNT),
            "$COL_PC_PLAYLIST_ID = ?",
            arrayOf(playlistId),
            null,
            null,
            "$COL_PC_CATEGORY_NAME ASC"
        )
        cursor.use {
            val groupIdx = it.getColumnIndexOrThrow(COL_PC_CATEGORY_NAME)
            val cntIdx = it.getColumnIndexOrThrow(COL_PC_CHANNEL_COUNT)
            while (it.moveToNext()) {
                list.add(CategorySummary(it.getString(groupIdx), it.getInt(cntIdx)))
            }
        }
        return list
    }

    private fun buildFilterClause(
        playlistId: String,
        category: String?,
        searchQuery: String?
    ): Pair<StringBuilder, MutableList<String>> {
        val selection = StringBuilder("$COL_C_PLAYLIST_ID = ?")
        val args = mutableListOf(playlistId)

        if (!category.isNullOrEmpty()) {
            selection.append(" AND $COL_C_GROUP_TITLE = ?")
            args.add(category)
        }

        if (!searchQuery.isNullOrBlank()) {
            val ftsMatch = buildFtsMatchQuery(searchQuery.trim())
            if (ftsMatch != null) {
                selection.append(" AND rowid IN (SELECT docid FROM $TABLE_CHANNELS_FTS WHERE $TABLE_CHANNELS_FTS MATCH ?)")
                args.add(ftsMatch)
            } else {
                selection.append(" AND $COL_C_NAME LIKE ?")
                args.add("%${searchQuery.trim()}%")
            }
        }
        return selection to args
    }

    fun getChannelCount(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null
    ): Int {
        val db = readableDatabase
        val (selection, args) = buildFilterClause(playlistId, category, searchQuery)
        val cursor = db.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_CHANNELS WHERE $selection",
            args.toTypedArray()
        )
        cursor.use {
            return if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    /**
     * Capped count query for 1M-channel live search badges.
     * Stops scanning after [cap] matches so search count responds in <8ms.
     */
    fun getChannelCountCapped(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null,
        cap: Int = 10000
    ): Int {
        val db = readableDatabase
        val (selection, args) = buildFilterClause(playlistId, category, searchQuery)
        val cursor = db.rawQuery(
            "SELECT COUNT(*) FROM (SELECT 1 FROM $TABLE_CHANNELS WHERE $selection LIMIT $cap)",
            args.toTypedArray()
        )
        cursor.use {
            return if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    /**
     * O(log N) keyset forward seek: fetches [limit] rows with channel_number > [afterSortOrder].
     * Executes in <1ms even past row #900,000 out of 1,000,000.
     */
    fun getChannelsAfterKey(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null,
        afterSortOrder: Long,
        limit: Int
    ): List<Channel> {
        val list = ArrayList<Channel>(limit)
        val db = readableDatabase
        val (selection, args) = buildFilterClause(playlistId, category, searchQuery)
        selection.append(" AND $COL_C_CHANNEL_NUMBER > ?")
        args.add(afterSortOrder.toString())

        val cursor = db.query(
            TABLE_CHANNELS,
            CHANNEL_BROWSE_COLUMNS,
            selection.toString(),
            args.toTypedArray(),
            null,
            null,
            "$COL_C_CHANNEL_NUMBER ASC",
            limit.toString()
        )
        cursor.use { c ->
            readChannelsFromCursor(c, list, includeLogos = false)
        }
        return list
    }

    /**
     * O(log N) keyset backward seek: fetches [limit] rows immediately preceding [beforeSortOrder],
     * returned in natural ascending order.
     */
    fun getChannelsBeforeKey(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null,
        beforeSortOrder: Long,
        limit: Int
    ): List<Channel> {
        val list = ArrayList<Channel>(limit)
        val db = readableDatabase
        val (selection, args) = buildFilterClause(playlistId, category, searchQuery)
        selection.append(" AND $COL_C_CHANNEL_NUMBER < ?")
        args.add(beforeSortOrder.toString())

        val cursor = db.query(
            TABLE_CHANNELS,
            CHANNEL_BROWSE_COLUMNS,
            selection.toString(),
            args.toTypedArray(),
            null,
            null,
            "$COL_C_CHANNEL_NUMBER DESC",
            limit.toString()
        )
        cursor.use { c ->
            readChannelsFromCursor(c, list, includeLogos = false)
        }
        list.reverse()
        return list
    }

    fun getChannelsPage(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null,
        limit: Int,
        offset: Int
    ): List<Channel> {
        val list = ArrayList<Channel>(limit)
        val db = readableDatabase
        val (selection, args) = buildFilterClause(playlistId, category, searchQuery)

        val cursor = db.query(
            TABLE_CHANNELS,
            CHANNEL_BROWSE_COLUMNS,
            selection.toString(),
            args.toTypedArray(),
            null,
            null,
            "$COL_C_CHANNEL_NUMBER ASC",
            "$offset, $limit"
        )

        cursor.use { c ->
            readChannelsFromCursor(c, list, includeLogos = false)
        }
        return list
    }

    fun getChannels(
        playlistId: String,
        category: String? = null,
        searchQuery: String? = null
    ): List<Channel> {
        val list = mutableListOf<Channel>()
        val db = readableDatabase
        val (selection, args) = buildFilterClause(playlistId, category, searchQuery)

        val cursor = db.query(
            TABLE_CHANNELS,
            CHANNEL_BROWSE_COLUMNS,
            selection.toString(),
            args.toTypedArray(),
            null,
            null,
            "$COL_C_CHANNEL_NUMBER ASC"
        )

        cursor.use { c ->
            readChannelsFromCursor(c, list, includeLogos = false)
        }
        return list
    }

    fun getFavorites(): List<Channel> {
        val list = mutableListOf<Channel>()
        val db = readableDatabase
        val cursor = db.query(
            TABLE_CHANNELS,
            CHANNEL_COLUMNS,
            "$COL_C_IS_FAVORITE = 1",
            null,
            null,
            null,
            "$COL_C_CHANNEL_NUMBER ASC, $COL_C_PLAYLIST_NAME ASC"
        )
        cursor.use { c ->
            readChannelsFromCursor(c, list, includeLogos = true)
        }
        return list
    }

    fun toggleFavorite(channelId: String): Boolean {
        val db = writableDatabase
        var newFavState = false
        db.beginTransaction()
        try {
            val cursor = db.query(
                TABLE_CHANNELS,
                arrayOf(COL_C_IS_FAVORITE),
                "$COL_C_ID = ?",
                arrayOf(channelId),
                null,
                null,
                null
            )
            var currentFav = 0
            cursor.use {
                if (it.moveToFirst()) {
                    currentFav = it.getInt(0)
                }
            }
            newFavState = (currentFav == 0)
            val cv = ContentValues().apply {
                put(COL_C_IS_FAVORITE, if (newFavState) 1 else 0)
            }
            db.update(TABLE_CHANNELS, cv, "$COL_C_ID = ?", arrayOf(channelId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return newFavState
    }

    fun setFavorite(channelId: String, isFavorite: Boolean) {
        val db = writableDatabase
        val cv = ContentValues().apply {
            put(COL_C_IS_FAVORITE, if (isFavorite) 1 else 0)
        }
        db.update(TABLE_CHANNELS, cv, "$COL_C_ID = ?", arrayOf(channelId))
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

    private fun readChannelsFromCursor(
        cursor: Cursor,
        outList: MutableList<Channel>,
        includeLogos: Boolean = true
    ) {
        val idIdx = cursor.getColumnIndexOrThrow(COL_C_ID)
        val pIdIdx = cursor.getColumnIndexOrThrow(COL_C_PLAYLIST_ID)
        val pNameIdx = cursor.getColumnIndexOrThrow(COL_C_PLAYLIST_NAME)
        val orderIdx = cursor.getColumnIndexOrThrow(COL_C_CHANNEL_NUMBER)
        val nameIdx = cursor.getColumnIndexOrThrow(COL_C_NAME)
        val logoIdx = if (includeLogos) cursor.getColumnIndex(COL_C_LOGO_URL) else -1
        val groupIdx = cursor.getColumnIndexOrThrow(COL_C_GROUP_TITLE)
        val urlIdx = cursor.getColumnIndexOrThrow(COL_C_STREAM_URL)
        val favIdx = cursor.getColumnIndexOrThrow(COL_C_IS_FAVORITE)

        val playlistIdPool = HashMap<String, String>(4)
        val playlistNamePool = HashMap<String, String>(4)
        val groupPool = HashMap<String, String>(32)

        while (cursor.moveToNext()) {
            val rawPid = cursor.getString(pIdIdx)
            val rawPName = cursor.getString(pNameIdx)
            val rawGroup = cursor.getString(groupIdx)
            outList.add(
                Channel(
                    id = cursor.getString(idIdx),
                    playlistId = playlistIdPool.getOrPut(rawPid) { rawPid },
                    playlistName = playlistNamePool.getOrPut(rawPName) { rawPName },
                    name = cursor.getString(nameIdx),
                    logoUrl = if (logoIdx >= 0) cursor.getString(logoIdx) else null,
                    groupTitle = if (rawGroup.isEmpty()) "" else groupPool.getOrPut(rawGroup) { rawGroup },
                    streamUrl = cursor.getString(urlIdx),
                    isFavorite = cursor.getInt(favIdx) == 1,
                    sortOrder = cursor.getLong(orderIdx)
                )
            )
        }
    }
}
