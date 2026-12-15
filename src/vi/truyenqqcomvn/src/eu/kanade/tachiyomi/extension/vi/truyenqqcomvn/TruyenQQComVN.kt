package eu.kanade.tachiyomi.extension.vi.truyenqqcomvn

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.rateLimit
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.source.model.getUrlWithoutDomain
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.tryParseDate
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Source
abstract class TruyenQQComVN : KeiSource() {

    override fun OkHttpClient.Builder.configureClient() = apply {
        rateLimit(3) { it.host == baseUrl.toHttpUrl().host && it.encodedPath.contains("/media/book/") }
        rateLimit(1, 2.seconds) { it.host == baseUrl.toHttpUrl().host }
    }

    private val dateFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT)
    private val dateZone = ZoneId.of("Asia/Ho_Chi_Minh")

    // ============================== Popular ===============================

    override suspend fun getPopularMangaList(page: Int): MangasPage = getSearchMangaList(page, "", FilterList(SoftFilter().apply { state = 2 }))

    // =============================== Latest ===============================

    override suspend fun getLatestMangaList(page: Int): MangasPage = getSearchMangaList(page, "", FilterList(SoftFilter().apply { state = 1 }))

    // =============================== Search ===============================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.isNotBlank()) {
            val url = baseUrl.toHttpUrl().newBuilder()
                .addPathSegment("tim-kiem")
                .addQueryParameter("s", query)
                .addPage(page)
                .build()
            return parseMangaPage(client.get(url, Fetch.DOCUMENT).asJsoup())
        }

        val softFilter = filters.firstInstanceOrNull<SoftFilter>()
        val genreFilter = filters.firstInstanceOrNull<GenreFilter>()

        val isSoftActive = softFilter != null && softFilter.state != 0
        val isGenreActive = genreFilter != null && genreFilter.state != 0

        if (isSoftActive && isGenreActive) {
            return fetchMangaPage(page, "truyen-moi")
        }

        val path = when {
            softFilter != null && softFilter.state != 0 -> softFilter.values[softFilter.state].id
            genreFilter != null && genreFilter.state != 0 -> "the-loai/${genreFilter.values[genreFilter.state].id}"
            else -> "truyen-moi"
        }

        return fetchMangaPage(page, path)
    }

    private suspend fun fetchMangaPage(page: Int, path: String): MangasPage {
        val url = baseUrl.toHttpUrl().newBuilder().apply {
            path.split("/").forEach { addPathSegment(it) }
            addPage(page)
        }.build()

        return parseMangaPage(client.get(url, Fetch.DOCUMENT).asJsoup())
    }

    private fun HttpUrl.Builder.addPage(page: Int): HttpUrl.Builder = apply {
        if (page > 1) addQueryParameter("page", page.toString())
    }

    private fun parseMangaPage(document: Document): MangasPage {
        val manga = document.select(".listing .item").map { element ->
            val anchor = element.selectFirst("h3 a")!!
            SManga(
                url = getUrlWithoutDomain(anchor.absUrl("href")),
                title = anchor.text(),
                thumbnailUrl = element.selectFirst(".cover img")?.absUrl("src"),
            )
        }
        val hasNextPage = document.select(".pagination .btn-page").any {
            it.text().contains("»") || (it.text().toIntOrNull() ?: 0) > (document.selectFirst(".pagination .btn-page.active")?.text()?.toIntOrNull() ?: 1)
        }
        return MangasPage(manga, hasNextPage)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        val reservedPaths = setOf("tim-kiem", "truyen-hot", "truyen-moi", "truyen-full", "the-loai")
        val slug = url.pathSegments.singleOrNull()
            ?.takeIf { it !in reservedPaths }
            ?: return null
        val path = "/$slug"

        return parseMangaDetails(path, client.get("$baseUrl$path", Fetch.DOCUMENT).asJsoup())
    }

    // =========================== Manga Details ============================

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        client.get(getMangaUrl(manga), Fetch.DOCUMENT).use { response ->
            val document = response.asJsoup()
            return SMangaUpdate(parseMangaDetails(manga.url, document), parseChapterList(document))
        }
    }

    private fun parseMangaDetails(mangaUrl: String, document: Document): SManga {
        val info = document.selectFirst(".book-info")!!

        return SManga(
            url = mangaUrl,
            title = document.selectFirst("h1[itemprop=name]")?.text()!!,
            thumbnailUrl = document.selectFirst(".poster img")?.absUrl("src"),
            author = info.select(".line:has(.fa-user) .result span").joinToString { it.text() },
            status = parseStatus(info.select(".line:has(.fa-ellipsis-h) .result .label-status").text()),
            description = document.selectFirst("div[itemprop=description]")?.wholeText()?.trim(),
            genres = info.select(".line:has(.fa-folder) .result a").map { it.text() },
            initialized = true,
        )
    }

    private fun parseStatus(status: String?): SManga.Status = when {
        status == null -> SManga.Status.UNKNOWN
        listOf("Đang ra", "Đang tiến hành", "Updating").any { status.contains(it, ignoreCase = true) } -> SManga.Status.ONGOING
        listOf("Hoàn thành", "Đã hoàn thành", "Full").any { status.contains(it, ignoreCase = true) } -> SManga.Status.COMPLETED
        else -> SManga.Status.UNKNOWN
    }

    private fun parseChapterList(document: Document): List<SChapter> = document.select("#chapter-list .item").map { element ->
        val anchor = element.selectFirst(".item-name a")!!
        SChapter(
            url = getUrlWithoutDomain(anchor.absUrl("href")),
            name = anchor.text(),
            dateUpload = parseRelativeDate(element.selectFirst(".item-time")?.text()),
        )
    }

    private fun parseRelativeDate(date: String?): Long {
        if (date == null) return 0L
        val now = Clock.System.now()
        val number = date.replace(nonDigitRegex, "").trim().toIntOrNull() ?: 0
        val duration = when {
            date.contains("giây trước", ignoreCase = true) -> number.seconds
            date.contains("phút trước", ignoreCase = true) -> number.minutes
            date.contains("giờ trước", ignoreCase = true) -> number.hours
            date.contains("ngày trước", ignoreCase = true) -> number.days
            date.contains("tuần trước", ignoreCase = true) -> (number * 7).days
            date.contains("tháng trước", ignoreCase = true) -> (number * 30).days
            date.contains("năm trước", ignoreCase = true) -> (number * 365).days
            date.contains("hôm qua", ignoreCase = true) -> 1.days
            else -> return dateFormat.tryParseDate(date, dateZone)
        }
        return (now - duration).toEpochMilliseconds()
    }

    // =============================== Pages ================================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        client.get(getChapterUrl(chapter), Fetch.DOCUMENT).use { response ->
            val document = response.asJsoup()
            val loginBox = document.selectFirst("div.login-required-box")
            if (loginBox != null) {
                throw Exception(loginBox.text())
            }
            return document
                .select(".inner img.lazy")
                .mapIndexed { idx, it ->
                    Page(idx, imageUrl = it.absUrl("data-src").ifEmpty { it.absUrl("src") })
                }
        }
    }

    // ============================== Filters ===============================

    override fun getFilterList(data: JsonElement?): FilterList = FilterList(
        Filter.Header("Tìm kiếm bằng tên sẽ bỏ qua bộ lọc Thể loại"),
        SoftFilter(),
        GenreFilter(getGenreList()),
    )

    companion object {
        private val nonDigitRegex = Regex("""[^0-9]""")
    }
}
