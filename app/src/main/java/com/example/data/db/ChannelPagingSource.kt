package com.example.data.db

import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.example.data.model.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Memory-efficient Paging 3 source backed by WAL-enabled SQLite.
 * Only holds active window pages in memory, keeping RAM flat even on 40,000+ channel playlists.
 */
class ChannelPagingSource(
    private val db: ZenDatabaseHelper,
    private val playlistId: String,
    private val category: String?,
    private val searchQuery: String?
) : PagingSource<Int, Channel>() {

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Channel> {
        val offset = params.key ?: 0
        val loadSize = params.loadSize

        return try {
            val items = withContext(Dispatchers.IO) {
                db.getChannelsPage(
                    playlistId = playlistId,
                    category = category,
                    searchQuery = searchQuery,
                    limit = loadSize,
                    offset = offset
                )
            }

            val prevKey = if (offset > 0) maxOf(0, offset - loadSize) else null
            val nextKey = if (items.size < loadSize) null else offset + items.size

            LoadResult.Page(
                data = items,
                prevKey = prevKey,
                nextKey = nextKey
            )
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Int, Channel>): Int? {
        val anchor = state.anchorPosition ?: return null
        val page = state.closestPageToPosition(anchor) ?: return null
        return page.prevKey?.plus(state.config.pageSize)
            ?: page.nextKey?.minus(state.config.pageSize)
    }
}
