package com.example.ai

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.EOFException
import java.net.URI
import java.util.Locale

/**
 * Extracts full subtitle tracks with exact microsecond timestamps from:
 * 1) Direct SRT / WebVTT / ASS-SSA text URLs
 * 2) HLS (.m3u8) subtitle renditions & VTT segments
 * 3) Local or bounded progressive containers (MKV/MP4 <= 64MB) via Media3 Extractors
 * 4) Live demuxed CuesWithTiming captured ahead of playback for large remote progressive streams
 */
@OptIn(UnstableApi::class)
object SubtitleExtractor {
    private const val TAG = "SubtitleExtractor"
    private const val MAX_DIRECT_DEMUX_BYTES = 64L * 1024L * 1024L

    private val ASS_OVERRIDE_REGEX = Regex("""\{[^}]*\}""")
    private val HTML_TAG_REGEX = Regex("""</?(?:b|i|u|font|c|v|lang)[^>]*>""", RegexOption.IGNORE_CASE)
    private val VTT_TIMING_REGEX = Regex(
        """(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{3})\s*-->\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{3})"""
    )
    private val HLS_SUB_LINE_REGEX = Regex("""#EXT-X-MEDIA:.*TYPE=SUBTITLES.*""", RegexOption.IGNORE_CASE)
    private val HLS_ATTR_REGEX = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,]*))""")

    suspend fun extractAllSubtitles(
        context: Context,
        streamUri: Uri,
        headers: Map<String, String>,
        preferredLanguage: String?,
        externalSubtitleUrl: String?,
        liveBuffer: LiveCueCaptureBuffer,
        httpClient: OkHttpClient
    ): List<TimedSubtitleCue> {
        // 1. Explicit external subtitle file (.srt / .vtt / .ass)
        if (!externalSubtitleUrl.isNullOrBlank()) {
            val externalCues = runCatching {
                val raw = fetchTextUrl(httpClient, externalSubtitleUrl, headers)
                parseAnySubtitleText(raw)
            }.getOrDefault(emptyList())
            if (externalCues.isNotEmpty()) return reindexCues(externalCues)
        }

        val urlStr = streamUri.toString().lowercase(Locale.US)

        // 2. HLS master / media playlist WebVTT subtitle extraction (fast, complete movie cues)
        if (urlStr.contains(".m3u8") ||
            urlStr.contains("extension=m3u8") ||
            urlStr.contains("output=m3u8") ||
            urlStr.contains("/hls/")
        ) {
            val hlsCues = runCatching {
                extractFromHlsPlaylist(httpClient, streamUri.toString(), headers, preferredLanguage)
            }.getOrDefault(emptyList())
            if (hlsCues.isNotEmpty()) return reindexCues(hlsCues)
        }

        // 3. Direct subtitle URL passed directly
        if (urlStr.endsWith(".srt") || urlStr.endsWith(".vtt") || urlStr.endsWith(".ass") || urlStr.endsWith(".ssa")) {
            val directCues = runCatching {
                val raw = fetchTextUrl(httpClient, streamUri.toString(), headers)
                parseAnySubtitleText(raw)
            }.getOrDefault(emptyList())
            if (directCues.isNotEmpty()) return reindexCues(directCues)
        }

        // 4. Local URI or small progressive HTTP stream (<= 64MB) full container demux
        val scheme = streamUri.scheme?.lowercase(Locale.US)
        val canFullDemux = scheme == "file" || scheme == "content" || runCatching {
            val headReq = buildRequest(streamUri.toString(), headers).newBuilder().head().build()
            httpClient.newCall(headReq).execute().use { resp ->
                val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                len in 1L..MAX_DIRECT_DEMUX_BYTES
            }
        }.getOrDefault(false)

        if (canFullDemux) {
            val demuxed = runCatching {
                demuxAllTextSubtitles(context, streamUri, headers, preferredLanguage, httpClient)
            }.getOrDefault(emptyList())
            if (demuxed.isNotEmpty()) return reindexCues(demuxed)
        }

        // 5. Fallback for large multi-GB remote MKV/MP4: return all captured demuxed cues buffered so far
        return reindexCues(liveBuffer.snapshotAll())
    }

    private fun extractFromHlsPlaylist(
        client: OkHttpClient,
        masterUrl: String,
        headers: Map<String, String>,
        preferredLanguage: String?
    ): List<TimedSubtitleCue> {
        val masterBody = fetchTextUrl(client, masterUrl, headers)
        val candidates = ArrayList<Pair<String, String>>()
        for (line in masterBody.lineSequence()) {
            val trimmed = line.trim()
            if (HLS_SUB_LINE_REGEX.matches(trimmed)) {
                val attrs = parseHlsAttributes(trimmed)
                val uriAttr = attrs["URI"]
                val langAttr = attrs["LANGUAGE"].orEmpty()
                if (!uriAttr.isNullOrBlank()) {
                    candidates.add(langAttr to resolveRelativeUrl(masterUrl, uriAttr))
                }
            }
        }
        if (candidates.isEmpty()) return emptyList()

        val chosenUrl = candidates.firstOrNull { (lang, _) ->
            !preferredLanguage.isNullOrBlank() && lang.equals(preferredLanguage, ignoreCase = true)
        }?.second ?: candidates.first().second

        val subPlaylistBody = fetchTextUrl(client, chosenUrl, headers)
        val segmentUrls = ArrayList<String>()
        for (line in subPlaylistBody.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                segmentUrls.add(resolveRelativeUrl(chosenUrl, trimmed))
            }
        }
        if (segmentUrls.isEmpty()) {
            return parseAnySubtitleText(subPlaylistBody)
        }

        val allCues = ArrayList<TimedSubtitleCue>()
        for (segUrl in segmentUrls) {
            val segBody = runCatching { fetchTextUrl(client, segUrl, headers) }.getOrNull() ?: continue
            allCues.addAll(parseVttOrSrtText(segBody))
        }
        return deduplicateAdjacentCues(allCues)
    }

    private fun parseHlsAttributes(line: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (match in HLS_ATTR_REGEX.findAll(line)) {
            val key = match.groupValues[1].uppercase(Locale.US)
            val valQuoted = match.groupValues[3]
            val valRaw = match.groupValues[4]
            map[key] = valQuoted.ifEmpty { valRaw }
        }
        return map
    }

    private fun resolveRelativeUrl(baseUrl: String, rel: String): String {
        return try {
            URI(baseUrl).resolve(rel).toString()
        } catch (_: Exception) {
            rel
        }
    }

    private fun demuxAllTextSubtitles(
        context: Context,
        uri: Uri,
        headers: Map<String, String>,
        preferredLanguage: String?,
        client: OkHttpClient
    ): List<TimedSubtitleCue> {
        val httpFactory = OkHttpDataSource.Factory(client)
        if (headers.isNotEmpty()) {
            httpFactory.setDefaultRequestProperties(headers)
        }
        val dsFactory = DefaultDataSource.Factory(context, httpFactory)
        val dataSource = dsFactory.createDataSource()
        val length = dataSource.open(DataSpec(uri))
        if (length > MAX_DIRECT_DEMUX_BYTES) {
            runCatching { dataSource.close() }
            return emptyList()
        }

        val parserFactory = DefaultSubtitleParserFactory()
        val capturedBuffer = LiveCueCaptureBuffer()
        val trackOutputs = HashMap<Int, SubtitleCapturingTrackOutput>()
        var chosenTrackId: Int? = null

        val extractorOutput = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput {
                return if (type == C.TRACK_TYPE_TEXT) {
                    trackOutputs.getOrPut(id) {
                        SubtitleCapturingTrackOutput(
                            trackId = id,
                            parserFactory = parserFactory,
                            preferredLanguage = preferredLanguage,
                            onSelectedTrack = { selectedId ->
                                if (chosenTrackId == null) chosenTrackId = selectedId
                            },
                            onCue = { cuesWithTiming, trackId ->
                                if (chosenTrackId == null || chosenTrackId == trackId) {
                                    chosenTrackId = trackId
                                    capturedBuffer.onCuesParsed(cuesWithTiming)
                                }
                            }
                        )
                    }
                } else {
                    DiscardingTrackOutput()
                }
            }

            override fun endTracks() {}
            override fun seekMap(seekMap: SeekMap) {}
        }

        try {
            val extractorsFactory = DefaultExtractorsFactory()
            val candidates = extractorsFactory.createExtractors(uri, emptyMap())
            val input = DefaultExtractorInput(dataSource, 0L, length)
            val extractor: Extractor = candidates.firstOrNull { ex ->
                try {
                    ex.sniff(input)
                } finally {
                    input.resetPeekPosition()
                }
            } ?: return emptyList()

            extractor.init(extractorOutput)
            val posHolder = PositionHolder()
            var loops = 0
            while (loops < 500_000) {
                loops++
                val res = try {
                    extractor.read(input, posHolder)
                } catch (_: EOFException) {
                    Extractor.RESULT_END_OF_INPUT
                }
                if (res == Extractor.RESULT_END_OF_INPUT) break
                if (res == Extractor.RESULT_SEEK) {
                    dataSource.close()
                    val newLen = dataSource.open(DataSpec(uri, posHolder.position, C.LENGTH_UNSET.toLong()))
                    // Re-creating extractor input at new position is required for SEEK
                    val seekInput = DefaultExtractorInput(dataSource, posHolder.position, if (newLen > 0) posHolder.position + newLen else C.LENGTH_UNSET.toLong())
                    var innerRes = Extractor.RESULT_CONTINUE
                    while (innerRes == Extractor.RESULT_CONTINUE && loops < 500_000) {
                        loops++
                        innerRes = try {
                            extractor.read(seekInput, posHolder)
                        } catch (_: EOFException) {
                            Extractor.RESULT_END_OF_INPUT
                        }
                    }
                    break
                }
            }
            extractor.release()
        } catch (e: Throwable) {
            Log.w(TAG, "Container demux subtitle scan stopped: ${e.message}")
        } finally {
            runCatching { dataSource.close() }
        }

        return capturedBuffer.snapshotAll()
    }

    fun parseAnySubtitleText(raw: String): List<TimedSubtitleCue> {
        val trimmed = raw.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return if (trimmed.contains("[Script Info]", ignoreCase = true) ||
            trimmed.contains("Dialogue:", ignoreCase = true)
        ) {
            parseAssText(trimmed)
        } else {
            parseVttOrSrtText(trimmed)
        }
    }

    fun parseVttOrSrtText(raw: String): List<TimedSubtitleCue> {
        val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.split("\n")
        val cues = ArrayList<TimedSubtitleCue>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            val timingMatch = VTT_TIMING_REGEX.find(line)
            if (timingMatch != null) {
                val startUs = parseTimestampUs(
                    h = timingMatch.groupValues[1],
                    m = timingMatch.groupValues[2],
                    s = timingMatch.groupValues[3],
                    ms = timingMatch.groupValues[4]
                )
                val endUs = parseTimestampUs(
                    h = timingMatch.groupValues[5],
                    m = timingMatch.groupValues[6],
                    s = timingMatch.groupValues[7],
                    ms = timingMatch.groupValues[8]
                )
                i++
                val textSb = StringBuilder()
                while (i < lines.size && lines[i].isNotBlank()) {
                    if (textSb.isNotEmpty()) textSb.append('\n')
                    textSb.append(cleanSubtitleLine(lines[i]))
                    i++
                }
                val text = textSb.toString().trim()
                if (text.isNotEmpty() && endUs > startUs) {
                    cues.add(TimedSubtitleCue(cues.size, startUs, endUs, text))
                }
            } else {
                i++
            }
        }
        return deduplicateAdjacentCues(cues)
    }

    fun parseAssText(raw: String): List<TimedSubtitleCue> {
        val cues = ArrayList<TimedSubtitleCue>()
        for (rawLine in raw.replace("\r\n", "\n").split('\n')) {
            val line = rawLine.trim()
            if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
            val payload = line.substringAfter(':')
            val parts = payload.split(",", limit = 10)
            if (parts.size < 10) continue
            val startUs = parseAssTimestampUs(parts[1].trim()) ?: continue
            val endUs = parseAssTimestampUs(parts[2].trim()) ?: continue
            val text = cleanSubtitleLine(
                parts[9]
                    .replace("\\N", "\n")
                    .replace("\\n", "\n")
                    .replace("\\h", " ")
            )
            if (text.isNotEmpty() && endUs > startUs) {
                cues.add(TimedSubtitleCue(cues.size, startUs, endUs, text))
            }
        }
        return deduplicateAdjacentCues(cues)
    }

    private fun parseTimestampUs(h: String, m: String, s: String, ms: String): Long {
        val hours = h.toLongOrNull() ?: 0L
        val mins = m.toLongOrNull() ?: 0L
        val secs = s.toLongOrNull() ?: 0L
        val millis = ms.toLongOrNull() ?: 0L
        return ((hours * 3600L + mins * 60L + secs) * 1000L + millis) * 1000L
    }

    private fun parseAssTimestampUs(ts: String): Long? {
        val parts = ts.split(':')
        if (parts.size != 3) return null
        val h = parts[0].toLongOrNull() ?: return null
        val m = parts[1].toLongOrNull() ?: return null
        val secParts = parts[2].split('.', ',')
        val s = secParts[0].toLongOrNull() ?: return null
        val cs = if (secParts.size > 1) secParts[1].take(2).padEnd(2, '0').toLongOrNull() ?: 0L else 0L
        return ((h * 3600L + m * 60L + s) * 1000L + cs * 10L) * 1000L
    }

    fun cleanSubtitleLine(line: String): String {
        return line
            .replace(ASS_OVERRIDE_REGEX, "")
            .replace(HTML_TAG_REGEX, "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
    }

    private fun deduplicateAdjacentCues(input: List<TimedSubtitleCue>): List<TimedSubtitleCue> {
        if (input.isEmpty()) return emptyList()
        val sorted = input.sortedBy { it.startUs }
        val result = ArrayList<TimedSubtitleCue>(sorted.size)
        for (cue in sorted) {
            val prev = result.lastOrNull()
            if (prev != null &&
                prev.text == cue.text &&
                kotlin.math.abs(prev.endUs - cue.startUs) <= 50_000L
            ) {
                result[result.lastIndex] = prev.copy(endUs = maxOf(prev.endUs, cue.endUs))
            } else {
                result.add(cue)
            }
        }
        return reindexCues(result)
    }

    fun reindexCues(cues: List<TimedSubtitleCue>): List<TimedSubtitleCue> {
        return cues.mapIndexed { idx, cue -> cue.copy(index = idx) }
    }

    private fun buildRequest(url: String, headers: Map<String, String>): Request {
        val builder = Request.Builder().url(url)
        for ((k, v) in headers) {
            builder.header(k, v)
        }
        return builder.build()
    }

    private fun fetchTextUrl(client: OkHttpClient, url: String, headers: Map<String, String>): String {
        client.newCall(buildRequest(url, headers)).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private class SubtitleCapturingTrackOutput(
        private val trackId: Int,
        private val parserFactory: SubtitleParser.Factory,
        private val preferredLanguage: String?,
        private val onSelectedTrack: (Int) -> Unit,
        private val onCue: (CuesWithTiming, Int) -> Unit
    ) : TrackOutput {
        private var parser: SubtitleParser? = null
        private val sampleBuffer = ByteArray(64 * 1024)
        private var bufferedBytes = 0
        private var isTextTrack = false

        override fun format(format: Format) {
            val mime = format.sampleMimeType
            isTextTrack = mime != null && (
                MimeTypes.isText(mime) ||
                    mime == MimeTypes.APPLICATION_SUBRIP ||
                    mime == MimeTypes.TEXT_VTT ||
                    mime == MimeTypes.TEXT_SSA ||
                    mime == MimeTypes.APPLICATION_TTML ||
                    mime == MimeTypes.APPLICATION_MP4VTT
                )
            if (isTextTrack && parserFactory.supportsFormat(format)) {
                parser = parserFactory.create(format)
                if (!preferredLanguage.isNullOrBlank() &&
                    format.language.equals(preferredLanguage, ignoreCase = true)
                ) {
                    onSelectedTrack(trackId)
                }
            }
        }

        override fun sampleData(
            input: androidx.media3.common.DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int
        ): Int {
            val toRead = minOf(length, sampleBuffer.size - bufferedBytes).coerceAtLeast(0)
            if (toRead == 0) {
                val tmp = ByteArray(minOf(length, 4096))
                val r = input.read(tmp, 0, tmp.size)
                return r
            }
            val read = input.read(sampleBuffer, bufferedBytes, toRead)
            if (read > 0) bufferedBytes += read
            return read
        }

        override fun sampleData(
            data: ParsableByteArray,
            length: Int,
            sampleDataPart: Int
        ) {
            val toCopy = minOf(length, sampleBuffer.size - bufferedBytes).coerceAtLeast(0)
            if (toCopy > 0) {
                data.readBytes(sampleBuffer, bufferedBytes, toCopy)
                bufferedBytes += toCopy
            }
            val remaining = length - toCopy
            if (remaining > 0) {
                data.skipBytes(remaining)
            }
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?
        ) {
            val p = parser
            val count = bufferedBytes
            bufferedBytes = 0
            if (!isTextTrack || p == null || count <= 0) return
            try {
                p.parse(
                    sampleBuffer,
                    0,
                    count,
                    SubtitleParser.OutputOptions.allCues()
                ) { cuesWithTiming ->
                    val adjusted = if (cuesWithTiming.startTimeUs == C.TIME_UNSET && timeUs >= 0L) {
                        CuesWithTiming(cuesWithTiming.cues, timeUs, cuesWithTiming.durationUs)
                    } else {
                        cuesWithTiming
                    }
                    onCue(adjusted, trackId)
                }
            } catch (_: Throwable) {
            }
        }
    }

    private class DiscardingTrackOutput : TrackOutput {
        private val sink = ByteArray(8192)
        override fun format(format: Format) {}
        override fun sampleData(
            input: androidx.media3.common.DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int
        ): Int = input.read(sink, 0, minOf(length, sink.size))

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            data.skipBytes(length)
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?
        ) {}
    }
}
