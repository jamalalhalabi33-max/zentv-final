package com.example

import androidx.test.core.app.ApplicationProvider
import com.example.data.db.ZenDatabaseHelper
import com.example.data.model.Channel
import com.example.data.model.Playlist
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

    @Test
    fun `launch MainActivity`() {
        val activity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertNotNull(activity)
    }

    @Test
    fun `database paged query handles large channel set`() {
        val db = ZenDatabaseHelper.getInstance(ApplicationProvider.getApplicationContext())
        val playlistId = "test_large_pl"
        val channels = (1..500).map { i ->
            Channel(
                id = "${playlistId}_$i",
                playlistId = playlistId,
                playlistName = "Test Large",
                name = "Channel $i Ultra HD",
                logoUrl = "http://cdn.example.com/$i.png",
                groupTitle = if (i % 2 == 0) "Sports" else "",
                streamUrl = "http://stream.example.com/$i.ts"
            )
        }
        db.insertPlaylist(
            Playlist(playlistId, "Test Large", "URL", "http://example.com/pl.m3u", channels.size),
            channels
        )

        assertEquals(500, db.getChannelCount(playlistId, null, null))
        val page1 = db.getChannelsPage(playlistId, null, null, limit = 60, offset = 0)
        val page2 = db.getChannelsPage(playlistId, null, null, limit = 60, offset = 60)
        assertEquals(60, page1.size)
        assertEquals(60, page2.size)
        assertEquals("Channel 1 Ultra HD", page1.first().name)
        assertEquals("Channel 61 Ultra HD", page2.first().name)
    }

    @Test
    fun `streaming m3u import inserts batches accurately`() {
        val db = ZenDatabaseHelper.getInstance(ApplicationProvider.getApplicationContext())
        val sb = StringBuilder("#EXTM3U\n")
        for (i in 1..2500) {
            val grp = if (i % 2 == 0) "Movies" else "News"
            sb.append("#EXTINF:-1 tvg-logo=\"http://logo.example.com/$i.png\" group-title=\"$grp\",Channel $i\n")
            sb.append("http://stream.example.com/live/$i.m3u8\n")
        }
        val playlist = db.insertPlaylistStreaming(
            playlistId = "stream_test_pl",
            name = "Streaming 2500",
            sourceType = "FILE",
            sourcePath = "test.m3u",
            inputStream = sb.toString().byteInputStream()
        )
        assertEquals(2500, playlist.channelCount)
        assertEquals(2500, db.getChannelCount("stream_test_pl", null, null))
        assertEquals(1250, db.getChannelCount("stream_test_pl", "Movies", null))
        val firstPage = db.getChannelsPage("stream_test_pl", "Movies", null, limit = 30, offset = 0)
        assertEquals(30, firstPage.size)
        assertEquals("Movies", firstPage.first().groupTitle)
    }

    @Test
    fun `favorite categories toggle and cleanup on playlist delete`() {
        val db = ZenDatabaseHelper.getInstance(ApplicationProvider.getApplicationContext())
        val playlist = Playlist("fav_cat_pl", "My IPTV", "URL", "http://example.com/list.m3u", 100)
        db.insertPlaylist(playlist, emptyList())

        val added = db.toggleFavoriteCategory(
            playlistId = playlist.id,
            playlistName = playlist.name,
            categoryName = "Sports",
            isAllChannels = false,
            channelCount = 42
        )
        assertTrue(added)
        val favCategories = db.getFavoriteCategories()
        assertTrue(favCategories.any { it.playlistId == playlist.id && it.categoryName == "Sports" })
        val ids = db.getFavoriteCategoryIds(playlist.id)
        assertTrue(ids.contains(db.buildFavoriteCategoryId(playlist.id, "Sports", false)))

        db.renamePlaylist(playlist.id, "Renamed IPTV")
        assertEquals("Renamed IPTV", db.getFavoriteCategories().first { it.playlistId == playlist.id }.playlistName)

        val removed = db.toggleFavoriteCategory(
            playlistId = playlist.id,
            playlistName = "Renamed IPTV",
            categoryName = "Sports",
            isAllChannels = false,
            channelCount = 42
        )
        assertFalse(removed)
        assertTrue(db.getFavoriteCategoryIds(playlist.id).isEmpty())

        db.toggleFavoriteCategory(playlist.id, "Renamed IPTV", "", true, 100)
        db.deletePlaylist(playlist.id)
        assertTrue(db.getFavoriteCategoryIds(playlist.id).isEmpty())
    }
}
