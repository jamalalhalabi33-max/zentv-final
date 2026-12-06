package com.example.data.stalker

enum class StalkerMediaType(val apiType: String, val label: String) {
    ITV("itv", "Live TV"),
    VOD("vod", "Movies"),
    SERIES("series", "Shows")
}

enum class StalkerItemKind {
    CHANNEL,
    MOVIE,
    SHOW,
    FOLDER,
    EPISODE,
    CATEGORY
}

data class StalkerPortal(
    val id: String,
    val name: String,
    val portalUrl: String,
    val endpointUrl: String?,
    val macAddress: String,
    val serialNumber: String,
    val deviceId: String,
    val lastToken: String?,
    val createdAt: Long = System.currentTimeMillis()
)

data class StalkerCategory(
    val id: String,
    val title: String,
    val alias: String = "",
    val censored: Boolean = false,
    val mediaType: StalkerMediaType,
    val isAllCategory: Boolean = false,
    var isFavorite: Boolean = false
)

data class StalkerMediaItem(
    val id: String,
    val portalId: String,
    val mediaType: StalkerMediaType,
    val kind: StalkerItemKind,
    val name: String,
    val cmd: String,
    val parentCmd: String = "",
    val logoUrl: String? = null,
    val categoryId: String = "",
    val year: String = "",
    val rating: String = "",
    val description: String = "",
    val movieId: String = "",
    val seasonId: String = "",
    val seriesNumbers: List<Int> = emptyList(),
    val seriesNumber: Int = 0,
    val hasFiles: Boolean = false,
    val streamId: String = "",
    val containerExtension: String = "",
    val subtitleUrl: String? = null,
    var isFavorite: Boolean = false
)

data class StalkerPageResult(
    val items: List<StalkerMediaItem>,
    val totalItems: Int,
    val page: Int,
    val hasMore: Boolean
)

data class StalkerFavorite(
    val id: String,
    val portalId: String,
    val portalName: String,
    val mediaType: StalkerMediaType,
    val itemKind: StalkerItemKind,
    val itemId: String,
    val categoryId: String,
    val parentId: String,
    val name: String,
    val cmd: String,
    val parentCmd: String,
    val seriesNumber: Int,
    val logoUrl: String?,
    val createdAt: Long
) {
    val isNavigableContainer: Boolean
        get() = itemKind == StalkerItemKind.FOLDER || itemKind == StalkerItemKind.SHOW
}

data class StalkerPlaybackContext(
    val portalId: String,
    val portalName: String,
    val portalUrl: String,
    val endpointUrl: String?,
    val macAddress: String,
    val serialNumber: String,
    val deviceId: String,
    val lastToken: String?,
    val itemId: String,
    val itemName: String,
    val cmd: String,
    val parentCmd: String = "",
    val streamId: String = "",
    val containerExtension: String = "",
    val mediaType: StalkerMediaType = StalkerMediaType.ITV,
    val watchdogTimeoutSec: Int = 25
) {
    fun toPortal(): StalkerPortal = StalkerPortal(
        id = portalId,
        name = portalName,
        portalUrl = portalUrl,
        endpointUrl = endpointUrl,
        macAddress = macAddress,
        serialNumber = serialNumber,
        deviceId = deviceId,
        lastToken = lastToken
    )

    fun toMediaItem(): StalkerMediaItem = StalkerMediaItem(
        id = itemId,
        portalId = portalId,
        mediaType = mediaType,
        kind = if (mediaType == StalkerMediaType.ITV) StalkerItemKind.CHANNEL else StalkerItemKind.MOVIE,
        name = itemName,
        cmd = cmd,
        parentCmd = parentCmd,
        streamId = streamId,
        containerExtension = containerExtension
    )

    fun toJsonString(): String {
        return org.json.JSONObject().apply {
            put("portalId", portalId)
            put("portalName", portalName)
            put("portalUrl", portalUrl)
            put("endpointUrl", endpointUrl ?: "")
            put("macAddress", macAddress)
            put("serialNumber", serialNumber)
            put("deviceId", deviceId)
            put("lastToken", lastToken ?: "")
            put("itemId", itemId)
            put("itemName", itemName)
            put("cmd", cmd)
            put("parentCmd", parentCmd)
            put("streamId", streamId)
            put("containerExtension", containerExtension)
            put("mediaType", mediaType.apiType)
            put("watchdogTimeoutSec", watchdogTimeoutSec)
        }.toString()
    }

    companion object {
        fun from(
            portal: StalkerPortal,
            item: StalkerMediaItem,
            watchdogTimeoutSec: Int = 25
        ): StalkerPlaybackContext {
            return StalkerPlaybackContext(
                portalId = portal.id,
                portalName = portal.name,
                portalUrl = portal.portalUrl,
                endpointUrl = portal.endpointUrl,
                macAddress = portal.macAddress,
                serialNumber = portal.serialNumber,
                deviceId = portal.deviceId,
                lastToken = portal.lastToken,
                itemId = item.id,
                itemName = item.name,
                cmd = item.cmd,
                parentCmd = item.parentCmd,
                streamId = item.streamId,
                containerExtension = item.containerExtension,
                mediaType = item.mediaType,
                watchdogTimeoutSec = watchdogTimeoutSec
            )
        }

        fun fromJsonString(raw: String?): StalkerPlaybackContext? {
            if (raw.isNullOrBlank()) return null
            return try {
                val obj = org.json.JSONObject(raw)
                val portalId = obj.optString("portalId").trim()
                val portalUrl = obj.optString("portalUrl").trim()
                val mac = obj.optString("macAddress").trim()
                if (portalId.isEmpty() || portalUrl.isEmpty() || mac.isEmpty()) return null
                val typeStr = obj.optString("mediaType", StalkerMediaType.ITV.apiType)
                val type = StalkerMediaType.values().firstOrNull { it.apiType == typeStr } ?: StalkerMediaType.ITV
                StalkerPlaybackContext(
                    portalId = portalId,
                    portalName = obj.optString("portalName", ""),
                    portalUrl = portalUrl,
                    endpointUrl = obj.optString("endpointUrl").takeIf { it.isNotBlank() },
                    macAddress = mac,
                    serialNumber = obj.optString("serialNumber", ""),
                    deviceId = obj.optString("deviceId", ""),
                    lastToken = obj.optString("lastToken").takeIf { it.isNotBlank() },
                    itemId = obj.optString("itemId", ""),
                    itemName = obj.optString("itemName", ""),
                    cmd = obj.optString("cmd", ""),
                    parentCmd = obj.optString("parentCmd", ""),
                    streamId = obj.optString("streamId", ""),
                    containerExtension = obj.optString("containerExtension", ""),
                    mediaType = type,
                    watchdogTimeoutSec = obj.optInt("watchdogTimeoutSec", 25).coerceIn(10, 120)
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

