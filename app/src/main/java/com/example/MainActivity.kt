package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.data.db.ZenDatabaseHelper
import com.example.data.model.CategorySummary
import com.example.data.model.Channel
import com.example.data.model.Playlist
import com.example.data.parser.M3uParser
import com.example.data.settings.SettingsManager
import com.example.ui.adapter.CategoryAdapter
import com.example.ui.adapter.ChannelAdapter
import com.example.ui.adapter.PlayerAdapter
import com.example.ui.adapter.PlaylistAdapter
import com.example.ui.dialog.AddPlaylistDialog
import com.example.ui.util.FocusUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

class MainActivity : androidx.fragment.app.FragmentActivity() {

    private lateinit var db: ZenDatabaseHelper
    private lateinit var settingsManager: SettingsManager

    // Side Navigation Rail UI
    private lateinit var navRail: LinearLayout
    private lateinit var navTabPlaylists: LinearLayout
    private lateinit var navTabFavorites: LinearLayout
    private lateinit var navTabSettings: LinearLayout
    private lateinit var tvFavCount: TextView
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

    // Settings Panel UI
    private lateinit var rvPlayers: RecyclerView

    // Adapters
    private lateinit var playlistAdapter: PlaylistAdapter
    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var favoritesAdapter: ChannelAdapter
    private lateinit var playerAdapter: PlayerAdapter

    // State tracking
    private var currentTab = 0 // 0 = Playlists, 1 = Favorites, 2 = Settings
    private var browseLevel = 0 // 0 = Playlists, 1 = Categories, 2 = Channels
    private var activePlaylist: Playlist? = null
    private var activeCategory: String? = null
    private var hasCategories = false
    private var currentSearchQuery = ""
    private var searchJob: Job? = null

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        db = ZenDatabaseHelper.getInstance(this)
        settingsManager = SettingsManager(this)

        initViews()
        setupAdapters()
        setupNavigation()
        setupBackHandler()

        // Initial load
        loadPlaylists()
        updateFavoritesBadge()

        // Ask for file access so built-in file browser works seamlessly
        checkAndRequestStoragePermission()
    }

    private fun getGridSpanCount(): Int {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return if (isLandscape) 3 else 1
    }

    private fun initViews() {
        navRail = findViewById(R.id.nav_rail)
        navTabPlaylists = findViewById(R.id.nav_tab_playlists)
        navTabFavorites = findViewById(R.id.nav_tab_favorites)
        navTabSettings = findViewById(R.id.nav_tab_settings)
        tvFavCount = findViewById(R.id.tv_fav_count)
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

        rvPlayers = findViewById(R.id.rv_players)

        // Setup standard RecyclerView layout managers (NO Leanback VerticalGridView!)
        val spanCount = getGridSpanCount()
        rvPlaylists.layoutManager = GridLayoutManager(this, spanCount)
        rvPlaylists.setHasFixedSize(true)

        rvCategories.layoutManager = GridLayoutManager(this, spanCount)
        rvCategories.setHasFixedSize(true)

        rvChannels.layoutManager = GridLayoutManager(this, spanCount)
        rvChannels.setHasFixedSize(true)

        rvFavorites.layoutManager = GridLayoutManager(this, spanCount)
        rvFavorites.setHasFixedSize(true)

        rvPlayers.layoutManager = LinearLayoutManager(this)
        rvPlayers.setHasFixedSize(true)

        // Apply focus highlights with scale 1.0f to eliminate all boundary overflow
        FocusUtils.applyFocusHighlight(navTabPlaylists, scale = 1.0f)
        FocusUtils.applyPressFeedback(navTabPlaylists)
        FocusUtils.applyFocusHighlight(navTabFavorites, scale = 1.0f)
        FocusUtils.applyPressFeedback(navTabFavorites)
        FocusUtils.applyFocusHighlight(navTabSettings, scale = 1.0f)
        FocusUtils.applyPressFeedback(navTabSettings)

        FocusUtils.applyFocusHighlight(btnAddPlaylist, scale = 1.0f)
        FocusUtils.applyPressFeedback(btnAddPlaylist)
        FocusUtils.applyFocusHighlight(btnPlaylistBack, scale = 1.0f)
        FocusUtils.applyPressFeedback(btnPlaylistBack)

        FocusUtils.applyFocusHighlight(btnEmptyAddPlaylist, scale = 1.0f)
        FocusUtils.applyPressFeedback(btnEmptyAddPlaylist)
        btnEmptyAddPlaylist.setOnClickListener {
            AddPlaylistDialog(
                context = this,
                onAddUrl = { name, url -> importPlaylistFromUrl(name, url) },
                onAddFile = { name, file -> importPlaylistFromFile(name, file, autoOpen = true) }
            ).show()
        }
    }

    private fun setupAdapters() {
        playlistAdapter = PlaylistAdapter(
            onPlaylistClick = { playlist -> openPlaylist(playlist) },
            onPlaylistDelete = { playlist -> deletePlaylist(playlist) },
            onPlaylistRename = { playlist -> showRenamePlaylistDialog(playlist) }
        )
        rvPlaylists.adapter = playlistAdapter

        categoryAdapter = CategoryAdapter { category ->
            openCategory(category.name)
        }
        rvCategories.adapter = categoryAdapter

        // Complete Long Click & Touch Favorite Toggle
        channelAdapter = ChannelAdapter(
            onChannelClick = { channel -> playChannel(channel) },
            onChannelToggleFavorite = { channel, pos -> toggleFavorite(channel, pos, isFavoritesTab = false) }
        )
        rvChannels.adapter = channelAdapter

        favoritesAdapter = ChannelAdapter(
            onChannelClick = { channel -> playChannel(channel) },
            onChannelToggleFavorite = { channel, pos -> toggleFavorite(channel, pos, isFavoritesTab = true) }
        )
        rvFavorites.adapter = favoritesAdapter

        playerAdapter = PlayerAdapter { selectedPlayer ->
            settingsManager.setPreferredPlayer(selectedPlayer)
            Toast.makeText(this, "${selectedPlayer.label} selected", Toast.LENGTH_SHORT).show()
        }
        rvPlayers.adapter = playerAdapter
    }

    private fun setupNavigation() {
        navTabPlaylists.setOnClickListener { selectTab(0) }
        navTabFavorites.setOnClickListener { selectTab(1) }
        navTabSettings.setOnClickListener { selectTab(2) }

        // D-pad right from navigation rail into content area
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
        navTabSettings.setOnKeyListener(navKeyHandler)

        btnAddPlaylist.setOnClickListener {
            AddPlaylistDialog(
                context = this,
                onAddUrl = { name, url -> importPlaylistFromUrl(name, url) },
                onAddFile = { name, file -> importPlaylistFromFile(name, file, autoOpen = true) }
            ).show()
        }

        // Live search docked inside side navigation bar
        etSearchQuery.isCursorVisible = false
        etSearchQuery.isFocusable = true
        etSearchQuery.isFocusableInTouchMode = false

        etSearchQuery.setOnClickListener {
            etSearchQuery.isFocusableInTouchMode = true
            etSearchQuery.isCursorVisible = true
            etSearchQuery.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(etSearchQuery, InputMethodManager.SHOW_IMPLICIT)
        }

        etSearchQuery.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
                etSearchQuery.isFocusableInTouchMode = true
                etSearchQuery.isCursorVisible = true
                etSearchQuery.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(etSearchQuery, InputMethodManager.SHOW_IMPLICIT)
                true
            } else {
                false
            }
        }

        etSearchQuery.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                etSearchQuery.isCursorVisible = false
                etSearchQuery.isFocusableInTouchMode = false
            }
        }

        etSearchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim() ?: ""
                btnClearSearch.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE

                searchJob?.cancel()
                searchJob = lifecycleScope.launch {
                    delay(150)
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
            handleSearchQueryChanged()
        }

        btnPlaylistBack.setOnClickListener {
            handleBackInsidePlaylists()
        }
    }

    private fun handleSearchQueryChanged() {
        if (currentTab != 0) {
            selectTab(0)
        }

        if (currentSearchQuery.isEmpty()) {
            if (browseLevel == 2) {
                loadChannelsForActiveSelection()
            }
            return
        }

        // When a search query is typed:
        if (browseLevel == 0) {
            // If on playlists root, open the first available playlist if any to search inside it
            lifecycleScope.launch {
                val playlists = withContext(Dispatchers.IO) { db.getPlaylists() }
                if (playlists.isNotEmpty()) {
                    activePlaylist = playlists.first()
                    browseLevel = 2
                    activeCategory = null
                    rvPlaylists.visibility = View.GONE
                    rvCategories.visibility = View.GONE
                    rvChannels.visibility = View.VISIBLE
                    updateContentTopBar()
                    loadChannelsForActiveSelection()
                }
            }
        } else {
            // Already inside playlist or category
            loadChannelsForActiveSelection()
        }
    }

    private fun focusContentFromNav() {
        when (currentTab) {
            0 -> {
                when {
                    rvChannels.visibility == View.VISIBLE && (rvChannels.adapter?.itemCount ?: 0) > 0 -> rvChannels.requestFocus()
                    rvCategories.visibility == View.VISIBLE && (rvCategories.adapter?.itemCount ?: 0) > 0 -> rvCategories.requestFocus()
                    rvPlaylists.visibility == View.VISIBLE && (rvPlaylists.adapter?.itemCount ?: 0) > 0 -> rvPlaylists.requestFocus()
                    btnPlaylistBack.visibility == View.VISIBLE -> btnPlaylistBack.requestFocus()
                }
            }
            1 -> {
                if (rvFavorites.visibility == View.VISIBLE && (rvFavorites.adapter?.itemCount ?: 0) > 0) {
                    rvFavorites.requestFocus()
                }
            }
            2 -> {
                if ((rvPlayers.adapter?.itemCount ?: 0) > 0) {
                    rvPlayers.requestFocus()
                }
            }
        }
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentSearchQuery.isNotEmpty()) {
                    etSearchQuery.setText("")
                    currentSearchQuery = ""
                    btnClearSearch.visibility = View.GONE
                    if (browseLevel == 2) {
                        loadChannelsForActiveSelection()
                    }
                    return
                }

                if (currentTab == 0 && browseLevel > 0) {
                    handleBackInsidePlaylists()
                    return
                }

                if (currentTab != 0) {
                    selectTab(0)
                    navTabPlaylists.requestFocus()
                    return
                }

                val focused = currentFocus
                if (focused != null && focused != navTabPlaylists && focused != navTabFavorites && focused != navTabSettings && focused != etSearchQuery) {
                    navTabPlaylists.requestFocus()
                    return
                }

                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })
    }

    private fun selectTab(index: Int) {
        currentTab = index
        contentFlipper.displayedChild = index

        navTabPlaylists.isSelected = (index == 0)
        navTabFavorites.isSelected = (index == 1)
        navTabSettings.isSelected = (index == 2)

        when (index) {
            0 -> updateContentTopBar()
            1 -> loadFavorites()
            2 -> loadSettings()
        }
    }

    // ==========================================
    // CHANNELS & PLAYLISTS BROWSING
    // ==========================================
    private fun loadPlaylists() {
        browseLevel = 0
        activePlaylist = null
        activeCategory = null

        lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { db.getPlaylists() }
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
        activePlaylist = playlist
        lifecycleScope.launch {
            val categories = withContext(Dispatchers.IO) { db.getCategories(playlist.id) }
            hasCategories = categories.isNotEmpty()

            if (hasCategories) {
                browseLevel = 1
                activeCategory = null
                val combinedCategories = mutableListOf<CategorySummary>()
                combinedCategories.add(
                    CategorySummary(getString(R.string.category_all), playlist.channelCount)
                )
                combinedCategories.addAll(categories)

                rvPlaylists.visibility = View.GONE
                rvChannels.visibility = View.GONE
                rvCategories.visibility = View.VISIBLE
                layoutPlaylistEmpty.visibility = View.GONE

                categoryAdapter.submitList(combinedCategories)
                updateContentTopBar()
                rvCategories.requestFocus()
            } else {
                browseLevel = 2
                activeCategory = null
                rvPlaylists.visibility = View.GONE
                rvCategories.visibility = View.GONE
                rvChannels.visibility = View.VISIBLE
                layoutPlaylistEmpty.visibility = View.GONE

                updateContentTopBar()
                loadChannelsForActiveSelection()
                rvChannels.requestFocus()
            }
        }
    }

    private fun openCategory(categoryName: String) {
        browseLevel = 2
        activeCategory = if (categoryName == getString(R.string.category_all)) null else categoryName
        rvCategories.visibility = View.GONE
        rvChannels.visibility = View.VISIBLE
        layoutPlaylistEmpty.visibility = View.GONE

        updateContentTopBar()
        loadChannelsForActiveSelection()
        rvChannels.requestFocus()
    }

    private fun loadChannelsForActiveSelection() {
        val playlist = activePlaylist ?: return
        lifecycleScope.launch {
            val channels = withContext(Dispatchers.IO) {
                db.getChannels(
                    playlistId = playlist.id,
                    category = activeCategory,
                    searchQuery = currentSearchQuery.ifBlank { null }
                )
            }
            channelAdapter.submitList(channels)

            if (channels.isEmpty()) {
                layoutPlaylistEmpty.visibility = View.VISIBLE
                btnEmptyAddPlaylist.visibility = View.GONE
                if (currentSearchQuery.isNotEmpty()) {
                    tvPlaylistEmpty.text = getString(R.string.empty_search)
                    tvPlaylistEmptySub.visibility = View.VISIBLE
                    tvPlaylistEmptySub.text = "Try searching for a different channel or clear the search filter."
                } else {
                    tvPlaylistEmpty.text = getString(R.string.empty_channels)
                    tvPlaylistEmptySub.visibility = View.GONE
                }
            } else {
                layoutPlaylistEmpty.visibility = View.GONE
            }

            if (activeCategory != null || currentSearchQuery.isNotEmpty()) {
                tvBreadcrumbBadge.text = "${channels.size} CH"
                tvBreadcrumbBadge.visibility = View.VISIBLE
            }
        }
    }

    private fun handleBackInsidePlaylists() {
        if (browseLevel == 2) {
            if (hasCategories) {
                browseLevel = 1
                activeCategory = null
                rvChannels.visibility = View.GONE
                rvCategories.visibility = View.VISIBLE
                layoutPlaylistEmpty.visibility = View.GONE
                updateContentTopBar()
                rvCategories.requestFocus()
            } else {
                loadPlaylists()
                rvPlaylists.requestFocus()
            }
        } else if (browseLevel == 1) {
            loadPlaylists()
            rvPlaylists.requestFocus()
        }
    }

    private fun updateContentTopBar() {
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
                        tvBreadcrumb.text = "Back"
                        btnPlaylistBack.visibility = View.VISIBLE
                        tvBreadcrumbBadge.text = "${activePlaylist?.channelCount ?: 0} CH"
                        tvBreadcrumbBadge.visibility = View.VISIBLE
                    }
                    2 -> {
                        val pName = activePlaylist?.name ?: ""
                        val catName = activeCategory ?: getString(R.string.category_all)
                        tvMainTitle.text = "$pName • $catName"
                        tvBreadcrumb.text = if (hasCategories) "Categories" else "Playlists"
                        btnPlaylistBack.visibility = View.VISIBLE
                    }
                }
            }
            1 -> {
                tvMainTitle.text = getString(R.string.nav_favorites)
                btnPlaylistBack.visibility = View.GONE
                tvBreadcrumbBadge.visibility = View.GONE
            }
            2 -> {
                tvMainTitle.text = getString(R.string.settings_player_title)
                btnPlaylistBack.visibility = View.GONE
                tvBreadcrumbBadge.visibility = View.GONE
            }
        }
    }

    private fun deletePlaylist(playlist: Playlist) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                db.deletePlaylist(playlist.id)
            }
            Toast.makeText(this@MainActivity, "Deleted '${playlist.name}'", Toast.LENGTH_SHORT).show()
            loadPlaylists()
            updateFavoritesBadge()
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
            val dm = resources.displayMetrics
            val targetWidth = minOf((460 * dm.density).toInt(), (dm.widthPixels * 0.90f).toInt())
            window.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    // ==========================================
    // IMPORT PLAYLIST (URL / FILE)
    // ==========================================
    private fun importPlaylistFromUrl(name: String, url: String) {
        progressLoading.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val playlist = withContext(Dispatchers.IO) {
                    val request = Request.Builder().url(url).build()
                    val response = httpClient.newCall(request).execute()
                    if (!response.isSuccessful) {
                        response.close()
                        throw Exception("HTTP ${response.code}")
                    }
                    val body = response.body ?: throw Exception("Empty response body")
                    val newId = UUID.randomUUID().toString()
                    val parsed = M3uParser.parse(body.byteStream(), newId, name)
                    val p = Playlist(
                        id = newId,
                        name = name,
                        sourceType = "URL",
                        sourcePath = url,
                        channelCount = parsed.size
                    )
                    db.insertPlaylist(p, parsed)
                    p
                }
                progressLoading.visibility = View.GONE
                Toast.makeText(this@MainActivity, "Added '${playlist.name}' (${playlist.channelCount} CH)", Toast.LENGTH_SHORT).show()
                loadPlaylists()
                openPlaylist(playlist)
                updateFavoritesBadge()
            } catch (e: Exception) {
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
                    val stream = FileInputStream(file)
                    val newId = UUID.randomUUID().toString()
                    val parsed = M3uParser.parse(stream, newId, name)
                    val p = Playlist(
                        id = newId,
                        name = name,
                        sourceType = "FILE",
                        sourcePath = file.name,
                        channelCount = parsed.size
                    )
                    db.insertPlaylist(p, parsed)
                    p
                }
                progressLoading.visibility = View.GONE
                Toast.makeText(this@MainActivity, "Loaded '${playlist.name}' (${playlist.channelCount} CH)", Toast.LENGTH_SHORT).show()
                loadPlaylists()
                if (autoOpen) {
                    openPlaylist(playlist)
                }
                updateFavoritesBadge()
            } catch (e: Exception) {
                progressLoading.visibility = View.GONE
                Toast.makeText(this@MainActivity, getString(R.string.error_file_read), Toast.LENGTH_LONG).show()
            }
        }
    }

    // ==========================================
    // FAVORITES TAB & LONG CLICK TOGGLE
    // ==========================================
    private fun loadFavorites() {
        updateContentTopBar()
        lifecycleScope.launch {
            val favs = withContext(Dispatchers.IO) { db.getFavorites() }
            favoritesAdapter.submitList(favs)
            if (favs.isEmpty()) {
                layoutFavoritesEmpty.visibility = View.VISIBLE
                rvFavorites.visibility = View.GONE
            } else {
                layoutFavoritesEmpty.visibility = View.GONE
                rvFavorites.visibility = View.VISIBLE
                rvFavorites.requestFocus()
            }
            updateFavoritesBadge(favs.size)
        }
    }

    private fun toggleFavorite(channel: Channel, position: Int, isFavoritesTab: Boolean) {
        lifecycleScope.launch {
            val newState = withContext(Dispatchers.IO) {
                db.toggleFavorite(channel.id)
            }
            channel.isFavorite = newState

            if (isFavoritesTab) {
                loadFavorites()
            } else {
                channelAdapter.updateFavorite(position, newState)
            }

            updateFavoritesBadge()

            val toastMsg = if (newState) getString(R.string.favorited_toast) else getString(R.string.unfavorited_toast)
            Toast.makeText(this@MainActivity, "${channel.name}: $toastMsg", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateFavoritesBadge(knownCount: Int? = null) {
        lifecycleScope.launch {
            val count = knownCount ?: withContext(Dispatchers.IO) { db.getFavorites().size }
            if (count > 0) {
                tvFavCount.text = count.toString()
                if (tvFavCount.visibility != View.VISIBLE) {
                    tvFavCount.visibility = View.VISIBLE
                    tvFavCount.scaleX = 0.4f
                    tvFavCount.scaleY = 0.4f
                    tvFavCount.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(280)
                        .setInterpolator(android.view.animation.OvershootInterpolator(2.2f))
                        .start()
                }
            } else {
                tvFavCount.visibility = View.GONE
            }
        }
    }

    // ==========================================
    // SETTINGS TAB
    // ==========================================
    private fun loadSettings() {
        updateContentTopBar()
        val players = settingsManager.getInstalledVideoPlayers()
        val currentPref = settingsManager.getPreferredPlayerPackage()
        playerAdapter.submitData(players, currentPref)
        rvPlayers.requestFocus()
    }

    // ==========================================
    // STREAM PLAYBACK
    // ==========================================
    private fun playChannel(channel: Channel) {
        val success = settingsManager.launchStream(channel.streamUrl)
        if (!success) {
            Toast.makeText(this, "Could not open stream: ${channel.name}", Toast.LENGTH_SHORT).show()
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
}
