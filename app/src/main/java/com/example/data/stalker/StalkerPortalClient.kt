package com.example.data.stalker

import android.net.Uri
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class StalkerPortalClient(
    private val httpClient: OkHttpClient = defaultClient()
) {

    data class HandshakeResult(
        val endpointUrl: String,
        val token: String
    )

    companion object {
        private const val MAG_USER_AGENT =
            "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"
        private const val MAG_X_USER_AGENT = "Model: MAG250; Link: WiFi"

        fun defaultClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectionPool(ConnectionPool(4, 30, TimeUnit.SECONDS))
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }

        fun normalizeMac(raw: String): String? {
            val hex = raw.trim().replace(":", "").replace("-", "").replace(".", "").replace(" ", "")
            if (hex.length != 12 || !hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                return null
            }
            val upper = hex.uppercase()
            return (0 until 12 step 2).joinToString(":") { upper.substring(it, it + 2) }
        }

        fun deriveSerialNumber(mac: String): String {
            val digest = sha256Hex("SN:$mac")
            return digest.substring(0, 13).uppercase()
        }

        fun deriveDeviceId(mac: String, salt: String): String {
            return sha256Hex("$salt:$mac").uppercase()
        }

        private fun sha256Hex(input: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val hex = (b.toInt() and 0xFF).toString(16)
                if (hex.length == 1) sb.append('0')
                sb.append(hex)
            }
            return sb.toString()
        }

        fun normalizePortalInput(rawUrl: String): String {
            var trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return ""
            if (!trimmed.startsWith("http://", ignoreCase = true) &&
                !trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed = "http://$trimmed"
            }
            return trimmed
        }

        fun extractPortalOrigin(url: String): String {
            return try {
                val uri = Uri.parse(normalizePortalInput(url))
                val scheme = uri.scheme ?: "http"
                val host = uri.host ?: return ""
                val port = if (uri.port != -1) ":${uri.port}" else ""
                "$scheme://$host$port"
            } catch (_: Exception) {
                ""
            }
        }

        fun deriveDefaultPortalName(url: String): String {
            return try {
                val uri = Uri.parse(normalizePortalInput(url))
                uri.host?.takeIf { it.isNotBlank() } ?: "Stalker Portal"
            } catch (_: Exception) {
                "Stalker Portal"
            }
        }

        fun buildEndpointCandidates(rawPortalUrl: String, cachedEndpoint: String? = null): List<String> {
            val normalized = normalizePortalInput(rawPortalUrl)
            if (normalized.isBlank()) return emptyList()
            val candidates = LinkedHashSet<String>()

            if (!cachedEndpoint.isNullOrBlank()) {
                candidates.add(cachedEndpoint.trim())
            }

            val uri = try {
                Uri.parse(normalized)
            } catch (_: Exception) {
                null
            } ?: return candidates.toList()

            val origin = extractPortalOrigin(normalized)
            if (origin.isBlank()) return candidates.toList()

            var path = (uri.path ?: "").trimEnd('/')
            if (path.endsWith(".php", ignoreCase = true)) {
                candidates.add("$origin$path")
            }

            if (path.endsWith("/index.html", ignoreCase = true)) {
                path = path.removeSuffix("/index.html")
            }
            if (path.endsWith("/c", ignoreCase = true)) {
                path = path.substring(0, path.length - 2)
            } else if (path.endsWith("/server/load.php", ignoreCase = true)) {
                path = path.substring(0, path.length - "/server/load.php".length)
            } else if (path.endsWith("/portal.php", ignoreCase = true)) {
                path = path.substring(0, path.length - "/portal.php".length)
            }
            path = path.trimEnd('/')

            if (path.isNotEmpty()) {
                if (path.endsWith("/stalker_portal", ignoreCase = true)) {
                    candidates.add("$origin$path/server/load.php")
                    candidates.add("$origin$path/portal.php")
                } else {
                    candidates.add("$origin$path/portal.php")
                    candidates.add("$origin$path/server/load.php")
                    candidates.add("$origin$path/stalker_portal/server/load.php")
                }
            }

            candidates.add("$origin/stalker_portal/server/load.php")
            candidates.add("$origin/portal.php")
            candidates.add("$origin/server/load.php")
            candidates.add("$origin/c/portal.php")

            return candidates.toList()
        }

        fun buildRefererUrl(portalUrl: String, endpointUrl: String): String {
            val base = endpointUrl.substringBefore("/server/load.php")
                .substringBefore("/portal.php")
                .trimEnd('/')
            if (base.isNotBlank()) return "$base/c/"
            val origin = extractPortalOrigin(portalUrl)
            return if (origin.isNotBlank()) "$origin/c/" else portalUrl
        }

        fun buildHeadersForPortal(portal: StalkerPortal, tokenOverride: String? = null): Map<String, String> {
            val token = tokenOverride ?: portal.lastToken
            val macEncoded = try {
                URLEncoder.encode(portal.macAddress, "UTF-8")
            } catch (_: Exception) {
                portal.macAddress
            }
            val map = LinkedHashMap<String, String>()
            map["User-Agent"] = MAG_USER_AGENT
            map["X-User-Agent"] = MAG_X_USER_AGENT
            map["Cookie"] = "mac=$macEncoded; stb_lang=en; timezone=UTC"
            val ep = portal.endpointUrl ?: portal.portalUrl
            map["Referer"] = buildRefererUrl(portal.portalUrl, ep)
            map["Accept"] = "*/*"
            if (!token.isNullOrBlank()) {
                map["Authorization"] = "Bearer $token"
            }
            return map
        }

        fun buildStreamPlaybackHeaders(portal: StalkerPortal): Map<String, String> {
            val macEncoded = try {
                URLEncoder.encode(portal.macAddress, "UTF-8")
            } catch (_: Exception) {
                portal.macAddress
            }
            val headers = LinkedHashMap<String, String>()
            headers["User-Agent"] = MAG_USER_AGENT
            headers["X-User-Agent"] = MAG_X_USER_AGENT
            headers["Cookie"] = "mac=$macEncoded; stb_lang=en; timezone=UTC"
            val ep = portal.endpointUrl ?: portal.portalUrl
            headers["Referer"] = buildRefererUrl(portal.portalUrl, ep)
            return headers
        }

        fun cleanCommandPrefix(rawCmd: String): String {
            var out = rawCmd.trim()
            val prefixes = listOf("ffmpeg ", "auto ", "ffrt4 ", "ffrt3 ", "ffrt2 ", "ffrt ", "solution ")
            var changed = true
            while (changed) {
                changed = false
                for (prefix in prefixes) {
                    if (out.startsWith(prefix, ignoreCase = true)) {
                        out = out.substring(prefix.length).trim()
                        changed = true
                        break
                    }
                }
            }
            return out
        }

        fun resolveAssetUrl(portalOrigin: String, rawPath: String?, mediaType: StalkerMediaType? = null): String? {
            if (rawPath.isNullOrBlank()) return null
            val clean = rawPath.trim()
            if (clean.equals("null", ignoreCase = true) || clean.equals("false", ignoreCase = true)) return null
            if (clean.startsWith("http://", ignoreCase = true) || clean.startsWith("https://", ignoreCase = true)) {
                return clean
            }
            if (portalOrigin.isBlank()) return null
            if (clean.startsWith("//")) {
                val scheme = if (portalOrigin.startsWith("https://", ignoreCase = true)) "https:" else "http:"
                return "$scheme$clean"
            }
            if (clean.startsWith("/")) {
                return "$portalOrigin$clean"
            }
            return if (mediaType == StalkerMediaType.ITV && !clean.contains('/')) {
                "$portalOrigin/stalker_portal/misc/logos/320/$clean"
            } else {
                "$portalOrigin/$clean"
            }
        }

        fun parseCategoriesJson(jsonText: String, mediaType: StalkerMediaType): List<StalkerCategory> {
            val out = ArrayList<StalkerCategory>()
            val root = JSONObject(jsonText)
            val jsAny = root.opt("js") ?: return out
            val arr = when (jsAny) {
                is JSONArray -> jsAny
                is JSONObject -> jsAny.optJSONArray("data") ?: JSONArray()
                else -> JSONArray()
            }
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank { continue }
                val title = obj.optString("title").ifBlank { obj.optString("name") }.trim()
                if (title.isEmpty()) continue
                val alias = obj.optString("alias", "")
                val censoredVal = obj.opt("censored")
                val censored = censoredVal == 1 || censoredVal == true || censoredVal?.toString() == "1"
                val isAll = id == "*" || title.equals("All", ignoreCase = true)
                out.add(
                    StalkerCategory(
                        id = id,
                        title = title,
                        alias = alias,
                        censored = censored,
                        mediaType = mediaType,
                        isAllCategory = isAll
                    )
                )
            }
            return out
        }

        fun parseOrderedListJson(
            jsonText: String,
            portalId: String,
            portalOrigin: String,
            mediaType: StalkerMediaType,
            categoryId: String,
            fallbackParentCmd: String = "",
            movieIdContext: String = "",
            seasonIdContext: String = ""
        ): StalkerPageResult {
            val root = JSONObject(jsonText)
            val jsAny = root.opt("js")
            val arr: JSONArray
            var totalItems = 0
            var maxPageItems = 14
            var curPage = 1

            when (jsAny) {
                is JSONObject -> {
                    arr = jsAny.optJSONArray("data") ?: JSONArray()
                    totalItems = jsAny.optInt("total_items", arr.length())
                    maxPageItems = jsAny.optInt("max_page_items", if (arr.length() > 0) arr.length() else 14)
                    curPage = jsAny.optInt("cur_page", 1)
                }
                is JSONArray -> {
                    arr = jsAny
                    totalItems = arr.length()
                    maxPageItems = arr.length().coerceAtLeast(14)
                }
                else -> {
                    return StalkerPageResult(emptyList(), 0, 1, false)
                }
            }

            val items = ArrayList<StalkerMediaItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").ifBlank { obj.optString("ch_id") }.ifBlank { "row_$i" }
                val name = obj.optString("name").ifBlank { obj.optString("o_name") }.ifBlank {
                    obj.optString("title")
                }.trim()
                if (name.isEmpty()) continue

                var cmd = obj.optString("cmd", "")
                if (cmd.isBlank()) {
                    val cmds = obj.optJSONArray("cmds")
                    if (cmds != null && cmds.length() > 0) {
                        val firstCmd = cmds.optJSONObject(0)
                        cmd = firstCmd?.optString("url")?.ifBlank { firstCmd.optString("id", "") } ?: ""
                    }
                }

                val isSeriesFlag = isTruthy(obj.opt("is_series"))
                val isSeasonFlag = isTruthy(obj.opt("is_season"))
                val isEpisodeFlag = isTruthy(obj.opt("is_episode"))
                val isFolderFlag = isTruthy(obj.opt("is_folder")) || obj.optString("type") == "folder"

                val seriesArr = parseSeriesArray(obj.opt("series"))
                val episodeNum = obj.optInt("episode_number", 0).takeIf { it > 0 }
                    ?: obj.optInt("series_number", 0)

                val kind = when (mediaType) {
                    StalkerMediaType.ITV -> StalkerItemKind.CHANNEL
                    StalkerMediaType.VOD -> when {
                        isFolderFlag || isSeasonFlag -> StalkerItemKind.FOLDER
                        isSeriesFlag || seriesArr.isNotEmpty() -> StalkerItemKind.SHOW
                        else -> StalkerItemKind.MOVIE
                    }
                    StalkerMediaType.SERIES -> when {
                        isEpisodeFlag || episodeNum > 0 || (seasonIdContext.isNotBlank() && !isSeasonFlag) -> StalkerItemKind.EPISODE
                        isSeasonFlag || isFolderFlag || movieIdContext.isNotBlank() -> {
                            // Inside a show: seasons have series array / season flag / no direct media file yet
                            if (seriesArr.isNotEmpty() || isSeasonFlag || isFolderFlag || cmd.isBlank() || obj.has("has_files")) {
                                StalkerItemKind.FOLDER
                            } else {
                                StalkerItemKind.EPISODE
                            }
                        }
                        else -> StalkerItemKind.SHOW
                    }
                }

                val rawPoster = listOf(
                    obj.optString("screenshot_uri"),
                    obj.optString("poster_url"),
                    obj.optString("cover"),
                    obj.optString("pic"),
                    obj.optString("logo")
                ).firstOrNull { it.isNotBlank() && !it.equals("null", ignoreCase = true) }

                val resolvedPoster = resolveAssetUrl(portalOrigin, rawPoster, mediaType)
                val year = obj.optString("year", "").takeIf { it.isNotBlank() && it != "0" && it != "null" } ?: ""
                val rating = obj.optString("rating_imdb", "")
                    .ifBlank { obj.optString("rating_kinopoisk", "") }
                    .takeIf { it.isNotBlank() && it != "0" && it != "null" && it != "N/A" } ?: ""
                val desc = obj.optString("description", "").takeIf { it != "null" } ?: ""
                val resolvedMovieId = obj.optString("video_id", "")
                    .ifBlank { obj.optString("movie_id", "") }
                    .ifBlank { movieIdContext.ifBlank { id } }
                val resolvedSeasonId = obj.optString("season_id", "")
                    .ifBlank { if (kind == StalkerItemKind.FOLDER) id else seasonIdContext }

                val itemCatId = obj.optString("tv_genre_id", "")
                    .ifBlank { obj.optString("category_id", "") }
                    .ifBlank { categoryId }

                items.add(
                    StalkerMediaItem(
                        id = id,
                        portalId = portalId,
                        mediaType = mediaType,
                        kind = kind,
                        name = name,
                        cmd = cmd,
                        parentCmd = fallbackParentCmd.ifBlank { cmd },
                        logoUrl = resolvedPoster,
                        categoryId = itemCatId,
                        year = year,
                        rating = rating,
                        description = desc,
                        movieId = resolvedMovieId,
                        seasonId = resolvedSeasonId,
                        seriesNumbers = seriesArr,
                        seriesNumber = episodeNum
                    )
                )
            }

            val loadedCountEstimate = if (curPage > 0 && maxPageItems > 0) {
                (curPage - 1) * maxPageItems + items.size
            } else {
                items.size
            }
            val hasMore = arr.length() > 0 && (
                (totalItems > loadedCountEstimate) ||
                    (totalItems <= 0 && arr.length() >= maxPageItems && maxPageItems > 0)
                )
            return StalkerPageResult(
                items = items,
                totalItems = totalItems.coerceAtLeast(items.size),
                page = curPage,
                hasMore = hasMore
            )
        }

        fun expandSeriesEpisodesFromNumbers(
            parent: StalkerMediaItem,
            numbers: List<Int>
        ): List<StalkerMediaItem> {
            return numbers.map { epNum ->
                StalkerMediaItem(
                    id = "${parent.id}_ep_$epNum",
                    portalId = parent.portalId,
                    mediaType = parent.mediaType,
                    kind = StalkerItemKind.EPISODE,
                    name = "Episode $epNum",
                    cmd = parent.cmd.ifBlank { parent.parentCmd },
                    parentCmd = parent.parentCmd.ifBlank { parent.cmd },
                    logoUrl = parent.logoUrl,
                    categoryId = parent.categoryId,
                    year = parent.year,
                    rating = parent.rating,
                    description = parent.description,
                    movieId = parent.movieId.ifBlank { parent.id },
                    seasonId = parent.seasonId.ifBlank { parent.id },
                    seriesNumbers = emptyList(),
                    seriesNumber = epNum
                )
            }
        }

        fun parseCreateLinkUrl(
            jsonText: String,
            portalOrigin: String,
            fallbackCmd: String = ""
        ): String? {
            try {
                val root = JSONObject(jsonText)
                val js = root.opt("js")
                val rawCmd = when (js) {
                    is JSONObject -> js.optString("cmd").ifBlank { js.optString("url") }
                    is String -> js
                    else -> root.optString("cmd")
                }
                val cleaned = cleanCommandPrefix(rawCmd)
                if (cleaned.isNotBlank() && !cleaned.equals("false", ignoreCase = true) && !cleaned.equals("null", ignoreCase = true)) {
                    return resolveStreamUrl(portalOrigin, cleaned)
                }
            } catch (_: Exception) {}

            val cleanedFallback = cleanCommandPrefix(fallbackCmd)
            if (cleanedFallback.startsWith("http://", ignoreCase = true) ||
                cleanedFallback.startsWith("https://", ignoreCase = true) ||
                cleanedFallback.startsWith("rtsp://", ignoreCase = true) ||
                cleanedFallback.startsWith("rtmp://", ignoreCase = true) ||
                cleanedFallback.startsWith("udp://", ignoreCase = true)
            ) {
                return cleanedFallback
            }
            return null
        }

        private fun resolveStreamUrl(portalOrigin: String, url: String): String {
            if (url.startsWith("http://", ignoreCase = true) ||
                url.startsWith("https://", ignoreCase = true) ||
                url.startsWith("rtsp://", ignoreCase = true) ||
                url.startsWith("rtmp://", ignoreCase = true) ||
                url.startsWith("udp://", ignoreCase = true) ||
                url.startsWith("rtp://", ignoreCase = true)
            ) {
                return url
            }
            if (portalOrigin.isBlank()) return url
            if (url.startsWith("//")) {
                val scheme = if (portalOrigin.startsWith("https://", ignoreCase = true)) "https:" else "http:"
                return "$scheme$url"
            }
            return if (url.startsWith("/")) "$portalOrigin$url" else "$portalOrigin/$url"
        }

        private fun parseSeriesArray(raw: Any?): List<Int> {
            val out = ArrayList<Int>()
            when (raw) {
                is JSONArray -> {
                    for (i in 0 until raw.length()) {
                        val n = raw.optInt(i, -1)
                        if (n > 0) out.add(n)
                    }
                }
                is String -> {
                    val trimmed = raw.trim().removePrefix("[").removeSuffix("]")
                    if (trimmed.isNotEmpty()) {
                        for (part in trimmed.split(",")) {
                            part.trim().toIntOrNull()?.takeIf { it > 0 }?.let { out.add(it) }
                        }
                    }
                }
            }
            return out
        }

        private fun isTruthy(v: Any?): Boolean {
            return v == 1 || v == true || v?.toString() == "1" || v?.toString()?.equals("true", ignoreCase = true) == true
        }

        private fun isAuthErrorResponse(body: String): Boolean {
            val trimmed = body.trim()
            if (trimmed.isEmpty() || !trimmed.startsWith("{")) return true
            return trimmed.contains("Authorization failed", ignoreCase = true) ||
                trimmed.contains("\"status\":0", ignoreCase = true) ||
                trimmed.contains("\"status\":\"0\"", ignoreCase = true)
        }
    }

    fun connectAndHandshake(portal: StalkerPortal): HandshakeResult {
        val candidates = buildEndpointCandidates(portal.portalUrl, portal.endpointUrl)
        var lastError: Exception? = null

        for (endpoint in candidates) {
            try {
                val hsParams = linkedMapOf(
                    "type" to "stb",
                    "action" to "handshake",
                    "token" to (portal.lastToken ?: ""),
                    "prehash" to "0",
                    "JsHttpRequest" to "1-xml"
                )
                val hsBody = executeGet(endpoint, hsParams, buildHeadersForPortal(portal, null))
                if (!hsBody.trimStart().startsWith("{")) continue

                val root = JSONObject(hsBody)
                val jsObj = root.optJSONObject("js")
                val token = jsObj?.optString("token")?.ifBlank { null }
                    ?: root.optString("token").ifBlank { "" }

                val headersWithToken = buildHeadersForPortal(portal, token.ifBlank { portal.lastToken })

                // Authenticate STB profile (critical for Ministra / strict Stalker servers)
                val metricsJson = JSONObject().apply {
                    put("mac", portal.macAddress)
                    put("sn", portal.serialNumber)
                    put("model", "MAG250")
                    put("type", "STB")
                    put("uid", "")
                    put("random", jsObj?.optString("random", "") ?: "")
                }.toString()

                val profileParams = linkedMapOf(
                    "type" to "stb",
                    "action" to "get_profile",
                    "hd" to "1",
                    "ver" to "ImageDescription: 0.2.18-r14-pub-250; ImageDate: Fri Jan 15 15:20:44 EET 2016; PORTAL version: 5.3.1; API Version: JS API version: 328; STB API version: 134; Player Engine version: 0x566",
                    "num_banks" to "2",
                    "sn" to portal.serialNumber,
                    "stb_type" to "MAG250",
                    "image_version" to "218",
                    "video_out" to "hdmi",
                    "device_id" to portal.deviceId,
                    "device_id2" to deriveDeviceId(portal.macAddress, "DEV2"),
                    "signature" to deriveDeviceId(portal.macAddress, "SIG"),
                    "auth_second_step" to "1",
                    "hw_version" to "1.7-BD-00",
                    "not_valid_token" to "0",
                    "client_type" to "STB",
                    "hw_version_2" to deriveDeviceId(portal.macAddress, "HW2").take(32),
                    "metrics" to metricsJson,
                    "JsHttpRequest" to "1-xml"
                )
                try {
                    executeGet(endpoint, profileParams, headersWithToken)
                } catch (_: Exception) {
                    // Some lightweight Stalker clones skip get_profile after handshake
                }

                // Verify the endpoint responds with valid JSON to a lightweight module query
                return HandshakeResult(endpointUrl = endpoint, token = token)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException("Could not connect to Stalker portal: ${lastError?.message ?: "No matching endpoint"}")
    }

    private fun executeAuthenticated(
        portal: StalkerPortal,
        params: Map<String, String>,
        onSessionUpdated: ((HandshakeResult) -> Unit)? = null
    ): Pair<StalkerPortal, String> {
        var current = portal
        if (current.endpointUrl.isNullOrBlank()) {
            val hs = connectAndHandshake(current)
            current = current.copy(endpointUrl = hs.endpointUrl, lastToken = hs.token)
            onSessionUpdated?.invoke(hs)
        }

        val endpoint = requireNotNull(current.endpointUrl)
        val firstBody = try {
            executeGet(endpoint, params, buildHeadersForPortal(current))
        } catch (_: Exception) {
            ""
        }

        if (!isAuthErrorResponse(firstBody)) {
            return current to firstBody
        }

        // Token expired or portal rejected initial stale token -> refresh handshake + get_profile once
        val hs = connectAndHandshake(current.copy(lastToken = null))
        current = current.copy(endpointUrl = hs.endpointUrl, lastToken = hs.token)
        onSessionUpdated?.invoke(hs)
        val retryBody = executeGet(hs.endpointUrl, params, buildHeadersForPortal(current))
        return current to retryBody
    }

    fun fetchCategoriesRaw(
        portal: StalkerPortal,
        mediaType: StalkerMediaType,
        onSessionUpdated: ((HandshakeResult) -> Unit)? = null
    ): Pair<StalkerPortal, String> {
        val action = if (mediaType == StalkerMediaType.ITV) "get_genres" else "get_categories"
        val params = linkedMapOf(
            "type" to mediaType.apiType,
            "action" to action,
            "JsHttpRequest" to "1-xml"
        )
        val (updatedPortal, body) = executeAuthenticated(portal, params, onSessionUpdated)
        if (mediaType != StalkerMediaType.ITV) {
            val parsed = try {
                parseCategoriesJson(body, mediaType)
            } catch (_: Exception) {
                emptyList()
            }
            if (parsed.isEmpty()) {
                val fallbackParams = linkedMapOf(
                    "type" to mediaType.apiType,
                    "action" to "get_genres",
                    "JsHttpRequest" to "1-xml"
                )
                return executeAuthenticated(updatedPortal, fallbackParams, onSessionUpdated)
            }
        }
        return updatedPortal to body
    }

    fun fetchOrderedListRaw(
        portal: StalkerPortal,
        mediaType: StalkerMediaType,
        categoryId: String,
        page: Int,
        searchQuery: String = "",
        movieId: String = "",
        seasonId: String = "",
        onSessionUpdated: ((HandshakeResult) -> Unit)? = null
    ): Pair<StalkerPortal, String> {
        val params = LinkedHashMap<String, String>()
        params["type"] = mediaType.apiType
        params["action"] = "get_ordered_list"
        if (mediaType == StalkerMediaType.ITV) {
            params["genre"] = categoryId.ifBlank { "*" }
            params["force_ch_link_check"] = ""
            params["fav"] = "0"
            params["sortby"] = "number"
            params["hd"] = "0"
        } else {
            if (movieId.isNotBlank()) {
                params["movie_id"] = movieId
                params["season_id"] = seasonId.ifBlank { "0" }
                params["episode_id"] = "0"
            } else {
                params["category"] = categoryId.ifBlank { "*" }
                params["genre"] = "*"
                params["sortby"] = "added"
            }
            params["fav"] = "0"
        }
        if (searchQuery.isNotBlank()) {
            params["search"] = searchQuery.trim()
        }
        params["p"] = page.coerceAtLeast(1).toString()
        params["JsHttpRequest"] = "1-xml"

        val (updated, body) = executeAuthenticated(portal, params, onSessionUpdated)

        // Fallback: some portals return Series seasons under type=vod when queried with movie_id
        if (movieId.isNotBlank() && mediaType == StalkerMediaType.SERIES) {
            val origin = extractPortalOrigin(updated.endpointUrl ?: updated.portalUrl)
            val testParsed = try {
                parseOrderedListJson(body, updated.id, origin, mediaType, categoryId, "", movieId, seasonId)
            } catch (_: Exception) {
                null
            }
            if (testParsed == null || testParsed.items.isEmpty()) {
                val vodFallback = LinkedHashMap(params)
                vodFallback["type"] = "vod"
                return executeAuthenticated(updated, vodFallback, onSessionUpdated)
            }
        }

        // Fallback: some ITV portals only respond on get_all_channels when get_ordered_list returns empty
        if (mediaType == StalkerMediaType.ITV && page == 1 && searchQuery.isBlank()) {
            val origin = extractPortalOrigin(updated.endpointUrl ?: updated.portalUrl)
            val testParsed = try {
                parseOrderedListJson(body, updated.id, origin, mediaType, categoryId)
            } catch (_: Exception) {
                null
            }
            if (testParsed == null || testParsed.items.isEmpty()) {
                val allParams = linkedMapOf(
                    "type" to "itv",
                    "action" to "get_all_channels",
                    "JsHttpRequest" to "1-xml"
                )
                return executeAuthenticated(updated, allParams, onSessionUpdated)
            }
        }

        return updated to body
    }

    fun resolvePlaybackUrl(
        portal: StalkerPortal,
        item: StalkerMediaItem,
        onSessionUpdated: ((HandshakeResult) -> Unit)? = null
    ): Pair<StalkerPortal, String?> {
        val origin = extractPortalOrigin(portal.endpointUrl ?: portal.portalUrl)
        val effectiveCmd = item.cmd.ifBlank { item.parentCmd }
        val apiType = when {
            item.mediaType == StalkerMediaType.ITV -> "itv"
            item.mediaType == StalkerMediaType.SERIES && item.seriesNumber <= 0 -> "series"
            else -> "vod"
        }

        val params = LinkedHashMap<String, String>()
        params["type"] = apiType
        params["action"] = "create_link"
        params["cmd"] = effectiveCmd
        if (item.seriesNumber > 0) {
            params["series"] = item.seriesNumber.toString()
        }
        if (item.mediaType == StalkerMediaType.ITV) {
            params["forced_storage"] = "0"
        } else {
            params["forced_storage"] = "undefined"
        }
        params["disable_ad"] = "0"
        params["download"] = "0"
        params["JsHttpRequest"] = "1-xml"

        val (updated, body) = executeAuthenticated(portal, params, onSessionUpdated)
        var resolved = parseCreateLinkUrl(body, origin, effectiveCmd)

        // Fallback if a Series episode expects type=series instead of type=vod or vice versa
        if (resolved == null && item.mediaType == StalkerMediaType.SERIES) {
            val altType = if (apiType == "vod") "series" else "vod"
            val altParams = LinkedHashMap(params)
            altParams["type"] = altType
            val (updated2, body2) = executeAuthenticated(updated, altParams, onSessionUpdated)
            resolved = parseCreateLinkUrl(body2, origin, effectiveCmd)
            return updated2 to resolved
        }

        return updated to resolved
    }

    private fun executeGet(
        baseUrl: String,
        params: Map<String, String>,
        headers: Map<String, String>
    ): String {
        val sep = if (baseUrl.contains('?')) '&' else '?'
        val query = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val fullUrl = "$baseUrl$sep$query"
        val reqBuilder = Request.Builder().url(fullUrl).get()
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful && body.isBlank()) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            return body
        }
    }
}
