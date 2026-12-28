package eu.kanade.tachiyomi.extension.vi.thegioitruyen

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
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.asJsoup
import keiyoushi.utils.comicTypeLanguage
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonElement
import keiyoushi.utils.tryParseDate
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import java.time.format.DateTimeFormatter
import java.util.Locale

@Source
abstract class TheGioiTruyen : KeiSource() {

    override fun OkHttpClient.Builder.configureClient() = apply {
        rateLimit(3)
    }

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val pagePart = if (page > 1) "page/$page/" else ""
        val response = client.get("$baseUrl/truyen/$pagePart", Fetch.DOCUMENT).asJsoup()
        return parseMangaList(response)
    }

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val pagePart = if (page > 1) "page/$page/" else ""
        val response = client.get("$baseUrl/truyen/$pagePart", Fetch.DOCUMENT).asJsoup()
        return parseMangaList(response)
    }

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val pagePart = if (page > 1) "page/$page/" else ""

        if (query.isNotBlank()) {
            val url = "$baseUrl/$pagePart".toHttpUrl().newBuilder()
                .addQueryParameter("post_type", "truyen")
                .addQueryParameter("s", query)
                .build()
            val response = client.get(url, Fetch.DOCUMENT).asJsoup()
            return parseMangaList(response)
        }

        val genreFilter = filters.firstInstanceOrNull<GenreFilter>()
        if (genreFilter != null && genreFilter.state != 0) {
            val genreSlug = genreFilter.values[genreFilter.state].value
            val url = "$baseUrl/the-loai/$genreSlug/$pagePart"
            val response = client.get(url, Fetch.DOCUMENT).asJsoup()
            return parseMangaList(response)
        }

        return getPopularMangaList(page)
    }

    private fun parseMangaList(document: Document): MangasPage {
        val mangas = document.select(".tgt-card").map { element ->
            val titleAnchor = element.selectFirst("a.tgt-card-title")!!
            SManga(
                url = getUrlWithoutDomain(titleAnchor.absUrl("href")),
                title = titleAnchor.text(),
                thumbnailUrl = element.selectFirst("a.tgt-card-thumb img")?.absUrl("src"),
            )
        }
        val hasNextPage = document.selectFirst(".next.page-numbers") != null
        return MangasPage(mangas, hasNextPage)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host) return null
        val path = url.encodedPath
        if (!path.contains("/truyen/")) return null

        val manga = SManga(
            url = path,
            title = "",
        )
        return getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false)
            .manga()
            .apply { initialized = true }
    }

    override val supportsFilterFetching: Boolean get() = true

    override suspend fun fetchFilterData(): JsonElement {
        val response = client.get("$baseUrl/the-loai/", Fetch.DOCUMENT)
        val document = response.asJsoup()
        val genres = document.select("a.tgt-genre-card").mapNotNull { element ->
            val name = element.selectFirst(".tgt-genre-name")!!.text()
            val value = element.attr("href").removeSuffix("/").substringAfterLast("/")
            FilterOption(name, value)
        }
        return FilterData(genres).toJsonElement()
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        val filterData = data?.parseAs<FilterData>() ?: return FilterList()
        val genres = listOf(FilterOption("<Chọn thể loại>", "")) + filterData.genres
        return FilterList(
            GenreFilter(genres.toTypedArray()),
        )
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val response = client.get(getMangaUrl(manga), Fetch.DOCUMENT)
        val document = response.asJsoup()

        return SMangaUpdate(
            manga = parseMangaDetails(document, manga),
            chapters = parseChapterList(document),
        )
    }

    private fun parseMangaDetails(document: Document, manga: SManga): SManga {
        val altName = document.selectFirst(".tgt-info-origin")?.text()
        val mangaTitle = document.selectFirst("h1.tgt-info-title")?.text()
            ?: document.selectFirst("p.tgt-sidebar-title")!!.text()
        val altTitles = altName.orEmpty().split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(mangaTitle.trim(), ignoreCase = true) }
            .distinct()
        val genres = document.select("a.tgt-genre-tag").map { it.text() }

        return SManga(
            url = manga.url,
            title = mangaTitle,
            memo = manga.memo,
            thumbnailUrl = document.selectFirst(".tgt-info-thumb img")?.attr("abs:src"),
            altTitles = altTitles,
            description = MarkdownDescription.Builder()
                .description(document.selectFirst(".tgt-desc")?.wholeText())
                .build(),
            genres = genres,
            originalLanguage = genres.firstNotNullOfOrNull { comicTypeLanguage(it) },
            extraInfo = document.select(".tgt-meta-table tr").mapNotNull { row ->
                val label = row.selectFirst("th")?.text()?.lowercase() ?: return@mapNotNull null
                val value = row.selectFirst("td")?.text()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                when {
                    "số chapter" in label -> SManga.ExtraInfo("Số chương", value)
                    "cập nhật" in label -> SManga.ExtraInfo("Cập nhật", value)
                    else -> null
                }
            },
            author = document.selectFirst("th:contains(Tác giả) + td")?.text(),
            status = parseStatus(document.selectFirst("th:contains(Tình trạng) + td")?.text()),
        )
    }

    private fun parseStatus(status: String?) = when {
        status == null -> SManga.Status.UNKNOWN
        listOf("Đang phát hành", "Đang Tiến Hành", "Đang Cập Nhật").any { status.contains(it, ignoreCase = true) } -> SManga.Status.ONGOING
        listOf("Hoàn Thành", "Đã Hoàn Thành", "Đã hoàn tất").any { status.contains(it, ignoreCase = true) } -> SManga.Status.COMPLETED
        listOf("Tạm Ngưng", "Tạm Hoãn").any { status.contains(it, ignoreCase = true) } -> SManga.Status.ON_HIATUS
        else -> SManga.Status.UNKNOWN
    }

    // =============================== Related ==============================

    override val supportsRelatedMangas get() = true

    override suspend fun getRelatedMangaList(manga: SManga): List<SManga> {
        val document = client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup()
        return document.select(".tgt-similar-grid .tgt-card").mapNotNull { element ->
            val link = element.selectFirst("a.tgt-card-title") ?: return@mapNotNull null
            SManga(
                url = getUrlWithoutDomain(link.absUrl("href")),
                title = link.text(),
                thumbnailUrl = element.selectFirst("a.tgt-card-thumb img")?.absUrl("src"),
            )
        }
    }

    private fun parseChapterList(document: Document): List<SChapter> = document.select("div#chapter-list a.tgt-chapter-item").map { element ->
        SChapter(
            url = getUrlWithoutDomain(element.absUrl("href")),
            name = element.selectFirst(".tgt-chap-name")!!.text(),
            dateUpload = element.selectFirst(".tgt-chap-date")?.text()?.let { parseDate(it) } ?: 0L,
        )
    }

    private val dateFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT)

    private fun parseDate(date: String): Long = dateFormat.tryParseDate(date)

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val response = client.get(getChapterUrl(chapter), Fetch.DOCUMENT)
        val document = response.asJsoup()

        return document.select(".tgt-reader-pages img.tgt-reader-page").mapIndexed { index, element ->
            Page(index, imageUrl = element.absUrl("src"))
        }
    }
}
