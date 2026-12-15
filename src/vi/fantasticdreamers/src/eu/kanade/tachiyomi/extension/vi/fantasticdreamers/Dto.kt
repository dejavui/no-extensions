package eu.kanade.tachiyomi.extension.vi.fantasticdreamers

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.OffsetDateTime

@Serializable
class BloggerFeedDto(
    val feed: BloggerFeedDataDto? = null,
)

@Serializable
class BloggerFeedDataDto(
    val entry: List<BloggerEntryDto>? = emptyList(),
    @SerialName($$"openSearch$totalResults") val totalResults: BloggerTotalResultsDto? = null,
)

@Serializable
class BloggerEntryDto(
    val title: BloggerTextDto? = null,
    val link: List<BloggerLinkDto>? = emptyList(),
    val published: BloggerTextDto? = null,
    val updated: BloggerTextDto? = null,
    val category: List<BloggerCategoryDto>? = emptyList(),
    val content: BloggerTextDto? = null,
    @SerialName($$"media$thumbnail") val thumbnail: BloggerThumbnailDto? = null,
) {
    fun toSManga(baseUrl: String): SManga {
        val entryTitle = title?.t ?: error("Title missing")
        val entryUrl = link?.find { it.rel == "alternate" }?.href?.substringAfter(baseUrl) ?: ""
        val thumb = thumbnail?.url?.replace("/s72-c", "/w600")?.replace("/s1600", "/w600")

        return SManga(
            url = entryUrl,
            title = entryTitle,
            thumbnailUrl = thumb,
        )
    }

    fun toSChapter(baseUrl: String): SChapter {
        val chapterName = title?.t ?: error("Title missing")
        val chapterUrl = link?.find { it.rel == "alternate" }?.href?.substringAfter(baseUrl) ?: ""
        val uploadDate = OffsetDateTime.parse(published?.t).toInstant().toEpochMilli()

        return SChapter(
            url = chapterUrl,
            name = chapterName,
            dateUpload = uploadDate,
        )
    }
}

@Serializable
class BloggerTextDto(
    @SerialName($$"$t") val t: String,
)

@Serializable
class BloggerLinkDto(
    val rel: String,
    val href: String,
)

@Serializable
class BloggerCategoryDto(
    val term: String,
)

@Serializable
class BloggerThumbnailDto(
    val url: String,
)

@Serializable
class BloggerTotalResultsDto(
    @SerialName($$"$t") val t: String,
)
