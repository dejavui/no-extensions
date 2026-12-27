package eu.kanade.tachiyomi.extension.vi.cuutruyen

import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.comicTypeLanguage
import keiyoushi.utils.toMarkdown
import keiyoushi.utils.tryParse
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import kotlin.time.Instant

@Serializable
class ResponseDto<T>(
    val data: T,
    @SerialName("_metadata")
    val metadata: PaginationMetadataDto?,
)

@Serializable
class PaginationMetadataDto(
    @SerialName("total_pages")
    val totalPages: Int,
    @SerialName("current_page")
    val currentPage: Int,
)

@Serializable
class AuthorDto(
    val name: String,
)

@Serializable
class TeamDto(
    val name: String,
)

@Serializable
class TagDto(
    val id: Int?,
    val name: String,
    val slug: String,
)

@Serializable
class TagGroupsDto(
    @SerialName("common_tags") private val commonTags: List<TagDto> = emptyList(),
    @SerialName("warning_tags") private val warningTags: List<TagDto> = emptyList(),
    @SerialName("normal_tags") private val normalTags: List<TagDto> = emptyList(),
) {
    fun allTags(): List<TagOption> = buildList {
        addAll(this@TagGroupsDto.commonTags)
        addAll(this@TagGroupsDto.warningTags)
        addAll(this@TagGroupsDto.normalTags)
    }
        .distinctBy { it.slug }
        .map { TagOption(it.name, it.slug) }
}

internal fun String?.toMarkdownDescription(): String? = this
    ?.takeIf { it.isNotBlank() }
    ?.let { Jsoup.parseBodyFragment(it).body().toMarkdown() }
    ?.takeIf { it.isNotBlank() }

@Serializable
class TitleDto(
    val name: String,
)

@Serializable
class MangaDto(
    val id: Int,
    private val name: String,
    @SerialName("cover_url") private val coverUrl: String?,
    @SerialName("cover_mobile_url") private val coverMobileUrl: String?,
) {
    fun toSManga(useMobileCover: Boolean): SManga = SManga(
        url = id.toString(),
        title = name,
        thumbnailUrl = (if (useMobileCover) coverMobileUrl ?: coverUrl else coverUrl)?.normalizeStorageUrl(),
    )
}

@Serializable
class MangaDtoDetail(
    val id: Int,
    private val name: String,

    @SerialName("cover_url") private val coverUrl: String?,
    @SerialName("cover_mobile_url") private val coverMobileUrl: String?,
    @SerialName("panorama_url") private val panoramaUrl: String?,
    @SerialName("panorama_mobile_url") private val panoramaMobileUrl: String?,

    private val author: AuthorDto?,
    @SerialName("author_name") private val authorName: String?,

    @SerialName("full_description") private val fullDescription: String?,

    private val description: String?,
    private val team: TeamDto?,

    private val tags: List<TagDto>,
    private val titles: List<TitleDto> = emptyList(),

    @SerialName("official_url") private val officialUrl: String?,
    @SerialName("views_count") private val viewsCount: Long?,
    @SerialName("is_nsfw") private val isNsfw: Boolean = false,
) {
    fun teamNames(): List<String> = listOfNotNull(team?.name?.takeIf { it.isNotBlank() })

    fun toSManga(useMobileCover: Boolean): SManga = SManga(
        url = id.toString(),
        title = name,
        altTitles = titles.map { it.name }
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(name.trim(), ignoreCase = true) }
            .distinct(),
        thumbnailUrl = (if (useMobileCover) coverMobileUrl ?: coverUrl else coverUrl)?.normalizeStorageUrl(),
        banner = (if (useMobileCover) panoramaMobileUrl ?: panoramaUrl else panoramaUrl)
            ?.takeIf { it.isNotBlank() }
            ?.normalizeStorageUrl(),
        description = fullDescription.toMarkdownDescription(),
        author = this@MangaDtoDetail.author?.name ?: authorName,
        genres = tags.map { it.name },
        originalLanguage = tags.firstNotNullOfOrNull { comicTypeLanguage(it.slug) },
        contentRating = if (isNsfw || tags.any { it.slug == "nsfw" }) SManga.ContentRating.Adults else null,
        status = tags.toStatus(),
        stats = SManga.Stats(views = viewsCount),
        externalLinks = listOfNotNull(
            officialUrl?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?.let { SManga.ExternalLink("Official", it) },
        ),
        extraInfo = listOfNotNull(
            team?.name?.takeIf { it.isNotBlank() }?.let { SManga.ExtraInfo("Nhóm dịch", it) },
        ),
    )

    private fun List<TagDto>.toStatus(): SManga.Status {
        val slugs = map { it.slug }
        return when {
            "tam-ngung" in slugs -> SManga.Status.ON_HIATUS
            "da-hoan-thanh" in slugs || "oneshot" in slugs -> SManga.Status.COMPLETED
            "dang-tien-hanh" in slugs -> SManga.Status.ONGOING
            else -> SManga.Status.UNKNOWN
        }
    }
}

@Serializable
class ChapterDto(
    private val id: Int,
    private val number: String,
    private val name: String?,
    @SerialName("created_at") private val createdAt: String?,
    private val order: Int?,
    @SerialName("views_count") private val viewsCount: Long?,
) {
    internal val sortOrder: Int get() = order ?: id

    fun toSChapter(mangaId: String, scanlators: List<String>): SChapter {
        val chapterName = buildString {
            append("Chương ")
            append(this@ChapterDto.number)

            if (!this@ChapterDto.name.isNullOrEmpty()) {
                append(": ")
                append(this@ChapterDto.name)
            }
        }

        return SChapter(
            url = id.toString(),
            name = chapterName,
            number = number.toDoubleOrNull() ?: Double.NaN,
            scanlators = scanlators,
            dateUpload = Instant.tryParse(createdAt),
            stats = SChapter.Stats(views = viewsCount),
            memo = buildJsonObject { put("mangaId", JsonPrimitive(mangaId)) },
        )
    }
}

@Serializable
class ChapterReaderDto(val pages: List<PageDto>)

@Serializable
class PageDto(
    val order: Int,
    private val status: String = "processed",
    @SerialName("image_url") private val imageUrl: String?,
    @SerialName("image_path") private val imagePath: String?,
    @SerialName("drm_data") private val drmData: String?,
) {
    fun toPage(index: Int): Page {
        if (status != "processed") {
            val message = when (status) {
                "enqueued" -> "Đang đợi xử lý hình ảnh, vui lòng chờ ít phút."
                "processing" -> "Đang xử lý hình ảnh, vui lòng chờ ít phút."
                "failed" -> "Xử lý hình ảnh thất bại."
                else -> "Hình ảnh chưa sẵn sàng."
            }

            throw Exception(message)
        }
        val urlString = imageUrl?.normalizeStorageUrl() ?: ("https://${STORAGE_CDN[0]}$imagePath")
        val url = urlString.toHttpUrl().newBuilder().apply {
            drmData?.takeIf(String::isNotBlank)?.let {
                fragment("drm_data=$it")
            }
        }.build().toString()
        return Page(index, imageUrl = url)
    }
}

private fun String.normalizeStorageUrl(): String {
    val url = toHttpUrlOrNull() ?: return this
    val replacementHost = when (url.host) {
        "storage-ct.lrclib.net" -> STORAGE_CDN[0]
        "storage-ct-riften.site" -> STORAGE_CDN[1]
        else -> return this
    }

    return url.newBuilder()
        .host(replacementHost)
        .build()
        .toString()
}

private val STORAGE_CDN = listOf("storage-bravo.cuutruyen.net", "storage-charlie.cuutruyen.net")
