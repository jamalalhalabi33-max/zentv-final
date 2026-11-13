package com.example.data.parser

import com.example.data.model.Channel
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader

object M3uParser {

    /**
     * Parses M3U into a single list (useful for small playlists and tests).
     * For 40,000+ channel imports on low-RAM devices, prefer [parseStreaming].
     */
    fun parse(inputStream: InputStream, playlistId: String, playlistName: String): List<Channel> {
        val all = ArrayList<Channel>(512)
        parseStreaming(inputStream, playlistId, playlistName, batchSize = 1000) { batch ->
            all.addAll(batch)
        }
        return all
    }

    /**
     * Low-memory streaming M3U / M3U8 parser tuned for 1GB RAM Android TV sticks.
     * Emits channels in fixed batches so peak heap stays under ~1MB even for 40,000+ channels.
     * Returns total parsed channel count.
     */
    fun parseStreaming(
        inputStream: InputStream,
        playlistId: String,
        playlistName: String,
        batchSize: Int = 1000,
        onBatch: (List<Channel>) -> Unit
    ): Int {
        val reader = BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8), 32 * 1024)
        val batch = ArrayList<Channel>(batchSize)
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

                if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                    currentExtInf = line
                } else if (line.startsWith("#EXTGRP:", ignoreCase = true)) {
                    val grp = line.substring(8).trim()
                    if (grp.isNotEmpty()) currentGroupOverride = grp
                } else if (!line.startsWith("#")) {
                    val streamUrl = line
                    val extInf = currentExtInf ?: ""

                    var channelName = extractChannelTitle(extInf)
                    if (channelName.isEmpty()) {
                        channelName = extractAttribute(extInf, "tvg-name")?.trim() ?: ""
                    }
                    if (channelName.isEmpty()) {
                        channelName = "Channel $sequentialIndex"
                    }

                    val rawLogo = extractAttribute(extInf, "tvg-logo")
                        ?: extractAttribute(extInf, "logo")
                        ?: extractAttribute(extInf, "tvg_logo")
                    val logoUrl = normalizeLogoUrl(rawLogo)

                    val rawGroup = (extractAttribute(extInf, "group-title")
                        ?: currentGroupOverride
                        ?: "").trim()
                    val groupTitle = if (rawGroup.isEmpty()) {
                        ""
                    } else {
                        groupPool.getOrPut(rawGroup) { rawGroup }
                    }

                    val id = "${playlistId}_${sequentialIndex}_${streamUrl.hashCode()}"

                    batch.add(
                        Channel(
                            id = id,
                            playlistId = playlistId,
                            playlistName = playlistName,
                            name = channelName,
                            logoUrl = logoUrl,
                            groupTitle = groupTitle,
                            streamUrl = streamUrl,
                            isFavorite = false
                        )
                    )

                    if (batch.size >= batchSize) {
                        onBatch(batch)
                        batch.clear()
                    }

                    currentExtInf = null
                    currentGroupOverride = null
                    sequentialIndex++
                    totalCount++
                }
            }
        }

        if (batch.isNotEmpty()) {
            onBatch(batch)
            batch.clear()
        }

        return totalCount
    }

    private fun extractChannelTitle(extInf: String): String {
        if (extInf.isEmpty()) return ""
        var inDoubleQuotes = false
        var inSingleQuotes = false
        var lastComma = -1
        for (i in extInf.indices) {
            when (extInf[i]) {
                '"' -> if (!inSingleQuotes) inDoubleQuotes = !inDoubleQuotes
                '\'' -> if (!inDoubleQuotes) inSingleQuotes = !inSingleQuotes
                ',' -> if (!inDoubleQuotes && !inSingleQuotes) lastComma = i
            }
        }
        if (lastComma != -1 && lastComma < extInf.length - 1) {
            return extInf.substring(lastComma + 1).trim()
        }
        return ""
    }

    private fun extractAttribute(extInf: String, key: String): String? {
        if (extInf.isEmpty()) return null
        val len = extInf.length
        val keyLen = key.length
        var idx = 0

        while (idx <= len - keyLen - 1) {
            val found = extInf.indexOf(key, idx, ignoreCase = true)
            if (found == -1) return null

            val prev = if (found > 0) extInf[found - 1] else ' '
            val validBefore = found == 0 ||
                prev.isWhitespace() ||
                prev == ',' ||
                prev == ':' ||
                prev == '"' ||
                prev == '\''

            if (validBefore) {
                var eqPos = found + keyLen
                while (eqPos < len && extInf[eqPos].isWhitespace()) eqPos++
                if (eqPos < len && extInf[eqPos] == '=') {
                    var valStart = eqPos + 1
                    while (valStart < len && extInf[valStart].isWhitespace()) valStart++
                    if (valStart >= len) return null

                    val firstChar = extInf[valStart]
                    return if (firstChar == '"' || firstChar == '\'') {
                        val closeIdx = extInf.indexOf(firstChar, valStart + 1)
                        if (closeIdx > valStart + 1) {
                            extInf.substring(valStart + 1, closeIdx)
                        } else null
                    } else {
                        var valEnd = valStart
                        while (valEnd < len && !extInf[valEnd].isWhitespace() && extInf[valEnd] != ',') {
                            valEnd++
                        }
                        if (valEnd > valStart) extInf.substring(valStart, valEnd) else null
                    }
                }
            }
            idx = found + keyLen
        }
        return null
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
