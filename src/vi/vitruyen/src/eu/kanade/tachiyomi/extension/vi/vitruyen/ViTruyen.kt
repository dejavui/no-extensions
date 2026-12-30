package eu.kanade.tachiyomi.extension.vi.vitruyen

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
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.parseAs
import keiyoushi.utils.parseCount
import keiyoushi.utils.tryParseDate
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import org.jsoup.nodes.Document
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Source
abstract class ViTruyen : KeiSource() {

    private val apiUrl: String
        get() = "https://api.${baseUrl.toHttpUrl().host}"

    private val dateFormat = DateTimeFormatter.ofPattern("dd/MM/yy", Locale.ROOT)

    private val vietnamZone = ZoneId.of("Asia/Ho_Chi_Minh")

    override fun OkHttpClient.Builder.configureClient() = apply {
        rateLimit(3)
    }

    // ============================== Popular ===============================

    override suspend fun getPopularMangaList(page: Int): MangasPage = getSearchMangaList(page, "", FilterList(SortFilter().apply { state = 1 }))

    // =============================== Latest ===============================

    override suspend fun getLatestMangaList(page: Int): MangasPage = getSearchMangaList(page, "", FilterList(SortFilter().apply { state = 0 }))

    // =============================== Search ===============================

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val genre = filters.firstInstanceOrNull<GenresFilter>()?.let {
            it.values[it.state].slug
        } ?: "dang-hot"

        val sort = filters.firstInstanceOrNull<SortFilter>()?.let { it.values[it.state].slug } ?: "latest"
        val status = filters.firstInstanceOrNull<StatusFilter>()?.let { it.values[it.state].slug } ?: ""
        val schedule = filters.firstInstanceOrNull<SchedulesFilter>()?.let { it.values[it.state].slug } ?: ""
        val translator = filters.firstInstanceOrNull<TranslatorsFilter>()?.let { it.values[it.state].slug } ?: ""
        val url = apiUrl.toHttpUrl().newBuilder().apply {
            if (query.isNotBlank()) {
                addPathSegments("api/next/search-suggestions")
                addQueryParameter("q", query)
            } else {
                addPathSegments("api/next/the-loai")
                addPathSegment(genre)
                addQueryParameter("page", page.toString())
                addQueryParameter("sort", sort)
                if (schedule.isNotBlank()) addQueryParameter("schedule", schedule)
                if (translator.isNotBlank()) addQueryParameter("translator", translator)
                if (status.isNotBlank()) {
                    addQueryParameter("status", status)
                }
            }
        }.build()

        val headers = headersBuilder().set("Accept", "application/json").build()
        client.get(url, headers, Fetch.NONE).use { response ->
            return parseMangaPage(response)
        }
    }

    private fun parseMangaPage(response: Response): MangasPage {
        val res = response.parseAs<Data>()
        val manga = res.items.map {
            SManga(
                url = if (it.slug.startsWith("/")) it.slug else "/${it.slug}",
                title = it.name,
                thumbnailUrl = it.image,
            )
        }

        val hasNextPage = res.page < res.totalPages

        return MangasPage(manga, hasNextPage)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host == baseUrl.toHttpUrl().host) {
            val manga = SManga(
                url = url.encodedPath,
                title = "",
            )
            return getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false).manga()
        }
        return null
    }

    // =========================== Manga Details ============================

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup()
        return SMangaUpdate(parseMangaDetails(manga.url, document), parseChapterList(document))
    }

    private fun parseMangaDetails(mangaUrl: String, document: Document): SManga {
        val hero = document.selectFirst(".v2-detail-hero")!!
        val alternativeName = hero.selectFirst(".mt-4:contains(Tên khác) p")
        val scanlators = hero.selectFirst(".mt-4:contains(Nhóm dịch) a")?.text()
        return SManga(
            url = mangaUrl,
            title = hero.selectFirst("h1")?.text()!!,
            altTitles = listOfNotNull(alternativeName?.text()),
            thumbnailUrl = hero.selectFirst("img")?.absUrl("src"),
            description = buildString {
                hero.selectFirst(".v2-creator-rich-content")?.wholeText()?.trim()?.let {
                    append(it)
                }
            }.trim(),
            genres = hero.select("a[href*='/the-loai/']").map { it.text() },
            author = hero.selectFirst(".mt-4:contains(Tác giả) a")?.text()
                ?: hero.selectFirst(".mt-4:contains(Tác giả)")?.ownText(),
            artist = hero.selectFirst(".mt-4:contains(Họa sĩ) a")?.text()
                ?: hero.selectFirst(".mt-4:contains(Họa sĩ)")?.ownText(),
            status = when {
                hero.selectFirst("span:contains(Đang cập nhật)") != null -> SManga.Status.ONGOING
                hero.selectFirst("span:contains(Hoàn thành)") != null -> SManga.Status.COMPLETED
                else -> SManga.Status.UNKNOWN
            },
            stats = SManga.Stats(
                views = hero.selectFirst("span:has(i.fa-eye)")?.text()?.parseCount(),
            ),
            extraInfo = listOfNotNull(
                SManga.ExtraInfo("Nhóm dịch", scanlators),
            ),
        )
    }

    private fun parseChapterList(document: Document): List<SChapter> = document.select(".v2-chapter-list a.v2-chapter-item").map { element ->
        val rawName = element.select(".v2-chapter-item-title").text()
        val isLocked = element.select("i.fa-lock").isNotEmpty() ||
            element.text().contains("Khóa")
        val isUnlocked = element.select("i.fa-unlock, i.fa-check").isNotEmpty() ||
            element.text().contains("Đã mở")
        val isFree = element.text().contains("Miễn phí")

        val scanlators = document.selectFirst(".v2-detail-hero")?.selectFirst(".mt-4:contains(Nhóm dịch) a")?.text()

        val chapterName = buildString {
            append(rawName)
            if (isLocked) {
                append(" 🔒")
            } else if (isUnlocked) {
                append(" 🔓")
            } else if (isFree) {
                append(" 🆓")
            }
        }

        SChapter(
            url = element.attr("href"),
            name = chapterName,
            scanlators = listOfNotNull(scanlators),
            dateUpload = dateFormat.tryParseDate(element.select(".tabular-nums").text(), vietnamZone),
        )
    }

    // =============================== Pages ================================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        client.get(getChapterUrl(chapter), Fetch.DOCUMENT).use { response ->
            val document = response.asJsoup()

            document.selectFirst(".v2-reader-lock-panel")?.let {
                val title = it.selectFirst("h3")?.text() ?: "Chương đang được khóa"
                val price = it.selectFirst("p")?.text() ?: ""
                throw Exception("$title. $price".trim())
            }

            return document.select(".v2-reader-page-image-wrap img").mapIndexed { index, element ->
                Page(index, imageUrl = element.absUrl("src"))
            }
        }
    }

    // ============================== Filters ===============================

    override val supportsFilterFetching get() = true

    override suspend fun fetchFilterData(): JsonElement = client.get("$apiUrl/api/next/categories", Fetch.NONE).use {
        it.parseAs<JsonElement>()
    }

    override fun getFilterList(data: JsonElement?): FilterList {
        val filters = mutableListOf<Filter<*>>(
            Filter.Header("Không dùng chung được với tìm kiếm bằng tên"),
        )

        data?.parseAs<FilterOptions>()?.categories?.takeIf { it.isNotEmpty() }?.let {
            val categories = it.map { item -> Genre(item.name, item.slug) }
            filters.add(GenresFilter(categories))
        }

        filters.add(SortFilter())
        filters.add(StatusFilter())
        filters.add(SchedulesFilter())
        filters.add(TranslatorsFilter())
        return FilterList(filters)
    }
}
