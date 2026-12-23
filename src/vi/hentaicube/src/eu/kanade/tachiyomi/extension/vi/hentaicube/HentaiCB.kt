package eu.kanade.tachiyomi.extension.vi.hentaicube

import eu.kanade.tachiyomi.multisrc.madara.GenreRoute
import eu.kanade.tachiyomi.multisrc.madara.Madara
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.network.post
import keiyoushi.network.rateLimit
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.asJsoup
import keiyoushi.utils.parseAs
import keiyoushi.utils.parseCount
import keiyoushi.utils.toJsonElement
import keiyoushi.utils.toJsonRequestBody
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.nodes.Document
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

@Source
abstract class HentaiCB : Madara() {
    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = apply {
        val host = baseUrl.toHttpUrl().host
        rateLimit(3) { it.host == host && it.encodedPath.contains("/wp-content/uploads/") }
        rateLimit(3) { it.host == host && it.encodedPath.contains("/ajax/chapters/") }
        rateLimit(1, 2.seconds) { it.host == baseUrl.toHttpUrl().host }
    }

    // The site's hub redirects to its current domain: same name, another TLD
    override suspend fun fetchBaseUrls(client: OkHttpClient): List<String> {
        val current = client.newBuilder().followRedirects(false).build()
            .get("$baseUrl/", Fetch.DOCUMENT, ensureSuccess = false)
            .use { it.header("Location") }
            ?.toHttpUrlOrNull()
            ?: return emptyList()
        val siteName = baseUrl.toHttpUrl().host.substringBefore('.')
        return if (current.host.substringBeforeLast('.') == siteName) listOf(current.toString()) else emptyList()
    }

    override val chapterDateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT)

    override val filterNonMangaItems = false

    override val mangaSubString = "read"

    override val mangaDetailsSelectorAuthor = "div.author-content a[rel=tag]"

    // Series pages come in two layouts: the second selector of each pair is for the one with a heading per field
    override val mangaDetailsSelectorStatus = ".manga-status-badge, .post-content_item:has(h5:contains(Tình trạng)) .summary-content"

    override val altNameSelector = ".post-content_item.alternative .summary-content, .post-content_item:has(h5:contains(Tên khác)) .summary-content"

    override val hiatusStatus = super.hiatusStatus + "tạm ngưng"

    override fun getHomeUrl(): String = baseUrl

    override val chapterMode = ChapterMode.MangaAjaxPaginated

    override fun processThumbnail(url: String?, fromSearch: Boolean): String? = url?.withoutWordPressSize()

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val queryFixed = query
            .replace("–", "-")
            .replace("’", "'")
            .replace("“", "\"")
            .replace("”", "\"")
            .replace("…", "...")

        return super.getSearchMangaList(page, queryFixed, filters)
    }
    override fun parseDetails(document: Document, id: String, preserveUrl: String?): SManga = super.parseDetails(document, id, preserveUrl).apply {
        // The site lists its translation groups as artists
        artist = null
        extraInfo = listOf(SManga.ExtraInfo("Dịch", document.select(mangaDetailsSelectorArtist).eachText()))
        document.selectFirst(".post-content_item:has(h5:matchesOwn(^Loại$)) .summary-content")?.let {
            genres = (genres + it.text().split(", ")).distinctBy(String::lowercase)
        }
        // Unrated series show 0
        val votes = document.selectFirst("#countrate")?.text()?.toIntOrNull()
        rating = SManga.Rating.of(document.selectFirst("#averagerate")?.text()?.toDoubleOrNull(), 5, votes).takeIf { votes != 0 }
        stats = SManga.Stats(
            views = document.selectFirst(".stat-views .stat-value, .manga-rate-view-comment .item:has(.ion-ios-eye)")?.text()?.parseCount(),
            followers = document.selectFirst(".stat-bookmarks .stat-value")?.text()?.parseCount(),
        )
    }
    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val chapterUrl = getChapterUrl(chapter)
        val document = client.get(chapterUrl, Fetch.DOCUMENT).asJsoup()

        val readerElement =
            document.selectFirst(".mcld-chapter-reactions")
                ?: document.selectFirst("[data-chapter-id], [data-manga-id]")
                ?: document.selectFirst(".reading-content .msr-reader")
        val chapterId = readerElement?.attr("data-chapter-id")?.toIntOrNull()
            ?: readerElement?.attr("data-msr-chapter")?.toIntOrNull()
        val mangaId = readerElement?.attr("data-manga-id")?.toIntOrNull()
            ?: readerElement?.attr("data-msr-manga")?.toIntOrNull()

        if (chapterId == null || mangaId == null) {
            val listStylesDoc = if (document.selectFirst("#single-pager") != null) {
                client.get(chapterUrl, Fetch.DOCUMENT).asJsoup()
            } else {
                document
            }
            return super.parsePages(listStylesDoc).distinctBy { it.imageUrl }
        }
        val reader = document.selectFirst(".msr-reader") ?: throw Exception("Không tìm thấy trình đọc truyện")
        val apiUrl = reader.absUrl("data-msr-api")
        val apiHeaders = headersBuilder()
            .set("Accept", "application/json")
            .set("X-MSR-Request", "1")
            .build()

        val payload = PagesRequestDto(
            chapter = chapterId,
            manga = mangaId,
        )

        val pages = client.post("${apiUrl}pages", apiHeaders, Fetch.XHR.from(chapterUrl), payload.toJsonRequestBody())
            .parseAs<PagesResponse> { it.removePrefix("\uFEFF") }

        if (!pages.code.isNullOrEmpty()) {
            throw Exception(pages.message ?: "Lỗi ${pages.code}")
        }

        return pages.items.mapIndexed { i, imageUrl ->
            Page(i, chapterUrl, imageUrl)
        }
    }

    override suspend fun fetchFilterData(): JsonElement = client.get("$baseUrl/the-loai-genres/", Fetch.DOCUMENT).asJsoup()
        .select(".layout-list a.title")
        .map {
            val url = it.absUrl("href").toHttpUrl()
            GenreRoute(it.attr("title"), url.pathSegments[1], url.encodedPath)
        }.toJsonElement()

    @Serializable
    private class PagesRequestDto(
        val chapter: Int,
        val manga: Int,
    )

    @Serializable
    private class PagesResponse(
        val items: List<String> = emptyList(),
        val protocol: Int = 0,
        val count: Int = 0,
        val code: String? = null,
        val message: String? = null,
    )
}
