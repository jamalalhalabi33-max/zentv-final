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
