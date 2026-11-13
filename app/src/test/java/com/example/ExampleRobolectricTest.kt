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
                channelNumber = i,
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
        assertEquals(1, page1.first().channelNumber)
        assertEquals(61, page2.first().channelNumber)
    }
}
