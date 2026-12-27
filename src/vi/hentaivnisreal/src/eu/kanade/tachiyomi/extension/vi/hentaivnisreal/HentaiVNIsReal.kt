package eu.kanade.tachiyomi.extension.vi.hentaivnisreal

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
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonElement
import keiyoushi.utils.tryParseDate
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import org.jsoup.nodes.Document
import java.time.format.DateTimeFormatter
import java.util.Locale

@Source
abstract class HentaiVNIsReal : KeiSource() {

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = apply {
        rateLimit(3)
    }

    // ============================== Popular ===============================

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val url = "$baseUrl/danh-sach".toHttpUrl().newBuilder().apply {
            if (page > 1) addQueryParameter("page", page.toString())
            addQueryParameter("sort", "most-viewed")
        }.build()
        return parseMangaPage(client.get(url, Fetch.DOCUMENT))
    }

    // ============================== Latest ================================

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = "$baseUrl/danh-sach".toHttpUrl().newBuilder().apply {
            if (page > 1) addQueryParameter("page", page.toString())
        }.build()
        return parseMangaPage(client.get(url, Fetch.DOCUMENT))
    }

    // ============================== Search ================================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val searchType = filters.firstInstanceOrNull<SearchTypeFilter>()?.toUriPart() ?: "all"
        val status = filters.firstInstanceOrNull<StatusFilter>()?.toUriPart().orEmpty()
        val sort = filters.firstInstanceOrNull<SortFilter>()?.toUriPart().orEmpty()
        val genres = filters.firstInstanceOrNull<GenreFilter>()?.state.orEmpty()

        val included = genres.filter { it.state == Filter.TriState.STATE_INCLUDE }.map { it.slug }
        val excluded = genres.filter { it.state == Filter.TriState.STATE_EXCLUDE }.map { it.slug }

        val url = "$baseUrl/tim-kiem".toHttpUrl().newBuilder().apply {
            if (query.isNotBlank()) {
                addQueryParameter("q", query)
            }
            if (searchType.isNotEmpty() && searchType != "all") {
                addQueryParameter("type", searchType)
            }
            if (status.isNotEmpty()) {
                addQueryParameter("status", status)
            }
            if (sort.isNotEmpty()) {
                addQueryParameter("sort", sort)
            }
            if (included.isNotEmpty()) {
                addQueryParameter("include", included.joinToString(","))
            }
            if (excluded.isNotEmpty()) {
                addQueryParameter("exclude", excluded.joinToString(","))
            }
            if (page > 1) {
                addQueryParameter("page", page.toString())
            }
        }.build()

        return parseMangaPage(client.get(url, Fetch.DOCUMENT))
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host || url.pathSegments.firstOrNull() != "truyen") return null

        val slug = url.pathSegments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        val manga = SManga(
            url = "/truyen/$slug",
            title = "",
        )
        return getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false)
            .manga()
            .apply { initialized = true }
    }

    private fun parseMangaPage(response: Response): MangasPage {
        val document = response.asJsoup()
        val mangas = document.select("ul.item-list li.item").map { element ->
            val titleAnchor = element.selectFirst("div.box-description p a")!!
            SManga(
                url = getUrlWithoutDomain(titleAnchor.absUrl("href")),
                title = titleAnchor.text(),
                thumbnailUrl = element.selectFirst("div.box-cover img")?.absUrl("src"),
            )
        }
        val hasNextPage = document.selectFirst("ul.pagination li a:contains(Next)") != null
        return MangasPage(mangas, hasNextPage)
    }

    // ============================== Details ===============================

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup()
        return SMangaUpdate(
            manga = parseMangaDetails(manga.url, document),
            chapters = parseChapterList(document),
        )
    }

    private fun parseMangaDetails(mangaUrl: String, document: Document): SManga {
        val info = document.selectFirst("div.page-info")!!
        val altTitle = info.select("span.info:contains(Tên Khác:) + span").text()
        val synopsis = info.select("p:has(span.info:contains(Nội dung:)) ~ p")
            .joinToString("\n") { it.wholeText().trim() }
            .trim()
        val mangaDescription = buildString {
            if (altTitle.isNotBlank()) {
                append("Tên Khác: ", altTitle)
            }
            if (synopsis.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append(synopsis)
            }
        }

        return SManga(
            url = mangaUrl,
            title = info.selectFirst("h1 a")!!.text(),
            altTitles = listOfNotNull(info.select("span.info:contains(Tên Khác:) + span").text()),
            author = info.select("span.info:contains(Tác giả:) + span").text().takeIf { it.isNotBlank() },
            genres = info.select("span.info:contains(Thể Loại:) ~ span a.tag").map { it.text() },
            status = parseStatus(info.select("span.info:contains(Tình Trạng:) + span").text()),
            description = mangaDescription,
            thumbnailUrl = document.selectFirst("div.page-ava img")?.absUrl("src"),
            initialized = true,
        )
    }

    private fun parseStatus(status: String?): SManga.Status = when {
        status == null -> SManga.Status.UNKNOWN
        status.contains("Đang tiến hành", ignoreCase = true) -> SManga.Status.ONGOING
        status.contains("Hoàn thành", ignoreCase = true) -> SManga.Status.COMPLETED
        else -> SManga.Status.UNKNOWN
    }

    // ============================= Chapters ===============================

    private fun parseChapterList(document: Document): List<SChapter> = document.select("table.listing tr").mapNotNull { element ->
        val anchor = element.selectFirst("td a") ?: return@mapNotNull null
        val href = anchor.absUrl("href").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        SChapter(
            url = getUrlWithoutDomain(href),
            name = anchor.selectFirst("h2.chuong_t")?.text()?.takeIf { it.isNotBlank() } ?: anchor.text(),
            dateUpload = dateFormat.tryParseDate(element.select("td").last()?.text()),
        )
    }

    private val dateFormat = DateTimeFormatter.ofPattern("d/M/yyyy", Locale.ROOT)

    // ============================== Pages =================================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val document = client.get(getChapterUrl(chapter), Fetch.DOCUMENT).asJsoup()
        return document.select("div#image img").mapIndexed { index, element ->
            Page(index, imageUrl = element.absUrl("src"))
        }
    }

    // ============================== Filters ===============================

    override val supportsFilterFetching get() = true

    override suspend fun fetchFilterData(): JsonElement = client.get("$baseUrl/the-loai", Fetch.DOCUMENT).asJsoup()
        .select("article.genre-entry a.genre-entry-name")
        .mapNotNull { element ->
            val name = element.text().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val slug = element.attr("href").removeSuffix("/").substringAfterLast("/")
                .takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            GenreOption(name, slug)
        }
        .distinctBy { it.slug }
        .toJsonElement()

    override fun getFilterList(data: JsonElement?): FilterList = getFilters(data?.parseAs<List<GenreOption>>())
}
