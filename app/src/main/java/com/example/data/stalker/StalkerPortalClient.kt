package com.example.data.stalker

import android.net.Uri
import android.util.Base64
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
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

        private val STREAM_SCHEMES = listOf("http://", "https://", "rtsp://", "rtmp://", "rtmps://", "udp://", "rtp://", "mms://", "mmsh://")
        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "0.0.0.0", "::1", "[::1]")
        private val ERROR_LINK_TOKENS = setOf("false", "null", "undefined", "0", "nothing to play", "limit", "error", "access denied", "not found")

        // Per-host session cookies (e.g. PHPSESSID, portal cookies) shared between API & stream playback
        private val hostSessionCookies = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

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
            if (base.isNotBlank()) return sanitizeHeaderValue("$base/c/")
            val origin = extractPortalOrigin(portalUrl)
            return sanitizeHeaderValue(if (origin.isNotBlank()) "$origin/c/" else portalUrl)
        }

        private fun sanitizeHeaderValue(raw: String): String {
            val sb = StringBuilder(raw.length)
            for (ch in raw) {
                if (ch.code in 32..126) {
                    sb.append(ch)
                }
            }
            return sb.toString().trim()
        }

        private fun extractHostKey(url: String): String {
            return try {
                Uri.parse(normalizePortalInput(url)).host?.lowercase() ?: ""
            } catch (_: Exception) {
                ""
            }
        }

        private fun buildCookieHeader(portal: StalkerPortal): String {
            val macEncoded = try {
                URLEncoder.encode(portal.macAddress, "UTF-8")
            } catch (_: Exception) {
                portal.macAddress
            }
            val sb = StringBuilder("mac=$macEncoded; stb_lang=en; timezone=UTC")
            val host = extractHostKey(portal.endpointUrl ?: portal.portalUrl)
            val cookies = if (host.isNotEmpty()) hostSessionCookies[host] else null
            if (!cookies.isNullOrEmpty()) {
                for ((k, v) in cookies) {
                    if (k != "mac" && k != "stb_lang" && k != "timezone" && v.isNotBlank()) {
                        sb.append("; ").append(k).append('=').append(v)
                    }
                }
            }
            return sanitizeHeaderValue(sb.toString())
        }

        fun buildHeadersForPortal(portal: StalkerPortal, tokenOverride: String? = null): Map<String, String> {
            val token = (tokenOverride ?: portal.lastToken)?.trim()
            val map = LinkedHashMap<String, String>()
            map["User-Agent"] = MAG_USER_AGENT
            map["X-User-Agent"] = MAG_X_USER_AGENT
            map["Cookie"] = buildCookieHeader(portal)
            val ep = portal.endpointUrl ?: portal.portalUrl
            val ref = buildRefererUrl(portal.portalUrl, ep)
            if (ref.isNotBlank()) map["Referer"] = ref
            map["Accept"] = "*/*"
            if (!token.isNullOrBlank()) {
                map["Authorization"] = "Bearer ${sanitizeHeaderValue(token)}"
            }
            return map
        }

        fun buildStreamPlaybackHeaders(portal: StalkerPortal): Map<String, String> {
            val headers = LinkedHashMap<String, String>()
            headers["User-Agent"] = MAG_USER_AGENT
            headers["X-User-Agent"] = MAG_X_USER_AGENT
            headers["Cookie"] = buildCookieHeader(portal)
            val ep = portal.endpointUrl ?: portal.portalUrl
            val ref = buildRefererUrl(portal.portalUrl, ep)
            if (ref.isNotBlank()) headers["Referer"] = ref
            val token = portal.lastToken?.trim()
            if (!token.isNullOrBlank()) {
                headers["Authorization"] = "Bearer ${sanitizeHeaderValue(token)}"
            }
            return headers
        }

        private fun optClean(obj: JSONObject?, key: String): String {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return ""
            val raw = obj.opt(key) ?: return ""
            if (raw === JSONObject.NULL) return ""
            val s = raw.toString().trim()
            return if (s.equals("null", ignoreCase = true) || s.equals("undefined", ignoreCase = true)) {
                ""
            } else {
                s
            }
        }

        private fun optIntSafe(obj: JSONObject?, key: String): Int {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return 0
            val raw = obj.opt(key) ?: return 0
            if (raw is Number) return raw.toInt()
            return raw.toString().trim().toIntOrNull() ?: 0
        }

        fun isValidPlayableUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            val lower = url.trim().lowercase()
            if (lower in ERROR_LINK_TOKENS) return false
            return STREAM_SCHEMES.any { lower.startsWith(it) }
        }

        fun hasPlayableScheme(cmd: String): Boolean {
            val cleaned = cleanCommandPrefix(cmd)
            return isValidPlayableUrl(cleaned)
        }

        fun cleanCommandPrefix(rawCmd: String): String {
            var out = rawCmd.trim()
                .removeSurrounding("\"")
                .removeSurrounding("'")
                .replace("\\/", "/")
                .replace("&amp;", "&")
                .trim()
            if (out.isEmpty()) return ""

            val prefixes = listOf(
                "ffmpeg ", "auto ", "ffrt4 ", "ffrt3 ", "ffrt2 ", "ffrt ",
                "solution ", "gst ", "curl ", "vlc ", "ext "
            )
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
            out = out.removeSurrounding("\"").removeSurrounding("'").trim()

            // Strip trailing ffmpeg/VLC CLI options (e.g. "http://.../1.ts -probesize 500000")
            val schemeIdx = findStreamSchemeIndex(out)
            if (schemeIdx >= 0) {
                out = out.substring(schemeIdx)
                val flagMatch = Regex("""\s+-[a-zA-Z_]""").find(out)
                if (flagMatch != null) {
                    out = out.substring(0, flagMatch.range.first).trim()
                }
                val newlineIdx = out.indexOfFirst { it == '\r' || it == '\n' }
                if (newlineIdx >= 0) {
                    out = out.substring(0, newlineIdx).trim()
                }
                out = out.trim('"', '\'', ' ')
                if (out.contains(' ')) {
                    out = out.replace(" ", "%20")
                }
            }
            return out
        }

        private fun findStreamSchemeIndex(text: String): Int {
            val lower = text.lowercase()
            var best = -1
            for (scheme in STREAM_SCHEMES) {
                val idx = lower.indexOf(scheme)
                if (idx >= 0 && (best == -1 || idx < best)) {
                    best = idx
                }
            }
            return best
        }

        fun tryDecodeBase64Command(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.length < 12 || trimmed.contains(' ') || trimmed.contains("://")) return null
            if (!trimmed.all {
                    it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' ||
                        it == '+' || it == '/' || it == '=' || it == '-' || it == '_'
                }
            ) {
                return null
            }
            return try {
                val flags = if (trimmed.contains('-') || trimmed.contains('_')) {
                    Base64.URL_SAFE or Base64.NO_WRAP
                } else {
                    Base64.DEFAULT
                }
                val decoded = String(Base64.decode(trimmed, flags), Charsets.UTF_8).trim()
                if (decoded.isEmpty()) return null
                if (decoded.startsWith("{")) {
                    val obj = JSONObject(decoded)
                    val inner = optClean(obj, "cmd")
                        .ifBlank { optClean(obj, "url") }
                        .ifBlank { optClean(obj, "stream_url") }
                    inner.ifBlank { null }
                } else if (STREAM_SCHEMES.any { decoded.contains(it, ignoreCase = true) } || decoded.startsWith("/")) {
                    decoded
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }

        fun resolveAssetUrl(portalOrigin: String, rawPath: String?, mediaType: StalkerMediaType? = null): String? {
            if (rawPath.isNullOrBlank()) return null
            val clean = rawPath.trim()
            if (clean.equals("null", ignoreCase = true) ||
                clean.equals("false", ignoreCase = true) ||
                clean.equals("undefined", ignoreCase = true)
            ) {
                return null
            }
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
            val trimmed = jsonText.trim()
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return out
            val arr: JSONArray = if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                val root = JSONObject(trimmed)
                val jsAny = root.opt("js") ?: return out
                when (jsAny) {
                    is JSONArray -> jsAny
                    is JSONObject -> jsAny.optJSONArray("data") ?: JSONArray()
                    else -> JSONArray()
                }
            }
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = optClean(obj, "id").ifBlank { continue }
                val title = optClean(obj, "title").ifBlank { optClean(obj, "name") }.trim()
                if (title.isEmpty()) continue
                val alias = optClean(obj, "alias")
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
            val trimmed = jsonText.trim()
            if (!trimmed.startsWith("{")) {
                return StalkerPageResult(emptyList(), 0, 1, false)
            }
            val root = JSONObject(trimmed)
            val jsAny = root.opt("js")
            val arr: JSONArray
            var totalItems = 0
            var maxPageItems = 14
            var curPage = 1

            when (jsAny) {
                is JSONObject -> {
                    arr = jsAny.optJSONArray("data") ?: JSONArray()
                    totalItems = optIntSafe(jsAny, "total_items").takeIf { it > 0 } ?: arr.length()
                    maxPageItems = optIntSafe(jsAny, "max_page_items").takeIf { it > 0 }
                        ?: if (arr.length() > 0) arr.length() else 14
                    curPage = optIntSafe(jsAny, "cur_page").takeIf { it > 0 } ?: 1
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

            val cleanFallbackCmd = if (fallbackParentCmd.equals("null", ignoreCase = true)) "" else fallbackParentCmd
            val inSpecificSeason = seasonIdContext.isNotBlank() && seasonIdContext != "0"

            val items = ArrayList<StalkerMediaItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = optClean(obj, "id")
                    .ifBlank { optClean(obj, "ch_id") }
                    .ifBlank { optClean(obj, "file_id") }
                    .ifBlank { "row_$i" }
                val name = optClean(obj, "name")
                    .ifBlank { optClean(obj, "o_name") }
                    .ifBlank { optClean(obj, "title") }
                    .ifBlank { optClean(obj, "file_name") }
                    .trim()
                if (name.isEmpty()) continue

                var cmd = optClean(obj, "cmd")
                if (cmd.isBlank()) {
                    cmd = optClean(obj, "url")
                }
                var hasNestedCmds = false
                if (cmd.isBlank()) {
                    val cmds = obj.optJSONArray("cmds")
                    if (cmds != null && cmds.length() > 0) {
                        hasNestedCmds = true
                        val firstCmd = cmds.optJSONObject(0)
                        cmd = optClean(firstCmd, "url").ifBlank { optClean(firstCmd, "cmd") }
                        if (cmd.isBlank()) {
                            val fileId = optClean(firstCmd, "id")
                            if (fileId.isNotBlank()) cmd = "/media/file_$fileId.mpg"
                        }
                    }
                }
                if (cmd.isBlank()) {
                    val files = obj.optJSONArray("files")
                    if (files != null && files.length() > 0) {
                        hasNestedCmds = true
                        val firstFile = files.optJSONObject(0)
                        cmd = optClean(firstFile, "url").ifBlank { optClean(firstFile, "cmd") }
                        if (cmd.isBlank()) {
                            val fileId = optClean(firstFile, "id")
                            if (fileId.isNotBlank()) cmd = "/media/file_$fileId.mpg"
                        }
                    }
                }

                val isSeriesFlag = isTruthy(obj.opt("is_series"))
                val isSeasonFlag = isTruthy(obj.opt("is_season"))
                val isEpisodeFlag = isTruthy(obj.opt("is_episode"))
                val isFolderFlag = isTruthy(obj.opt("is_folder")) || optClean(obj, "type").equals("folder", ignoreCase = true)
                val hasFilesFlag = isTruthy(obj.opt("has_files")) || optClean(obj, "has_files") == "1"

                val seriesArr = parseSeriesArray(obj.opt("series"))
                val episodeNum = optIntSafe(obj, "episode_number").takeIf { it > 0 }
                    ?: optIntSafe(obj, "series_number")
                val seasonNum = optIntSafe(obj, "season_number")

                val kind = when (mediaType) {
                    StalkerMediaType.ITV -> StalkerItemKind.CHANNEL
                    StalkerMediaType.VOD -> when {
                        movieIdContext.isNotBlank() && isSeasonFlag -> StalkerItemKind.FOLDER
                        movieIdContext.isNotBlank() && (isEpisodeFlag || inSpecificSeason || episodeNum > 0) -> StalkerItemKind.EPISODE
                        isFolderFlag || isSeasonFlag -> StalkerItemKind.FOLDER
                        isSeriesFlag || seriesArr.isNotEmpty() -> StalkerItemKind.SHOW
                        else -> StalkerItemKind.MOVIE
                    }
                    StalkerMediaType.SERIES -> when {
                        isSeasonFlag || isFolderFlag -> StalkerItemKind.FOLDER
                        movieIdContext.isNotBlank() && !inSpecificSeason && (seriesArr.isNotEmpty() || seasonNum > 0) && !isEpisodeFlag ->
                            StalkerItemKind.FOLDER
                        isEpisodeFlag || inSpecificSeason -> StalkerItemKind.EPISODE
                        movieIdContext.isNotBlank() -> {
                            val looksPlayable = hasNestedCmds ||
                                episodeNum > 0 ||
                                cmd.contains("/media/file_", ignoreCase = true) ||
                                hasPlayableScheme(cmd)
                            if (looksPlayable && !isSeasonFlag && seriesArr.isEmpty()) {
                                StalkerItemKind.EPISODE
                            } else {
                                StalkerItemKind.FOLDER
                            }
                        }
                        else -> StalkerItemKind.SHOW
                    }
                }

                val rawPoster = listOf(
                    optClean(obj, "screenshot_uri"),
                    optClean(obj, "poster_url"),
                    optClean(obj, "cover"),
                    optClean(obj, "pic"),
                    optClean(obj, "logo")
                ).firstOrNull { it.isNotBlank() }

                val resolvedPoster = resolveAssetUrl(portalOrigin, rawPoster, mediaType)
                val year = optClean(obj, "year").takeIf { it.isNotBlank() && it != "0" } ?: ""
                val rating = optClean(obj, "rating_imdb")
                    .ifBlank { optClean(obj, "rating_kinopoisk") }
                    .takeIf { it.isNotBlank() && it != "0" && it != "N/A" } ?: ""
                val desc = optClean(obj, "description")
                val resolvedMovieId = optClean(obj, "video_id")
                    .ifBlank { optClean(obj, "movie_id") }
                    .ifBlank { movieIdContext.ifBlank { id } }
                val resolvedSeasonId = optClean(obj, "season_id")
                    .ifBlank { if (kind == StalkerItemKind.FOLDER) id else seasonIdContext }

                val itemCatId = optClean(obj, "tv_genre_id")
                    .ifBlank { optClean(obj, "category_id") }
                    .ifBlank { categoryId }

                items.add(
                    StalkerMediaItem(
                        id = id,
                        portalId = portalId,
                        mediaType = mediaType,
                        kind = kind,
                        name = name,
                        cmd = cmd,
                        parentCmd = cleanFallbackCmd.ifBlank { cmd },
                        logoUrl = resolvedPoster,
                        categoryId = itemCatId,
                        year = year,
                        rating = rating,
                        description = desc,
                        movieId = resolvedMovieId,
                        seasonId = resolvedSeasonId,
                        seriesNumbers = seriesArr,
                        seriesNumber = episodeNum,
                        hasFiles = hasFilesFlag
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
            val usableCmd = parent.cmd.ifBlank { parent.parentCmd }
            return numbers.map { epNum ->
                StalkerMediaItem(
                    id = "${parent.id}_ep_$epNum",
                    portalId = parent.portalId,
                    mediaType = parent.mediaType,
                    kind = StalkerItemKind.EPISODE,
                    name = "Episode $epNum",
                    cmd = usableCmd,
                    parentCmd = parent.parentCmd.ifBlank { usableCmd },
                    logoUrl = parent.logoUrl,
                    categoryId = parent.categoryId,
                    year = parent.year,
                    rating = parent.rating,
                    description = parent.description,
                    movieId = parent.movieId.ifBlank { parent.id },
                    seasonId = parent.seasonId.ifBlank { if (parent.kind == StalkerItemKind.FOLDER) parent.id else "0" },
                    seriesNumbers = emptyList(),
                    seriesNumber = epNum,
                    hasFiles = parent.hasFiles
                )
            }
        }

        fun parseCreateLinkUrl(
            jsonText: String,
            portalOrigin: String,
            fallbackCmd: String = ""
        ): String? {
            try {
                val trimmed = jsonText.trim()
                if (trimmed.startsWith("{")) {
                    val root = JSONObject(trimmed)
                    val js = root.opt("js")
                    val rawCmd = when (js) {
                        is JSONObject -> optClean(js, "cmd")
                            .ifBlank { optClean(js, "url") }
                            .ifBlank { optClean(js, "stream_url") }
                            .ifBlank { optClean(js, "link") }
                        is String -> js.trim()
                        else -> optClean(root, "cmd").ifBlank { optClean(root, "url") }
                    }
                    val decoded = tryDecodeBase64Command(rawCmd) ?: rawCmd
                    val cleaned = cleanCommandPrefix(decoded)
                    if (isAcceptableResolvedTarget(cleaned)) {
                        return resolveStreamUrl(portalOrigin, cleaned)
                    }
                }
            } catch (_: Exception) {}

            val decodedFallback = tryDecodeBase64Command(fallbackCmd) ?: fallbackCmd
            val cleanedFallback = cleanCommandPrefix(decodedFallback)
            if (isValidPlayableUrl(cleanedFallback) && !isLoopbackUrl(cleanedFallback)) {
                return cleanedFallback
            }
            return null
        }

        private fun isAcceptableResolvedTarget(cleaned: String): Boolean {
            if (cleaned.isBlank()) return false
            val lower = cleaned.lowercase()
            if (lower in ERROR_LINK_TOKENS) return false
            if (isValidPlayableUrl(cleaned)) return true
            // Accept genuine server-relative path (e.g. /play/123.ts), reject error strings with spaces
            return cleaned.startsWith("/") && !cleaned.contains(' ')
        }

        private fun isLoopbackUrl(url: String): Boolean {
            return try {
                val host = Uri.parse(url).host?.lowercase() ?: return false
                host in LOOPBACK_HOSTS
            } catch (_: Exception) {
                false
            }
        }

        private fun resolveStreamUrl(portalOrigin: String, url: String): String {
            if (isValidPlayableUrl(url)) {
                if (isLoopbackUrl(url) && portalOrigin.isNotBlank()) {
                    try {
                        val originUri = Uri.parse(portalOrigin)
                        val parsed = Uri.parse(url)
                        val host = originUri.host
                        if (!host.isNullOrBlank()) {
                            val scheme = originUri.scheme ?: parsed.scheme ?: "http"
                            val port = when {
                                parsed.port != -1 && parsed.port != 80 && parsed.port != 443 -> parsed.port
                                originUri.port != -1 -> originUri.port
                                else -> -1
                            }
                            val authority = if (port != -1) "$host:$port" else host
                            return parsed.buildUpon()
                                .scheme(scheme)
                                .encodedAuthority(authority)
                                .build()
                                .toString()
                        }
                    } catch (_: Exception) {}
                }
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
                is JSONObject -> {
                    val keys = raw.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = raw.optInt(k, -1)
                        val n = if (v > 0) v else k.toIntOrNull() ?: -1
                        if (n > 0) out.add(n)
                    }
                    out.sort()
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
                trimmed.contains("token expired", ignoreCase = true) ||
                trimmed.contains("invalid token", ignoreCase = true) ||
                trimmed.contains("access denied", ignoreCase = true) ||
                trimmed.contains("\"status\":0", ignoreCase = true) ||
                trimmed.contains("\"status\":\"0\"", ignoreCase = true)
        }

        private fun isEmptyJsResponse(body: String): Boolean {
            return try {
                val trimmed = body.trim()
                if (!trimmed.startsWith("{")) return true
                val root = JSONObject(trimmed)
                val js = root.opt("js")
                when (js) {
                    null, JSONObject.NULL -> true
                    is Boolean -> !js
                    is String -> js.isBlank() || js.equals("false", ignoreCase = true) || js.equals("null", ignoreCase = true)
                    is JSONArray -> js.length() == 0
                    is JSONObject -> optClean(js, "cmd").isBlank() && optClean(js, "url").isBlank() && !js.has("data")
                    else -> false
                }
            } catch (_: Exception) {
                true
            }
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
                    "token" to "",
                    "prehash" to "0",
                    "JsHttpRequest" to "1-xml"
                )
                val hsBody = executeGet(endpoint, hsParams, buildHeadersForPortal(portal, null))
                if (!hsBody.trimStart().startsWith("{")) continue

                val root = JSONObject(hsBody)
                val jsObj = root.optJSONObject("js")
                var token = optClean(jsObj, "token").ifBlank { optClean(root, "token") }

                val headersWithToken = buildHeadersForPortal(
                    portal.copy(endpointUrl = endpoint),
                    token.ifBlank { portal.lastToken }
                )

                // Authenticate STB profile (critical for Ministra / strict Stalker servers)
                val metricsJson = JSONObject().apply {
                    put("mac", portal.macAddress)
                    put("sn", portal.serialNumber)
                    put("model", "MAG250")
                    put("type", "STB")
                    put("uid", "")
                    put("random", optClean(jsObj, "random"))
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
                    val profileBody = executeGet(endpoint, profileParams, headersWithToken)
                    if (profileBody.trimStart().startsWith("{")) {
                        val pRoot = JSONObject(profileBody)
                        val pJs = pRoot.optJSONObject("js")
                        val refreshed = optClean(pJs, "token").ifBlank { optClean(pRoot, "token") }
                        if (refreshed.isNotBlank()) token = refreshed
                    }
                } catch (_: Exception) {
                    // Some lightweight Stalker clones skip get_profile after handshake
                }

                return HandshakeResult(endpointUrl = endpoint, token = token)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException("Could not connect to Stalker portal: ${lastError?.message ?: "No matching endpoint"}")
    }

    private fun refreshSession(
        portal: StalkerPortal,
        onSessionUpdated: ((HandshakeResult) -> Unit)?
    ): StalkerPortal {
        val hs = connectAndHandshake(portal.copy(lastToken = null))
        val updated = portal.copy(endpointUrl = hs.endpointUrl, lastToken = hs.token)
        onSessionUpdated?.invoke(hs)
        return updated
    }

    private fun executeAuthenticated(
        portal: StalkerPortal,
        params: Map<String, String>,
        onSessionUpdated: ((HandshakeResult) -> Unit)? = null
    ): Pair<StalkerPortal, String> {
        var current = portal
        if (current.endpointUrl.isNullOrBlank()) {
            current = refreshSession(current, onSessionUpdated)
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
        current = refreshSession(current, onSessionUpdated)
        val retryBody = executeGet(requireNotNull(current.endpointUrl), params, buildHeadersForPortal(current))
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
        episodeId: String = "0",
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
                params["episode_id"] = episodeId.ifBlank { "0" }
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

        // Fallback: portals frequently expect type=vod for Series seasons/episodes or type=series for VOD shows
        if (movieId.isNotBlank() && (mediaType == StalkerMediaType.SERIES || mediaType == StalkerMediaType.VOD)) {
            val origin = extractPortalOrigin(updated.endpointUrl ?: updated.portalUrl)
            val testParsed = try {
                parseOrderedListJson(body, updated.id, origin, mediaType, categoryId, "", movieId, seasonId)
            } catch (_: Exception) {
                null
            }
            if (testParsed == null || testParsed.items.isEmpty()) {
                val altType = if (mediaType == StalkerMediaType.SERIES) "vod" else "series"
                val altParams = LinkedHashMap(params)
                altParams["type"] = altType
                val (updatedAlt, altBody) = executeAuthenticated(updated, altParams, onSessionUpdated)
                val altParsed = try {
                    parseOrderedListJson(altBody, updatedAlt.id, origin, mediaType, categoryId, "", movieId, seasonId)
                } catch (_: Exception) {
                    null
                }
                if (altParsed != null && altParsed.items.isNotEmpty()) {
                    return updatedAlt to altBody
                }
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

    private fun tryCreateLink(
        portal: StalkerPortal,
        origin: String,
        apiType: String,
        cmd: String,
        seriesNumber: Int,
        forcedStorage: String,
        allowSessionRefresh: Boolean,
        extraParams: Map<String, String> = emptyMap(),
        onSessionUpdated: ((HandshakeResult) -> Unit)?
    ): Pair<StalkerPortal, String?> {
        if (cmd.isBlank()) return portal to null

        val params = LinkedHashMap<String, String>()
        params["type"] = apiType
        params["action"] = "create_link"
        params["cmd"] = cmd
        if (seriesNumber > 0) {
            params["series"] = seriesNumber.toString()
        }
        params["forced_storage"] = forcedStorage
        params["disable_ad"] = "0"
        params["download"] = "0"
        for ((k, v) in extraParams) {
            if (v.isNotBlank()) params[k] = v
        }
        params["JsHttpRequest"] = "1-xml"

        var (current, body) = try {
            executeAuthenticated(portal, params, onSessionUpdated)
        } catch (_: Exception) {
            return portal to null
        }
        var resolved = parseCreateLinkUrl(body, origin, "")

        if (resolved == null && allowSessionRefresh && (isEmptyJsResponse(body) || isAuthErrorResponse(body))) {
            current = try {
                refreshSession(current, onSessionUpdated)
            } catch (_: Exception) {
                return current to null
            }
            val retryBody = try {
                executeGet(requireNotNull(current.endpointUrl), params, buildHeadersForPortal(current))
            } catch (_: Exception) {
                ""
            }
            resolved = parseCreateLinkUrl(retryBody, origin, "")
        }

        return current to resolved
    }

    private fun fetchVodOrEpisodeFileItems(
        portal: StalkerPortal,
        item: StalkerMediaItem,
        origin: String,
        onSessionUpdated: ((HandshakeResult) -> Unit)?
    ): Pair<StalkerPortal, List<StalkerMediaItem>> {
        val targetMovieId = item.movieId.ifBlank { item.id }.takeIf {
            it.isNotBlank() && !it.startsWith("row_") && !it.contains("_ep_")
        } ?: return portal to emptyList()

        val targetSeasonId = item.seasonId.ifBlank { "0" }
        val targetEpisodeId = if (
            item.kind == StalkerItemKind.EPISODE &&
            item.id != targetMovieId &&
            !item.id.startsWith("row_") &&
            !item.id.contains("_ep_")
        ) {
            item.id
        } else {
            "0"
        }

        val queryAttempts = mutableListOf<Pair<StalkerMediaType, String>>()
        val primaryType = if (item.mediaType == StalkerMediaType.SERIES) StalkerMediaType.VOD else item.mediaType
        queryAttempts.add(primaryType to targetEpisodeId)
        if (targetEpisodeId != "0") {
            queryAttempts.add(primaryType to "0")
        }
        if (item.mediaType == StalkerMediaType.SERIES) {
            queryAttempts.add(StalkerMediaType.SERIES to targetEpisodeId)
        }

        var current = portal
        for ((queryType, epId) in queryAttempts) {
            try {
                val (updated, body) = fetchOrderedListRaw(
                    portal = current,
                    mediaType = queryType,
                    categoryId = item.categoryId.ifBlank { "*" },
                    page = 1,
                    movieId = targetMovieId,
                    seasonId = targetSeasonId,
                    episodeId = epId,
                    onSessionUpdated = onSessionUpdated
                )
                current = updated
                val parsed = parseOrderedListJson(
                    jsonText = body,
                    portalId = current.id,
                    portalOrigin = origin,
                    mediaType = StalkerMediaType.VOD,
                    categoryId = item.categoryId.ifBlank { "*" },
                    fallbackParentCmd = item.parentCmd,
                    movieIdContext = targetMovieId,
                    seasonIdContext = targetSeasonId
                )
                if (parsed.items.isNotEmpty()) {
                    return current to parsed.items
                }
            } catch (_: Exception) {}
        }
        return current to emptyList()
    }

    fun resolvePlaybackUrl(
        portal: StalkerPortal,
        item: StalkerMediaItem,
        onSessionUpdated: ((HandshakeResult) -> Unit)? = null
    ): Pair<StalkerPortal, String?> {
        var current = portal
        val origin = extractPortalOrigin(current.endpointUrl ?: current.portalUrl)
        val rawCmd = item.cmd.takeUnless { it.equals("null", ignoreCase = true) }?.trim().orEmpty()
        val rawParentCmd = item.parentCmd.takeUnless { it.equals("null", ignoreCase = true) }?.trim().orEmpty()
        val effectiveCmd = rawCmd.ifBlank { rawParentCmd }

        if (item.mediaType == StalkerMediaType.ITV) {
            val chExtra = if (item.id.isNotBlank() && !item.id.startsWith("row_")) mapOf("ch_id" to item.id) else emptyMap()
            val itvCandidates = LinkedHashSet<String>()
            if (effectiveCmd.isNotBlank()) {
                itvCandidates.add(effectiveCmd)
                val cleaned = cleanCommandPrefix(effectiveCmd)
                if (cleaned.isNotBlank()) itvCandidates.add(cleaned)
                tryDecodeBase64Command(effectiveCmd)?.let { dec ->
                    itvCandidates.add(dec)
                    val decClean = cleanCommandPrefix(dec)
                    if (decClean.isNotBlank()) itvCandidates.add(decClean)
                }
            }
            if (item.id.isNotBlank() && !item.id.startsWith("row_")) {
                itvCandidates.add("ffrt http://localhost/ch/${item.id}")
                itvCandidates.add("ffmpeg http://localhost/ch/${item.id}")
                itvCandidates.add("/ch/${item.id}")
            }

            var refreshedOnce = false
            for (cand in itvCandidates) {
                val (u, resolved) = tryCreateLink(
                    portal = current,
                    origin = origin,
                    apiType = "itv",
                    cmd = cand,
                    seriesNumber = 0,
                    forcedStorage = "0",
                    allowSessionRefresh = !refreshedOnce,
                    extraParams = chExtra,
                    onSessionUpdated = onSessionUpdated
                )
                current = u
                refreshedOnce = true
                if (resolved != null) return current to resolved
            }

            // Final fallback: direct playable stream URL embedded directly in channel cmd
            if (effectiveCmd.isNotBlank()) {
                val decoded = tryDecodeBase64Command(effectiveCmd) ?: effectiveCmd
                val direct = cleanCommandPrefix(decoded)
                if (isValidPlayableUrl(direct) && !isLoopbackUrl(direct)) {
                    return current to direct
                }
            }
            return current to null
        }

        // Movies (VOD) & Shows (SERIES / EPISODE)
        val primaryType = if (item.mediaType == StalkerMediaType.SERIES && item.seriesNumber <= 0) "series" else "vod"
        val secondaryType = if (primaryType == "vod") "series" else "vod"
        val forcedStorage = "undefined"
        var refreshedOnce = false

        val directCmdCandidates = LinkedHashSet<String>()
        if (effectiveCmd.isNotBlank()) {
            directCmdCandidates.add(effectiveCmd)
            val cleaned = cleanCommandPrefix(effectiveCmd)
            if (cleaned.isNotBlank()) directCmdCandidates.add(cleaned)
            tryDecodeBase64Command(effectiveCmd)?.let { dec ->
                directCmdCandidates.add(dec)
                val decClean = cleanCommandPrefix(dec)
                if (decClean.isNotBlank()) directCmdCandidates.add(decClean)
            }
        }

        // Try direct cmd if we have one (unless portal omitted it / requires 2-step file resolution)
        for (cand in directCmdCandidates) {
            for (typeTry in listOf(primaryType, secondaryType)) {
                val (u, resolved) = tryCreateLink(
                    portal = current,
                    origin = origin,
                    apiType = typeTry,
                    cmd = cand,
                    seriesNumber = item.seriesNumber,
                    forcedStorage = forcedStorage,
                    allowSessionRefresh = !refreshedOnce,
                    onSessionUpdated = onSessionUpdated
                )
                current = u
                refreshedOnce = true
                if (resolved != null) return current to resolved
            }
        }

        // 2-Step VOD / Episode File Resolution via get_ordered_list(movie_id, season_id, episode_id)
        val (updatedAfterLookup, fileItems) = fetchVodOrEpisodeFileItems(current, item, origin, onSessionUpdated)
        current = updatedAfterLookup
        if (fileItems.isNotEmpty()) {
            val chosen = if (item.seriesNumber > 0) {
                fileItems.firstOrNull { it.seriesNumber == item.seriesNumber } ?: fileItems.first()
            } else {
                fileItems.first()
            }

            val fileCmds = LinkedHashSet<String>()
            if (chosen.cmd.isNotBlank()) {
                fileCmds.add(chosen.cmd)
                val cleaned = cleanCommandPrefix(chosen.cmd)
                if (cleaned.isNotBlank()) fileCmds.add(cleaned)
            }
            if (chosen.id.isNotBlank() && !chosen.id.startsWith("row_")) {
                fileCmds.add("/media/file_${chosen.id}.mpg")
                fileCmds.add("/media/${chosen.id}.mpg")
            }

            for (cand in fileCmds) {
                for (typeTry in listOf("vod", "series")) {
                    val (u, resolved) = tryCreateLink(
                        portal = current,
                        origin = origin,
                        apiType = typeTry,
                        cmd = cand,
                        seriesNumber = item.seriesNumber,
                        forcedStorage = forcedStorage,
                        allowSessionRefresh = !refreshedOnce,
                        onSessionUpdated = onSessionUpdated
                    )
                    current = u
                    refreshedOnce = true
                    if (resolved != null) return current to resolved
                }
            }
            for (cand in fileCmds) {
                val decoded = tryDecodeBase64Command(cand) ?: cand
                val direct = cleanCommandPrefix(decoded)
                if (isValidPlayableUrl(direct) && !isLoopbackUrl(direct)) {
                    return current to direct
                }
            }
        }

        // Fallback /media/<id>.mpg candidates when portal expects standard Stalker path syntax
        val mediaIdCandidates = LinkedHashSet<String>()
        if (item.id.isNotBlank() && !item.id.startsWith("row_") && !item.id.contains("_ep_")) {
            mediaIdCandidates.add("/media/file_${item.id}.mpg")
            mediaIdCandidates.add("/media/${item.id}.mpg")
        }
        if (item.movieId.isNotBlank() && item.movieId != item.id && !item.movieId.startsWith("row_")) {
            mediaIdCandidates.add("/media/file_${item.movieId}.mpg")
            mediaIdCandidates.add("/media/${item.movieId}.mpg")
        }
        for (cand in mediaIdCandidates) {
            for (typeTry in listOf("vod", "series")) {
                val (u, resolved) = tryCreateLink(
                    portal = current,
                    origin = origin,
                    apiType = typeTry,
                    cmd = cand,
                    seriesNumber = item.seriesNumber,
                    forcedStorage = forcedStorage,
                    allowSessionRefresh = !refreshedOnce,
                    onSessionUpdated = onSessionUpdated
                )
                current = u
                refreshedOnce = true
                if (resolved != null) return current to resolved
            }
        }

        // Final fallback: direct playable URL already present in cmd
        if (effectiveCmd.isNotBlank()) {
            val decoded = tryDecodeBase64Command(effectiveCmd) ?: effectiveCmd
            val direct = cleanCommandPrefix(decoded)
            if (isValidPlayableUrl(direct) && !isLoopbackUrl(direct)) {
                return current to direct
            }
        }

        return current to null
    }

    private fun storeCookiesFromResponse(url: String, headers: okhttp3.Headers) {
        val host = extractHostKey(url)
        if (host.isEmpty()) return
        val setCookies = headers.values("Set-Cookie")
        if (setCookies.isEmpty()) return
        val jar = hostSessionCookies.getOrPut(host) { ConcurrentHashMap() }
        for (rawCookie in setCookies) {
            val pair = rawCookie.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val name = pair.substring(0, eq).trim()
                val value = pair.substring(eq + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty() && !value.equals("deleted", ignoreCase = true)) {
                    jar[name] = value
                }
            }
        }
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
            val cleanVal = sanitizeHeaderValue(v)
            if (k.isNotBlank() && cleanVal.isNotEmpty()) {
                reqBuilder.header(k, cleanVal)
            }
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            storeCookiesFromResponse(baseUrl, resp.headers)
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful && body.isBlank()) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            return body
        }
    }
}
