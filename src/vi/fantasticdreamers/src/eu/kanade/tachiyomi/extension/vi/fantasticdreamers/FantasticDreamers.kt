package eu.kanade.tachiyomi.extension.vi.fantasticdreamers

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
import keiyoushi.utils.parseAs
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

@Source
abstract class FantasticDreamers : KeiSource() {

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = rateLimit(3)

    override val supportsLatest = false

    override suspend fun getPopularMangaList(page: Int): MangasPage = getSearchMangaList(page, "", FilterList())

    override suspend fun getLatestMangaList(page: Int): MangasPage = throw UnsupportedOperationException()

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val url = apiUrl("Manga")
            .addQueryParameter("q", "label:Manga $query".trim())
            .addQueryParameter("start-index", ((page - 1) * 20 + 1).toString())
            .addQueryParameter("max-results", "20")
            .build()

        return client.get(url, Fetch.DOCUMENT).use { response ->
            val feed = response.parseAs<BloggerFeedDto>()
            val mangas = feed.feed?.entry?.map { it.toSManga(baseUrl) }.orEmpty()
            val hasNextPage = (feed.feed?.totalResults?.t?.toIntOrNull() ?: 0) > page * 20
            MangasPage(mangas, hasNextPage)
        }
    }

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val document = client.get(getMangaUrl(manga), Fetch.DOCUMENT).asJsoup()

        return SMangaUpdate(
            manga = {
                if (fetchDetails) {
                    manga.apply {
                        description = document.selectFirst("#synopsis")?.text()
                        genre = document.select("article.oh.a2 .label").joinToString { it.text() }

                        document.select("#extra-info .y6x11p").forEach { element ->
                            val text = element.text()
                            when {
                                text.contains("Tác giả") -> author = element.selectFirst(".dt")?.text()
                                text.contains("Họa sĩ") -> artist = element.selectFirst(".dt")?.text()
                            }
                        }

                        status = document.selectFirst("aside.s1 .y6x11p:contains(Trạng thái) .dt a")?.text().let {
                            when (it?.lowercase()) {
                                "đang tiến hành" -> SManga.Status.ONGOING
                                "hoàn thành" -> SManga.Status.COMPLETED
                                "tạm dừng" -> SManga.Status.ON_HIATUS
                                "huỷ bỏ" -> SManga.Status.CANCELLED
                                else -> SManga.Status.UNKNOWN
                            }
                        }
                    }
                } else {
                    manga
                }
            },
            chapters = {
                if (fetchChapters) {
                    val label = chapterFeedRegex.find(document.html())?.groupValues?.get(1)
                        ?: manga.title.trim()

                    val url = apiUrl(label)
                        .addQueryParameter("max-results", "150")
                        .build()

                    client.get(url, Fetch.DOCUMENT).use { feedResponse ->
                        val feed = feedResponse.parseAs<BloggerFeedDto>()
                        feed.feed?.entry?.filter { it.category?.any { cat -> cat.term == "Chapter" } == true }
                            ?.map { it.toSChapter(baseUrl) } ?: emptyList()
                    }
                } else {
                    chapters
                }
            },
        )
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> = client.get(getChapterUrl(chapter), Fetch.DOCUMENT).use { response ->
        val document = response.asJsoup()
        document.select(".check-box img").mapIndexed { index, element ->
            Page(index, imageUrl = element.attr("abs:src"))
        }
    }

    private fun apiUrl(label: String): HttpUrl.Builder = baseUrl.toHttpUrl().newBuilder()
        .addPathSegments("feeds/posts/default/-/$label")
        .addQueryParameter("alt", "json")

    private val chapterFeedRegex = """clwd\.run\(['"](.*?)['"]\)""".toRegex()
}
