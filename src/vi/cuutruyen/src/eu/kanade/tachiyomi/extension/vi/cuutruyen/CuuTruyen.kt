package eu.kanade.tachiyomi.extension.vi.cuutruyen

import android.content.SharedPreferences
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.source.ConfigurableSource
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
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.utils.string
import keiyoushi.utils.toJsonElement
import kotlinx.serialization.json.JsonElement
import okhttp3.CacheControl
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import kotlin.time.Duration.Companion.seconds

@Source
abstract class CuuTruyen :
    KeiSource(),
    ConfigurableSource {

    private val preferences: SharedPreferences by getPreferencesLazy()

    private val apiUrl: String get() = "$baseUrl/api/v2"

    override fun OkHttpClient.Builder.configureClient() = apply {
        addInterceptor(ImageInterceptor())
        rateLimit(1, 2.seconds) { it.host == baseUrl.toHttpUrl().host }
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        ListPreference(screen.context).apply {
            key = COVER_QUALITY_PREF_KEY
            title = "Chất lượng ảnh bìa"
            summary = "%s"
            entries = arrayOf("Chất lượng cao (Desktop)", "Chất lượng thấp (Mobile)")
            entryValues = arrayOf(COVER_QUALITY_DESKTOP, COVER_QUALITY_MOBILE)
            setDefaultValue(COVER_QUALITY_DESKTOP)
        }.also(screen::addPreference)
    }

    private val useMobileCover: Boolean
        get() = preferences.getString(COVER_QUALITY_PREF_KEY, COVER_QUALITY_DESKTOP) == COVER_QUALITY_MOBILE

    // ============================== Popular ===============================

    override suspend fun getPopularMangaList(page: Int): MangasPage {
        val url = apiUrl.toHttpUrl().newBuilder().apply {
            addPathSegments("mangas/top")
            addQueryParameter("duration", "all")
            addQueryParameter("page", page.toString())
            addQueryParameter("per_page", "24")
        }.build()

        client.get(url, Fetch.XHR, CacheControl.FORCE_NETWORK).use { response ->
            val responseDto = response.parseAs<ResponseDto<List<MangaDto>>>()
            return parseMangaList(responseDto.data, responseDto.metadata)
        }
    }

    // =============================== Latest ===============================

    override suspend fun getLatestMangaList(page: Int): MangasPage {
        val url = apiUrl.toHttpUrl().newBuilder().apply {
            addPathSegments("mangas/recently_updated")
            addQueryParameter("page", page.toString())
            addQueryParameter("per_page", "30")
        }.build()

        client.get(url, Fetch.XHR, CacheControl.FORCE_NETWORK).use { response ->
            val responseDto = response.parseAs<ResponseDto<List<MangaDto>>>()
            return parseMangaList(responseDto.data, responseDto.metadata)
        }
    }

    // =============================== Search ===============================

    override suspend fun getSearchMangaList(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage {
        if (query.startsWith(PREFIX_ID_SEARCH)) {
            val id = query.removePrefix(PREFIX_ID_SEARCH).trim()
            if (id.toIntOrNull() == null) {
                throw Exception("ID tìm kiếm không hợp lệ (phải là một số).")
            }
            val manga = client.get("$apiUrl/mangas/$id", Fetch.XHR).use { response ->
                response.parseAs<ResponseDto<MangaDto>>()
                    .data
                    .toSManga(useMobileCover)
            }
            return MangasPage(listOf(manga), false)
        }

        val tagQuery = filters.firstInstanceOrNull<TagFilter>()
            ?.selectedNames()
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString(" AND ") { "\"$it\"" }

        val url = apiUrl.toHttpUrl().newBuilder().apply {
            addPathSegments("mangas/search")
            if (query.isNotEmpty()) {
                addQueryParameter("q", query)
            }
            if (tagQuery != null) {
                addQueryParameter("tags", tagQuery)
            }
            addQueryParameter("page", page.toString())
            addQueryParameter("per_page", "24")
        }.build()

        client.get(url, Fetch.XHR, CacheControl.FORCE_NETWORK).use { response ->
            val responseDto = response.parseAs<ResponseDto<List<MangaDto>>>()
            return parseMangaList(responseDto.data, responseDto.metadata)
        }
    }

    private fun parseMangaList(
        data: List<MangaDto>,
        metadata: PaginationMetadataDto?,
    ): MangasPage {
        val manga = data.map { it.toSManga(useMobileCover) }
        val hasNextPage = metadata?.let { it.currentPage < it.totalPages } ?: false

        return MangasPage(manga, hasNextPage)
    }

    // =========================== Manga Details ============================

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host != baseUrl.toHttpUrl().host || url.pathSegments.firstOrNull() != "mangas") return null
        val mangaId = url.pathSegments.getOrNull(1)?.toIntOrNull() ?: return null
        val detail = client.get("$apiUrl/mangas/$mangaId", Fetch.XHR)
            .parseAs<ResponseDto<MangaDtoDetail>>()
            .data
        return detail.toSManga(useMobileCover).apply { initialized = true }
    }

    override fun getMangaUrl(manga: SManga): String = "$baseUrl/mangas/${manga.url.substringAfterLast('/')}"

    override fun getChapterUrl(chapter: SChapter): String = "$baseUrl/mangas/${chapter.memo["mangaId"]?.string ?: chapter.memo["mangaId"]?.parseAs<String>()}/chapters/${chapter.url.substringAfterLast('/')}"

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val mangaId = manga.url.substringAfterLast('/')
        val detail = client.get("$apiUrl/mangas/$mangaId", Fetch.XHR)
            .parseAs<ResponseDto<MangaDtoDetail>>().data

        return SMangaUpdate(
            manga = {
                if (fetchDetails) {
                    detail.toSManga(useMobileCover)
                } else {
                    manga
                }
            },
            chapters = {
                if (fetchChapters) {
                    val scanlators = detail.teamNames()
                    client.get("$apiUrl/mangas/$mangaId/chapters", Fetch.XHR)
                        .parseAs<ResponseDto<List<ChapterDto>>>()
                        .data
                        .sortedByDescending { it.sortOrder }
                        .map { it.toSChapter(mangaId, scanlators) }
                } else {
                    chapters
                }
            },
        )
    }

    // =============================== Pages ================================

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val url = apiUrl.toHttpUrl().newBuilder().apply {
            addPathSegment("chapters")
            addPathSegment(chapter.url.substringAfterLast('/'))
        }.build()

        client.get(url, Fetch.XHR, CacheControl.FORCE_NETWORK).use { response ->
            val pages = response.parseAs<ResponseDto<ChapterReaderDto>>().data.pages
            return pages.sortedBy { it.order }.mapIndexed { index, page ->
                page.toPage(index)
            }
        }
    }

    // ============================== Filters ===============================

    override val supportsFilterFetching get() = true

    override suspend fun fetchFilterData(): JsonElement = client.get("$apiUrl/tags/popular", Fetch.XHR)
        .parseAs<ResponseDto<TagGroupsDto>>()
        .data
        .allTags()
        .toJsonElement()

    override fun getFilterList(data: JsonElement?): FilterList = getFilters(data?.parseAs<List<TagOption>>())

    companion object {
        private const val PREFIX_ID_SEARCH = "id:"
        private const val COVER_QUALITY_PREF_KEY = "coverQuality"
        private const val COVER_QUALITY_DESKTOP = "cover_url"
        private const val COVER_QUALITY_MOBILE = "cover_mobile_url"
    }
}
