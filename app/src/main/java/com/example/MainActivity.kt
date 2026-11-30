package com.example

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.widget.ViewFlipper
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.paging.LoadState
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.ai.ChannelLogoEnricher
import com.example.ai.configureAppCheck
import com.example.data.db.ChannelPagingSource
import com.example.data.db.ZenDatabaseHelper
import com.example.data.image.TvImageLoader
import com.example.data.matches.MatchRepository
import com.example.data.matches.SportMatch
import com.example.data.model.CategorySummary
import com.example.data.model.Channel
import com.example.data.model.FavoriteCategory
import com.example.data.model.Playlist
import com.example.data.settings.SettingsManager
import com.example.data.stalker.StalkerFavorite
import com.example.data.stalker.StalkerItemKind
import com.example.data.stalker.StalkerPortalClient
import com.example.player.PlayerActivity
import com.example.ui.adapter.CategoryAdapter
import com.example.ui.adapter.ChannelAdapter
import com.example.ui.adapter.FavoriteListItem
import com.example.ui.adapter.FavoritesAdapter
import com.example.ui.adapter.MatchesAdapter
import com.example.ui.adapter.PagedChannelAdapter
import com.example.ui.adapter.PlayerAdapter
import com.example.ui.adapter.PlaylistAdapter
import com.example.ui.dialog.AddPlaylistDialog
import com.example.ui.dialog.GeminiApiKeyDialog
import com.example.ui.stalker.StalkerController
import com.example.ui.util.FocusUtils
import com.example.ui.util.MobileScreenHelper
import com.example.ui.util.TvGridLayoutManager
import com.example.ui.util.TvLinearLayoutManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

class MainActivity : FragmentActivity() {

    private lateinit var db: ZenDatabaseHelper
    private lateinit var settingsManager: SettingsManager

    // Side Navigation Rail & Adaptive Containers UI
    private lateinit var rootMainContainer: LinearLayout
    private lateinit var navRail: LinearLayout
    private lateinit var llNavTopRow: LinearLayout
    private lateinit var llNavHeader: LinearLayout
    private lateinit var tvBrandTitle: TextView
    private lateinit var llNavTabsContainer: LinearLayout
    private lateinit var vNavSpacer: View
    private lateinit var mainContentContainer: LinearLayout
    private lateinit var llRailSearch: LinearLayout
    private lateinit var navTabPlaylists: LinearLayout
    private lateinit var navTabFavorites: LinearLayout
    private lateinit var navTabStalker: LinearLayout
    private lateinit var navTabMatches: LinearLayout
    private lateinit var navTabSettings: LinearLayout
    private lateinit var ivNavPlaylists: ImageView
    private lateinit var ivNavFavorites: ImageView
    private lateinit var ivNavStalker: ImageView
    private lateinit var ivNavMatches: ImageView
    private lateinit var ivNavSettings: ImageView
    private lateinit var tvNavPlaylists: TextView
    private lateinit var tvNavFavorites: TextView
    private lateinit var tvNavStalker: TextView
    private lateinit var tvNavMatches: TextView
    private lateinit var tvNavSettings: TextView
    private lateinit var btnAddPlaylist: Button

    // Docked Search in Side Rail
    private lateinit var etSearchQuery: EditText
    private lateinit var btnClearSearch: ImageView

    // Main Content UI
    private lateinit var contentFlipper: ViewFlipper
    private lateinit var btnPlaylistBack: LinearLayout
    private lateinit var tvBreadcrumb: TextView
    private lateinit var tvMainTitle: TextView
    private lateinit var tvBreadcrumbBadge: TextView
    private lateinit var btnAddStalkerPortal: Button
    private lateinit var btnRefreshMatches: LinearLayout
    private lateinit var progressLoading: ProgressBar

    // Playlists Panel UI
    private lateinit var layoutPlaylistEmpty: View
    private lateinit var tvPlaylistEmpty: TextView
    private lateinit var tvPlaylistEmptySub: TextView
    private lateinit var btnEmptyAddPlaylist: Button
    private lateinit var rvPlaylists: RecyclerView
    private lateinit var rvCategories: RecyclerView
    private lateinit var rvChannels: RecyclerView

    // Favorites Panel UI
    private lateinit var layoutFavoritesEmpty: View
    private lateinit var tvFavoritesEmpty: TextView
    private lateinit var rvFavorites: RecyclerView

    // Stalker Panel UI
    private lateinit var layoutStalkerEmpty: View
    private lateinit var btnEmptyAddStalkerPortal: Button
    private lateinit var rvStalker: RecyclerView
    private lateinit var stalkerController: StalkerController

    // Matches Panel UI
    private lateinit var layoutMatchesEmpty: View
    private lateinit var tvMatchesEmpty: TextView
    private lateinit var rvMatches: RecyclerView

    // Settings Panel UI
    private lateinit var rvPlayers: RecyclerView

    // Adapters
    private lateinit var playlistAdapter: PlaylistAdapter
    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var channelAdapter: PagedChannelAdapter
    private lateinit var cachedCategoryAdapter: ChannelAdapter
    private lateinit var favoritesAdapter: FavoritesAdapter
    private lateinit var matchesAdapter: MatchesAdapter
    private lateinit var playerAdapter: PlayerAdapter

    // State tracking
    private var currentTab = 1 // 0 = Channels, 1 = Favorites (default), 2 = Stalker, 3 = Players, 4 = Matches
    private var browseLevel = 0 // 0 = Playlists, 1 = Categories, 2 = Channels
    private var activePlaylist: Playlist? = null
    private var activeCategory: String? = null
    private var showingCachedFavoriteCategory: FavoriteCategory? = null
    private var returnToFavoritesOnBack = false
    private var currentSearchQuery = ""
    private var searchJob: Job? = null
    private var pagingJob: Job? = null
    private var countJob: Job? = null
    private var matchesLoadJob: Job? = null
    private val inFlightCategoryFavKeys = HashSet<String>()
    private val m3uCategoryCacheJobs = HashMap<String, Job>()

    private var awaitingPlayerReturn = false
    private var backKeyDownInWindow = false
    private var isRestoringUi = false
    private var returnedFromPlayerElapsedMs = 0L
    private var lastPlayedChannelPos = RecyclerView.NO_POSITION
    private var lastPlayedChannelId: String? = null
    private var lastPlayedChannelOrder: Long = 0L
    private var lastPlayedInFavorites = false
    private var lastPlayedInStalker = false
    private var lastPlayedInMatches = false
    private var lastPlayedMatchPos = RecyclerView.NO_POSITION
    private var lastPlayedStalkerPos = RecyclerView.NO_POSITION
    private var lastPlayedStalkerId: String? = null
    private var pendingChannelFocusPos = RecyclerView.NO_POSITION
    private var pendingChannelFocusId: String? = null

    private var cachedPlaylists: List<Playlist>? = null
    private val cachedCategoriesByPlaylist = HashMap<String, List<CategorySummary>>(4)
    private var favoritesLoaded = false
    private var favoritesDirty = true
    private var cachedPlayersList: List<com.example.data.model.VideoPlayerApp>? = null
    private var latestConfig: Configuration? = null

    private val navPrefs by lazy {
        getSharedPreferences("zentv_nav_state", Context.MODE_PRIVATE)
    }

    private val httpClientLazy = lazy {
        OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply {
                maxRequests = 2
                maxRequestsPerHost = 2
            })
            .connectionPool(ConnectionPool(1, 15, TimeUnit.SECONDS))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
    private val httpClient: OkHttpClient by httpClientLazy

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        MobileScreenHelper.applyImmersiveFullscreen(window, this)
        setContentView(R.layout.activity_main)

        db = ZenDatabaseHelper.getInstance(this)
        settingsManager = SettingsManager(this)

        initViews()
        setupAdapters()
        setupNavigation()
        setupBackHandler()
        MobileScreenHelper.applyImmersiveFullscreen(window, this)

        val shouldRestoreFromPlayer = navPrefs.getBoolean(KEY_AWAITING_PLAYER_RETURN, false)
        val shouldRestore = savedInstanceState != null ||
            shouldRestoreFromPlayer ||
            ZenTvApplication.hasActiveNavigationSession
        if (shouldRestore) {
            restoreNavigationState(savedInstanceState)
        } else {
            // Always start on Favorites tab when opening the app fresh
            selectTab(1)
            navTabFavorites.requestFocus()
            if (!navPrefs.getBoolean(KEY_STORAGE_PROMPTED, false)) {
                navPrefs.edit().putBoolean(KEY_STORAGE_PROMPTED, true).apply()
                checkAndRequestStoragePermission()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        MobileScreenHelper.applyImmersiveFullscreen(window, this)
        backKeyDownInWindow = false
        if (awaitingPlayerReturn) {
            awaitingPlayerReturn = false
            returnedFromPlayerElapsedMs = SystemClock.elapsedRealtime()
            navPrefs.edit().putBoolean(KEY_AWAITING_PLAYER_RETURN, false).apply()
            restoreLastPlayedFocus()
        }
    }

    override fun onPause() {
        super.onPause()
        cancelMatchesWork()
        if (!isFinishing) {
            ZenTvApplication.hasActiveNavigationSession = true
        }
        persistNavigationState(awaitingPlayer = awaitingPlayerReturn)
    }

    override fun onDestroy() {
        cancelMatchesWork()
        if (isFinishing) {
            ZenTvApplication.hasActiveNavigationSession = false
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            MobileScreenHelper.applyImmersiveFullscreen(window, this)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!MobileScreenHelper.isTelevisionDevice(this)) {
            MobileScreenHelper.applyImmersiveFullscreen(window, this)
            applyMobileAdaptiveLayout(newConfig)
            updateAdaptiveGridSpans(newConfig)
            if (::stalkerController.isInitialized) {
                stalkerController.onConfigurationChanged(newConfig)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        cancelMatchesWork()
        if (awaitingPlayerReturn) {
            // Release Favorites image cache & DB scratch buffers safely without mutating active RecyclerView pools
            TvImageLoader.get(this).releaseForPlayback()
            if (httpClientLazy.isInitialized()) {
                Thread { runCatching { httpClient.connectionPool.evictAll() } }.apply {
                    isDaemon = true
                    start()
                }
            }
            SQLiteDatabase.releaseMemory()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (SystemClock.elapsedRealtime() - returnedFromPlayerElapsedMs < PLAYER_RETURN_BACK_GUARD_MS) {
                return true
            }
            if (event.action == KeyEvent.ACTION_DOWN) {
                backKeyDownInWindow = true
            } else if (event.action == KeyEvent.ACTION_UP) {
                if (!backKeyDownInWindow) {
                    // Drop orphan ACTION_UP leaked when closing an external player window
                    return true
                }
                backKeyDownInWindow = false
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, currentTab)
        outState.putInt(KEY_LEVEL, browseLevel)
        outState.putString(KEY_PLAYLIST_ID, activePlaylist?.id)
        outState.putString(KEY_CATEGORY, activeCategory)
        outState.putBoolean(KEY_RETURN_TO_FAV, returnToFavoritesOnBack)
        outState.putString(KEY_SEARCH, currentSearchQuery)
        outState.putInt(KEY_CHANNEL_POS, lastPlayedChannelPos)
        outState.putString(KEY_CHANNEL_ID, lastPlayedChannelId)
        outState.putLong(KEY_CHANNEL_ORDER, lastPlayedChannelOrder)
        outState.putBoolean(KEY_IN_FAV_TAB, lastPlayedInFavorites)
        outState.putBoolean(KEY_IN_STALKER_TAB, lastPlayedInStalker)
        outState.putBoolean(KEY_IN_MATCHES_TAB, lastPlayedInMatches)
        outState.putInt(KEY_MATCH_POS, lastPlayedMatchPos)
        outState.putInt(KEY_STALKER_POS, lastPlayedStalkerPos)
        outState.putString(KEY_STALKER_ID, lastPlayedStalkerId)
        val stalkerState = if (::stalkerController.isInitialized) {
            stalkerController.exportStateJson()
        } else {
            navPrefs.getString(KEY_STALKER_STATE, null)
        }
        outState.putString(KEY_STALKER_STATE, stalkerState)
        persistNavigationState(awaitingPlayer = awaitingPlayerReturn)
    }

    companion object {
        private const val KEY_TAB = "nav_tab"
        private const val KEY_LEVEL = "nav_level"
        private const val KEY_PLAYLIST_ID = "nav_playlist_id"
        private const val KEY_CATEGORY = "nav_category"
        private const val KEY_RETURN_TO_FAV = "nav_return_to_fav"
        private const val KEY_SEARCH = "nav_search"
        private const val KEY_CHANNEL_POS = "nav_channel_pos"
        private const val KEY_CHANNEL_ID = "nav_channel_id"
        private const val KEY_CHANNEL_ORDER = "nav_channel_order"
        private const val KEY_IN_FAV_TAB = "nav_in_fav_tab"
        private const val KEY_IN_STALKER_TAB = "nav_in_stalker_tab"
        private const val KEY_IN_MATCHES_TAB = "nav_in_matches_tab"
        private const val KEY_MATCH_POS = "nav_match_pos"
        private const val KEY_STALKER_POS = "nav_stalker_pos"
        private const val KEY_STALKER_ID = "nav_stalker_id"
        private const val KEY_STALKER_STATE = "nav_stalker_state"
        private const val KEY_AWAITING_PLAYER_RETURN = "nav_awaiting_player"
        private const val KEY_STORAGE_PROMPTED = "storage_prompted_once"
        private const val SEARCH_COUNT_CAP = 10000
        private const val PLAYER_RETURN_BACK_GUARD_MS = 850L
    }

    private fun getPlaylistAndCategorySpanCount(
        config: Configuration = latestConfig ?: resources.configuration
    ): Int {
        if (MobileScreenHelper.isTelevisionDevice(this)) {
            val isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
            return if (isLandscape) 2 else 1
        }
        val contentW = MobileScreenHelper.getEffectiveContentWidthDp(this, config)
        return if (contentW >= 520) 2 else 1
    }

    private fun getChannelSpanCount(
        config: Configuration = latestConfig ?: resources.configuration
    ): Int {
        if (MobileScreenHelper.isTelevisionDevice(this)) {
            val isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
            if (!isLandscape) return 1
            // 3 columns on TV/wide landscape (>= 700dp), 2 columns on narrower phone landscape so names never cut
            return if (config.screenWidthDp >= 700) 3 else 2
        }
        val contentW = MobileScreenHelper.getEffectiveContentWidthDp(this, config)
        return when {
            contentW >= 520 -> 3
            contentW >= 280 -> 2
            else -> 1
        }
    }

    private fun getFavoritesSpanCount(
        config: Configuration = latestConfig ?: resources.configuration
    ): Int {
        if (MobileScreenHelper.isTelevisionDevice(this)) {
            val chSpan = getChannelSpanCount(config)
            return if (chSpan == 3) 6 else chSpan
        }
        val contentW = MobileScreenHelper.getEffectiveContentWidthDp(this, config)
        return when {
            contentW >= 520 -> 6
            contentW >= 280 -> 2
            else -> 1
        }
    }

    private fun dpToPx(dp: Float): Int = (dp * resources.displayMetrics.density).toInt()

    private fun applyMobileAdaptiveLayout(config: Configuration = resources.configuration) {
        if (MobileScreenHelper.isTelevisionDevice(this)) return
        latestConfig = Configuration(config)

        val isPortrait = MobileScreenHelper.isPortrait(this, config)
        val isShortLandscape = MobileScreenHelper.isShortLandscape(this, config)
        val screenWidthDp = MobileScreenHelper.getScreenWidthDp(this, config)

        val navTabs = listOf(
            Triple(navTabPlaylists, ivNavPlaylists, tvNavPlaylists),
            Triple(navTabFavorites, ivNavFavorites, tvNavFavorites),
            Triple(navTabStalker, ivNavStalker, tvNavStalker),
            Triple(navTabMatches, ivNavMatches, tvNavMatches),
            Triple(navTabSettings, ivNavSettings, tvNavSettings)
        )

        if (isPortrait) {
            rootMainContainer.orientation = LinearLayout.VERTICAL

            navRail.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            navRail.setPadding(dpToPx(12f), dpToPx(10f), dpToPx(12f), dpToPx(8f))

            llNavTopRow.setPadding(0, 0, 0, dpToPx(6f))
            llNavHeader.setPadding(dpToPx(4f), 0, dpToPx(8f), 0)
            tvBrandTitle.textSize = 20f

            if (btnAddPlaylist.parent !== llNavTopRow) {
                (btnAddPlaylist.parent as? ViewGroup)?.removeView(btnAddPlaylist)
                llNavTopRow.addView(btnAddPlaylist)
            }
            btnAddPlaylist.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dpToPx(34f)
            )
            btnAddPlaylist.minWidth = 0
            btnAddPlaylist.minimumWidth = 0
            btnAddPlaylist.setPadding(dpToPx(12f), 0, dpToPx(12f), 0)
            btnAddPlaylist.textSize = 11.5f

            llRailSearch.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(38f)
            ).apply {
                bottomMargin = dpToPx(8f)
            }

            vNavSpacer.visibility = View.GONE
            llNavTabsContainer.orientation = LinearLayout.HORIZONTAL

            navTabs.forEachIndexed { idx, (tab, icon, label) ->
                tab.layoutParams = LinearLayout.LayoutParams(0, dpToPx(50f), 1f).apply {
                    marginEnd = if (idx < navTabs.lastIndex) dpToPx(4f) else 0
                    bottomMargin = 0
                }
                tab.orientation = LinearLayout.VERTICAL
                tab.gravity = Gravity.CENTER
                tab.setPadding(dpToPx(4f), dpToPx(4f), dpToPx(4f), dpToPx(4f))

                val iconPx = dpToPx(20f)
                icon.layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)

                label.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = 0
                    topMargin = dpToPx(2f)
                }
                label.textSize = 10.5f
                label.maxLines = 1
                label.ellipsize = TextUtils.TruncateAt.END
                label.gravity = Gravity.CENTER
            }

            mainContentContainer.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            mainContentContainer.setPadding(dpToPx(12f), dpToPx(8f), dpToPx(12f), dpToPx(8f))

            val compactTopBar = screenWidthDp < 480
            tvMainTitle.textSize = if (compactTopBar) 15f else 17f
            (btnAddStalkerPortal.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = if (compactTopBar) dpToPx(32f) else dpToPx(36f)
                lp.marginStart = dpToPx(8f)
                btnAddStalkerPortal.layoutParams = lp
            }
            btnAddStalkerPortal.setPadding(
                dpToPx(if (compactTopBar) 10f else 14f),
                0,
                dpToPx(if (compactTopBar) 10f else 14f),
                0
            )
            btnAddStalkerPortal.textSize = if (compactTopBar) 11f else 12f
            (btnRefreshMatches.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = dpToPx(48f)
                lp.marginStart = dpToPx(8f)
                btnRefreshMatches.layoutParams = lp
            }
            btnRefreshMatches.setPadding(
                dpToPx(if (compactTopBar) 10f else 12f),
                0,
                dpToPx(if (compactTopBar) 10f else 14f),
                0
            )
            (btnPlaylistBack.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = if (compactTopBar) dpToPx(30f) else dpToPx(34f)
                lp.marginEnd = dpToPx(if (compactTopBar) 8f else 12f)
                btnPlaylistBack.layoutParams = lp
            }
            tvBreadcrumb.maxWidth = if (compactTopBar) dpToPx(90f) else Int.MAX_VALUE
            tvBreadcrumb.maxLines = 1
            tvBreadcrumb.ellipsize = TextUtils.TruncateAt.END
        } else {
            rootMainContainer.orientation = LinearLayout.HORIZONTAL

            val railWidthPx = dpToPx(if (isShortLandscape) 176f else 210f)
            navRail.layoutParams = LinearLayout.LayoutParams(
                railWidthPx,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            val vPad = dpToPx(if (isShortLandscape) 8f else 16f)
            val hPad = dpToPx(if (isShortLandscape) 10f else 12f)
            navRail.setPadding(hPad, vPad, hPad, vPad)

            llNavTopRow.setPadding(0, 0, 0, dpToPx(if (isShortLandscape) 4f else 10f))
            llNavHeader.setPadding(dpToPx(11f), 0, 0, 0)
            tvBrandTitle.textSize = if (isShortLandscape) 20f else 24f

            if (btnAddPlaylist.parent !== navRail) {
                (btnAddPlaylist.parent as? ViewGroup)?.removeView(btnAddPlaylist)
                navRail.addView(btnAddPlaylist)
            }
            vNavSpacer.visibility = View.VISIBLE
            btnAddPlaylist.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(if (isShortLandscape) 38f else 44f)
            )
            btnAddPlaylist.setPadding(dpToPx(14f), 0, dpToPx(14f), 0)
            btnAddPlaylist.textSize = if (isShortLandscape) 12f else 13f

            llRailSearch.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(if (isShortLandscape) 36f else 42f)
            ).apply {
                bottomMargin = dpToPx(if (isShortLandscape) 6f else 12f)
            }

            llNavTabsContainer.orientation = LinearLayout.VERTICAL
            val tabHeightPx = dpToPx(if (isShortLandscape) 38f else 48f)
            val tabMarginPx = dpToPx(if (isShortLandscape) 4f else 6f)
            val iconPx = dpToPx(if (isShortLandscape) 20f else 25f)

            for ((tab, icon, label) in navTabs) {
                tab.layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    tabHeightPx
                ).apply {
                    marginEnd = 0
                    bottomMargin = tabMarginPx
                }
                tab.orientation = LinearLayout.HORIZONTAL
                tab.gravity = Gravity.CENTER_VERTICAL
                tab.setPadding(dpToPx(12f), 0, dpToPx(12f), 0)

                icon.layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)

                label.layoutParams = LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginStart = dpToPx(12f)
                    topMargin = 0
                }
                label.textSize = if (isShortLandscape) 12.5f else 13.5f
                label.maxLines = 1
                label.ellipsize = TextUtils.TruncateAt.END
                label.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }

            mainContentContainer.layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.MATCH_PARENT,
                1f
            )
            mainContentContainer.setPadding(
                dpToPx(14f),
                dpToPx(if (isShortLandscape) 10f else 16f),
                dpToPx(14f),
                dpToPx(if (isShortLandscape) 8f else 12f)
            )

            tvMainTitle.textSize = if (isShortLandscape) 16f else 18f
            (btnAddStalkerPortal.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = dpToPx(36f)
                lp.marginStart = dpToPx(10f)
                btnAddStalkerPortal.layoutParams = lp
            }
            btnAddStalkerPortal.setPadding(dpToPx(14f), 0, dpToPx(14f), 0)
            btnAddStalkerPortal.textSize = 12f
            (btnRefreshMatches.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = dpToPx(48f)
                lp.marginStart = dpToPx(10f)
                btnRefreshMatches.layoutParams = lp
            }
            btnRefreshMatches.setPadding(dpToPx(12f), 0, dpToPx(14f), 0)
            (btnPlaylistBack.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.height = dpToPx(34f)
                lp.marginEnd = dpToPx(12f)
                btnPlaylistBack.layoutParams = lp
            }
            tvBreadcrumb.maxWidth = Int.MAX_VALUE
        }
    }

    private fun updateAdaptiveGridSpans(config: Configuration = resources.configuration) {
        if (MobileScreenHelper.isTelevisionDevice(this)) return

        val playlistSpan = getPlaylistAndCategorySpanCount(config)
        val channelSpan = getChannelSpanCount(config)
        val favSpan = getFavoritesSpanCount(config)

        (rvPlaylists.layoutManager as? GridLayoutManager)?.let { lm ->
            if (lm.spanCount != playlistSpan) {
                lm.spanCount = playlistSpan
                lm.requestLayout()
            }
        }
        (rvCategories.layoutManager as? GridLayoutManager)?.let { lm ->
            if (lm.spanCount != playlistSpan) {
                lm.spanCount = playlistSpan
                lm.requestLayout()
            }
        }
        (rvChannels.layoutManager as? GridLayoutManager)?.let { lm ->
            if (lm.spanCount != channelSpan) {
                lm.spanCount = channelSpan
                lm.requestLayout()
            }
        }
        (rvFavorites.layoutManager as? GridLayoutManager)?.let { lm ->
            if (lm.spanCount != favSpan) {
                lm.spanCount = favSpan
                lm.requestLayout()
            }
        }
    }

    private fun initViews() {
        rootMainContainer = findViewById(R.id.root_main_container)
        navRail = findViewById(R.id.nav_rail)
        llNavTopRow = findViewById(R.id.ll_nav_top_row)
        llNavHeader = findViewById(R.id.ll_nav_header)
        tvBrandTitle = findViewById(R.id.tv_brand_title)
        llNavTabsContainer = findViewById(R.id.ll_nav_tabs_container)
        vNavSpacer = findViewById(R.id.v_nav_spacer)
        mainContentContainer = findViewById(R.id.main_content_container)
        llRailSearch = findViewById(R.id.ll_rail_search)
        navTabPlaylists = findViewById(R.id.nav_tab_playlists)
        navTabFavorites = findViewById(R.id.nav_tab_favorites)
        navTabStalker = findViewById(R.id.nav_tab_stalker)
        navTabMatches = findViewById(R.id.nav_tab_matches)
        navTabSettings = findViewById(R.id.nav_tab_settings)
        ivNavPlaylists = findViewById(R.id.iv_nav_playlists)
        ivNavFavorites = findViewById(R.id.iv_nav_favorites)
        ivNavStalker = findViewById(R.id.iv_nav_stalker)
        ivNavMatches = findViewById(R.id.iv_nav_matches)
        ivNavSettings = findViewById(R.id.iv_nav_settings)
        tvNavPlaylists = findViewById(R.id.tv_nav_playlists)
        tvNavFavorites = findViewById(R.id.tv_nav_favorites)
        tvNavStalker = findViewById(R.id.tv_nav_stalker)
        tvNavMatches = findViewById(R.id.tv_nav_matches)
        tvNavSettings = findViewById(R.id.tv_nav_settings)
        btnAddPlaylist = findViewById(R.id.btn_add_playlist)

        etSearchQuery = findViewById(R.id.et_search_query)
        btnClearSearch = findViewById(R.id.btn_clear_search)

        contentFlipper = findViewById(R.id.content_flipper)
        contentFlipper.setInAnimation(this, R.anim.anim_fade_slide_in)
        contentFlipper.setOutAnimation(this, R.anim.anim_fade_slide_out)

        btnPlaylistBack = findViewById(R.id.btn_playlist_back)
        tvBreadcrumb = findViewById(R.id.tv_breadcrumb)
        tvMainTitle = findViewById(R.id.tv_main_title)
        tvBreadcrumbBadge = findViewById(R.id.tv_breadcrumb_badge)
        btnAddStalkerPortal = findViewById(R.id.btn_add_stalker_portal)
        btnRefreshMatches = findViewById(R.id.btn_refresh_matches)
        progressLoading = findViewById(R.id.progress_loading)

        layoutPlaylistEmpty = findViewById(R.id.layout_playlist_empty)
        tvPlaylistEmpty = findViewById(R.id.tv_playlist_empty)
        tvPlaylistEmptySub = findViewById(R.id.tv_playlist_empty_sub)
        btnEmptyAddPlaylist = findViewById(R.id.btn_empty_add_playlist)

        rvPlaylists = findViewById(R.id.rv_playlists)
        rvCategories = findViewById(R.id.rv_categories)
        rvChannels = findViewById(R.id.rv_channels)

        layoutFavoritesEmpty = findViewById(R.id.layout_favorites_empty)
        tvFavoritesEmpty = findViewById(R.id.tv_favorites_empty)
        rvFavorites = findViewById(R.id.rv_favorites)

        layoutStalkerEmpty = findViewById(R.id.layout_stalker_empty)
        btnEmptyAddStalkerPortal = findViewById(R.id.btn_empty_add_stalker_portal)
        rvStalker = findViewById(R.id.rv_stalker)

        layoutMatchesEmpty = findViewById(R.id.layout_matches_empty)
        tvMatchesEmpty = findViewById(R.id.tv_matches_empty)
        rvMatches = findViewById(R.id.rv_matches)

        rvPlayers = findViewById(R.id.rv_players)

        // Apply mobile-only cutout/IME insets and adaptive portrait/landscape chrome before grid spans
        MobileScreenHelper.installCutoutAndImeInsets(this, rootMainContainer)
        applyMobileAdaptiveLayout(resources.configuration)

        val playlistSpan = getPlaylistAndCategorySpanCount()
        val channelSpan = getChannelSpanCount()
        val sidebarProvider = { activeSidebarTabView() }

        rvPlaylists.layoutManager = TvGridLayoutManager(this, playlistSpan, sidebarProvider)
        rvPlaylists.setHasFixedSize(true)
        rvPlaylists.itemAnimator = null

        val catLm = TvGridLayoutManager(this, playlistSpan, sidebarProvider).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    // Index 0 ("All Channels") always crowns the top across full width
                    val span = getPlaylistAndCategorySpanCount()
                    return if (position == 0) span else 1
                }
            }.apply {
                isSpanIndexCacheEnabled = true
                isSpanGroupIndexCacheEnabled = true
            }
        }
        rvCategories.layoutManager = catLm
        rvCategories.setHasFixedSize(true)
        rvCategories.itemAnimator = null

        // Tight pools & zero-animator rendering tuned for up to 1,000,000 channels on 1GB RAM TV sticks
        rvChannels.layoutManager = TvGridLayoutManager(this, channelSpan, sidebarProvider)
        rvChannels.setHasFixedSize(true)
        rvChannels.setItemViewCacheSize(4)
        rvChannels.recycledViewPool.setMaxRecycledViews(0, 14)
        rvChannels.itemAnimator = null
        rvChannels.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                TvImageLoader.get(this@MainActivity)
                    .setPreloadsPaused(newState == RecyclerView.SCROLL_STATE_SETTLING)
            }
        })

        val favSpanCount = getFavoritesSpanCount()
        val favLm = TvGridLayoutManager(this, favSpanCount, sidebarProvider).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    val activeSpan = getFavoritesSpanCount()
                    if (position !in 0 until favoritesAdapter.itemCount) return activeSpan
                    return when (favoritesAdapter.getItemViewType(position)) {
                        FavoritesAdapter.VIEW_TYPE_HEADER -> activeSpan
                        FavoritesAdapter.VIEW_TYPE_CATEGORY -> when (activeSpan) {
                            6 -> 3
                            2 -> if (!MobileScreenHelper.isTelevisionDevice(this@MainActivity) &&
                                MobileScreenHelper.isPortrait(this@MainActivity)
                            ) 2 else 1
                            else -> 1
                        }
                        else -> if (activeSpan == 6) 2 else 1
                    }
                }
            }.apply {
                isSpanIndexCacheEnabled = true
                isSpanGroupIndexCacheEnabled = true
            }
        }
        rvFavorites.layoutManager = favLm
        rvFavorites.setHasFixedSize(false)
        rvFavorites.setItemViewCacheSize(4)
        rvFavorites.recycledViewPool.setMaxRecycledViews(FavoritesAdapter.VIEW_TYPE_HEADER, 3)
        rvFavorites.recycledViewPool.setMaxRecycledViews(FavoritesAdapter.VIEW_TYPE_CATEGORY, 6)
        rvFavorites.recycledViewPool.setMaxRecycledViews(FavoritesAdapter.VIEW_TYPE_CHANNEL, 12)
        rvFavorites.recycledViewPool.setMaxRecycledViews(FavoritesAdapter.VIEW_TYPE_STALKER_POSTER, 12)
        rvFavorites.itemAnimator = null
        rvFavorites.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                val fastFling = newState == RecyclerView.SCROLL_STATE_SETTLING
                favoritesAdapter.setScrolling(fastFling)
                TvImageLoader.get(this@MainActivity).setPreloadsPaused(fastFling)
            }
        })

        rvPlayers.layoutManager = TvLinearLayoutManager(this, sidebarProvider)
        rvPlayers.setHasFixedSize(false)
        rvPlayers.itemAnimator = null

        // Strict 2 matches per row grid tuned for zero-lag scrolling on low-RAM armv7a TVs & phones
        rvMatches.layoutManager = TvGridLayoutManager(this, 2, sidebarProvider)
        rvMatches.setHasFixedSize(true)
        rvMatches.setItemViewCacheSize(4)
        rvMatches.recycledViewPool.setMaxRecycledViews(0, 10)
        rvMatches.itemAnimator = null
        rvMatches.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                TvImageLoader.get(this@MainActivity)
                    .setPreloadsPaused(newState == RecyclerView.SCROLL_STATE_SETTLING)
            }
        })

        stalkerController = StalkerController(
            activity = this,
            db = db,
            stalkerClient = StalkerPortalClient(httpClient),
            rvStalker = rvStalker,
            layoutEmpty = layoutStalkerEmpty,
            btnEmptyAdd = btnEmptyAddStalkerPortal,
            progressLoading = progressLoading,
            sidebarProvider = sidebarProvider,
            topBarTargetProvider = {
                if (stalkerController.level == 0) btnAddStalkerPortal else btnPlaylistBack
            },
            onTopBarUpdate = { updateContentTopBar() },
            onBadgeUpdate = { badge ->
                if (currentTab == 2 && !badge.isNullOrBlank()) {
                    tvBreadcrumbBadge.text = badge
                    tvBreadcrumbBadge.visibility = View.VISIBLE
                } else if (currentTab == 2) {
                    tvBreadcrumbBadge.visibility = View.GONE
                }
            },
            onOpenFromFavorites = {
                currentTab = 2
                contentFlipper.displayedChild = 2
                navTabPlaylists.isSelected = false
                navTabFavorites.isSelected = true
                navTabStalker.isSelected = false
                navTabMatches.isSelected = false
                navTabSettings.isSelected = false
                updateContentTopBar()
            },
            onReturnToFavorites = { selectTab(1) },
            onFavoritesDirty = { favoritesDirty = true },
            onStateChanged = { persistNavigationState(awaitingPlayer = awaitingPlayerReturn) },
            onLaunchPlayback = { streamUrl, headers, title, itemId, pos, fromFav, isVod, subtitleUrl ->
                playStalkerStream(streamUrl, headers, title, itemId, pos, fromFav, isVod, subtitleUrl)
            }
        )

        // Apply focus highlights with scale = 1.0f to guarantee zero overflow
        FocusUtils.applyFocusHighlight(navTabPlaylists, scale = 1.0f)
        FocusUtils.applyPressFeedback(navTabPlaylists)
        FocusUtils.applyFocusHighlight(navTabFavorites, scale = 1.0f)
        FocusUtils.applyPressFeedback(navTabFavorites)
        FocusUtils.applyFocusHighlight(navTabStalker, scale = 1.0f)
        FocusUtils.applyPressFeedback(navTabStalker)
        FocusUtils.applyFocusHighlight(navTabMatches, scale = 1.0f)
        FocusUtils.applyPressFeedback(navTabMatches)
        FocusUtils.applyFocusHighlight(navTabSettings, scale = 1.0f)
        FocusUtils.applyPressFeedback(navTabSettings)

        FocusUtils.applyFocusHighlight(btnAddPlaylist, scale = 1.0f)
        FocusUtils.applyPressFeedback(btnAddPlaylist)
        FocusUtils.applyFocusHighlight(btnPlaylistBack, scale = 1.0f)
        FocusUtils.applyPressFeedback(btnPlaylistBack)
        FocusUtils.applyFocusHighlight(btnAddStalkerPortal, scale = 1.0f)
        FocusUtils.applyPressFeedback(btnAddStalkerPortal)
        FocusUtils.applyFocusHighlight(btnRefreshMatches, scale = 1.0f)
        FocusUtils.applyPressFeedback(btnRefreshMatches)

        FocusUtils.applyFocusHighlight(btnEmptyAddPlaylist, scale = 1.0f)
        FocusUtils.applyPressFeedback(btnEmptyAddPlaylist)
        btnEmptyAddPlaylist.setOnClickListener {
            showAddPlaylistDialog()
        }

        FocusUtils.applyFocusHighlight(btnEmptyAddStalkerPortal, scale = 1.0f)
        FocusUtils.applyPressFeedback(btnEmptyAddStalkerPortal)
        btnAddStalkerPortal.setOnClickListener {
            stalkerController.showAddPortalDialog()
        }
        btnEmptyAddStalkerPortal.setOnClickListener {
            stalkerController.showAddPortalDialog()
        }
        btnRefreshMatches.setOnClickListener {
            loadTodayMatches(focusGrid = false)
        }
    }

    private fun setupAdapters() {
        playlistAdapter = PlaylistAdapter(
            onPlaylistClick = { playlist -> openPlaylist(playlist) },
            onPlaylistDelete = { playlist -> deletePlaylist(playlist) },
            onPlaylistRename = { playlist -> showRenamePlaylistDialog(playlist) }
        )
        rvPlaylists.adapter = playlistAdapter

        categoryAdapter = CategoryAdapter(
            allChannelsLabel = getString(R.string.category_all),
            onCategoryClick = { category -> openCategory(category.name, category.count) },
            onCategoryLongClick = { category, pos -> toggleCategoryFavorite(category, pos) }
        )
        rvCategories.adapter = categoryAdapter

        channelAdapter = PagedChannelAdapter(
            onChannelClick = { channel, pos ->
                lastPlayedInFavorites = false
                lastPlayedChannelPos = pos
                lastPlayedChannelId = channel.id
                lastPlayedChannelOrder = channel.sortOrder
                playChannel(channel)
            },
            onChannelToggleFavorite = { channel, pos -> toggleChannelFavoritePaged(channel, pos) }
        )
        cachedCategoryAdapter = ChannelAdapter(
            onChannelClick = { channel ->
                lastPlayedInFavorites = false
                lastPlayedChannelId = channel.id
                lastPlayedChannelOrder = channel.sortOrder
                playChannel(channel)
            },
            onChannelToggleFavorite = { channel, pos -> toggleChannelFavoritePaged(channel, pos) }
        )
        rvChannels.adapter = channelAdapter

        channelAdapter.addLoadStateListener { loadStates ->
            if (browseLevel == 2 && currentTab == 0) {
                val refreshDone = loadStates.refresh is LoadState.NotLoading
                if (refreshDone) {
                    val isEmpty = channelAdapter.itemCount == 0
                    if (isEmpty) {
                        layoutPlaylistEmpty.visibility = View.VISIBLE
                        btnEmptyAddPlaylist.visibility = View.GONE
                        if (currentSearchQuery.isNotEmpty()) {
                            tvPlaylistEmpty.text = getString(R.string.empty_search)
                            tvPlaylistEmptySub.visibility = View.VISIBLE
                            tvPlaylistEmptySub.text = "Try another channel name or clear the search."
                        } else {
                            tvPlaylistEmpty.text = getString(R.string.empty_channels)
                            tvPlaylistEmptySub.visibility = View.GONE
                        }
                    } else {
                        layoutPlaylistEmpty.visibility = View.GONE
                        val targetId = pendingChannelFocusId
                        val resolvedPos = when {
                            targetId != null -> {
                                val byId = channelAdapter.findPositionByChannelId(targetId)
                                if (byId != RecyclerView.NO_POSITION) byId else pendingChannelFocusPos
                            }
                            else -> pendingChannelFocusPos
                        }
                        if (resolvedPos in 0 until channelAdapter.itemCount) {
                            pendingChannelFocusId = null
                            pendingChannelFocusPos = RecyclerView.NO_POSITION
                            scrollToPositionAndFocus(rvChannels, resolvedPos)
                        }
                    }
                }
            }
        }

        favoritesAdapter = FavoritesAdapter(
            onCategoryClick = { favCat -> openFavoriteCategory(favCat) },
            onCategoryLongClick = { favCat -> removeFavoriteCategoryFromTab(favCat) },
            onChannelClick = { channel, pos ->
                lastPlayedInFavorites = true
                lastPlayedInStalker = false
                lastPlayedChannelPos = pos
                lastPlayedChannelId = channel.id
                lastPlayedChannelOrder = channel.sortOrder
                playChannel(channel)
            },
            onChannelToggleFavorite = { channel, pos -> toggleFavoriteInFavoritesTab(channel, pos) },
            onStalkerFavoriteClick = { fav, pos ->
                lastPlayedInFavorites = true
                lastPlayedInStalker = false
                lastPlayedStalkerPos = pos
                lastPlayedStalkerId = fav.id
                stalkerController.openFavorite(fav, pos)
            },
            onStalkerFavoriteRemove = { fav, _ -> removeStalkerFavoriteFromTab(fav) }
        )
        rvFavorites.adapter = favoritesAdapter

        matchesAdapter = MatchesAdapter { match, position ->
            playMatch(match, position)
        }
        rvMatches.adapter = matchesAdapter

        playerAdapter = PlayerAdapter(
            onPlayerSelected = { selectedPlayer ->
                settingsManager.setPreferredPlayer(selectedPlayer)
                Toast.makeText(this, "${selectedPlayer.label} selected", Toast.LENGTH_SHORT).show()
            },
            onLiveM3u8Toggled = { enabled ->
                settingsManager.setLiveM3u8Enabled(enabled)
                val msg = if (enabled) "Live TV HLS (.m3u8) enabled" else "Live TV HLS (.m3u8) disabled"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            },
            onGeminiApiKeyClick = {
                GeminiApiKeyDialog(
                    context = this,
                    initialKey = settingsManager.getGeminiApiKey(),
                    onCancelledOrDismissed = { rvPlayers.requestFocus() },
                    onSaveKey = { newKey ->
                        settingsManager.setGeminiApiKey(newKey)
                        playerAdapter.updateGeminiApiKey(newKey)
                        if (newKey.isNotBlank()) {
                            ChannelLogoEnricher.resetNotFoundAndEnqueue(this, lifecycleScope) {
                                refreshUiAfterLogoEnrichment()
                            }
                            Toast.makeText(
                                this,
                                "Gemini 3.1 Flash Lite logo AI enabled",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(this, "Gemini API key cleared", Toast.LENGTH_SHORT).show()
                        }
                        rvPlayers.requestFocus()
                    }
                ).show()
            }
        )
        rvPlayers.adapter = playerAdapter
    }

    private fun setupNavigation() {
        navTabPlaylists.setOnClickListener {
            returnToFavoritesOnBack = false
            if (currentTab == 0 && browseLevel > 0) {
                loadPlaylists()
            } else {
                selectTab(0)
            }
        }
        navTabFavorites.setOnClickListener {
            returnToFavoritesOnBack = false
            selectTab(1)
        }
        navTabStalker.setOnClickListener {
            returnToFavoritesOnBack = false
            if (currentTab == 2 && stalkerController.level > 0) {
                stalkerController.loadPortals(focusGrid = true)
            } else {
                selectTab(2)
            }
        }
        navTabMatches.setOnClickListener {
            returnToFavoritesOnBack = false
            selectTab(4)
        }
        navTabSettings.setOnClickListener {
            returnToFavoritesOnBack = false
            selectTab(3)
        }

        // D-pad right from any navigation rail item jumps smoothly to active content
        val navKeyHandler = View.OnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                focusContentFromNav()
                true
            } else {
                false
            }
        }
        navTabPlaylists.setOnKeyListener(navKeyHandler)
        navTabFavorites.setOnKeyListener(navKeyHandler)
        navTabStalker.setOnKeyListener(navKeyHandler)
        navTabMatches.setOnKeyListener(navKeyHandler)
        navTabSettings.setOnKeyListener(navKeyHandler)
        btnAddPlaylist.setOnKeyListener(navKeyHandler)

        btnAddPlaylist.setOnClickListener { showAddPlaylistDialog() }

        // Search Bar: cursor strictly hidden on TV until explicitly clicked / D-pad OK pressed
        etSearchQuery.isCursorVisible = false
        etSearchQuery.isFocusable = true
        etSearchQuery.isFocusableInTouchMode = false

        val activateSearchInput = {
            etSearchQuery.isFocusableInTouchMode = true
            etSearchQuery.isCursorVisible = true
            etSearchQuery.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(etSearchQuery, InputMethodManager.SHOW_IMPLICIT)
        }

        etSearchQuery.setOnClickListener { activateSearchInput() }

        etSearchQuery.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        activateSearchInput()
                        return@setOnKeyListener true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        focusContentFromNav()
                        return@setOnKeyListener true
                    }
                }
            }
            false
        }

        etSearchQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                deactivateSearchCursor()
                focusContentFromNav()
                true
            } else {
                false
            }
        }

        etSearchQuery.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                deactivateSearchCursor()
            }
        }

        etSearchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim() ?: ""
                btnClearSearch.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
                if (isRestoringUi || query == currentSearchQuery) return

                searchJob?.cancel()
                searchJob = lifecycleScope.launch {
                    delay(220)
                    currentSearchQuery = query
                    handleSearchQueryChanged()
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnClearSearch.setOnClickListener {
            etSearchQuery.setText("")
            currentSearchQuery = ""
            btnClearSearch.visibility = View.GONE
            deactivateSearchCursor()
            handleSearchQueryChanged()
        }

        btnPlaylistBack.setOnClickListener {
            if (currentTab == 2) {
                stalkerController.handleBack()
            } else {
                handleBackInsidePlaylists()
            }
        }
    }

    private fun activeSidebarTabView(): View {
        return when {
            currentTab == 0 && returnToFavoritesOnBack -> navTabFavorites
            currentTab == 0 -> navTabPlaylists
            currentTab == 1 -> navTabFavorites
            currentTab == 2 && stalkerController.returnToFavoritesOnBack -> navTabFavorites
            currentTab == 2 -> navTabStalker
            currentTab == 4 -> navTabMatches
            else -> navTabSettings
        }
    }

    private fun deactivateSearchCursor() {
        etSearchQuery.isCursorVisible = false
        etSearchQuery.isFocusableInTouchMode = false
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(etSearchQuery.windowToken, 0)
        MobileScreenHelper.applyImmersiveFullscreen(window, this)
    }

    private fun showAddPlaylistDialog() {
        AddPlaylistDialog(
            context = this,
            onAddUrl = { name, url -> importPlaylistFromUrl(name, url) },
            onAddFile = { name, file -> importPlaylistFromFile(name, file, autoOpen = true) }
        ).show()
    }

    private fun handleSearchQueryChanged() {
        val searchFocused = etSearchQuery.hasFocus() || etSearchQuery.isCursorVisible
        if (currentTab == 2) {
            stalkerController.handleSearch(currentSearchQuery, focusGrid = !searchFocused)
            return
        }
        if (currentTab != 0 && currentSearchQuery.isEmpty()) {
            return
        }
        if (currentTab != 0) {
            selectTab(0, focusTarget = false)
        }

        val cachedFavCat = showingCachedFavoriteCategory
        if (currentTab == 0 && browseLevel == 2 && cachedFavCat != null) {
            displayCachedM3uFavoriteCategory(cachedFavCat, focusGrid = !searchFocused)
            return
        }

        if (currentSearchQuery.isEmpty()) {
            if (browseLevel == 2) {
                loadChannelsForActiveSelection(focusGrid = !searchFocused)
            }
            return
        }

        if (browseLevel != 2) {
            lifecycleScope.launch {
                val targetPlaylist = activePlaylist ?: withContext(Dispatchers.IO) { db.getPlaylists().firstOrNull() }
                if (targetPlaylist != null) {
                    showingCachedFavoriteCategory = null
                    activePlaylist = targetPlaylist
                    browseLevel = 2
                    activeCategory = null
                    rvPlaylists.visibility = View.GONE
                    rvCategories.visibility = View.GONE
                    rvChannels.visibility = View.VISIBLE
                    updateContentTopBar()
                    // Keep focus in search input while typing so user is never kicked out after 1 letter
                    loadChannelsForActiveSelection(focusGrid = !searchFocused)
                }
            }
        } else {
            loadChannelsForActiveSelection(focusGrid = !searchFocused)
        }
    }

    private fun focusContentFromNav() {
        when (currentTab) {
            0 -> {
                when {
                    rvChannels.visibility == View.VISIBLE && (rvChannels.adapter?.itemCount ?: 0) > 0 -> rvChannels.requestFocus()
                    rvCategories.visibility == View.VISIBLE && categoryAdapter.itemCount > 0 -> rvCategories.requestFocus()
                    rvPlaylists.visibility == View.VISIBLE && playlistAdapter.itemCount > 0 -> rvPlaylists.requestFocus()
                    btnEmptyAddPlaylist.visibility == View.VISIBLE -> btnEmptyAddPlaylist.requestFocus()
                    btnPlaylistBack.visibility == View.VISIBLE -> btnPlaylistBack.requestFocus()
                }
            }
            1 -> {
                if (rvFavorites.visibility == View.VISIBLE && favoritesAdapter.itemCount > 0) {
                    rvFavorites.requestFocus()
                }
            }
            2 -> {
                when {
                    rvStalker.visibility == View.VISIBLE && stalkerController.adapter.itemCount > 0 -> rvStalker.requestFocus()
                    btnEmptyAddStalkerPortal.visibility == View.VISIBLE -> btnEmptyAddStalkerPortal.requestFocus()
                    btnAddStalkerPortal.visibility == View.VISIBLE -> btnAddStalkerPortal.requestFocus()
                    btnPlaylistBack.visibility == View.VISIBLE -> btnPlaylistBack.requestFocus()
                }
            }
            3 -> {
                if (playerAdapter.itemCount > 0) {
                    rvPlayers.requestFocus()
                }
            }
            4 -> {
                if (rvMatches.visibility == View.VISIBLE && matchesAdapter.itemCount > 0) {
                    rvMatches.requestFocus()
                } else if (btnRefreshMatches.visibility == View.VISIBLE) {
                    btnRefreshMatches.requestFocus()
                }
            }
        }
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (SystemClock.elapsedRealtime() - returnedFromPlayerElapsedMs < PLAYER_RETURN_BACK_GUARD_MS) {
                    return
                }
                if (etSearchQuery.isCursorVisible) {
                    deactivateSearchCursor()
                    return
                }

                if (currentSearchQuery.isNotEmpty()) {
                    etSearchQuery.setText("")
                    currentSearchQuery = ""
                    btnClearSearch.visibility = View.GONE
                    if (currentTab == 2) {
                        stalkerController.handleSearch("", focusGrid = true)
                    } else if (browseLevel == 2) {
                        loadChannelsForActiveSelection(focusGrid = true)
                    }
                    return
                }

                if (currentTab == 0 && browseLevel > 0) {
                    handleBackInsidePlaylists()
                    return
                }

                if (currentTab == 2 && stalkerController.handleBack()) {
                    return
                }

                val focused = currentFocus
                val inSidebar = focused == navTabPlaylists ||
                    focused == navTabFavorites ||
                    focused == navTabStalker ||
                    focused == navTabMatches ||
                    focused == navTabSettings ||
                    focused == btnAddPlaylist ||
                    focused == etSearchQuery ||
                    focused == btnClearSearch

                if (!inSidebar) {
                    activeSidebarTabView().requestFocus()
                    return
                }

                if (currentTab != 1) {
                    selectTab(1)
                    navTabFavorites.requestFocus()
                    return
                }

                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })
    }

    private fun cancelMatchesWork() {
        matchesLoadJob?.cancel()
        matchesLoadJob = null
    }

    private fun selectTab(index: Int, focusTarget: Boolean = true) {
        val wasInMatches = currentTab == 4
        if (index != 4) {
            cancelMatchesWork()
            if (wasInMatches) {
                progressLoading.visibility = View.GONE
            }
        }

        currentTab = index
        contentFlipper.displayedChild = index

        navTabPlaylists.isSelected = (index == 0)
        navTabFavorites.isSelected = (index == 1)
        navTabStalker.isSelected = (index == 2)
        navTabSettings.isSelected = (index == 3)
        navTabMatches.isSelected = (index == 4)

        when (index) {
            0 -> {
                if (browseLevel == 0 && playlistAdapter.itemCount == 0) {
                    loadPlaylists()
                } else {
                    updateContentTopBar()
                }
            }
            1 -> loadFavorites(focusGrid = focusTarget)
            2 -> {
                if (stalkerController.level == 0 && stalkerController.adapter.itemCount == 0) {
                    stalkerController.loadPortals(focusGrid = focusTarget)
                } else {
                    updateContentTopBar()
                    if (focusTarget) focusContentFromNav()
                }
            }
            3 -> loadSettings(focusGrid = focusTarget)
            4 -> loadTodayMatches(focusGrid = focusTarget)
        }
    }

    // ==========================================
    // CHANNELS, CATEGORIES & PLAYLISTS BROWSING
    // ==========================================
    private fun loadPlaylists() {
        pagingJob?.cancel()
        browseLevel = 0
        showingCachedFavoriteCategory = null
        activePlaylist = null
        activeCategory = null
        if (rvChannels.adapter !== channelAdapter) {
            rvChannels.adapter = channelAdapter
        }

        lifecycleScope.launch {
            val list = cachedPlaylists ?: withContext(Dispatchers.IO) { db.getPlaylists() }.also {
                cachedPlaylists = it
            }
            if (list.isEmpty()) {
                layoutPlaylistEmpty.visibility = View.VISIBLE
                tvPlaylistEmpty.text = "Your Personal Cinema"
                tvPlaylistEmptySub.visibility = View.VISIBLE
                tvPlaylistEmptySub.text = "Add your M3U playlist URL or local file to explore live channels."
                btnEmptyAddPlaylist.visibility = View.VISIBLE
                rvPlaylists.visibility = View.GONE
            } else {
                layoutPlaylistEmpty.visibility = View.GONE
                rvPlaylists.visibility = View.VISIBLE
                playlistAdapter.submitList(list)
            }
            rvCategories.visibility = View.GONE
            rvChannels.visibility = View.GONE
            updateContentTopBar()
        }
    }

    private fun openPlaylist(playlist: Playlist) {
        pagingJob?.cancel()
        showingCachedFavoriteCategory = null
        returnToFavoritesOnBack = false
        activePlaylist = playlist
        browseLevel = 1
        activeCategory = null

        lifecycleScope.launch {
            val allLabel = getString(R.string.category_all)
            val memCached = cachedCategoriesByPlaylist[playlist.id]
            val combinedCategories: List<CategorySummary>

            if (memCached != null) {
                combinedCategories = memCached
            } else {
                val (categories, favCatIds, hasCached) = withContext(Dispatchers.IO) {
                    Triple(
                        db.getCategories(playlist.id),
                        db.getFavoriteCategoryIds(playlist.id),
                        db.hasCachedPlaylist(playlist.id)
                    )
                }

                // If Android cleared app cache on critical storage while URL playlist exists, rebuild cache once
                if (!hasCached && playlist.channelCount > 0 && playlist.sourceType == "URL") {
                    importPlaylistFromUrl(playlist.name, playlist.sourcePath, existingPlaylistId = playlist.id)
                    return@launch
                }

                combinedCategories = ArrayList<CategorySummary>(categories.size + 1).apply {
                    val allId = db.buildFavoriteCategoryId(playlist.id, allLabel, isAllChannels = true)
                    add(CategorySummary(allLabel, playlist.channelCount, isFavorite = favCatIds.contains(allId)))
                    for (cat in categories) {
                        val catId = db.buildFavoriteCategoryId(playlist.id, cat.name, isAllChannels = false)
                        add(cat.copy(isFavorite = favCatIds.contains(catId)))
                    }
                }
                cachedCategoriesByPlaylist[playlist.id] = combinedCategories
            }

            rvPlaylists.visibility = View.GONE
            rvChannels.visibility = View.GONE
            rvCategories.visibility = View.VISIBLE
            layoutPlaylistEmpty.visibility = View.GONE

            categoryAdapter.submitList(combinedCategories) {
                rvCategories.scrollToPosition(0)
                rvCategories.requestFocus()
            }
            updateContentTopBar()
        }
    }

    private fun openCategory(categoryName: String, knownCount: Int? = null) {
        val playlist = activePlaylist
        val isAll = categoryName == getString(R.string.category_all)
        val favCat = if (playlist != null) {
            db.getFavoriteCategories().find {
                it.playlistId == playlist.id &&
                    ((it.isAllChannels && isAll) || (!it.isAllChannels && it.categoryName == categoryName))
            }
        } else null

        if (favCat != null) {
            openFavoriteCategory(favCat)
            return
        }

        showingCachedFavoriteCategory = null
        returnToFavoritesOnBack = false
        browseLevel = 2
        activeCategory = if (isAll) null else categoryName
        if (rvChannels.adapter !== channelAdapter) {
            rvChannels.adapter = channelAdapter
        }
        rvCategories.visibility = View.GONE
        rvChannels.visibility = View.VISIBLE
        layoutPlaylistEmpty.visibility = View.GONE

        updateContentTopBar()
        loadChannelsForActiveSelection(focusGrid = true, knownTotalCount = knownCount)
    }

    private fun loadChannelsForActiveSelection(
        focusGrid: Boolean = true,
        knownTotalCount: Int? = null,
        restoreScrollPosition: Int = RecyclerView.NO_POSITION,
        restoreChannelId: String? = null,
        restoreSortOrder: Long = 0L
    ) {
        val cachedFav = showingCachedFavoriteCategory
        if (cachedFav != null) {
            displayCachedM3uFavoriteCategory(cachedFav, focusGrid = focusGrid)
            return
        }
        val playlist = activePlaylist ?: return
        val cat = activeCategory
        val query = currentSearchQuery.ifBlank { null }

        if (rvChannels.adapter !== channelAdapter) {
            rvChannels.adapter = channelAdapter
        }
        pagingJob?.cancel()
        countJob?.cancel()
        channelAdapter.clearOverrides()
        pendingChannelFocusPos = if (restoreScrollPosition >= 0) restoreScrollPosition else RecyclerView.NO_POSITION
        pendingChannelFocusId = restoreChannelId
        val initialAnchorOrder = if (restoreSortOrder > 0L) (restoreSortOrder - 15L).coerceAtLeast(0L) else 0L
        if (initialAnchorOrder == 0L) {
            rvChannels.scrollToPosition(if (restoreScrollPosition >= 0) restoreScrollPosition else 0)
        }

        val immediateCount = when {
            knownTotalCount != null -> knownTotalCount
            cat == null && query == null -> playlist.channelCount
            else -> null
        }

        if (immediateCount != null) {
            if (browseLevel == 2 && currentTab == 0) {
                tvBreadcrumbBadge.text = "$immediateCount CH"
                tvBreadcrumbBadge.visibility = View.VISIBLE
            }
        } else {
            countJob = lifecycleScope.launch {
                val totalCount = withContext(Dispatchers.IO) {
                    if (query != null) {
                        db.getChannelCountCapped(playlist.id, cat, query, SEARCH_COUNT_CAP)
                    } else {
                        db.getChannelCount(playlist.id, cat, null)
                    }
                }
                if (browseLevel == 2 && currentTab == 0) {
                    val label = if (query != null && totalCount >= SEARCH_COUNT_CAP) {
                        "${SEARCH_COUNT_CAP}+ CH"
                    } else {
                        "$totalCount CH"
                    }
                    tvBreadcrumbBadge.text = label
                    tvBreadcrumbBadge.visibility = View.VISIBLE
                }
            }
        }

        pagingJob = lifecycleScope.launch {
            Pager(
                config = PagingConfig(
                    pageSize = 24,
                    prefetchDistance = 12,
                    enablePlaceholders = false,
                    initialLoadSize = 36,
                    maxSize = 96
                ),
                pagingSourceFactory = {
                    ChannelPagingSource(
                        db = db,
                        playlistId = playlist.id,
                        category = cat,
                        searchQuery = query,
                        initialAnchorOrder = initialAnchorOrder
                    )
                }
            ).flow.collectLatest { pagingData ->
                channelAdapter.submitData(pagingData)
            }
        }
        if (focusGrid) {
            rvChannels.requestFocus()
        }
    }

    private fun handleBackInsidePlaylists() {
        if (returnToFavoritesOnBack) {
            returnToFavoritesOnBack = false
            showingCachedFavoriteCategory = null
            if (rvChannels.adapter !== channelAdapter) {
                rvChannels.adapter = channelAdapter
            }
            pagingJob?.cancel()
            browseLevel = 0
            activePlaylist = null
            activeCategory = null
            selectTab(1)
            return
        }
        if (browseLevel == 2) {
            showingCachedFavoriteCategory = null
            if (rvChannels.adapter !== channelAdapter) {
                rvChannels.adapter = channelAdapter
            }
            pagingJob?.cancel()
            browseLevel = 1
            activeCategory = null
            rvChannels.visibility = View.GONE
            rvCategories.visibility = View.VISIBLE
            layoutPlaylistEmpty.visibility = View.GONE
            updateContentTopBar()
            rvCategories.requestFocus()
        } else if (browseLevel == 1) {
            loadPlaylists()
            rvPlaylists.requestFocus()
        }
    }

    private fun updateContentTopBar() {
        val showAddPortalTop = currentTab == 2 && stalkerController.level == 0
        btnAddStalkerPortal.visibility = if (showAddPortalTop) View.VISIBLE else View.GONE
        if (showAddPortalTop) {
            val downTargetId = if (btnEmptyAddStalkerPortal.visibility == View.VISIBLE) {
                R.id.btn_empty_add_stalker_portal
            } else {
                R.id.rv_stalker
            }
            btnAddStalkerPortal.nextFocusDownId = downTargetId
            btnAddStalkerPortal.nextFocusLeftId = R.id.nav_tab_stalker
        }
        val showRefreshMatchesTop = currentTab == 4
        btnRefreshMatches.visibility = if (showRefreshMatchesTop) View.VISIBLE else View.GONE
        if (showRefreshMatchesTop) {
            val hasMatches = rvMatches.visibility == View.VISIBLE && matchesAdapter.itemCount > 0
            btnRefreshMatches.nextFocusDownId = if (hasMatches) R.id.rv_matches else R.id.btn_refresh_matches
            btnRefreshMatches.nextFocusLeftId = R.id.nav_tab_matches
            btnRefreshMatches.nextFocusUpId = R.id.btn_refresh_matches
        }
        when (currentTab) {
            0 -> {
                when (browseLevel) {
                    0 -> {
                        tvMainTitle.text = getString(R.string.nav_playlists)
                        btnPlaylistBack.visibility = View.GONE
                        tvBreadcrumbBadge.visibility = View.GONE
                    }
                    1 -> {
                        val pName = activePlaylist?.name ?: ""
                        tvMainTitle.text = pName
                        tvBreadcrumb.text = "Playlists"
                        btnPlaylistBack.visibility = View.VISIBLE
                        btnPlaylistBack.nextFocusLeftId = R.id.nav_tab_playlists
                        btnPlaylistBack.nextFocusDownId = R.id.rv_categories
                        tvBreadcrumbBadge.text = "${activePlaylist?.channelCount ?: 0} CH"
                        tvBreadcrumbBadge.visibility = View.VISIBLE
                    }
                    2 -> {
                        val pName = activePlaylist?.name ?: ""
                        val catName = activeCategory ?: getString(R.string.category_all)
                        tvMainTitle.text = "$pName • $catName"
                        tvBreadcrumb.text = if (returnToFavoritesOnBack) {
                            getString(R.string.nav_favorites)
                        } else {
                            "Categories"
                        }
                        btnPlaylistBack.visibility = View.VISIBLE
                        btnPlaylistBack.nextFocusLeftId = R.id.nav_tab_playlists
                        btnPlaylistBack.nextFocusDownId = R.id.rv_channels
                    }
                }
            }
            1 -> {
                tvMainTitle.text = getString(R.string.nav_favorites)
                btnPlaylistBack.visibility = View.GONE
                tvBreadcrumbBadge.visibility = View.GONE
            }
            2 -> {
                tvMainTitle.text = stalkerController.getTopBarTitle()
                if (stalkerController.level > 0) {
                    tvBreadcrumb.text = stalkerController.getBreadcrumbLabel()
                    btnPlaylistBack.visibility = View.VISIBLE
                    btnPlaylistBack.nextFocusLeftId = R.id.nav_tab_stalker
                    btnPlaylistBack.nextFocusDownId = R.id.rv_stalker
                } else {
                    btnPlaylistBack.visibility = View.GONE
                }
            }
            3 -> {
                tvMainTitle.text = getString(R.string.settings_player_title)
                btnPlaylistBack.visibility = View.GONE
                tvBreadcrumbBadge.visibility = View.GONE
            }
            4 -> {
                tvMainTitle.text = getString(R.string.nav_matches)
                btnPlaylistBack.visibility = View.GONE
                tvBreadcrumbBadge.visibility = View.GONE
            }
        }
    }

    private fun deletePlaylist(playlist: Playlist) {
        lifecycleScope.launch {
            val removedLogos = withContext(Dispatchers.IO) {
                db.deletePlaylist(playlist.id)
            }
            withContext(Dispatchers.IO) {
                val loader = TvImageLoader.get(this@MainActivity)
                for (logo in removedLogos) {
                    if (!db.isLogoUrlStillReferencedInFavorites(logo)) {
                        loader.evictLogo(logo, deletePermanent = true, context = this@MainActivity)
                    }
                }
            }
            cachedPlaylists = null
            cachedCategoriesByPlaylist.remove(playlist.id)
            favoritesDirty = true
            Toast.makeText(this@MainActivity, "Deleted '${playlist.name}'", Toast.LENGTH_SHORT).show()
            loadPlaylists()
        }
    }

    private fun showRenamePlaylistDialog(playlist: Playlist) {
        val input = EditText(this).apply {
            setText(playlist.name)
            setSelection(playlist.name.length)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.zen_text_primary))
            setBackgroundResource(R.drawable.bg_search_rail)
            setPadding(32, 24, 32, 24)
            textSize = 14f
        }

        val container = FrameLayout(this).apply {
            setPadding(48, 24, 48, 12)
            addView(input)
        }

        val dialog = AlertDialog.Builder(this, R.style.Theme_ZenTV_Dialog)
            .setTitle("Rename Playlist")
            .setView(container)
            .setPositiveButton("Save") { d, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty() && newName != playlist.name) {
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            db.renamePlaylist(playlist.id, newName)
                        }
                        cachedPlaylists = null
                        favoritesDirty = true
                        Toast.makeText(this@MainActivity, "Renamed to '$newName'", Toast.LENGTH_SHORT).show()
                        loadPlaylists()
                    }
                }
                d.dismiss()
            }
            .setNegativeButton("Cancel") { d, _ -> d.dismiss() }
            .create()

        dialog.show()
        dialog.window?.let { window ->
            MobileScreenHelper.applyImmersiveFullscreen(window, this)
            val dm = resources.displayMetrics
            val targetWidth = minOf((460 * dm.density).toInt(), (dm.widthPixels * 0.90f).toInt())
            window.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    // ==========================================
    // IMPORT PLAYLIST (URL / FILE)
    // ==========================================
    private fun importPlaylistFromUrl(
        name: String,
        url: String,
        existingPlaylistId: String? = null
    ) {
        progressLoading.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val playlist = withContext(Dispatchers.IO) {
                    val request = Request.Builder()
                        .url(url)
                        .header("User-Agent", "ZenTV/1.0 (Android TV)")
                        .build()
                    httpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            throw Exception("HTTP ${response.code}")
                        }
                        val body = response.body ?: throw Exception("Empty response body")
                        val newId = existingPlaylistId ?: UUID.randomUUID().toString()
                        body.byteStream().use { stream ->
                            db.insertPlaylistStreaming(
                                playlistId = newId,
                                name = name,
                                sourceType = "URL",
                                sourcePath = url,
                                inputStream = stream
                            )
                        }
                    }
                }
                cachedPlaylists = null
                cachedCategoriesByPlaylist.remove(playlist.id)
                progressLoading.visibility = View.GONE
                if (existingPlaylistId == null) {
                    Toast.makeText(this@MainActivity, "Added '${playlist.name}' (${playlist.channelCount} CH)", Toast.LENGTH_SHORT).show()
                }
                openPlaylist(playlist)
            } catch (_: Exception) {
                progressLoading.visibility = View.GONE
                Toast.makeText(this@MainActivity, getString(R.string.error_url_download), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun importPlaylistFromFile(name: String, file: File, autoOpen: Boolean) {
        progressLoading.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val playlist = withContext(Dispatchers.IO) {
                    val newId = UUID.randomUUID().toString()
                    FileInputStream(file).use { stream ->
                        db.insertPlaylistStreaming(
                            playlistId = newId,
                            name = name,
                            sourceType = "FILE",
                            sourcePath = file.name,
                            inputStream = stream
                        )
                    }
                }
                cachedPlaylists = null
                cachedCategoriesByPlaylist.remove(playlist.id)
                progressLoading.visibility = View.GONE
                Toast.makeText(this@MainActivity, "Loaded '${playlist.name}' (${playlist.channelCount} CH)", Toast.LENGTH_SHORT).show()
                if (autoOpen) {
                    openPlaylist(playlist)
                } else {
                    loadPlaylists()
                }
            } catch (_: Exception) {
                progressLoading.visibility = View.GONE
                Toast.makeText(this@MainActivity, getString(R.string.error_file_read), Toast.LENGTH_LONG).show()
            }
        }
    }

    // ==========================================
    // FAVORITES TAB & LONG CLICK TOGGLE
    // ==========================================
    private fun toggleCategoryFavorite(category: CategorySummary, position: Int) {
        val playlist = activePlaylist ?: return
        val isAll = category.name == getString(R.string.category_all)
        val favId = db.buildFavoriteCategoryId(
            playlistId = playlist.id,
            categoryName = if (isAll) "" else category.name,
            isAllChannels = isAll
        )
        if (!inFlightCategoryFavKeys.add(favId)) return

        lifecycleScope.launch {
            try {
                val (newState, oldLogos) = withContext(Dispatchers.IO) {
                    val cachedLogosBefore = db.getCachedCategoryLogoUrls(favId)
                    val toggled = db.toggleFavoriteCategory(
                        playlistId = playlist.id,
                        playlistName = playlist.name,
                        categoryName = if (isAll) "" else category.name,
                        isAllChannels = isAll,
                        channelCount = category.count
                    )
                    toggled to cachedLogosBefore
                }
                categoryAdapter.updateFavorite(position, newState)
                cachedCategoriesByPlaylist[playlist.id]?.let { existing ->
                    cachedCategoriesByPlaylist[playlist.id] = existing.mapIndexed { idx, item ->
                        if (idx == position) item.copy(isFavorite = newState) else item
                    }
                }
                favoritesDirty = true

                if (newState) {
                    cacheM3uFavoriteCategoryInBackground(
                        favCatId = favId,
                        playlistId = playlist.id,
                        categoryName = if (isAll) null else category.name
                    )
                } else {
                    m3uCategoryCacheJobs.remove(favId)?.cancel()
                    if (oldLogos.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            val loader = TvImageLoader.get(this@MainActivity)
                            for (logo in oldLogos) {
                                if (!db.isLogoUrlStillReferencedInFavorites(logo)) {
                                    loader.evictLogo(logo, deletePermanent = true, context = this@MainActivity)
                                }
                            }
                        }
                    }
                }

                val toastMsg = if (newState) {
                    getString(R.string.category_favorited_toast)
                } else {
                    getString(R.string.category_unfavorited_toast)
                }
                Toast.makeText(this@MainActivity, "${category.name}: $toastMsg", Toast.LENGTH_SHORT).show()
            } finally {
                inFlightCategoryFavKeys.remove(favId)
            }
        }
    }

    private fun cacheM3uFavoriteCategoryInBackground(
        favCatId: String,
        playlistId: String,
        categoryName: String?
    ) {
        m3uCategoryCacheJobs[favCatId]?.cancel()
        m3uCategoryCacheJobs[favCatId] = lifecycleScope.launch(Dispatchers.IO) {
            try {
                val channels = db.playlistCache.getChannelsWithLogos(
                    playlistId = playlistId,
                    category = categoryName,
                    limit = 2000
                )
                if (channels.isNotEmpty()) {
                    db.saveCachedFavoriteCategoryM3uItems(favCatId, channels)
                }
                ChannelLogoEnricher.enqueueMissingLogos(
                    context = this@MainActivity,
                    scope = lifecycleScope,
                    priorityFavCategoryId = favCatId
                ) {
                    refreshUiAfterLogoEnrichment()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Best-effort offline cache
            }
        }
    }

    private fun refreshUiAfterLogoEnrichment() {
        favoritesDirty = true
        if (currentTab == 1) {
            loadFavorites(focusGrid = false)
        } else if (currentTab == 0 && browseLevel == 2 && showingCachedFavoriteCategory != null) {
            showingCachedFavoriteCategory?.let { favCat ->
                displayCachedM3uFavoriteCategory(favCat, focusGrid = false)
            }
        } else if (currentTab == 2) {
            stalkerController.refreshVisibleCachedCategoryLogos()
        }
    }

    private fun buildFavoriteItems(
        categories: List<FavoriteCategory>,
        channels: List<Channel>,
        stalkerFavorites: List<StalkerFavorite>,
        stalkerHeadersByPortal: Map<String, Map<String, String>>
    ): List<FavoriteListItem> {
        val stkContainers = stalkerFavorites.filter {
            it.itemKind == StalkerItemKind.CATEGORY ||
                it.itemKind == StalkerItemKind.FOLDER ||
                it.itemKind == StalkerItemKind.SHOW
        }
        val stkChannels = stalkerFavorites.filter { it.itemKind == StalkerItemKind.CHANNEL }
        val stkVod = stalkerFavorites.filter {
            it.itemKind == StalkerItemKind.MOVIE || it.itemKind == StalkerItemKind.EPISODE
        }

        val items = ArrayList<FavoriteListItem>(
            categories.size + channels.size + stalkerFavorites.size + 4
        )
        val totalCats = categories.size + stkContainers.size
        if (totalCats > 0) {
            items.add(FavoriteListItem.Header(getString(R.string.favorites_categories_header), totalCats))
            for (cat in categories) {
                val title = if (cat.isAllChannels) getString(R.string.category_all) else cat.categoryName
                items.add(FavoriteListItem.CategoryItem(cat, title))
            }
            for (fav in stkContainers) {
                if (fav.itemKind == StalkerItemKind.SHOW) {
                    val hdrs = stalkerHeadersByPortal[fav.portalId] ?: emptyMap()
                    items.add(FavoriteListItem.StalkerMediaPosterItem(fav, hdrs))
                } else {
                    items.add(FavoriteListItem.StalkerCategoryOrFolder(fav))
                }
            }
        }
        val totalChannels = channels.size + stkChannels.size
        if (totalChannels > 0) {
            items.add(FavoriteListItem.Header(getString(R.string.favorites_channels_header), totalChannels))
            for (ch in channels) {
                items.add(FavoriteListItem.ChannelItem(ch))
            }
            for (fav in stkChannels) {
                val hdrs = stalkerHeadersByPortal[fav.portalId] ?: emptyMap()
                items.add(FavoriteListItem.StalkerChannelItem(fav, hdrs))
            }
        }
        if (stkVod.isNotEmpty()) {
            items.add(FavoriteListItem.Header("Favorite Movies & Shows", stkVod.size))
            for (fav in stkVod) {
                val hdrs = stalkerHeadersByPortal[fav.portalId] ?: emptyMap()
                items.add(FavoriteListItem.StalkerMediaPosterItem(fav, hdrs))
            }
        }
        return items
    }

    private fun loadFavorites(
        focusGrid: Boolean = true,
        restorePosition: Int = RecyclerView.NO_POSITION,
        restoreChannelId: String? = null
    ) {
        updateContentTopBar()
        if (favoritesLoaded && !favoritesDirty && restorePosition == RecyclerView.NO_POSITION && restoreChannelId == null) {
            val isEmpty = favoritesAdapter.itemCount == 0
            layoutFavoritesEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
            rvFavorites.visibility = if (isEmpty) View.GONE else View.VISIBLE
            if (focusGrid && !isEmpty) {
                rvFavorites.requestFocus()
            }
            return
        }
        lifecycleScope.launch {
            val (items, isEmpty) = withContext(Dispatchers.IO) {
                val favCategories = db.getFavoriteCategories()
                val favChannels = db.getFavorites()
                val stkFavs = db.getStalkerFavorites()
                val headersMap = if (stkFavs.isNotEmpty()) {
                    db.getStalkerPortals().associate { p ->
                        p.id to StalkerPortalClient.buildImageHeaders(p)
                    }
                } else {
                    emptyMap()
                }
                val built = buildFavoriteItems(favCategories, favChannels, stkFavs, headersMap)
                built to built.isEmpty()
            }
            favoritesLoaded = true
            favoritesDirty = false
            favoritesAdapter.submitList(items) {
                if (isEmpty) {
                    layoutFavoritesEmpty.visibility = View.VISIBLE
                    rvFavorites.visibility = View.GONE
                    if (focusGrid && etSearchQuery.hasFocus()) {
                        navTabFavorites.requestFocus()
                    }
                } else {
                    layoutFavoritesEmpty.visibility = View.GONE
                    rvFavorites.visibility = View.VISIBLE
                    val targetPos = if (restoreChannelId != null) {
                        val byCh = favoritesAdapter.findPositionByChannelId(restoreChannelId)
                        if (byCh != RecyclerView.NO_POSITION) {
                            byCh
                        } else {
                            val byStk = favoritesAdapter.findPositionByStalkerFavoriteId(restoreChannelId)
                            if (byStk != RecyclerView.NO_POSITION) byStk else restorePosition
                        }
                    } else {
                        restorePosition
                    }
                    if (targetPos in items.indices) {
                        scrollToPositionAndFocus(rvFavorites, targetPos)
                    } else if (focusGrid) {
                        rvFavorites.requestFocus()
                    }
                }
            }
            if (!isEmpty) {
                ChannelLogoEnricher.enqueueMissingLogos(this@MainActivity, lifecycleScope) {
                    refreshUiAfterLogoEnrichment()
                }
            }
        }
    }

    private fun displayCachedM3uFavoriteCategory(favCat: FavoriteCategory, focusGrid: Boolean) {
        pagingJob?.cancel()
        countJob?.cancel()
        val query = currentSearchQuery.ifBlank { null }
        if (rvChannels.adapter !== cachedCategoryAdapter) {
            rvChannels.adapter = cachedCategoryAdapter
        }
        lifecycleScope.launch {
            val channels = withContext(Dispatchers.IO) {
                db.getCachedFavoriteCategoryM3uChannels(favCat.id, query)
            }
            if (browseLevel == 2 && currentTab == 0 && showingCachedFavoriteCategory?.id == favCat.id) {
                tvBreadcrumbBadge.text = "${channels.size} CH"
                tvBreadcrumbBadge.visibility = View.VISIBLE
            }
            if (channels.isEmpty()) {
                layoutPlaylistEmpty.visibility = View.VISIBLE
                btnEmptyAddPlaylist.visibility = View.GONE
                tvPlaylistEmpty.text = if (query != null) getString(R.string.empty_search) else getString(R.string.empty_channels)
                tvPlaylistEmptySub.visibility = View.GONE
                rvChannels.visibility = View.GONE
            } else {
                layoutPlaylistEmpty.visibility = View.GONE
                rvChannels.visibility = View.VISIBLE
                cachedCategoryAdapter.submitList(channels) {
                    if (focusGrid && !isFinishing && !isDestroyed && rvChannels.isAttachedToWindow) {
                        rvChannels.scrollToPosition(0)
                        rvChannels.requestFocus()
                    }
                }
            }
        }
    }

    private fun openFavoriteCategory(favCat: FavoriteCategory) {
        lifecycleScope.launch {
            val (playlist, hasCached) = withContext(Dispatchers.IO) {
                db.getPlaylistById(favCat.playlistId) to db.hasCachedFavoriteCategoryItems(favCat.id)
            }
            if (playlist == null && !hasCached) {
                val removedLogos = withContext(Dispatchers.IO) { db.removeFavoriteCategory(favCat.id) }
                withContext(Dispatchers.IO) {
                    val loader = TvImageLoader.get(this@MainActivity)
                    for (logo in removedLogos) {
                        if (!db.isLogoUrlStillReferencedInFavorites(logo)) {
                            loader.evictLogo(logo, deletePermanent = true, context = this@MainActivity)
                        }
                    }
                }
                favoritesDirty = true
                loadFavorites()
                return@launch
            }

            returnToFavoritesOnBack = true
            currentTab = 0
            contentFlipper.displayedChild = 0
            navTabPlaylists.isSelected = false
            navTabFavorites.isSelected = true
            navTabStalker.isSelected = false
            navTabMatches.isSelected = false
            navTabSettings.isSelected = false

            activePlaylist = playlist ?: Playlist(
                id = favCat.playlistId,
                name = favCat.playlistName,
                sourceType = "CACHED",
                sourcePath = "",
                channelCount = favCat.channelCount
            )
            browseLevel = 2
            activeCategory = if (favCat.isAllChannels) null else favCat.categoryName

            rvPlaylists.visibility = View.GONE
            rvCategories.visibility = View.GONE
            rvChannels.visibility = View.VISIBLE
            layoutPlaylistEmpty.visibility = View.GONE

            if (!hasCached) {
                withContext(Dispatchers.IO) {
                    val channels = db.playlistCache.getChannelsWithLogos(
                        playlistId = favCat.playlistId,
                        category = if (favCat.isAllChannels) null else favCat.categoryName,
                        limit = 2000
                    )
                    if (channels.isNotEmpty()) {
                        db.saveCachedFavoriteCategoryM3uItems(favCat.id, channels)
                    }
                }
            }

            showingCachedFavoriteCategory = favCat
            updateContentTopBar()
            displayCachedM3uFavoriteCategory(favCat, focusGrid = true)
            ChannelLogoEnricher.enqueueMissingLogos(
                context = this@MainActivity,
                scope = lifecycleScope,
                priorityFavCategoryId = favCat.id
            ) {
                refreshUiAfterLogoEnrichment()
            }
        }
    }

    private fun removeStalkerFavoriteFromTab(fav: StalkerFavorite) {
        lifecycleScope.launch {
            val (removedLogo, catLogos) = withContext(Dispatchers.IO) {
                val catUrls = if (fav.itemKind == StalkerItemKind.CATEGORY) {
                    db.getCachedCategoryLogoUrls(fav.id)
                } else {
                    emptyList()
                }
                val logo = db.removeStalkerFavorite(fav.id)
                logo to catUrls
            }
            withContext(Dispatchers.IO) {
                val loader = TvImageLoader.get(this@MainActivity)
                if (!removedLogo.isNullOrBlank() && !db.isLogoUrlStillReferencedInFavorites(removedLogo)) {
                    loader.evictLogo(removedLogo, deletePermanent = true, context = this@MainActivity)
                }
                for (logo in catLogos) {
                    if (!db.isLogoUrlStillReferencedInFavorites(logo)) {
                        loader.evictLogo(logo, deletePermanent = true, context = this@MainActivity)
                    }
                }
            }
            favoritesDirty = true
            loadFavorites(focusGrid = false)
            Toast.makeText(
                this@MainActivity,
                "${fav.name}: ${getString(R.string.unfavorited_toast)}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun removeFavoriteCategoryFromTab(favCat: FavoriteCategory) {
        val displayTitle = if (favCat.isAllChannels) getString(R.string.category_all) else favCat.categoryName
        m3uCategoryCacheJobs.remove(favCat.id)?.cancel()
        lifecycleScope.launch {
            val removedLogos = withContext(Dispatchers.IO) {
                db.removeFavoriteCategory(favCat.id)
            }
            withContext(Dispatchers.IO) {
                val loader = TvImageLoader.get(this@MainActivity)
                for (logo in removedLogos) {
                    if (!db.isLogoUrlStillReferencedInFavorites(logo)) {
                        loader.evictLogo(logo, deletePermanent = true, context = this@MainActivity)
                    }
                }
            }
            cachedCategoriesByPlaylist.remove(favCat.playlistId)
            favoritesDirty = true
            loadFavorites(focusGrid = false)
            Toast.makeText(
                this@MainActivity,
                "$displayTitle: ${getString(R.string.category_unfavorited_toast)}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun toggleChannelFavoritePaged(channel: Channel, position: Int) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                db.toggleFavoriteWithLogo(channel.id)
            }
            channel.isFavorite = result.isFavorite
            if (rvChannels.adapter === cachedCategoryAdapter) {
                cachedCategoryAdapter.updateFavorite(position, result.isFavorite)
            } else {
                channelAdapter.updateFavorite(position, channel.id, result.isFavorite)
            }
            favoritesDirty = true

            val loader = TvImageLoader.get(this@MainActivity)
            if (result.isFavorite) {
                // Load, cache permanently on disk, and enrich missing PNG logos strictly when added to Favorites
                loader.cacheFavoriteLogo(this@MainActivity, result.logoUrl)
                lifecycleScope.launch(Dispatchers.IO) {
                    loader.cacheFavoriteLogoPermanently(this@MainActivity, result.logoUrl)
                    ChannelLogoEnricher.enqueueMissingLogos(this@MainActivity, lifecycleScope) {
                        refreshUiAfterLogoEnrichment()
                    }
                }
            } else {
                withContext(Dispatchers.IO) {
                    val logo = result.logoUrl ?: channel.logoUrl
                    if (!logo.isNullOrBlank() && !db.isLogoUrlStillReferencedInFavorites(logo)) {
                        loader.evictLogo(logo, deletePermanent = true, context = this@MainActivity)
                    }
                }
            }

            val toastMsg = if (result.isFavorite) getString(R.string.favorited_toast) else getString(R.string.unfavorited_toast)
            Toast.makeText(this@MainActivity, "${channel.name}: $toastMsg", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleFavoriteInFavoritesTab(channel: Channel, position: Int) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                db.toggleFavoriteWithLogo(channel.id)
            }
            channel.isFavorite = result.isFavorite
            if (!result.isFavorite) {
                withContext(Dispatchers.IO) {
                    val logo = result.logoUrl ?: channel.logoUrl
                    if (!logo.isNullOrBlank() && !db.isLogoUrlStillReferencedInFavorites(logo)) {
                        TvImageLoader.get(this@MainActivity)
                            .evictLogo(logo, deletePermanent = true, context = this@MainActivity)
                    }
                }
            }
            favoritesDirty = true
            loadFavorites(focusGrid = false)

            val toastMsg = if (result.isFavorite) getString(R.string.favorited_toast) else getString(R.string.unfavorited_toast)
            Toast.makeText(this@MainActivity, "${channel.name}: $toastMsg", Toast.LENGTH_SHORT).show()
        }
    }

    // ==========================================
    // TODAY'S MATCHES TAB (REFRESH ON ENTER ONLY, ZERO BACKGROUND WORK)
    // ==========================================
    private fun loadTodayMatches(
        focusGrid: Boolean = true,
        restorePosition: Int = RecyclerView.NO_POSITION
    ) {
        updateContentTopBar()
        cancelMatchesWork()
        progressLoading.visibility = View.VISIBLE

        matchesLoadJob = lifecycleScope.launch {
            try {
                val result = MatchRepository.fetchTodayMatches()
                if (currentTab != 4 || isFinishing || isDestroyed) return@launch
                progressLoading.visibility = View.GONE

                result.onSuccess { list ->
                    if (list.isEmpty()) {
                        tvMatchesEmpty.text = getString(R.string.match_empty)
                        layoutMatchesEmpty.visibility = View.VISIBLE
                        rvMatches.visibility = View.GONE
                        matchesAdapter.submitMatches(emptyList()) {
                            if (currentTab == 4) updateContentTopBar()
                        }
                    } else {
                        layoutMatchesEmpty.visibility = View.GONE
                        rvMatches.visibility = View.VISIBLE
                        matchesAdapter.submitMatches(list) {
                            if (currentTab == 4 && !isFinishing && !isDestroyed && rvMatches.isAttachedToWindow) {
                                updateContentTopBar()
                                if (restorePosition in list.indices) {
                                    scrollToPositionAndFocus(rvMatches, restorePosition)
                                } else if (focusGrid) {
                                    rvMatches.scrollToPosition(0)
                                    rvMatches.requestFocus()
                                }
                            }
                        }
                    }
                }.onFailure {
                    if (matchesAdapter.itemCount == 0) {
                        tvMatchesEmpty.text = getString(R.string.match_error_load)
                        layoutMatchesEmpty.visibility = View.VISIBLE
                        rvMatches.visibility = View.GONE
                        updateContentTopBar()
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.match_error_load),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                if (currentTab == 4) {
                    progressLoading.visibility = View.GONE
                }
            }
        }
    }

    private fun playMatch(match: SportMatch, position: Int) {
        lastPlayedInMatches = true
        lastPlayedInFavorites = false
        lastPlayedInStalker = false
        lastPlayedMatchPos = position
        awaitingPlayerReturn = true
        persistNavigationState(awaitingPlayer = true)

        val title = listOf(match.homeName, match.awayName)
            .filter { it.isNotBlank() }
            .joinToString(" ${getString(R.string.match_vs)} ")
            .ifBlank { getString(R.string.match_live_title) }

        try {
            PlayerActivity.launchMatch(
                context = this,
                watchUrl = match.watchUrl,
                externalMatchId = match.externalMatchId,
                title = title
            )
        } catch (_: Exception) {
            awaitingPlayerReturn = false
            navPrefs.edit().putBoolean(KEY_AWAITING_PLAYER_RETURN, false).apply()
            Toast.makeText(this, R.string.error_playback, Toast.LENGTH_SHORT).show()
        }
    }

    // ==========================================
    // SETTINGS TAB
    // ==========================================
    private fun loadSettings(focusGrid: Boolean = true) {
        updateContentTopBar()
        val players = cachedPlayersList ?: settingsManager.getInstalledVideoPlayers().also {
            cachedPlayersList = it
        }
        val currentPref = settingsManager.getPreferredPlayerPackage()
        playerAdapter.submitData(
            newList = players,
            currentPrefPackage = currentPref,
            liveM3u8Enabled = settingsManager.isLiveM3u8Enabled(),
            geminiApiKey = settingsManager.getGeminiApiKey()
        )
        if (focusGrid) {
            rvPlayers.requestFocus()
        }
    }

    // ==========================================
    // STREAM PLAYBACK & RETURN RESTORATION
    // ==========================================
    private fun playChannel(channel: Channel) {
        val intent = settingsManager.buildStreamIntent(
            streamUrl = channel.streamUrl,
            forceNewTask = true,
            isVod = false,
            streamTitle = channel.name
        )
        if (intent == null) {
            Toast.makeText(this, R.string.error_playback, Toast.LENGTH_LONG).show()
            return
        }

        lastPlayedInStalker = false
        lastPlayedChannelId = channel.id
        lastPlayedChannelOrder = channel.sortOrder
        awaitingPlayerReturn = true
        persistNavigationState(awaitingPlayer = true)

        try {
            startActivity(intent)
        } catch (_: Exception) {
            awaitingPlayerReturn = false
            navPrefs.edit().putBoolean(KEY_AWAITING_PLAYER_RETURN, false).apply()
            Toast.makeText(this, "Could not open stream: ${channel.name}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun playStalkerStream(
        streamUrl: String,
        headers: Map<String, String>,
        title: String,
        itemId: String,
        position: Int,
        fromFavorites: Boolean,
        isVod: Boolean,
        subtitleUrl: String? = null
    ) {
        val intent = settingsManager.buildStreamIntent(
            streamUrl = streamUrl,
            forceNewTask = true,
            headers = headers,
            isVod = isVod,
            streamTitle = title,
            subtitleUrl = subtitleUrl
        )
        if (intent == null) {
            Toast.makeText(this, R.string.error_playback, Toast.LENGTH_LONG).show()
            return
        }

        lastPlayedInFavorites = fromFavorites
        lastPlayedInStalker = !fromFavorites
        lastPlayedStalkerPos = position
        lastPlayedStalkerId = itemId
        if (fromFavorites) {
            lastPlayedChannelPos = position
        }
        awaitingPlayerReturn = true
        persistNavigationState(awaitingPlayer = true)

        try {
            startActivity(intent)
        } catch (_: Exception) {
            awaitingPlayerReturn = false
            navPrefs.edit().putBoolean(KEY_AWAITING_PLAYER_RETURN, false).apply()
            Toast.makeText(this, "Could not open stream: $title", Toast.LENGTH_SHORT).show()
        }
    }

    private fun persistNavigationState(awaitingPlayer: Boolean) {
        val stalkerState = if (::stalkerController.isInitialized) {
            stalkerController.exportStateJson()
        } else {
            navPrefs.getString(KEY_STALKER_STATE, null)
        }
        navPrefs.edit()
            .putInt(KEY_TAB, currentTab)
            .putInt(KEY_LEVEL, browseLevel)
            .putString(KEY_PLAYLIST_ID, activePlaylist?.id)
            .putString(KEY_CATEGORY, activeCategory)
            .putBoolean(KEY_RETURN_TO_FAV, returnToFavoritesOnBack)
            .putString(KEY_SEARCH, currentSearchQuery)
            .putInt(KEY_CHANNEL_POS, lastPlayedChannelPos)
            .putString(KEY_CHANNEL_ID, lastPlayedChannelId)
            .putLong(KEY_CHANNEL_ORDER, lastPlayedChannelOrder)
            .putBoolean(KEY_IN_FAV_TAB, lastPlayedInFavorites)
            .putBoolean(KEY_IN_STALKER_TAB, lastPlayedInStalker)
            .putBoolean(KEY_IN_MATCHES_TAB, lastPlayedInMatches)
            .putInt(KEY_MATCH_POS, lastPlayedMatchPos)
            .putInt(KEY_STALKER_POS, lastPlayedStalkerPos)
            .putString(KEY_STALKER_ID, lastPlayedStalkerId)
            .putString(KEY_STALKER_STATE, stalkerState)
            .putBoolean(KEY_AWAITING_PLAYER_RETURN, awaitingPlayer)
            .apply()
    }

    private fun restoreNavigationState(savedInstanceState: Bundle?) {
        val tab = savedInstanceState?.getInt(KEY_TAB, 1) ?: navPrefs.getInt(KEY_TAB, 1)
        val level = savedInstanceState?.getInt(KEY_LEVEL, 0) ?: navPrefs.getInt(KEY_LEVEL, 0)
        val playlistId = savedInstanceState?.getString(KEY_PLAYLIST_ID) ?: navPrefs.getString(KEY_PLAYLIST_ID, null)
        val category = savedInstanceState?.getString(KEY_CATEGORY) ?: navPrefs.getString(KEY_CATEGORY, null)
        val returnFav = savedInstanceState?.getBoolean(KEY_RETURN_TO_FAV, false)
            ?: navPrefs.getBoolean(KEY_RETURN_TO_FAV, false)
        val savedSearch = savedInstanceState?.getString(KEY_SEARCH) ?: navPrefs.getString(KEY_SEARCH, "") ?: ""
        val channelPos = savedInstanceState?.getInt(KEY_CHANNEL_POS, RecyclerView.NO_POSITION)
            ?: navPrefs.getInt(KEY_CHANNEL_POS, RecyclerView.NO_POSITION)
        val channelId = savedInstanceState?.getString(KEY_CHANNEL_ID)
            ?: navPrefs.getString(KEY_CHANNEL_ID, null)
        val channelOrder = savedInstanceState?.getLong(KEY_CHANNEL_ORDER, 0L)
            ?: navPrefs.getLong(KEY_CHANNEL_ORDER, 0L)
        val inFavTab = savedInstanceState?.getBoolean(KEY_IN_FAV_TAB, false)
            ?: navPrefs.getBoolean(KEY_IN_FAV_TAB, false)
        val inStalkerTab = savedInstanceState?.getBoolean(KEY_IN_STALKER_TAB, false)
            ?: navPrefs.getBoolean(KEY_IN_STALKER_TAB, false)
        val inMatchesTab = savedInstanceState?.getBoolean(KEY_IN_MATCHES_TAB, false)
            ?: navPrefs.getBoolean(KEY_IN_MATCHES_TAB, false)
        val matchPos = savedInstanceState?.getInt(KEY_MATCH_POS, RecyclerView.NO_POSITION)
            ?: navPrefs.getInt(KEY_MATCH_POS, RecyclerView.NO_POSITION)
        val stalkerPos = savedInstanceState?.getInt(KEY_STALKER_POS, RecyclerView.NO_POSITION)
            ?: navPrefs.getInt(KEY_STALKER_POS, RecyclerView.NO_POSITION)
        val stalkerId = savedInstanceState?.getString(KEY_STALKER_ID)
            ?: navPrefs.getString(KEY_STALKER_ID, null)
        val stalkerStateJson = savedInstanceState?.getString(KEY_STALKER_STATE)
            ?: navPrefs.getString(KEY_STALKER_STATE, null)

        awaitingPlayerReturn = false
        returnedFromPlayerElapsedMs = SystemClock.elapsedRealtime()
        navPrefs.edit().putBoolean(KEY_AWAITING_PLAYER_RETURN, false).apply()

        lastPlayedChannelPos = channelPos
        lastPlayedChannelId = channelId
        lastPlayedChannelOrder = channelOrder
        lastPlayedInFavorites = inFavTab
        lastPlayedInStalker = inStalkerTab
        lastPlayedInMatches = inMatchesTab
        lastPlayedMatchPos = matchPos
        lastPlayedStalkerPos = stalkerPos
        lastPlayedStalkerId = stalkerId
        returnToFavoritesOnBack = returnFav
        currentSearchQuery = savedSearch
        if (savedSearch.isNotEmpty()) {
            isRestoringUi = true
            etSearchQuery.setText(savedSearch)
            btnClearSearch.visibility = View.VISIBLE
            isRestoringUi = false
        }

        if (tab == 1) {
            currentTab = 1
            contentFlipper.displayedChild = 1
            navTabPlaylists.isSelected = false
            navTabFavorites.isSelected = true
            navTabStalker.isSelected = false
            navTabMatches.isSelected = false
            navTabSettings.isSelected = false
            val restoreId = stalkerId ?: channelId
            loadFavorites(focusGrid = true, restorePosition = channelPos, restoreChannelId = restoreId)
            return
        }

        if (tab == 2) {
            val stalkerReturnToFav = stalkerStateJson?.let {
                runCatching { org.json.JSONObject(it).optBoolean("returnToFavoritesOnBack", false) }.getOrDefault(false)
            } ?: false
            currentTab = 2
            contentFlipper.displayedChild = 2
            navTabPlaylists.isSelected = false
            navTabFavorites.isSelected = stalkerReturnToFav
            navTabStalker.isSelected = !stalkerReturnToFav
            navTabMatches.isSelected = false
            navTabSettings.isSelected = false
            stalkerController.restoreStateFromJson(
                jsonText = stalkerStateJson,
                focusGrid = true,
                fallbackPos = stalkerPos,
                fallbackId = stalkerId
            )
            return
        }

        if (tab == 3) {
            selectTab(3, focusTarget = true)
            return
        }

        if (tab == 4) {
            currentTab = 4
            contentFlipper.displayedChild = 4
            navTabPlaylists.isSelected = false
            navTabFavorites.isSelected = false
            navTabStalker.isSelected = false
            navTabMatches.isSelected = true
            navTabSettings.isSelected = false
            loadTodayMatches(focusGrid = true, restorePosition = matchPos)
            return
        }

        // tab == 0: restore playlist / category / channels view cleanly at exact keyset page
        currentTab = 0
        contentFlipper.displayedChild = 0
        navTabPlaylists.isSelected = !returnFav
        navTabFavorites.isSelected = returnFav
        navTabStalker.isSelected = false
        navTabMatches.isSelected = false
        navTabSettings.isSelected = false

        if (level == 0 || playlistId.isNullOrBlank()) {
            loadPlaylists()
            return
        }

        lifecycleScope.launch {
            val playlist = withContext(Dispatchers.IO) { db.getPlaylistById(playlistId) }
            if (playlist == null) {
                selectTab(1)
                return@launch
            }
            activePlaylist = playlist
            if (level == 1) {
                openPlaylist(playlist)
            } else {
                browseLevel = 2
                activeCategory = category
                rvPlaylists.visibility = View.GONE
                rvCategories.visibility = View.GONE
                rvChannels.visibility = View.VISIBLE
                layoutPlaylistEmpty.visibility = View.GONE
                updateContentTopBar()
                loadChannelsForActiveSelection(
                    focusGrid = true,
                    restoreScrollPosition = channelPos,
                    restoreChannelId = channelId,
                    restoreSortOrder = channelOrder
                )
            }
        }
    }

    private fun restoreLastPlayedFocus() {
        val targetId = lastPlayedChannelId
        if (lastPlayedInMatches && currentTab == 4) {
            loadTodayMatches(focusGrid = true, restorePosition = lastPlayedMatchPos)
        } else if (lastPlayedInStalker && currentTab == 2 && rvStalker.visibility == View.VISIBLE) {
            stalkerController.restoreFocus(lastPlayedStalkerPos, lastPlayedStalkerId)
        } else if (lastPlayedInFavorites && currentTab == 1 && rvFavorites.visibility == View.VISIBLE) {
            val stkId = lastPlayedStalkerId
            val pos = when {
                stkId != null -> {
                    val foundStk = favoritesAdapter.findPositionByStalkerFavoriteId(stkId)
                    if (foundStk != RecyclerView.NO_POSITION) foundStk else lastPlayedChannelPos
                }
                targetId != null -> {
                    val found = favoritesAdapter.findPositionByChannelId(targetId)
                    if (found != RecyclerView.NO_POSITION) found else lastPlayedChannelPos
                }
                else -> lastPlayedChannelPos
            }
            if (pos >= 0) scrollToPositionAndFocus(rvFavorites, pos)
        } else if (!lastPlayedInFavorites && currentTab == 0 && browseLevel == 2 && rvChannels.visibility == View.VISIBLE) {
            val pos = if (targetId != null) {
                val found = if (rvChannels.adapter === cachedCategoryAdapter) {
                    cachedCategoryAdapter.currentList.indexOfFirst { it.id == targetId }
                } else {
                    channelAdapter.findPositionByChannelId(targetId)
                }
                if (found != RecyclerView.NO_POSITION && found >= 0) found else lastPlayedChannelPos
            } else {
                lastPlayedChannelPos
            }
            if (pos >= 0) scrollToPositionAndFocus(rvChannels, pos)
        }
    }

    private fun scrollToPositionAndFocus(rv: RecyclerView, position: Int) {
        val count = rv.adapter?.itemCount ?: 0
        if (position !in 0 until count) return
        rv.scrollToPosition(position)
        rv.post {
            if (isFinishing || isDestroyed || !rv.isAttachedToWindow) return@post
            val holder = rv.findViewHolderForAdapterPosition(position)
            if (holder != null) {
                holder.itemView.requestFocus()
            } else {
                rv.layoutManager?.scrollToPosition(position)
                rv.post {
                    if (isFinishing || isDestroyed || !rv.isAttachedToWindow) return@post
                    rv.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus() ?: rv.requestFocus()
                }
            }
        }
    }

    // ==========================================
    // STORAGE PERMISSION
    // ==========================================
    private fun checkAndRequestStoragePermission() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val hasAccess = try {
                    Environment.isExternalStorageManager()
                } catch (_: Throwable) {
                    false
                }
                if (!hasAccess) {
                    try {
                        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                            data = Uri.parse("package:$packageName")
                        }
                        startActivity(intent)
                    } catch (_: Exception) {
                        try {
                            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                        } catch (_: Exception) {}
                    }
                }
            } else {
                val readPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                val writePerm = ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                if (readPerm != PackageManager.PERMISSION_GRANTED || writePerm != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(
                        this,
                        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                        1001
                    )
                }
            }
        } catch (_: Throwable) {
            // Gracefully ignore in testing or restricted environments
        }
    }

    // ==========================================
    // LOW-RAM MEMORY TRIMMING (1GB MiTV STICK)
    // ==========================================
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        TvImageLoader.get(this).trimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            SQLiteDatabase.releaseMemory()
            if (httpClientLazy.isInitialized()) {
                Thread { runCatching { httpClient.connectionPool.evictAll() } }.apply {
                    isDaemon = true
                    start()
                }
            }
            if (::rvPlaylists.isInitialized && rvPlaylists.visibility != View.VISIBLE) {
                rvPlaylists.recycledViewPool.clear()
            }
            if (::rvCategories.isInitialized && rvCategories.visibility != View.VISIBLE) {
                rvCategories.recycledViewPool.clear()
            }
            if (::rvChannels.isInitialized && (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || rvChannels.visibility != View.VISIBLE)) {
                rvChannels.recycledViewPool.clear()
            }
            if (::rvFavorites.isInitialized && (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || currentTab != 1)) {
                rvFavorites.recycledViewPool.clear()
            }
            if (::stalkerController.isInitialized) {
                stalkerController.clearPoolOnTrim(level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || currentTab != 2)
            }
            if (::rvMatches.isInitialized && (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN || currentTab != 4)) {
                rvMatches.recycledViewPool.clear()
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
    }
}
