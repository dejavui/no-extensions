package eu.kanade.tachiyomi.extension.vi.truyenggvn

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
import keiyoushi.utils.tryParseDate
import kotlinx.serialization.json.JsonElement
import okhttp3.CacheControl
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

@Source
abstract class TruyenGGVN : KeiSource() {

    override fun OkHttpClient.Builder.configureClient() = apply {
        rateLimit(1, 2.seconds) { it.host == baseUrl.toHttpUrl().host }
    }

    private val dateFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT)
    private val dateZone = ZoneId.of("Asia/Ho_Chi_Minh")

    // ============================= Utilities ==============================

    private fun mangaFromElement(document: Document): MangasPage {
        val mangas = document.select("#main_homepage ul.list_grid.grid li").map { element ->
            val link = element.selectFirst("h3 a")!!
            SManga(
                url = getUrlWithoutDomain(link.absUrl("href")),
                title = link.text(),
                thumbnailUrl = element.selectFirst("img")?.absUrl("src"),
            )
        }

        val hasNextPage = document.selectFirst(".page_redirect a:contains(›)") != null

        return MangasPage(mangas, hasNextPage)
    }

    private fun parseStatus(status: String?): SManga.Status {
        val ongoingWords = listOf("Đang Cập Nhật", "Đang Tiến Hành", "Còn tiếp", "Đang ra")
        val completedWords = listOf("Hoàn Thành", "Đã Hoàn Thành", "Hoàn")
        val hiatusWords = listOf("Tạm ngưng", "Tạm hoãn", "Bị drop")
        return when {
            status == null -> SManga.Status.UNKNOWN
            ongoingWords.any { status.contains(it, ignoreCase = true) } -> SManga.Status.ONGOING
            completedWords.any { status.contains(it, ignoreCase = true) } -> SManga.Status.COMPLETED
            hiatusWords.any { status.contains(it, ignoreCase = true) } -> SManga.Status.ON_HIATUS
            else -> SManga.Status.UNKNOWN
        }
    }

    // ============================== Popular ===============================

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val url = "$baseUrl/truyen-yeu-thich" + if (page > 1) "/trang-$page.html" else ""

        return mangaFromElement(client.get(url, Fetch.DOCUMENT).asJsoup())
    }

    // =============================== Latest ===============================

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = "$baseUrl/truyen-moi-cap-nhat" + if (page > 1) "/trang-$page.html" else ""

        return mangaFromElement(client.get(url, Fetch.DOCUMENT).asJsoup())
    }

    // =============================== Search ===============================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val endpoint = if (query.isNotBlank()) "tim-kiem" else "tim-kiem-nang-cao"
        val url = ("$baseUrl/$endpoint" + if (page > 1) "/trang-$page.html" else "").toHttpUrl().newBuilder().apply {
            if (query.isNotBlank()) {
                addQueryParameter("q", query)
            } else {
                (filters.ifEmpty { getFilterList() }).forEach { filter ->
                    when (filter) {
                        is CountryFilter -> addQueryParameter("country", filter.values[filter.state].id)
                        is StatusFilter -> addQueryParameter("status", filter.values[filter.state].id)
                        is ChapterCountFilter -> addQueryParameter("minchapter", filter.values[filter.state].id)
                        is SortFilter -> filter.state?.let {
                            addQueryParameter("sort", (it.index * 2 + if (it.ascending) 1 else 0).toString())
                        }
                        is GenreFilter -> {
                            addQueryParameter(
                                "category",
                                filter.state.filter { it.state == Filter.TriState.STATE_INCLUDE }
                                    .joinToString(",") { it.id },
                            )
                            addQueryParameter(
                                "notcategory",
                                filter.state.filter { it.state == Filter.TriState.STATE_EXCLUDE }
                                    .joinToString(",") { it.id },
                            )
                        }
                        else -> {}
                    }
                }
            }
        }.build()

        return mangaFromElement(client.get(url, Fetch.DOCUMENT).asJsoup())
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null

        val segments = url.pathSegments.filter { it.isNotEmpty() }
        if (segments.size != 2 || segments[0] != "truyen-tranh") return null

        val mangaSlug = segments[1].substringBefore("-chap-")
        val mangaPath = "/truyen-tranh/$mangaSlug"

        val document = client.get("$baseUrl$mangaPath", Fetch.DOCUMENT).asJsoup()
        return parseMangaDetails(mangaPath, document)
    }

    // =============================== Details ==============================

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

    private fun parseMangaDetails(mangaUrl: String, document: Document): SManga = SManga(
        url = mangaUrl,
        title = document.select("h1[itemprop=name]").text(),
        author = document.select("span:contains(Tác Giả) + span").text().takeIf { it.isNotBlank() },
        genres = document.select(".book-genres ul li a").map { it.text() },
        status = parseStatus(document.select("span:contains(Tình trạng) + span").text()),
        description = document.selectFirst(".detail-content")?.wholeText()?.trim(),
        thumbnailUrl = document.selectFirst(".image img")?.absUrl("src"),
        initialized = true,
    )

    // ============================== Chapters ==============================

    private fun parseChapterList(document: Document): List<SChapter> = document.select(".list_chapter .works-chapter-item").map { element ->
        val link = element.selectFirst("a")!!
        SChapter(
            url = getUrlWithoutDomain(link.absUrl("href")),
            name = link.text(),
            dateUpload = dateFormat.tryParseDate(element.selectFirst(".time-chap")?.text(), dateZone),
        )
    }

    // =============================== Pages ================================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val cacheControl = CacheControl.FORCE_NETWORK
        client.get(getChapterUrl(chapter), Fetch.DOCUMENT, cacheControl).use { response ->
            val document = response.asJsoup()
            return document.select(".page-chapter img").mapIndexed { index, element ->
                Page(
                    index,
                    imageUrl = element.absUrl("src")
                        .ifEmpty {
                            element.absUrl("data-original")
                                .ifEmpty { element.absUrl("data-cdn") }
                        },
                )
            }
        }
    }

    // ============================= Filters ================================

    override fun getFilterList(data: JsonElement?): FilterList = FilterList(
        GenreFilter(getGenreList()),
        Filter.Separator(),
        StatusFilter(),
        SortFilter(),
        ChapterCountFilter(),
        CountryFilter(),
    )
}
