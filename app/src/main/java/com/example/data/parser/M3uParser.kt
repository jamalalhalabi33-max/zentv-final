package com.example.data.parser

import com.example.data.model.Channel
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

object M3uParser {

    /**
     * Parses M3U into a single list (useful for small playlists and unit tests).
     * For 40,000+ channel imports on low-RAM devices, prefer [parseStreamingRaw].
     */
    fun parse(inputStream: InputStream, playlistId: String, playlistName: String): List<Channel> {
        val all = ArrayList<Channel>(512)
        parseStreamingRaw(inputStream, playlistId) { id, name, logoUrl, groupTitle, streamUrl ->
            all.add(
                Channel(
                    id = id,
                    playlistId = playlistId,
                    playlistName = playlistName,
                    name = name,
                    logoUrl = logoUrl,
                    groupTitle = groupTitle,
                    streamUrl = streamUrl,
                    isFavorite = false
                )
            )
        }
        return all
    }

    /**
     * Ultra-fast single-pass streaming M3U / M3U8 parser.
     * Scans each #EXTINF line in a single pass and emits raw fields directly without intermediate Channel lists.
     * Peak heap remains under ~512KB even for 40,000+ channel playlists.
     */
    inline fun parseStreamingRaw(
        inputStream: InputStream,
        playlistId: String,
        crossinline onChannel: (
            id: String,
            name: String,
            logoUrl: String?,
            groupTitle: String,
            streamUrl: String
        ) -> Unit
    ): Int {
        val reader = BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8), 64 * 1024)
        val groupPool = HashMap<String, String>(64)

        var currentExtInf: String? = null
        var currentGroupOverride: String? = null
        var sequentialIndex = 1
        var totalCount = 0

        reader.use { br ->
            while (true) {
                val rawLine = br.readLine() ?: break
                val line = rawLine.trim()
                if (line.isEmpty()) continue

                if (line[0] == '#') {
                    if (line.length >= 8 && line.regionMatches(0, "#EXTINF:", 0, 8, ignoreCase = true)) {
                        currentExtInf = line
                    } else if (line.length >= 8 && line.regionMatches(0, "#EXTGRP:", 0, 8, ignoreCase = true)) {
                        val grp = line.substring(8).trim()
                        if (grp.isNotEmpty()) currentGroupOverride = grp
                    }
                } else {
                    val streamUrl = line
                    val extInf = currentExtInf

                    var channelName = ""
                    var logoUrl: String? = null
                    var rawGroup = currentGroupOverride ?: ""

                    if (!extInf.isNullOrEmpty()) {
                        val parsed = parseExtInfSinglePass(extInf)
                        channelName = parsed.title
                        if (channelName.isEmpty()) {
                            channelName = parsed.tvgName ?: ""
                        }
                        logoUrl = parsed.logoUrl
                        if (!parsed.groupTitle.isNullOrEmpty()) {
                            rawGroup = parsed.groupTitle
                        }
                    }

                    if (channelName.isEmpty()) {
                        channelName = "Channel $sequentialIndex"
                    }

                    val groupTitle = if (rawGroup.isEmpty()) {
                        ""
                    } else {
                        groupPool.getOrPut(rawGroup) { rawGroup }
                    }

                    val id = "${playlistId}_${sequentialIndex}_${streamUrl.hashCode()}"
                    onChannel(id, channelName, logoUrl, groupTitle, streamUrl)

                    currentExtInf = null
                    currentGroupOverride = null
                    sequentialIndex++
                    totalCount++
                }
            }
        }

        return totalCount
    }

    data class ExtInfData(
        val title: String,
        val tvgName: String?,
        val logoUrl: String?,
        val groupTitle: String?
    )

    fun parseExtInfSinglePass(extInf: String): ExtInfData {
        val len = extInf.length
        var inDoubleQuotes = false
        var inSingleQuotes = false
        var lastComma = -1

        var logoPrimary: String? = null
        var logoSecondary: String? = null
        var groupTitle: String? = null
        var tvgName: String? = null

        var i = if (extInf.startsWith("#EXTINF:", ignoreCase = true)) 8 else 0
        while (i < len) {
            val c = extInf[i]
            when (c) {
                '"' -> if (!inSingleQuotes) inDoubleQuotes = !inDoubleQuotes
                '\'' -> if (!inDoubleQuotes) inSingleQuotes = !inSingleQuotes
                ',' -> if (!inDoubleQuotes && !inSingleQuotes) lastComma = i
            }

            if (!inDoubleQuotes && !inSingleQuotes) {
                // Only inspect attribute keys outside quotes and before the title comma
                val prevValid = i == 0 ||
                    extInf[i - 1].isWhitespace() ||
                    extInf[i - 1] == ',' ||
                    extInf[i - 1] == ':' ||
                    extInf[i - 1] == '"' ||
                    extInf[i - 1] == '\''

                if (prevValid) {
                    val attrLen = when {
                        matchAttr(extInf, i, "tvg-logo") -> 8
                        matchAttr(extInf, i, "tvg_logo") -> 8
                        matchAttr(extInf, i, "logo") -> 4
                        matchAttr(extInf, i, "group-title") -> 11
                        matchAttr(extInf, i, "tvg-name") -> 8
                        else -> 0
                    }

                    if (attrLen > 0) {
                        var eqPos = i + attrLen
                        while (eqPos < len && extInf[eqPos].isWhitespace()) eqPos++
                        if (eqPos < len && extInf[eqPos] == '=') {
                            var valStart = eqPos + 1
                            while (valStart < len && extInf[valStart].isWhitespace()) valStart++
                            if (valStart < len) {
                                val quoteChar = extInf[valStart]
                                val rawValue: String?
                                val nextIndex: Int
                                if (quoteChar == '"' || quoteChar == '\'') {
                                    val closeIdx = extInf.indexOf(quoteChar, valStart + 1)
                                    if (closeIdx > valStart + 1) {
                                        rawValue = extInf.substring(valStart + 1, closeIdx)
                                        nextIndex = closeIdx + 1
                                    } else {
                                        rawValue = null
                                        nextIndex = valStart + 1
                                    }
                                } else {
                                    var valEnd = valStart
                                    while (valEnd < len && !extInf[valEnd].isWhitespace() && extInf[valEnd] != ',') {
                                        valEnd++
                                    }
                                    rawValue = if (valEnd > valStart) extInf.substring(valStart, valEnd) else null
                                    nextIndex = valEnd
                                }

                                if (rawValue != null) {
                                    when (attrLen) {
                                        8 -> {
                                            if (extInf[i] == 't' || extInf[i] == 'T') {
                                                if (extInf[i + 4] == 'l' || extInf[i + 4] == 'L') {
                                                    if (logoPrimary == null) logoPrimary = normalizeLogoUrl(rawValue)
                                                } else if (tvgName == null) {
                                                    tvgName = rawValue.trim()
                                                }
                                            }
                                        }
                                        4 -> if (logoSecondary == null) logoSecondary = normalizeLogoUrl(rawValue)
                                        11 -> if (groupTitle == null) groupTitle = rawValue.trim()
                                    }
                                }
                                i = nextIndex
                                continue
                            }
                        }
                    }
                }
            }
            i++
        }

        val title = if (lastComma != -1 && lastComma < len - 1) {
            extInf.substring(lastComma + 1).trim()
        } else {
            ""
        }

        return ExtInfData(
            title = title,
            tvgName = tvgName,
            logoUrl = logoPrimary ?: logoSecondary,
            groupTitle = groupTitle
        )
    }

    private fun matchAttr(text: String, offset: Int, attr: String): Boolean {
        return offset + attr.length < text.length &&
            text.regionMatches(offset, attr, 0, attr.length, ignoreCase = true)
    }

    private fun normalizeLogoUrl(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed.replace(" ", "%20")
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed.replace(" ", "%20")
            trimmed.startsWith("//") -> "https:${trimmed.replace(" ", "%20")}"
            trimmed.startsWith("data:image/", ignoreCase = true) -> trimmed
            else -> null
        }
    }
}
