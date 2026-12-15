package eu.kanade.tachiyomi.extension.vi.matodex

import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.tryParseDateTime
import kotlinx.serialization.Serializable
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val MANGA_URL = "/"
private const val AUTHOR = "Takahiro, Takemura Youhei"

@Serializable
class MatoInfoDto(
    val title: String,
    private val altTitles: List<String> = emptyList(),
    private val cover: String,
    private val status: String,
    private val description: String,
    private val chapterCount: Int,
) {
    fun toSManga(): SManga {
        val mangaDescription = buildString {
            if (altTitles.isNotEmpty()) {
                append("Tên khác: ${altTitles.joinToString()}\n\n")
            }
            append("\n\nSố chương: $chapterCount")
            append(this@MatoInfoDto.description)
        }
        val mangaStatus = when (status) {
            "ongoing" -> SManga.Status.ONGOING
            "completed" -> SManga.Status.COMPLETED
            else -> SManga.Status.UNKNOWN
        }

        return SManga(
            url = MANGA_URL,
            title = title,
            author = AUTHOR,
            thumbnailUrl = cover,
            description = mangaDescription,
            status = mangaStatus,
            initialized = true,
        )
    }
}

@Serializable
class MatoChapterDto(
    val id: String,
    private val title: String,
    private val number: Double,
    private val publishedAt: String,
) {
    fun toSChapter(): SChapter = SChapter(
        url = id,
        name = title,
        chapterNumber = number.toFloat(),
        dateUpload = dateFormat.tryParseDateTime(publishedAt, vnZone),
    )
}

@Serializable
class MatoChapterPayloadDto(
    private val pages: List<String>,
) {
    fun toPages(): List<Page> = pages.mapIndexed { index, page ->
        Page(index, imageUrl = page)
    }
}

private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)

private val vnZone = ZoneId.of("Asia/Ho_Chi_Minh")
