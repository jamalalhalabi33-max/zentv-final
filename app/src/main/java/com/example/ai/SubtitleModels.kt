package com.example.ai

import androidx.media3.common.text.Cue
import androidx.media3.extractor.text.CuesWithTiming
import java.util.TreeMap

enum class AiSubtitleLanguage(
    val displayName: String,
    val shortBadge: String,
    val isoCode: String
) {
    ENGLISH("English", "EN", "en"),
    TURKISH("Turkish", "TR", "tr"),
    ARABIC("Arabic", "AR", "ar")
}

data class TimedSubtitleCue(
    val index: Int,
    val startUs: Long,
    val endUs: Long,
    val text: String
)

/**
 * Thread-safe capture store for Media3 CuesWithTiming parsed directly during stream demuxing.
 * Preserves exact start/end microsecond timestamps for every demuxed subtitle cue.
 */
class LiveCueCaptureBuffer {
    private val lock = Any()
    private val cueMap = TreeMap<Long, MutableList<TimedSubtitleCue>>()
    private var openCueStartUs: Long = -1L
    private var openCueText: String? = null

    fun clear() {
        synchronized(lock) {
            cueMap.clear()
            openCueStartUs = -1L
            openCueText = null
        }
    }

    fun onCuesParsed(cuesWithTiming: CuesWithTiming) {
        val startUs = cuesWithTiming.startTimeUs
        if (startUs < 0L) return
        val combinedText = cuesWithTiming.cues
            .mapNotNull { cue: Cue -> cue.text?.toString()?.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()

        synchronized(lock) {
            val pendingText = openCueText
            if (openCueStartUs in 0L until startUs && !pendingText.isNullOrEmpty()) {
                val cappedEnd = minOf(startUs, openCueStartUs + 6_000_000L)
                putCueLocked(openCueStartUs, cappedEnd, pendingText)
                openCueStartUs = -1L
                openCueText = null
            }

            if (combinedText.isEmpty()) {
                openCueStartUs = -1L
                openCueText = null
                return
            }

            val durUs = cuesWithTiming.durationUs
            if (durUs > 0L && durUs != Long.MIN_VALUE + 1L) {
                putCueLocked(startUs, startUs + durUs, combinedText)
            } else {
                openCueStartUs = startUs
                openCueText = combinedText
            }
        }
    }

    fun onSimpleCue(startUs: Long, text: String) {
        val clean = text.trim()
        if (startUs < 0L || clean.isEmpty()) return
        synchronized(lock) {
            val pendingText = openCueText
            if (openCueStartUs in 0L until startUs && !pendingText.isNullOrEmpty() && pendingText != clean) {
                val cappedEnd = minOf(startUs, openCueStartUs + 6_000_000L)
                putCueLocked(openCueStartUs, cappedEnd, pendingText)
            }
            putCueLocked(startUs, startUs + 4_500_000L, clean)
            openCueStartUs = -1L
            openCueText = null
        }
    }

    private fun putCueLocked(startUs: Long, endUs: Long, text: String) {
        if (endUs <= startUs || text.isBlank()) return
        val bucket = cueMap.getOrPut(startUs) { ArrayList(1) }
        val exists = bucket.any { it.text == text && kotlin.math.abs(it.endUs - endUs) < 10_000L }
        if (!exists) {
            bucket.add(TimedSubtitleCue(index = 0, startUs = startUs, endUs = endUs, text = text))
        }
    }

    fun snapshotAll(): List<TimedSubtitleCue> {
        synchronized(lock) {
            val out = ArrayList<TimedSubtitleCue>()
            var idx = 0
            for ((_, list) in cueMap) {
                for (cue in list) {
                    out.add(cue.copy(index = idx++))
                }
            }
            val openText = openCueText
            if (openCueStartUs >= 0L && !openText.isNullOrEmpty()) {
                out.add(
                    TimedSubtitleCue(
                        index = idx,
                        startUs = openCueStartUs,
                        endUs = openCueStartUs + 4_000_000L,
                        text = openText
                    )
                )
            }
            return out
        }
    }

    fun count(): Int {
        synchronized(lock) {
            var total = cueMap.values.sumOf { it.size }
            if (openCueStartUs >= 0L && !openCueText.isNullOrEmpty()) total++
            return total
        }
    }
}
