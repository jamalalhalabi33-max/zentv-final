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
    fun `launch MainActivity starts on Favorites tab with search unfocused`() {
        val activity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertNotNull(activity)
        val favTab = activity.findViewById<android.view.View>(R.id.nav_tab_favorites)
        val playlistsTab = activity.findViewById<android.view.View>(R.id.nav_tab_playlists)
        val flipper = activity.findViewById<android.widget.ViewFlipper>(R.id.content_flipper)
        val searchInput = activity.findViewById<android.widget.EditText>(R.id.et_search_query)

        assertTrue("Favorites tab should be selected on launch", favTab.isSelected)
        assertFalse("Playlists tab should not be selected on launch", playlistsTab.isSelected)
        assertEquals("Content flipper should open on Favorites (index 1)", 1, flipper.displayedChild)
        assertFalse("Search bar must not steal initial focus", searchInput.isCursorVisible)
    }

    @Test
    fun `getPlaylistById retrieves exact playlist quickly`() {
        val db = ZenDatabaseHelper.getInstance(ApplicationProvider.getApplicationContext())
        val playlist = Playlist("lookup_pl", "Sports Pack", "URL", "http://example.com/s.m3u", 12)
        db.insertPlaylist(playlist, emptyList())
        val loaded = db.getPlaylistById("lookup_pl")
        assertNotNull(loaded)
        assertEquals("Sports Pack", loaded?.name)
        assertNull(db.getPlaylistById("does_not_exist"))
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

    @Test
    fun `fts4 search and keyset seek pagination work without offset scans`() {
        val db = ZenDatabaseHelper.getInstance(ApplicationProvider.getApplicationContext())
        val playlistId = "fts_keyset_pl"
        val channels = (1..400).map { i ->
            val label = when {
                i % 10 == 0 -> "|AR| BEIN SPORTS $i HD"
                i % 5 == 0 -> "CNN News $i"
                else -> "Entertainment $i"
            }
            Channel(
                id = "${playlistId}_$i",
                playlistId = playlistId,
                playlistName = "Big Test",
                name = label,
                logoUrl = null,
                groupTitle = if (i % 2 == 0) "Sports" else "General",
                streamUrl = "http://stream.example.com/$i.ts",
                sortOrder = i.toLong()
            )
        }
        db.insertPlaylist(
            Playlist(playlistId, "Big Test", "URL", "http://example.com/big.m3u", channels.size),
            channels
        )

        // O(log N) forward seek starting right before channel #250
        val forward = db.getChannelsAfterKey(playlistId, null, null, afterSortOrder = 249L, limit = 20)
        assertEquals(20, forward.size)
        assertEquals(250L, forward.first().sortOrder)
        assertEquals(269L, forward.last().sortOrder)

        // O(log N) backward seek immediately preceding channel #250
        val backward = db.getChannelsBeforeKey(playlistId, null, null, beforeSortOrder = 250L, limit = 20)
        assertEquals(20, backward.size)
        assertEquals(230L, backward.first().sortOrder)
        assertEquals(249L, backward.last().sortOrder)

        // FTS4 prefix query with special punctuation characters & capped count
        assertEquals("bein* sports*", ZenDatabaseHelper.buildFtsMatchQuery("|AR| BEIN-SPORTS")
            ?.replace("ar* ", ""))
        val matchedBein = db.getChannelsAfterKey(playlistId, null, "bein sport", afterSortOrder = 0L, limit = 25)
        assertEquals(25, matchedBein.size)
        assertTrue(matchedBein.all { it.name.contains("BEIN SPORTS") })

        val cappedCount = db.getChannelCountCapped(playlistId, null, "bein", cap = 15)
        assertEquals(15, cappedCount)
        val exactCount = db.getChannelCount(playlistId, null, "bein")
        assertEquals(40, exactCount)
    }

    @Test
    fun `search bar container propagates child focus state for dpad highlight`() {
        val activity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val searchContainer = activity.findViewById<android.widget.LinearLayout>(R.id.ll_rail_search)
        val searchInput = activity.findViewById<android.widget.EditText>(R.id.et_search_query)

        assertTrue(searchContainer.addStatesFromChildren())
        assertTrue(searchInput.isFocusable)
        assertFalse(searchInput.isFocusableInTouchMode)
    }

    @Test
    fun `cached playlist categories and logo-free channel browse vs favorite logos work`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = ZenDatabaseHelper.getInstance(context)
        val playlistId = "cached_cat_pl"
        val channels = listOf(
            Channel("${playlistId}_1", playlistId, "Cached", "Alpha TV", "http://cdn.example.com/a.png", "News", "http://stream/1", isFavorite = true, sortOrder = 1L),
            Channel("${playlistId}_2", playlistId, "Cached", "Beta TV", "http://cdn.example.com/b.png", "Sports", "http://stream/2", isFavorite = false, sortOrder = 2L),
            Channel("${playlistId}_3", playlistId, "Cached", "Gamma TV", "http://cdn.example.com/c.png", "Sports", "http://stream/3", isFavorite = false, sortOrder = 3L)
        )
        db.insertPlaylist(Playlist(playlistId, "Cached", "URL", "http://example.com/c.m3u", channels.size), channels)

        // Categories come directly from persistent playlist_categories storage cache
        val categories = db.getCategories(playlistId)
        assertEquals(2, categories.size)
        assertEquals("News", categories[0].name)
        assertEquals(1, categories[0].count)
        assertEquals("Sports", categories[1].name)
        assertEquals(2, categories[1].count)

        // Channel browse queries skip logo URLs for zero heap overhead
        val browsed = db.getChannelsAfterKey(playlistId, null, null, 0L, 10)
        assertEquals(3, browsed.size)
        assertTrue(browsed.all { it.logoUrl == null })

        // Favorites query retains logo URLs for showcase display
        val favs = db.getFavorites().filter { it.playlistId == playlistId }
        assertEquals(1, favs.size)
        assertEquals("http://cdn.example.com/a.png", favs.first().logoUrl)

        // Verify centered text-only browse card vs 2x logo Favorites showcase card
        val inflater = android.view.LayoutInflater.from(context)
        val browseCard = inflater.inflate(R.layout.item_channel_row, null)
        assertNull(browseCard.findViewById<android.view.View>(R.id.iv_channel_logo))
        assertNotNull(browseCard.findViewById<android.widget.TextView>(R.id.tv_channel_name))

        val favCard = inflater.inflate(R.layout.item_favorite_channel_card, null)
        assertNotNull(favCard.findViewById<android.widget.ImageView>(R.id.iv_channel_logo))
        val logoContainer = favCard.findViewById<android.view.View>(R.id.fl_logo_container)
        val expected108dp = (108 * context.resources.displayMetrics.density).toInt()
        assertEquals(expected108dp, logoContainer.layoutParams.width)
        assertEquals(expected108dp, logoContainer.layoutParams.height)
    }

    @Test
    fun `full playlist is cached in app cache dir and logos only resolve on favorite toggle`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = ZenDatabaseHelper.getInstance(context)
        val playlistId = "app_cache_pl"
        val ch = Channel(
            id = "${playlistId}_1",
            playlistId = playlistId,
            playlistName = "Cache Test",
            name = "Showcase HD",
            logoUrl = "http://cdn.example.com/showcase.png",
            groupTitle = "Movies",
            streamUrl = "http://stream/showcase.ts",
            isFavorite = false,
            sortOrder = 1L
        )
        db.insertPlaylist(Playlist(playlistId, "Cache Test", "URL", "http://example.com/p.m3u", 1), listOf(ch))

        val cacheDbFile = com.example.data.db.PlaylistCacheHelper.getCacheDbFile(context)
        assertEquals(context.cacheDir, cacheDbFile.parentFile)
        assertEquals("zentv_playlist_cache.db", cacheDbFile.name)
        val activeCacheFile = java.io.File(requireNotNull(db.playlistCache.databaseName))
        assertEquals("cache", activeCacheFile.parentFile?.name)
        assertEquals("zentv_playlist_cache.db", activeCacheFile.name)
        assertTrue(db.hasCachedPlaylist(playlistId))

        // Browse returns null logoUrl so logos never load in normal grids
        val browsed = db.getChannelsAfterKey(playlistId, null, null, 0L, 10)
        assertEquals(1, browsed.size)
        assertNull(browsed.first().logoUrl)

        // Adding to favorites resolves logoUrl so it can be cached exclusively for Favorites
        val added = db.toggleFavoriteWithLogo(ch.id)
        assertTrue(added.isFavorite)
        assertEquals("http://cdn.example.com/showcase.png", added.logoUrl)
        assertEquals(1, db.getFavorites().count { it.id == ch.id && it.logoUrl == "http://cdn.example.com/showcase.png" })

        // Removing from favorites removes it and yields logoUrl for cache eviction
        val removed = db.toggleFavoriteWithLogo(ch.id)
        assertFalse(removed.isFavorite)
        assertEquals("http://cdn.example.com/showcase.png", removed.logoUrl)
        assertTrue(db.getFavorites().none { it.id == ch.id })

        val favLogoDir = com.example.data.image.TvImageLoader.get(context).getFavoriteLogoCacheDir(context)
        assertTrue(favLogoDir.absolutePath.startsWith(context.cacheDir.absolutePath))
    }

    @Test
    fun `built in player option appears first in players tab and routes to PlayerActivity`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val settingsManager = com.example.data.settings.SettingsManager(context)
        val players = settingsManager.getInstalledVideoPlayers()

        assertTrue(players.size >= 2)
        val builtInOption = players.first()
        assertTrue(builtInOption.isBuiltIn)
        assertEquals(context.getString(R.string.player_built_in), builtInOption.label)
        assertEquals(com.example.data.settings.SettingsManager.PACKAGE_BUILT_IN, builtInOption.packageName)

        settingsManager.setPreferredPlayer(builtInOption)
        assertTrue(settingsManager.isBuiltInPlayerSelected())

        val intent = settingsManager.buildStreamIntent("http://stream.example.com/live.ts")
        assertNotNull(intent)
        assertEquals(com.example.player.PlayerActivity::class.java.name, intent?.component?.className)
        assertEquals("http://stream.example.com/live.ts", intent?.dataString)

        val defaultOption = players[1]
        assertTrue(defaultOption.isSystemDefault)
        settingsManager.setPreferredPlayer(defaultOption)
        assertFalse(settingsManager.isBuiltInPlayerSelected())
    }

    @Test
    fun `stalker protocol mac normalization endpoints json parsing and stream headers work`() {
        assertEquals("00:1A:79:AB:CD:EF", com.example.data.stalker.StalkerPortalClient.normalizeMac("001a79abcdef"))
        assertEquals("00:1A:79:AB:CD:EF", com.example.data.stalker.StalkerPortalClient.normalizeMac("00-1a-79-ab-cd-ef"))
        assertNull(com.example.data.stalker.StalkerPortalClient.normalizeMac("00:1A:79:ZZ"))

        val candidates = com.example.data.stalker.StalkerPortalClient.buildEndpointCandidates("my.portal.tv:8080/stalker_portal/c/")
        assertTrue(candidates.contains("http://my.portal.tv:8080/stalker_portal/server/load.php"))
        assertTrue(candidates.contains("http://my.portal.tv:8080/portal.php"))

        val genresJson = """{"js":[{"id":"10","title":"Sports HD"},{"id":"20","title":"News"}]}"""
        val cats = com.example.data.stalker.StalkerPortalClient.parseCategoriesJson(genresJson, com.example.data.stalker.StalkerMediaType.ITV)
        assertEquals(2, cats.size)
        assertEquals("Sports HD", cats[0].title)

        val vodJson = """
            {"js":{"total_items":2,"max_page_items":14,"cur_page":1,"data":[
                {"id":"m1","name":"Dune Part Two","cmd":"http://cdn.tv/vod/dune.mp4","screenshot_uri":"/posters/dune.jpg","year":"2024","rating_imdb":"8.6"},
                {"id":"s1","name":"Severance","cmd":"http://cdn.tv/ser/sev","screenshot_uri":"posters/sev.jpg","is_series":"1","series":[1,2,3]}
            ]}}
        """.trimIndent()
        val parsed = com.example.data.stalker.StalkerPortalClient.parseOrderedListJson(
            jsonText = vodJson,
            portalId = "p1",
            portalOrigin = "http://my.portal.tv:8080",
            mediaType = com.example.data.stalker.StalkerMediaType.VOD,
            categoryId = "5"
        )
        assertEquals(2, parsed.items.size)
        val movie = parsed.items[0]
        assertEquals(com.example.data.stalker.StalkerItemKind.MOVIE, movie.kind)
        assertEquals("http://my.portal.tv:8080/posters/dune.jpg", movie.logoUrl)
        assertEquals("2024", movie.year)

        val show = parsed.items[1]
        assertEquals(com.example.data.stalker.StalkerItemKind.SHOW, show.kind)
        assertEquals(listOf(1, 2, 3), show.seriesNumbers)
        val eps = com.example.data.stalker.StalkerPortalClient.expandSeriesEpisodesFromNumbers(show, show.seriesNumbers)
        assertEquals(3, eps.size)
        assertEquals("Episode 2", eps[1].name)
        assertEquals(2, eps[1].seriesNumber)

        val linkJson = """{"js":{"cmd":"ffmpeg http://live.portal.tv:8080/play/1234.ts"}}"""
        val streamUrl = com.example.data.stalker.StalkerPortalClient.parseCreateLinkUrl(linkJson, "http://my.portal.tv:8080")
        assertEquals("http://live.portal.tv:8080/play/1234.ts", streamUrl)

        val portal = com.example.data.stalker.StalkerPortal(
            id = "p1",
            name = "Test Portal",
            portalUrl = "http://my.portal.tv:8080/c/",
            endpointUrl = "http://my.portal.tv:8080/stalker_portal/server/load.php",
            macAddress = "00:1A:79:AB:CD:EF",
            serialNumber = "SN123",
            deviceId = "DEV123",
            lastToken = "tok123"
        )
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sm = com.example.data.settings.SettingsManager(context)
        sm.setPreferredPlayer(sm.getInstalledVideoPlayers().first { it.isBuiltIn })
        val playIntent = sm.buildStreamIntent(
            streamUrl = requireNotNull(streamUrl),
            headers = com.example.data.stalker.StalkerPortalClient.buildStreamPlaybackHeaders(portal)
        )
        assertNotNull(playIntent)
        assertTrue(playIntent!!.getStringExtra("header_Cookie")?.contains("00%3A1A%3A79%3AAB%3ACD%3AEF") == true)
        assertTrue(playIntent.getStringExtra("header_User-Agent")?.contains("MAG200") == true)
    }

    @Test
    fun `stalker portal and all favorite kinds persist and clean up on portal delete`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = ZenDatabaseHelper.getInstance(context)
        val portal = com.example.data.stalker.StalkerPortal(
            id = "stk_portal_test",
            name = "Cinema STB",
            portalUrl = "http://stb.example.com/c/",
            endpointUrl = "http://stb.example.com/portal.php",
            macAddress = "00:1A:79:11:22:33",
            serialNumber = "SN1",
            deviceId = "DEV1",
            lastToken = "tok"
        )
        db.insertStalkerPortal(portal)
        assertEquals(1, db.getStalkerPortals().count { it.id == portal.id })

        db.playlistCache.putStalkerCache("cat:${portal.id}:vod", portal.id, """{"js":[]}""")
        assertNotNull(db.playlistCache.getStalkerCache("cat:${portal.id}:vod"))

        val kinds = listOf(
            com.example.data.stalker.StalkerItemKind.CATEGORY to com.example.data.stalker.StalkerMediaType.ITV,
            com.example.data.stalker.StalkerItemKind.CHANNEL to com.example.data.stalker.StalkerMediaType.ITV,
            com.example.data.stalker.StalkerItemKind.FOLDER to com.example.data.stalker.StalkerMediaType.SERIES,
            com.example.data.stalker.StalkerItemKind.SHOW to com.example.data.stalker.StalkerMediaType.SERIES,
            com.example.data.stalker.StalkerItemKind.MOVIE to com.example.data.stalker.StalkerMediaType.VOD
        )
        for ((index, pair) in kinds.withIndex()) {
            val res = db.toggleStalkerFavorite(
                portal = portal,
                mediaType = pair.second,
                itemKind = pair.first,
                itemId = "item_$index",
                categoryId = "cat_1",
                parentId = "parent_1",
                name = "Fav ${pair.first.name}",
                cmd = "ffmpeg http://s/$index.ts",
                parentCmd = "",
                seriesNumber = 0,
                logoUrl = "http://img.example.com/$index.png"
            )
            assertTrue(res.isFavorite)
        }
        assertEquals(5, db.getStalkerFavorites().count { it.portalId == portal.id })

        val evicted = db.deleteStalkerPortal(portal.id)
        assertEquals(5, evicted.size)
        assertTrue(db.getStalkerPortals().none { it.id == portal.id })
        assertTrue(db.getStalkerFavorites().none { it.portalId == portal.id })
        assertNull(db.playlistCache.getStalkerCache("cat:${portal.id}:vod"))
    }

    @Test
    fun `MainActivity displays Stalker tab with top-right Add Portal button and Players at index 3`() {
        val activity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val stalkerTab = activity.findViewById<android.view.View>(R.id.nav_tab_stalker)
        val settingsTab = activity.findViewById<android.view.View>(R.id.nav_tab_settings)
        val addPortalBtn = activity.findViewById<android.view.View>(R.id.btn_add_stalker_portal)
        val flipper = activity.findViewById<android.widget.ViewFlipper>(R.id.content_flipper)

        assertEquals(android.view.View.GONE, addPortalBtn.visibility)

        stalkerTab.performClick()
        assertTrue(stalkerTab.isSelected)
        assertEquals(2, flipper.displayedChild)
        assertEquals(android.view.View.VISIBLE, addPortalBtn.visibility)

        settingsTab.performClick()
        assertTrue(settingsTab.isSelected)
        assertEquals(3, flipper.displayedChild)
        assertEquals(android.view.View.GONE, addPortalBtn.visibility)
    }

    @Test
    fun `mobile device enters immersive fullscreen and adapts portrait to 20_9 landscape while TV stays unchanged`() {
        val appContext = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertFalse(
            "Default Robolectric environment should be detected as mobile",
            com.example.ui.util.MobileScreenHelper.isTelevisionDevice(appContext)
        )

        val portraitActivity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java)
            .setup()
            .get()

        val root = portraitActivity.findViewById<android.widget.LinearLayout>(R.id.root_main_container)
        val navTabs = portraitActivity.findViewById<android.widget.LinearLayout>(R.id.ll_nav_tabs_container)
        val navTopRow = portraitActivity.findViewById<android.widget.LinearLayout>(R.id.ll_nav_top_row)
        val navRail = portraitActivity.findViewById<android.widget.LinearLayout>(R.id.nav_rail)
        val addBtn = portraitActivity.findViewById<android.view.View>(R.id.btn_add_playlist)
        val channelsRv = portraitActivity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rv_channels)
        val favRv = portraitActivity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rv_favorites)

        // Default Robolectric mobile screen is portrait (~320x470dp) -> compact top vertical shell + multi-col channels
        assertEquals(android.widget.LinearLayout.VERTICAL, root.orientation)
        assertEquals(android.widget.LinearLayout.HORIZONTAL, navTabs.orientation)
        assertSame("Add playlist button should move into top header on mobile portrait", navTopRow, addBtn.parent)
        assertEquals(2, (channelsRv.layoutManager as androidx.recyclerview.widget.GridLayoutManager).spanCount)
        assertEquals(2, (favRv.layoutManager as androidx.recyclerview.widget.GridLayoutManager).spanCount)

        // Edge-to-edge / cutout mode must be enabled on mobile
        assertEquals(
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
            portraitActivity.window.attributes.layoutInDisplayCutoutMode
        )

        // Simulate rotating phone to 20:9 short landscape (800x360dp)
        val landscapeConfig = android.content.res.Configuration(portraitActivity.resources.configuration).apply {
            orientation = android.content.res.Configuration.ORIENTATION_LANDSCAPE
            screenWidthDp = 800
            screenHeightDp = 360
        }
        portraitActivity.onConfigurationChanged(landscapeConfig)

        assertEquals(android.widget.LinearLayout.HORIZONTAL, root.orientation)
        assertEquals(android.widget.LinearLayout.VERTICAL, navTabs.orientation)
        assertSame("Add playlist button returns to nav rail bottom in landscape", navRail, addBtn.parent)
        assertEquals(3, (channelsRv.layoutManager as androidx.recyclerview.widget.GridLayoutManager).spanCount)
        assertEquals(6, (favRv.layoutManager as androidx.recyclerview.widget.GridLayoutManager).spanCount)

        // Verify TV mode detection flips cleanly without triggering mobile-only layout changes
        assertFalse(com.example.ui.util.MobileScreenHelper.isTelevisionDevice(portraitActivity))
        org.robolectric.Shadows.shadowOf(portraitActivity.packageManager)
            .setSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK, true)
        assertTrue(com.example.ui.util.MobileScreenHelper.isTelevisionDevice(portraitActivity))
    }

    @Test
    @Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun `television device skips mobile layout adaptation completely`() {
        val tvActivity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java)
            .setup()
            .get()
        assertTrue(com.example.ui.util.MobileScreenHelper.isTelevisionDevice(tvActivity))

        val root = tvActivity.findViewById<android.widget.LinearLayout>(R.id.root_main_container)
        val navRail = tvActivity.findViewById<android.widget.LinearLayout>(R.id.nav_rail)
        val addBtn = tvActivity.findViewById<android.view.View>(R.id.btn_add_playlist)
        val expected210dp = (210 * tvActivity.resources.displayMetrics.density).toInt()

        assertEquals(android.widget.LinearLayout.HORIZONTAL, root.orientation)
        assertEquals(expected210dp, navRail.layoutParams.width)
        assertSame(navRail, addBtn.parent)
    }
}
