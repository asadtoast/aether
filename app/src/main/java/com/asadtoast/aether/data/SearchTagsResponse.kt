package com.asadtoast.aether.data

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class SearchTagsResponse(
    val tags: List<TagSuggestion>
)

@JsonClass(generateAdapter = true)
data class TagSuggestion(
    val value: String,
    val count: Float
) {
    val actualTag: String
        get() = when {
            value.contains("➔") -> value.substringAfterLast("➔").trim()
            value.contains("->") -> value.substringAfterLast("->").trim()
            else -> value
        }

    val displayCount: Int
        get() = count.toInt()
}