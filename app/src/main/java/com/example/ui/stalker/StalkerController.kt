package com.example.ui.stalker

import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.db.ZenDatabaseHelper
import com.example.data.image.TvImageLoader
import com.example.data.stalker.StalkerCategory
import com.example.data.stalker.StalkerFavorite
import com.example.data.stalker.StalkerItemKind
import com.example.data.stalker.StalkerMediaItem
import com.example.data.stalker.StalkerMediaType
import com.example.data.stalker.StalkerPortal
import com.example.data.stalker.StalkerPortalClient
import com.example.ui.adapter.StalkerBrowseAdapter
import com.example.ui.adapter.StalkerListItem
import com.example.ui.dialog.AddStalkerPortalDialog
import com.example.ui.util.MobileScreenHelper
import com.example.ui.util.TvGridLayoutManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class StalkerController(
    private val activity: FragmentActivity,
    private val db: ZenDatabaseHelper,
    private val stalkerClient: StalkerPortalClient,
    private val rvStalker: RecyclerView,
    private val layoutEmpty: View,
    private val btnEmptyAdd: Button,
    private val progressLoading: ProgressBar,
    private val sidebarProvider: () -> View?,
    private val onTopBarUpdate: () -> Unit,
    private val onBadgeUpdate: (String?) -> Unit,
    private val onOpenFromFavorites: () -> Unit,
    private val onReturnToFavorites: () -> Unit,
    private val onFavoritesDirty: () -> Unit,
    private val onStateChanged: (() -> Unit)? = null,
    private val onLaunchPlayback: (
        streamUrl: String,
        headers: Map<String, String>,
        title: String,
        itemId: String,
        pos: Int,
        fromFavorites: Boolean,
        isVod: Boolean,
        subtitleUrl: String?
    ) -> Unit
) {

    var level: Int = 0
        private set
    var activePortal: StalkerPortal? = null
        private set
    var activeMediaType: StalkerMediaType = StalkerMediaType.ITV
        private set
    var activeCategory: StalkerCategory? = null
        private set
    var activeShow: StalkerMediaItem? = null
        private set
    var activeSeason: StalkerMediaItem? = null
        private set
    var returnToFavoritesOnBack: Boolean = false
        private set

    private var cachedPortals: List<StalkerPortal>? = null
    private val loadedItems = ArrayList<StalkerMediaItem>()
    private val loadedItemKeys = HashSet<String>()
    private var nextPage = 1
    private var hasMore = false
    private var loadingMore = false
    private var totalItems = 0
    private var activeSearchQuery = ""
    private var fetchJob: Job? = null
    private var pageJob: Job? = null
    private var loadGeneration: Int = 0
    private var latestConfig: Configuration? = null

    val adapter: StalkerBrowseAdapter = StalkerBrowseAdapter(
        onPortalClick = { portal -> openPortal(portal) },
        onPortalDelete = { portal -> deletePortal(portal) },
        onPortalRename = { portal -> showRenamePortalDialog(portal) },
        onSectionClick = { mediaType -> openSection(mediaType) },
        onCategoryClick = { category -> openCategory(category) },
        onCategoryLongClick = { category, pos -> toggleCategoryFavorite(category, pos) },
        onMediaClick = { item, pos -> onMediaItemActivated(item, pos) },
        onMediaLongClick = { item, pos -> toggleMediaFavorite(item, pos) }
    )

    init {
        val gridLm = TvGridLayoutManager(activity, 12, sidebarProvider).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    if (position !in 0 until adapter.itemCount) return 12
                    val type = adapter.getItemViewType(position)
                    if (MobileScreenHelper.isTelevisionDevice(activity)) {
                        val isLandscape = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                        if (!isLandscape) return 12
                        val wideTv = activity.resources.configuration.screenWidthDp >= 700
                        return when (type) {
                            StalkerBrowseAdapter.VIEW_TYPE_PORTAL -> 6
                            StalkerBrowseAdapter.VIEW_TYPE_SECTION -> 4
                            StalkerBrowseAdapter.VIEW_TYPE_CATEGORY -> 6
                            StalkerBrowseAdapter.VIEW_TYPE_CHANNEL -> if (wideTv) 4 else 6
                            StalkerBrowseAdapter.VIEW_TYPE_MEDIA_POSTER -> if (wideTv) 3 else 6
                            else -> 6
                        }
                    }

                    val activeCfg = latestConfig ?: activity.resources.configuration
                    val contentW = MobileScreenHelper.getEffectiveContentWidthDp(activity, activeCfg)
                    if (MobileScreenHelper.isPortrait(activity, activeCfg)) {
                        return when (type) {
                            StalkerBrowseAdapter.VIEW_TYPE_CHANNEL,
                            StalkerBrowseAdapter.VIEW_TYPE_MEDIA_POSTER -> if (contentW >= 280) 6 else 12
                            else -> 12
                        }
                    }
                    return when (type) {
                        StalkerBrowseAdapter.VIEW_TYPE_PORTAL,
                        StalkerBrowseAdapter.VIEW_TYPE_CATEGORY -> if (contentW >= 500) 6 else 12
                        StalkerBrowseAdapter.VIEW_TYPE_SECTION -> if (contentW >= 460) 4 else 6
                        StalkerBrowseAdapter.VIEW_TYPE_CHANNEL -> if (contentW >= 520) 4 else 6
                        StalkerBrowseAdapter.VIEW_TYPE_MEDIA_POSTER -> when {
                            contentW >= 620 -> 3
                            contentW >= 420 -> 4
                            else -> 6
                        }
                        else -> 6
                    }
                }
            }
        }
        rvStalker.layoutManager = gridLm
        rvStalker.adapter = adapter
        rvStalker.setHasFixedSize(false)
        rvStalker.setItemViewCacheSize(4)
        rvStalker.recycledViewPool.setMaxRecycledViews(StalkerBrowseAdapter.VIEW_TYPE_CHANNEL, 14)
        rvStalker.recycledViewPool.setMaxRecycledViews(StalkerBrowseAdapter.VIEW_TYPE_MEDIA_POSTER, 12)
        rvStalker.itemAnimator = null

        rvStalker.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                if (level < 3 || !hasMore || loadingMore) return
                val lastVisible = gridLm.findLastVisibleItemPosition()
                if (lastVisible != RecyclerView.NO_POSITION && lastVisible >= adapter.itemCount - 8) {
                    loadNextPage()
                }
            }
        })
    }

    fun getTopBarTitle(): String {
        val portalName = activePortal?.name ?: ""
        return when (level) {
            0 -> activity.getString(R.string.nav_stalker)
            1 -> portalName
            2 -> "$portalName • ${activeMediaType.label}"
            3 -> {
                val catTitle = activeCategory?.title ?: activity.getString(R.string.category_all)
                "$portalName • $catTitle"
            }
            4 -> activeShow?.name ?: portalName
            else -> activeSeason?.name ?: activeShow?.name ?: portalName
        }
    }

    fun getBreadcrumbLabel(): String {
        if (returnToFavoritesOnBack && ((level == 3 && activeShow == null) || level == 4)) {
            return activity.getString(R.string.nav_favorites)
        }
        return when (level) {
            1 -> activity.getString(R.string.nav_stalker)
            2 -> activePortal?.name ?: "Portal"
            3 -> activeMediaType.label
            4 -> activeCategory?.title ?: activeMediaType.label
            else -> activeShow?.name ?: "Seasons"
        }
    }

    fun showAddPortalDialog(
        initialUrl: String = "",
        initialMac: String = "",
        initialName: String = ""
    ) {
        AddStalkerPortalDialog(
            context = activity,
            initialUrl = initialUrl,
            initialMac = initialMac,
            initialName = initialName
        ) { name, portalUrl, macAddress ->
            connectAndSavePortal(name, portalUrl, macAddress)
        }.show()
    }

    private fun connectAndSavePortal(name: String, portalUrl: String, macAddress: String) {
        val tempPortal = StalkerPortal(
            id = UUID.randomUUID().toString(),
            name = name,
            portalUrl = portalUrl,
            endpointUrl = null,
            macAddress = macAddress,
            serialNumber = StalkerPortalClient.deriveSerialNumber(macAddress),
            deviceId = StalkerPortalClient.deriveDeviceId(macAddress, "DEV1"),
            lastToken = null
        )

        progressLoading.visibility = View.VISIBLE
        activity.lifecycleScope.launch {
            try {
                val hs = withContext(Dispatchers.IO) {
                    stalkerClient.connectAndHandshake(tempPortal)
                }
                val verified = tempPortal.copy(endpointUrl = hs.endpointUrl, lastToken = hs.token)
                withContext(Dispatchers.IO) {
                    db.insertStalkerPortal(verified)
                }
                cachedPortals = null
                progressLoading.visibility = View.GONE
                Toast.makeText(activity, "Added '${verified.name}'", Toast.LENGTH_SHORT).show()
                returnToFavoritesOnBack = false
                loadPortals(focusGrid = true)
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                progressLoading.visibility = View.GONE
                val errDialog = AlertDialog.Builder(activity, R.style.Theme_ZenTV_Dialog)
                    .setTitle("Portal Connection Issue")
                    .setMessage(
                        "Could not complete initial handshake with $portalUrl.\n\nReason: ${e.message ?: "Unreachable"}\n\nYou can save it anyway or edit the URL/MAC."
                    )
                    .setPositiveButton("Save Anyway") { d, _ ->
                        d.dismiss()
                        activity.lifecycleScope.launch {
                            withContext(Dispatchers.IO) { db.insertStalkerPortal(tempPortal) }
                            cachedPortals = null
                            Toast.makeText(activity, "Saved '${tempPortal.name}'", Toast.LENGTH_SHORT).show()
                            returnToFavoritesOnBack = false
                            loadPortals(focusGrid = true)
                        }
                    }
                    .setNegativeButton("Edit") { d, _ ->
                        d.dismiss()
                        showAddPortalDialog(portalUrl, macAddress, name)
                    }
                    .create()
                if (!activity.isFinishing && !activity.isDestroyed) {
                    errDialog.show()
                    MobileScreenHelper.applyImmersiveFullscreen(errDialog.window, activity)
                }
            }
        }
    }

    fun loadPortals(focusGrid: Boolean = true) {
        loadGeneration++
        fetchJob?.cancel()
        pageJob?.cancel()
        level = 0
        returnToFavoritesOnBack = false
        activePortal = null
        activeCategory = null
        activeShow = null
        activeSeason = null
        hasMore = false
        loadingMore = false
        onBadgeUpdate(null)
        onTopBarUpdate()
        onStateChanged?.invoke()

        val expectedGen = loadGeneration
        activity.lifecycleScope.launch {
            val portals = cachedPortals ?: withContext(Dispatchers.IO) {
                db.getStalkerPortals()
            }.also { cachedPortals = it }
            if (expectedGen != loadGeneration) return@launch

            if (portals.isEmpty()) {
                layoutEmpty.visibility = View.VISIBLE
                btnEmptyAdd.visibility = View.VISIBLE
                rvStalker.visibility = View.GONE
                if (focusGrid) btnEmptyAdd.requestFocus()
            } else {
                layoutEmpty.visibility = View.GONE
                rvStalker.visibility = View.VISIBLE
                adapter.submitList(portals.map { StalkerListItem.PortalRow(it) }) {
                    if (focusGrid && !activity.isFinishing && !activity.isDestroyed && rvStalker.isAttachedToWindow) {
                        rvStalker.requestFocus()
                    }
                }
            }
        }
    }

    fun openPortal(portal: StalkerPortal) {
        loadGeneration++
        fetchJob?.cancel()
        pageJob?.cancel()
        returnToFavoritesOnBack = false
        activePortal = portal
        activeCategory = null
        activeShow = null
        activeSeason = null
        level = 1
        hasMore = false
        loadingMore = false
        onBadgeUpdate(null)
        adapter.setImageHeaders(StalkerPortalClient.buildImageHeaders(portal))

        val sections = listOf(
            StalkerListItem.SectionRow(StalkerMediaType.ITV, "Live Channels & TV Streams"),
            StalkerListItem.SectionRow(StalkerMediaType.VOD, "On-Demand Feature Films"),
            StalkerListItem.SectionRow(StalkerMediaType.SERIES, "Series, Seasons & Episodes")
        )
        layoutEmpty.visibility = View.GONE
        rvStalker.visibility = View.VISIBLE
        adapter.submitList(sections) {
            if (!activity.isFinishing && !activity.isDestroyed && rvStalker.isAttachedToWindow) {
                rvStalker.scrollToPosition(0)
                rvStalker.requestFocus()
            }
        }
        onTopBarUpdate()
        onStateChanged?.invoke()
    }

    fun openSection(mediaType: StalkerMediaType) {
        val portal = activePortal ?: return
        loadGeneration++
        fetchJob?.cancel()
        pageJob?.cancel()
        activeMediaType = mediaType
        activeCategory = null
        activeShow = null
        activeSeason = null
        level = 2
        hasMore = false
        loadingMore = false
        onBadgeUpdate(null)
        onTopBarUpdate()
        onStateChanged?.invoke()

        val expectedGen = loadGeneration
        progressLoading.visibility = View.VISIBLE
        fetchJob = activity.lifecycleScope.launch {
            try {
                val cacheKey = "cat_v2:${portal.id}:${mediaType.apiType}"
                var latestPortal = portal
                var rawJson = withContext(Dispatchers.IO) {
                    db.playlistCache.getStalkerCache(cacheKey)
                }

                if (rawJson == null) {
                    val (updatedPortal, fetched) = withContext(Dispatchers.IO) {
                        stalkerClient.fetchCategoriesRaw(portal, mediaType) { hs ->
                            db.updateStalkerPortalSession(portal.id, hs.endpointUrl, hs.token)
                        }
                    }
                    latestPortal = updatedPortal
                    activePortal = updatedPortal
                    cachedPortals = null
                    rawJson = fetched
                    withContext(Dispatchers.IO) {
                        db.playlistCache.putStalkerCache(cacheKey, portal.id, fetched)
                    }
                }

                val parsed = withContext(Dispatchers.IO) {
                    val rawCats = StalkerPortalClient.parseCategoriesJson(rawJson, mediaType)
                    val favIds = db.getStalkerFavoriteIds(portal.id)
                    val allCatId = db.buildStalkerFavoriteId(portal.id, mediaType, StalkerItemKind.CATEGORY, "*")
                    val combined = ArrayList<StalkerCategory>(rawCats.size + 1)
                    if (rawCats.none { it.isAllCategory }) {
                        combined.add(
                            StalkerCategory(
                                id = "*",
                                title = activity.getString(R.string.category_all),
                                mediaType = mediaType,
                                isAllCategory = true,
                                isFavorite = favIds.contains(allCatId)
                            )
                        )
                    }
                    for (cat in rawCats) {
                        val favId = db.buildStalkerFavoriteId(portal.id, mediaType, StalkerItemKind.CATEGORY, cat.id)
                        combined.add(cat.copy(isFavorite = favIds.contains(favId)))
                    }
                    combined
                }

                if (expectedGen != loadGeneration) return@launch
                progressLoading.visibility = View.GONE
                onBadgeUpdate("${parsed.size} CAT")
                layoutEmpty.visibility = View.GONE
                rvStalker.visibility = View.VISIBLE
                adapter.setImageHeaders(StalkerPortalClient.buildImageHeaders(latestPortal))
                adapter.submitList(parsed.map { StalkerListItem.CategoryRow(it) }) {
                    if (expectedGen == loadGeneration &&
                        !activity.isFinishing &&
                        !activity.isDestroyed &&
                        rvStalker.isAttachedToWindow
                    ) {
                        rvStalker.scrollToPosition(0)
                        rvStalker.requestFocus()
                    }
                }
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                if (expectedGen == loadGeneration) {
                    progressLoading.visibility = View.GONE
                    Toast.makeText(
                        activity,
                        "Failed to load ${mediaType.label}: ${e.message ?: "Error"}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    fun openCategory(category: StalkerCategory, focusGrid: Boolean = true) {
        activeCategory = category
        activeShow = null
        activeSeason = null
        level = 3
        onTopBarUpdate()
        onStateChanged?.invoke()
        loadItemsPage(page = 1, append = false, focusGrid = focusGrid)
    }

    fun handleSearch(query: String, focusGrid: Boolean) {
        val clean = query.trim()
        if (clean == activeSearchQuery && level >= 3) return
        activeSearchQuery = clean

        if (level == 0) {
            if (clean.isEmpty()) return
            activity.lifecycleScope.launch {
                val targetPortal = activePortal ?: cachedPortals?.firstOrNull()
                    ?: withContext(Dispatchers.IO) { db.getStalkerPortals().firstOrNull() }
                if (targetPortal != null) {
                    activePortal = targetPortal
                    activeMediaType = StalkerMediaType.ITV
                    activeCategory = StalkerCategory(
                        id = "*",
                        title = activity.getString(R.string.category_all),
                        mediaType = activeMediaType,
                        isAllCategory = true
                    )
                    adapter.setImageHeaders(StalkerPortalClient.buildImageHeaders(targetPortal))
                    level = 3
                    onTopBarUpdate()
                    loadItemsPage(page = 1, append = false, focusGrid = focusGrid)
                }
            }
            return
        }

        if (level == 1 || level == 2) {
            if (clean.isEmpty()) return
            activeCategory = StalkerCategory(
                id = "*",
                title = activity.getString(R.string.category_all),
                mediaType = activeMediaType,
                isAllCategory = true
            )
            level = 3
            onTopBarUpdate()
        }

        loadItemsPage(page = 1, append = false, focusGrid = focusGrid)
    }

    private fun loadItemsPage(
        page: Int,
        append: Boolean,
        focusGrid: Boolean = false,
        movieIdOverride: String = "",
        seasonIdOverride: String = "",
        restoreId: String? = null,
        restoreScrollPos: Int = RecyclerView.NO_POSITION
    ) {
        val portal = activePortal ?: return
        val catId = activeCategory?.id ?: "*"
        val effectiveMovieId = when {
            movieIdOverride.isNotBlank() -> movieIdOverride
            level == 5 -> activeShow?.movieId?.ifBlank { activeShow?.id ?: "" } ?: ""
            level == 4 -> activeShow?.movieId?.ifBlank { activeShow?.id ?: "" } ?: ""
            else -> ""
        }
        val effectiveSeasonId = when {
            seasonIdOverride.isNotBlank() -> seasonIdOverride
            level == 5 -> activeSeason?.id ?: ""
            else -> ""
        }
        val query = if (level == 3) activeSearchQuery else ""

        if (append) {
            if (loadingMore || !hasMore) return
            loadingMore = true
            pageJob?.cancel()
        } else {
            loadGeneration++
            fetchJob?.cancel()
            pageJob?.cancel()
            nextPage = 1
            hasMore = false
            loadingMore = false
            progressLoading.visibility = View.VISIBLE
        }

        val expectedGen = loadGeneration
        val job = activity.lifecycleScope.launch {
            try {
                val origin = StalkerPortalClient.extractPortalOrigin(portal.endpointUrl ?: portal.portalUrl)
                val cacheKey =
                    "list_v2:${portal.id}:${activeMediaType.apiType}:$catId:$effectiveMovieId:$effectiveSeasonId:$query:p$page"

                var latestPortal = portal
                var rawJson = withContext(Dispatchers.IO) {
                    db.playlistCache.getStalkerCache(cacheKey)
                }
                if (rawJson == null) {
                    val (updatedPortal, fetched) = withContext(Dispatchers.IO) {
                        stalkerClient.fetchOrderedListRaw(
                            portal = portal,
                            mediaType = activeMediaType,
                            categoryId = catId,
                            page = page,
                            searchQuery = query,
                            movieId = effectiveMovieId,
                            seasonId = effectiveSeasonId
                        ) { hs ->
                            db.updateStalkerPortalSession(portal.id, hs.endpointUrl, hs.token)
                        }
                    }
                    latestPortal = updatedPortal
                    activePortal = updatedPortal
                    cachedPortals = null
                    rawJson = fetched
                    withContext(Dispatchers.IO) {
                        db.playlistCache.putStalkerCache(cacheKey, portal.id, fetched)
                    }
                }

                val parsedAndMarked = withContext(Dispatchers.IO) {
                    val pageResult = StalkerPortalClient.parseOrderedListJson(
                        jsonText = rawJson,
                        portalId = portal.id,
                        portalOrigin = origin,
                        mediaType = activeMediaType,
                        categoryId = catId,
                        fallbackParentCmd = activeSeason?.cmd?.ifBlank { activeShow?.cmd } ?: activeShow?.cmd ?: "",
                        movieIdContext = effectiveMovieId,
                        seasonIdContext = effectiveSeasonId
                    )
                    var items = pageResult.items
                    if (items.isEmpty() && level >= 4 && !append) {
                        val fallbackContainer = activeSeason ?: activeShow
                        if (fallbackContainer != null && fallbackContainer.seriesNumbers.isNotEmpty()) {
                            items = StalkerPortalClient.expandSeriesEpisodesFromNumbers(
                                fallbackContainer,
                                fallbackContainer.seriesNumbers
                            )
                        }
                    }
                    // Handle portals where get_all_channels returns every channel regardless of categoryId
                    if (activeMediaType == StalkerMediaType.ITV &&
                        catId != "*" &&
                        page == 1 &&
                        items.any { it.categoryId == catId }
                    ) {
                        items = items.filter { it.categoryId == catId }
                    }
                    // Handle portals that ignore search parameter on server side
                    if (query.isNotBlank() && items.any { it.name.contains(query, ignoreCase = true) }) {
                        items = items.filter { it.name.contains(query, ignoreCase = true) }
                    }

                    val favIds = db.getStalkerFavoriteIds(portal.id)
                    val marked = items.map { item ->
                        val favId = db.buildStalkerFavoriteId(portal.id, item.mediaType, item.kind, item.id)
                        item.copy(isFavorite = favIds.contains(favId))
                    }
                    pageResult.copy(items = marked)
                }

                if (expectedGen != loadGeneration) return@launch

                progressLoading.visibility = View.GONE
                loadingMore = false
                adapter.setImageHeaders(StalkerPortalClient.buildImageHeaders(latestPortal))

                if (!append) {
                    loadedItems.clear()
                    loadedItemKeys.clear()
                }
                for (item in parsedAndMarked.items) {
                    val dedupKey = "${item.kind.name}:${item.id}:${item.seriesNumber}"
                    if (loadedItemKeys.add(dedupKey)) {
                        loadedItems.add(item)
                    }
                }
                nextPage = page + 1
                totalItems = parsedAndMarked.totalItems.coerceAtLeast(loadedItems.size)
                hasMore = parsedAndMarked.hasMore && parsedAndMarked.items.isNotEmpty()

                val countLabel = if (activeMediaType == StalkerMediaType.ITV) {
                    "$totalItems CH"
                } else {
                    "$totalItems"
                }
                onBadgeUpdate(countLabel)

                if (loadedItems.isEmpty()) {
                    layoutEmpty.visibility = View.VISIBLE
                    btnEmptyAdd.visibility = View.GONE
                    rvStalker.visibility = View.GONE
                } else {
                    layoutEmpty.visibility = View.GONE
                    rvStalker.visibility = View.VISIBLE
                    val rows = loadedItems.map { StalkerListItem.MediaRow(it) }
                    adapter.submitList(rows) {
                        if (expectedGen != loadGeneration || activity.isFinishing || activity.isDestroyed) {
                            return@submitList
                        }
                        if (!append) {
                            val targetPos = when {
                                restoreId != null -> {
                                    adapter.findPositionByItemId(restoreId).takeIf { it >= 0 }
                                        ?: restoreScrollPos.takeIf { it in 0 until rows.size }
                                        ?: 0
                                }
                                restoreScrollPos in 0 until rows.size -> restoreScrollPos
                                else -> 0
                            }
                            if ((focusGrid || restoreId != null || restoreScrollPos >= 0) && rvStalker.isAttachedToWindow) {
                                rvStalker.scrollToPosition(targetPos)
                                rvStalker.post {
                                    if (expectedGen != loadGeneration ||
                                        activity.isFinishing ||
                                        activity.isDestroyed ||
                                        !rvStalker.isAttachedToWindow
                                    ) {
                                        return@post
                                    }
                                    rvStalker.findViewHolderForAdapterPosition(targetPos)?.itemView?.requestFocus()
                                        ?: rvStalker.requestFocus()
                                }
                            }
                        }
                    }
                }
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                if (expectedGen == loadGeneration) {
                    progressLoading.visibility = View.GONE
                    loadingMore = false
                    Toast.makeText(activity, "Error loading Stalker list: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        if (append) pageJob = job else fetchJob = job
    }

    private fun loadNextPage() {
        loadItemsPage(page = nextPage, append = true, focusGrid = false)
    }

    private fun onMediaItemActivated(item: StalkerMediaItem, position: Int) {
        when (item.kind) {
            StalkerItemKind.SHOW, StalkerItemKind.FOLDER -> openContainerItem(item)
            StalkerItemKind.CHANNEL, StalkerItemKind.MOVIE, StalkerItemKind.EPISODE -> {
                playMediaItem(item, position, fromFavorites = false)
            }
            StalkerItemKind.CATEGORY -> {}
        }
    }

    private fun openContainerItem(item: StalkerMediaItem, fromFavorites: Boolean = false) {
        if (fromFavorites) {
            returnToFavoritesOnBack = true
        }
        val portal = activePortal ?: return
        adapter.setImageHeaders(StalkerPortalClient.buildImageHeaders(portal))

        // Fast local expansion when portal embedded "series": [1,2,3...] directly on the item
        if (item.seriesNumbers.isNotEmpty() &&
            item.cmd.isNotBlank() &&
            !item.cmd.equals("null", ignoreCase = true)
        ) {
            loadGeneration++
            fetchJob?.cancel()
            pageJob?.cancel()
            if (level <= 3 || fromFavorites) {
                level = 4
                activeShow = item
                activeSeason = null
            } else {
                level = 5
                activeSeason = item
            }
            loadedItems.clear()
            loadedItemKeys.clear()
            val episodes = StalkerPortalClient.expandSeriesEpisodesFromNumbers(item, item.seriesNumbers)
            loadedItems.addAll(episodes)
            hasMore = false
            loadingMore = false
            onBadgeUpdate("${episodes.size} EP")
            onTopBarUpdate()
            onStateChanged?.invoke()
            layoutEmpty.visibility = View.GONE
            rvStalker.visibility = View.VISIBLE
            adapter.submitList(episodes.map { StalkerListItem.MediaRow(it) }) {
                if (!activity.isFinishing && !activity.isDestroyed && rvStalker.isAttachedToWindow) {
                    rvStalker.scrollToPosition(0)
                    rvStalker.requestFocus()
                }
            }
            return
        }

        if (level <= 3 || fromFavorites) {
            level = 4
            activeShow = item
            activeSeason = null
            onTopBarUpdate()
            onStateChanged?.invoke()
            loadItemsPage(
                page = 1,
                append = false,
                focusGrid = true,
                movieIdOverride = item.movieId.ifBlank { item.id },
                seasonIdOverride = if (item.kind == StalkerItemKind.FOLDER) item.seasonId.ifBlank { item.id } else "0"
            )
        } else {
            level = 5
            activeSeason = item
            onTopBarUpdate()
            onStateChanged?.invoke()
            loadItemsPage(
                page = 1,
                append = false,
                focusGrid = true,
                movieIdOverride = item.movieId.ifBlank { activeShow?.movieId ?: activeShow?.id ?: "" },
                seasonIdOverride = item.seasonId.ifBlank { item.id }
            )
        }
    }

    private fun playMediaItem(
        item: StalkerMediaItem,
        position: Int,
        fromFavorites: Boolean,
        portalOverride: StalkerPortal? = null
    ) {
        val portal = portalOverride ?: activePortal ?: return
        progressLoading.visibility = View.VISIBLE
        activity.lifecycleScope.launch {
            try {
                val (updatedPortal, streamUrl) = withContext(Dispatchers.IO) {
                    stalkerClient.resolvePlaybackUrl(portal, item) { hs ->
                        db.updateStalkerPortalSession(portal.id, hs.endpointUrl, hs.token)
                    }
                }
                if (activePortal?.id == updatedPortal.id) {
                    activePortal = updatedPortal
                    adapter.setImageHeaders(StalkerPortalClient.buildImageHeaders(updatedPortal))
                }
                progressLoading.visibility = View.GONE
                if (streamUrl.isNullOrBlank() || !StalkerPortalClient.isValidPlayableUrl(streamUrl)) {
                    Toast.makeText(activity, "Could not resolve stream link for '${item.name}'", Toast.LENGTH_LONG).show()
                    return@launch
                }
                val headers = StalkerPortalClient.buildStreamPlaybackHeaders(updatedPortal, streamUrl)
                val isVod = item.kind == StalkerItemKind.MOVIE ||
                    item.kind == StalkerItemKind.EPISODE ||
                    item.mediaType != StalkerMediaType.ITV
                val showTitle = activeShow?.name?.trim().orEmpty()
                val displayTitle = if (item.kind == StalkerItemKind.EPISODE &&
                    showTitle.isNotEmpty() &&
                    !item.name.contains(showTitle, ignoreCase = true)
                ) {
                    "$showTitle - ${item.name}"
                } else {
                    item.name
                }
                onLaunchPlayback(streamUrl, headers, displayTitle, item.id, position, fromFavorites, isVod, item.subtitleUrl)
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                progressLoading.visibility = View.GONE
                Toast.makeText(activity, "Playback error: ${e.message ?: "Failed"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun openFavorite(fav: StalkerFavorite, position: Int) {
        activity.lifecycleScope.launch {
            val portal = withContext(Dispatchers.IO) { db.getStalkerPortalById(fav.portalId) }
            if (portal == null) {
                withContext(Dispatchers.IO) { db.removeStalkerFavorite(fav.id) }
                onFavoritesDirty()
                Toast.makeText(activity, "Portal was removed", Toast.LENGTH_SHORT).show()
                return@launch
            }

            when (fav.itemKind) {
                StalkerItemKind.CATEGORY -> {
                    returnToFavoritesOnBack = true
                    activePortal = portal
                    activeMediaType = fav.mediaType
                    adapter.setImageHeaders(StalkerPortalClient.buildImageHeaders(portal))
                    val cat = StalkerCategory(
                        id = fav.categoryId.ifBlank { "*" },
                        title = fav.name,
                        mediaType = fav.mediaType,
                        isAllCategory = fav.categoryId == "*",
                        isFavorite = true
                    )
                    onOpenFromFavorites()
                    openCategory(cat, focusGrid = true)
                }
                StalkerItemKind.FOLDER, StalkerItemKind.SHOW -> {
                    returnToFavoritesOnBack = true
                    activePortal = portal
                    activeMediaType = fav.mediaType
                    activeCategory = null
                    adapter.setImageHeaders(StalkerPortalClient.buildImageHeaders(portal))
                    val container = StalkerMediaItem(
                        id = fav.itemId,
                        portalId = portal.id,
                        mediaType = fav.mediaType,
                        kind = fav.itemKind,
                        name = fav.name,
                        cmd = fav.cmd,
                        parentCmd = fav.parentCmd,
                        logoUrl = fav.logoUrl,
                        categoryId = fav.categoryId,
                        movieId = fav.parentId.ifBlank { fav.itemId },
                        seasonId = if (fav.itemKind == StalkerItemKind.FOLDER) fav.itemId else "",
                        seriesNumber = fav.seriesNumber,
                        isFavorite = true
                    )
                    onOpenFromFavorites()
                    openContainerItem(container, fromFavorites = true)
                }
                StalkerItemKind.CHANNEL, StalkerItemKind.MOVIE, StalkerItemKind.EPISODE -> {
                    val media = StalkerMediaItem(
                        id = fav.itemId,
                        portalId = portal.id,
                        mediaType = fav.mediaType,
                        kind = fav.itemKind,
                        name = fav.name,
                        cmd = fav.cmd,
                        parentCmd = fav.parentCmd,
                        logoUrl = fav.logoUrl,
                        categoryId = fav.categoryId,
                        movieId = fav.parentId,
                        seriesNumber = fav.seriesNumber,
                        isFavorite = true
                    )
                    playMediaItem(media, position, fromFavorites = true, portalOverride = portal)
                }
            }
        }
    }

    private fun toggleCategoryFavorite(category: StalkerCategory, position: Int) {
        val portal = activePortal ?: return
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                db.toggleStalkerFavorite(
                    portal = portal,
                    mediaType = category.mediaType,
                    itemKind = StalkerItemKind.CATEGORY,
                    itemId = category.id,
                    categoryId = category.id,
                    parentId = "",
                    name = category.title,
                    cmd = "",
                    parentCmd = "",
                    seriesNumber = 0,
                    logoUrl = null
                )
            }
            adapter.updateCategoryFavorite(position, result.isFavorite)
            onFavoritesDirty()
            val msg = if (result.isFavorite) {
                activity.getString(R.string.category_favorited_toast)
            } else {
                activity.getString(R.string.category_unfavorited_toast)
            }
            Toast.makeText(activity, "${category.title}: $msg", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleMediaFavorite(item: StalkerMediaItem, position: Int) {
        val portal = activePortal ?: return
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                db.toggleStalkerFavorite(
                    portal = portal,
                    mediaType = item.mediaType,
                    itemKind = item.kind,
                    itemId = item.id,
                    categoryId = item.categoryId,
                    parentId = item.movieId,
                    name = item.name,
                    cmd = item.cmd,
                    parentCmd = item.parentCmd,
                    seriesNumber = item.seriesNumber,
                    logoUrl = item.logoUrl
                )
            }
            item.isFavorite = result.isFavorite
            adapter.updateMediaFavorite(position, item.id, result.isFavorite)
            onFavoritesDirty()

            val loader = TvImageLoader.get(activity)
            if (result.isFavorite) {
                loader.cacheFavoriteLogo(activity, result.logoUrl)
            } else {
                loader.evictLogo(result.logoUrl)
            }

            val msg = if (result.isFavorite) {
                activity.getString(R.string.favorited_toast)
            } else {
                activity.getString(R.string.unfavorited_toast)
            }
            Toast.makeText(activity, "${item.name}: $msg", Toast.LENGTH_SHORT).show()
        }
    }

    private fun deletePortal(portal: StalkerPortal) {
        activity.lifecycleScope.launch {
            val removedLogos = withContext(Dispatchers.IO) {
                db.deleteStalkerPortal(portal.id)
            }
            val loader = TvImageLoader.get(activity)
            for (logo in removedLogos) {
                loader.evictLogo(logo)
            }
            cachedPortals = null
            onFavoritesDirty()
            Toast.makeText(activity, "Deleted '${portal.name}'", Toast.LENGTH_SHORT).show()
            loadPortals(focusGrid = true)
        }
    }

    private fun showRenamePortalDialog(portal: StalkerPortal) {
        val input = EditText(activity).apply {
            setText(portal.name)
            setSelection(portal.name.length)
            setTextColor(ContextCompat.getColor(activity, R.color.zen_text_primary))
            setBackgroundResource(R.drawable.bg_search_rail)
            setPadding(32, 24, 32, 24)
            textSize = 14f
        }
        val container = FrameLayout(activity).apply {
            setPadding(48, 24, 48, 12)
            addView(input)
        }
        val dialog = AlertDialog.Builder(activity, R.style.Theme_ZenTV_Dialog)
            .setTitle("Rename Portal")
            .setView(container)
            .setPositiveButton("Save") { d, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty() && newName != portal.name) {
                    activity.lifecycleScope.launch {
                        withContext(Dispatchers.IO) { db.renameStalkerPortal(portal.id, newName) }
                        cachedPortals = null
                        onFavoritesDirty()
                        Toast.makeText(activity, "Renamed to '$newName'", Toast.LENGTH_SHORT).show()
                        loadPortals(focusGrid = true)
                    }
                }
                d.dismiss()
            }
            .setNegativeButton("Cancel") { d, _ -> d.dismiss() }
            .create()

        dialog.show()
        dialog.window?.let { window ->
            MobileScreenHelper.applyImmersiveFullscreen(window, activity)
            val dm = activity.resources.displayMetrics
            val targetWidth = minOf((460 * dm.density).toInt(), (dm.widthPixels * 0.90f).toInt())
            window.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    fun handleBack(): Boolean {
        if (level == 0) return false
        loadGeneration++
        fetchJob?.cancel()
        pageJob?.cancel()
        progressLoading.visibility = View.GONE

        if (returnToFavoritesOnBack && ((level == 3 && activeShow == null) || level == 4)) {
            returnToFavoritesOnBack = false
            level = 0
            activePortal = null
            activeCategory = null
            activeShow = null
            activeSeason = null
            onBadgeUpdate(null)
            onReturnToFavorites()
            return true
        }

        when (level) {
            5 -> {
                level = 4
                activeSeason = null
                val show = activeShow
                onTopBarUpdate()
                if (show != null) {
                    loadItemsPage(
                        page = 1,
                        append = false,
                        focusGrid = true,
                        movieIdOverride = show.movieId.ifBlank { show.id },
                        seasonIdOverride = "0"
                    )
                }
            }
            4 -> {
                activeShow = null
                activeSeason = null
                level = 3
                onTopBarUpdate()
                loadItemsPage(page = 1, append = false, focusGrid = true)
            }
            3 -> {
                val mediaType = activeMediaType
                activeCategory = null
                openSection(mediaType)
            }
            2 -> {
                val portal = activePortal
                if (portal != null) openPortal(portal) else loadPortals(focusGrid = true)
            }
            1 -> loadPortals(focusGrid = true)
        }
        onStateChanged?.invoke()
        return true
    }

    fun exportStateJson(): String {
        val obj = org.json.JSONObject()
        obj.put("level", level)
        obj.put("portalId", activePortal?.id ?: "")
        obj.put("mediaType", activeMediaType.name)
        obj.put("returnToFavoritesOnBack", returnToFavoritesOnBack)
        obj.put("searchQuery", activeSearchQuery)

        val lm = rvStalker.layoutManager as? GridLayoutManager
        val focusedChild = rvStalker.focusedChild
        val focusedPos = if (focusedChild != null) rvStalker.getChildAdapterPosition(focusedChild) else RecyclerView.NO_POSITION
        val scrollPos = if (focusedPos >= 0) focusedPos else (lm?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION)
        obj.put("scrollPos", scrollPos)

        activeCategory?.let { cat ->
            obj.put(
                "category",
                org.json.JSONObject().apply {
                    put("id", cat.id)
                    put("title", cat.title)
                    put("alias", cat.alias)
                    put("censored", cat.censored)
                    put("mediaType", cat.mediaType.name)
                    put("isAllCategory", cat.isAllCategory)
                    put("isFavorite", cat.isFavorite)
                }
            )
        }
        activeShow?.let { obj.put("show", mediaItemToJson(it)) }
        activeSeason?.let { obj.put("season", mediaItemToJson(it)) }
        return obj.toString()
    }

    fun restoreStateFromJson(
        jsonText: String?,
        focusGrid: Boolean = true,
        fallbackPos: Int = RecyclerView.NO_POSITION,
        fallbackId: String? = null
    ) {
        if (jsonText.isNullOrBlank()) {
            loadPortals(focusGrid = focusGrid)
            return
        }
        val obj = runCatching { org.json.JSONObject(jsonText) }.getOrNull()
        if (obj == null) {
            loadPortals(focusGrid = focusGrid)
            return
        }

        val targetLevel = obj.optInt("level", 0)
        val portalId = obj.optString("portalId", "")
        if (targetLevel <= 0 || portalId.isBlank()) {
            loadPortals(focusGrid = focusGrid)
            return
        }

        val mediaType = runCatching {
            StalkerMediaType.valueOf(obj.optString("mediaType", StalkerMediaType.ITV.name))
        }.getOrDefault(StalkerMediaType.ITV)
        val returnFav = obj.optBoolean("returnToFavoritesOnBack", false)
        val savedSearch = obj.optString("searchQuery", "")
        val savedScrollPos = obj.optInt("scrollPos", RecyclerView.NO_POSITION)
        val catObj = obj.optJSONObject("category")
        val restoredCategory = catObj?.let {
            StalkerCategory(
                id = it.optString("id", "*"),
                title = it.optString("title", activity.getString(R.string.category_all)),
                alias = it.optString("alias", ""),
                censored = it.optBoolean("censored", false),
                mediaType = runCatching {
                    StalkerMediaType.valueOf(it.optString("mediaType", mediaType.name))
                }.getOrDefault(mediaType),
                isAllCategory = it.optBoolean("isAllCategory", false),
                isFavorite = it.optBoolean("isFavorite", false)
            )
        }
        val restoredShow = obj.optJSONObject("show")?.let { jsonToMediaItem(it) }
        val restoredSeason = obj.optJSONObject("season")?.let { jsonToMediaItem(it) }

        val effectivePos = if (fallbackPos >= 0) fallbackPos else savedScrollPos
        val expectedGen = ++loadGeneration
        fetchJob?.cancel()
        pageJob?.cancel()

        activity.lifecycleScope.launch {
            val portal = withContext(Dispatchers.IO) {
                db.getStalkerPortals().firstOrNull { it.id == portalId }
            }
            if (expectedGen != loadGeneration) return@launch
            if (portal == null) {
                loadPortals(focusGrid = focusGrid)
                return@launch
            }

            activePortal = portal
            activeMediaType = mediaType
            activeCategory = restoredCategory
            activeShow = restoredShow
            activeSeason = restoredSeason
            returnToFavoritesOnBack = returnFav
            activeSearchQuery = savedSearch
            adapter.setImageHeaders(StalkerPortalClient.buildImageHeaders(portal))

            when (targetLevel) {
                1 -> openPortal(portal)
                2 -> openSection(mediaType)
                3 -> {
                    level = 3
                    onTopBarUpdate()
                    loadItemsPage(
                        page = 1,
                        append = false,
                        focusGrid = focusGrid,
                        restoreId = fallbackId,
                        restoreScrollPos = effectivePos
                    )
                }
                4 -> {
                    val show = restoredShow
                    if (show == null) {
                        level = 3
                        onTopBarUpdate()
                        loadItemsPage(page = 1, append = false, focusGrid = focusGrid)
                    } else if (show.seriesNumbers.isNotEmpty() && show.cmd.isNotBlank() && !show.cmd.equals("null", ignoreCase = true)) {
                        level = 4
                        loadedItems.clear()
                        loadedItemKeys.clear()
                        val episodes = StalkerPortalClient.expandSeriesEpisodesFromNumbers(show, show.seriesNumbers)
                        loadedItems.addAll(episodes)
                        hasMore = false
                        loadingMore = false
                        onBadgeUpdate("${episodes.size} EP")
                        onTopBarUpdate()
                        layoutEmpty.visibility = View.GONE
                        rvStalker.visibility = View.VISIBLE
                        adapter.submitList(episodes.map { StalkerListItem.MediaRow(it) }) {
                            restoreFocus(effectivePos, fallbackId)
                        }
                    } else {
                        level = 4
                        onTopBarUpdate()
                        loadItemsPage(
                            page = 1,
                            append = false,
                            focusGrid = focusGrid,
                            movieIdOverride = show.movieId.ifBlank { show.id },
                            seasonIdOverride = if (show.kind == StalkerItemKind.FOLDER) show.seasonId.ifBlank { show.id } else "0",
                            restoreId = fallbackId,
                            restoreScrollPos = effectivePos
                        )
                    }
                }
                else -> {
                    val season = restoredSeason
                    val show = restoredShow
                    if (season == null) {
                        level = 3
                        onTopBarUpdate()
                        loadItemsPage(page = 1, append = false, focusGrid = focusGrid)
                    } else if (season.seriesNumbers.isNotEmpty() && season.cmd.isNotBlank() && !season.cmd.equals("null", ignoreCase = true)) {
                        level = 5
                        loadedItems.clear()
                        loadedItemKeys.clear()
                        val episodes = StalkerPortalClient.expandSeriesEpisodesFromNumbers(season, season.seriesNumbers)
                        loadedItems.addAll(episodes)
                        hasMore = false
                        loadingMore = false
                        onBadgeUpdate("${episodes.size} EP")
                        onTopBarUpdate()
                        layoutEmpty.visibility = View.GONE
                        rvStalker.visibility = View.VISIBLE
                        adapter.submitList(episodes.map { StalkerListItem.MediaRow(it) }) {
                            restoreFocus(effectivePos, fallbackId)
                        }
                    } else {
                        level = 5
                        onTopBarUpdate()
                        loadItemsPage(
                            page = 1,
                            append = false,
                            focusGrid = focusGrid,
                            movieIdOverride = season.movieId.ifBlank { show?.movieId ?: show?.id ?: "" },
                            seasonIdOverride = season.seasonId.ifBlank { season.id },
                            restoreId = fallbackId,
                            restoreScrollPos = effectivePos
                        )
                    }
                }
            }
        }
    }

    private fun mediaItemToJson(item: StalkerMediaItem): org.json.JSONObject {
        return org.json.JSONObject().apply {
            put("id", item.id)
            put("portalId", item.portalId)
            put("mediaType", item.mediaType.name)
            put("kind", item.kind.name)
            put("name", item.name)
            put("cmd", item.cmd)
            put("parentCmd", item.parentCmd)
            put("logoUrl", item.logoUrl ?: "")
            put("categoryId", item.categoryId)
            put("year", item.year)
            put("rating", item.rating)
            put("description", item.description)
            put("movieId", item.movieId)
            put("seasonId", item.seasonId)
            put("seriesNumber", item.seriesNumber)
            put("hasFiles", item.hasFiles)
            put("streamId", item.streamId)
            put("containerExtension", item.containerExtension)
            put("isFavorite", item.isFavorite)
            val arr = org.json.JSONArray()
            item.seriesNumbers.forEach { arr.put(it) }
            put("seriesNumbers", arr)
        }
    }

    private fun jsonToMediaItem(obj: org.json.JSONObject): StalkerMediaItem {
        val nums = ArrayList<Int>()
        val arr = obj.optJSONArray("seriesNumbers")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                nums.add(arr.optInt(i))
            }
        }
        return StalkerMediaItem(
            id = obj.optString("id", ""),
            portalId = obj.optString("portalId", ""),
            mediaType = runCatching {
                StalkerMediaType.valueOf(obj.optString("mediaType", StalkerMediaType.VOD.name))
            }.getOrDefault(StalkerMediaType.VOD),
            kind = runCatching {
                StalkerItemKind.valueOf(obj.optString("kind", StalkerItemKind.SHOW.name))
            }.getOrDefault(StalkerItemKind.SHOW),
            name = obj.optString("name", ""),
            cmd = obj.optString("cmd", ""),
            parentCmd = obj.optString("parentCmd", ""),
            logoUrl = obj.optString("logoUrl", "").takeIf { it.isNotBlank() },
            categoryId = obj.optString("categoryId", ""),
            year = obj.optString("year", ""),
            rating = obj.optString("rating", ""),
            description = obj.optString("description", ""),
            movieId = obj.optString("movieId", ""),
            seasonId = obj.optString("seasonId", ""),
            seriesNumbers = nums,
            seriesNumber = obj.optInt("seriesNumber", 0),
            hasFiles = obj.optBoolean("hasFiles", false),
            streamId = obj.optString("streamId", ""),
            containerExtension = obj.optString("containerExtension", ""),
            isFavorite = obj.optBoolean("isFavorite", false)
        )
    }

    fun restoreFocus(fallbackPos: Int, itemId: String?) {
        val pos = if (itemId != null) {
            val found = adapter.findPositionByItemId(itemId)
            if (found != RecyclerView.NO_POSITION) found else fallbackPos
        } else {
            fallbackPos
        }
        val count = adapter.itemCount
        if (pos in 0 until count) {
            rvStalker.scrollToPosition(pos)
            rvStalker.post {
                if (activity.isFinishing || activity.isDestroyed || !rvStalker.isAttachedToWindow) {
                    return@post
                }
                rvStalker.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
                    ?: rvStalker.requestFocus()
            }
        }
    }

    fun onConfigurationChanged(config: Configuration = activity.resources.configuration) {
        latestConfig = Configuration(config)
        (rvStalker.layoutManager as? GridLayoutManager)?.let { lm ->
            lm.spanSizeLookup.invalidateSpanIndexCache()
            lm.requestLayout()
        }
    }

    fun clearPoolOnTrim(fullHide: Boolean) {
        if (fullHide || rvStalker.visibility != View.VISIBLE) {
            rvStalker.recycledViewPool.clear()
        }
    }
}
