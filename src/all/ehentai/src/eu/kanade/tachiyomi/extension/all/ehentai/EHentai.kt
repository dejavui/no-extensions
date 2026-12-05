package eu.kanade.tachiyomi.extension.all.ehentai

import android.content.SharedPreferences
import android.net.Uri
import androidx.preference.CheckBoxPreference
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.source.KeiSource
import keiyoushi.source.SMangaUpdate
import keiyoushi.utils.asJsoup
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicLong

@Source
abstract class EHentai :
    KeiSource(),
    ConfigurableSource {

    private val ehLang: String = when (lang) {
        "ja" -> "japanese"
        "en" -> "english"
        "zh" -> "chinese"
        "nl" -> "dutch"
        "fr" -> "french"
        "de" -> "german"
        "hu" -> "hungarian"
        "it" -> "italian"
        "ko" -> "korean"
        "pl" -> "polish"
        "pt-BR" -> "portuguese"
        "ru" -> "russian"
        "es" -> "spanish"
        "th" -> "thai"
        "vi" -> "vietnamese"
        "none" -> "n/a"
        "other" -> "other"
        else -> ""
    }

    private val preferences: SharedPreferences by getPreferencesLazy()
    private val memberId get() = getMemberIdPref()
    private val passHash get() = getPassHashPref()
    private val igneous get() = getIgneousPref()
    private val forceEh get() = getForceEhPref()

    override val baseUrl: String
        get() = when {
            System.getenv("CI") == "true" -> "https://e-hentai.org"
            !forceEh && memberId.isNotEmpty() && passHash.isNotEmpty() -> "https://exhentai.org"
            else -> "https://e-hentai.org"
        }

    private class Cursor(val requestId: Long, val value: String)
    private val nextCursors = object : LinkedHashMap<String, Cursor>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cursor>): Boolean = size > MAX_CURSORS
    }

    private val listingRequestCounter = AtomicLong()

    private fun cursorKey(listingUrl: String, page: Int) = "$listingUrl#$page"

    private fun isLangNatural(): Boolean = lang !in listOf("all", "none", "other")

    override suspend fun getPopularManga(page: Int): MangasPage = if (isLangNatural()) {
        loadListing("$baseUrl/?f_search=${languageTag()}&f_srdd=5&f_sr=on", page)
    } else {
        getLatestUpdates(page)
    }

    override suspend fun getLatestUpdates(page: Int): MangasPage = loadListing(baseUrl, page)

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        if (query.startsWith(PREFIX_ID_SEARCH)) {
            val idAndToken = query.removePrefix(PREFIX_ID_SEARCH)
            return MangasPage(listOf(fetchGallery(idAndToken)), false)
        }

        val enforceLanguageFilter = filters.firstInstanceOrNull<EnforceLanguageFilter>()?.state == true
        var modifiedQuery = when {
            !isLangNatural() -> query
            query.isBlank() -> languageTag(enforceLanguageFilter)
            else -> languageTag(enforceLanguageFilter).let { if (it.isNotEmpty()) "$query,$it" else query }
        }

        filters.filterIsInstance<TextFilter>().forEach { filter ->
            if (filter.state.isNotEmpty()) {
                val splitted = filter.state.split(",").filter(String::isNotBlank)
                splitted.forEach { tag ->
                    val trimmed = tag.trim().lowercase()
                    val tagName = trimmed.removePrefix("-")
                    val isExclude = trimmed.startsWith('-')
                    modifiedQuery += if (isExclude) {
                        " -${filter.type}:\"$tagName\""
                    } else {
                        " ${filter.type}:\"$tagName\""
                    }
                }
            }
        }

        val baseSearchUrl = "$baseUrl$QUERY_PREFIX&f_search=${
            withContext(Dispatchers.IO) {
                URLEncoder.encode(modifiedQuery, "UTF-8")
            }
        }"
        val uri = Uri.parse(baseSearchUrl).buildUpon()

        filters.firstInstanceOrNull<GenreGroup>()?.state?.let { options ->
            if (options.none { it.state }) {
                options.forEach { it.state = true }
            }
        }

        val favorites = filters.firstInstanceOrNull<Favorites>()?.state == true
        val watched = filters.firstInstanceOrNull<Watched>()?.state == true

        if (favorites) {
            uri.appendPath("favorites.php")
        } else if (watched) {
            uri.appendPath("watched")
        }

        filters.forEach {
            if (it is UriFilter) it.addToUri(uri)
        }

        val listingUrl = uri.toString()
        return loadListing(listingUrl, page, useFrom = listingUrl.contains("f_spf") || listingUrl.contains("f_spt"))
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        if (url.host.removePrefix("www.") !in setOf("e-hentai.org", "exhentai.org")) return null
        val segments = url.pathSegments
        if (segments.size < 3 || segments[0] != "g") return null
        return fetchGallery("${segments[1]}/${segments[2]}")
    }

    private suspend fun fetchGallery(idAndToken: String): SManga = Parser.parseDetails(client.get("$baseUrl/g/$idAndToken", Fetch.DOCUMENT))

    private suspend fun loadListing(listingUrl: String, page: Int, useFrom: Boolean = false): MangasPage {
        var current = 1
        var cursor: String? = null
        for (candidate in page downTo 2) {
            val cached = synchronized(nextCursors) { nextCursors[cursorKey(listingUrl, candidate)] }
            if (cached != null) {
                current = candidate
                cursor = cached.value
                break
            }
        }

        while (true) {
            val result = fetchListingPage(listingUrl, current, cursor, useFrom)
            if (current == page) return result.page
            if (!result.page.hasNextPage) return MangasPage(emptyList(), false)
            cursor = result.nextCursor ?: return MangasPage(emptyList(), false)
            current++
        }
    }

    private suspend fun fetchListingPage(listingUrl: String, page: Int, cursor: String?, useFrom: Boolean): Parser.ListingResult {
        val requestId = listingRequestCounter.incrementAndGet()
        var url = listingUrl
        if (cursor != null) {
            if (useFrom) url = addParam(url, "from", cursor)
            url = addParam(url, "next", cursor)
        }
        val response = client.get(url, Fetch.DOCUMENT)
        val result = Parser.parseMangaPage(response, ehLang, isLangNatural() && getEnforceLanguagePref())

        result.nextCursor?.let { id ->
            val key = cursorKey(listingUrl, page + 1)
            synchronized(nextCursors) {
                val existing = nextCursors[key]
                if (existing == null || existing.requestId <= requestId) {
                    nextCursors[key] = Cursor(requestId, id)
                }
            }
        }

        return result
    }

    private fun addParam(url: String, param: String, value: String) = Uri.parse(url)
        .buildUpon()
        .appendQueryParameter(param, value)
        .toString()

    override suspend fun fetchMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val updatedManga = if (fetchDetails) Parser.parseDetails(client.get(getMangaUrl(manga), Fetch.DOCUMENT), manga.url) else manga
        val updatedChapters = if (fetchChapters) {
            listOf(
                SChapter.create().apply {
                    url = manga.url
                    name = "Chapter"
                    chapter_number = 1f
                },
            )
        } else {
            chapters
        }
        return SMangaUpdate(updatedManga, updatedChapters)
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val pageUrls = mutableListOf<String>()
        var next: String? = getChapterUrl(chapter)
        while (next != null) {
            val doc = client.get(next, Fetch.DOCUMENT).asJsoup()
            val hrefs = Parser.parseChapterPage(doc)

            hrefs.firstOrNull { "/mpv/" in it }?.let { return getMpvPages(it) }

            pageUrls += hrefs
            next = Parser.nextPageUrl(doc)
        }
        return pageUrls.mapIndexed { index, url -> Page(index, url = url) }
    }

    private suspend fun getMpvPages(mpvHref: String): List<Page> {
        val scripts = client.get(mpvHref.substringBefore('#'), Fetch.DOCUMENT).asJsoup()
            .select("script")
            .joinToString("\n") { it.data() }

        val gid = GID_REGEX.find(scripts)?.groupValues?.get(1)
            ?: throw Exception("Could not find gallery id on MPV page")
        val imageList = IMAGE_LIST_REGEX.find(scripts)?.groupValues?.get(1)
            ?: throw Exception("Could not find image list on MPV page")

        return imageList.parseAs<List<MpvImageDto>>().mapIndexed { index, image ->
            Page(index, url = "$baseUrl/s/${image.key}/$gid-${index + 1}")
        }
    }

    override suspend fun getImageUrl(page: Page): String = Parser.parseImageUrl(client.get(page.url, Fetch.DOCUMENT), getOriginalImagePref(), true)

    private fun languageTag(enforceLanguageFilter: Boolean = false): String = if (isLangNatural() && (enforceLanguageFilter || getEnforceLanguagePref())) "language:$ehLang" else ""

    private val languageMappings = listOf(
        Pair("japanese", listOf("0", "1024", "2048")),
        Pair("english", listOf("1", "1025", "2049")),
        Pair("chinese", listOf("10", "1034", "2058")),
        Pair("dutch", listOf("20", "1044", "2068")),
        Pair("french", listOf("30", "1054", "2078")),
        Pair("german", listOf("40", "1064", "2088")),
        Pair("hungarian", listOf("50", "1074", "2098")),
        Pair("italian", listOf("60", "1084", "2108")),
        Pair("korean", listOf("70", "1094", "2118")),
        Pair("polish", listOf("80", "1104", "2128")),
        Pair("portuguese", listOf("90", "1114", "2138")),
        Pair("russian", listOf("100", "1124", "2148")),
        Pair("spanish", listOf("110", "1134", "2158")),
        Pair("thai", listOf("120", "1144", "2168")),
        Pair("vietnamese", listOf("130", "1154", "2178")),
        Pair("n/a", listOf("254", "1278", "2302")),
        Pair("other", listOf("255", "1279", "2303")),
    )

    private val cookieHeader by lazy {
        val excludedLanguages = if (isLangNatural()) {
            languageMappings.filter { it.first != ehLang }
                .flatMap { it.second }
                .joinToString("x")
        } else {
            ""
        }

        listOf(
            "uconfig" to if (excludedLanguages.isNotEmpty()) "prn_n-xl_$excludedLanguages" else "prn_n",
            "inline_set" to "dm_l",
            "nw" to "1",
            "ipb_member_id" to memberId,
            "ipb_pass_hash" to passHash,
            "igneous" to igneous,
        ).filter { it.second.isNotEmpty() }
            .joinToString("; ") { "${it.first}=${it.second}" }
    }

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = cookieJar(CookieJar.NO_COOKIES)
        .addInterceptor { chain -> proceedWithImageFallback(chain) }
        .addInterceptor { chain -> proceedWithSiteCookies(chain) }

    private fun proceedWithSiteCookies(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = baseUrl.toHttpUrl().host
        if (request.url.host != host && !request.url.host.endsWith(".$host")) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("Cookie", cookieHeader).build())
    }

    private fun proceedWithImageFallback(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val result = runCatching { chain.proceed(request) }
        val bakUrl = request.url.fragment ?: return result.getOrThrow()

        val response = result.getOrNull()
        val isUsableImage = response?.isSuccessful == true && runCatching { response.hasValidImageHeader() }.getOrDefault(false)
        if (isUsableImage) return result.getOrThrow()

        val bakHttpUrl = bakUrl.toHttpUrlOrNull()
        val sourceHost = baseUrl.toHttpUrl().host
        if (bakHttpUrl == null || !(bakHttpUrl.host == sourceHost || bakHttpUrl.host.endsWith(".$sourceHost"))) {
            return result.getOrThrow()
        }

        response?.close()
        val bakRequest = Request.Builder().url(bakHttpUrl).headers(headers).build()
        val newImageUrl = try {
            Parser.parseImageUrl(chain.proceed(bakRequest), getOriginalImagePref(), false)
        } catch (e: Exception) {
            result.exceptionOrNull()?.let { throw it }
            throw java.io.IOException("Image fallback failed (HTTP ${response?.code})", e)
        }

        return chain.proceed(request.newBuilder().url(newImageUrl).build())
    }

    private fun Response.hasValidImageHeader(): Boolean {
        val header = peekBody(IMAGE_HEADER_SIZE).bytes()
        return IMAGE_SIGNATURES.any { header.startsWith(it) } ||
            (header.startsWith(RIFF_SIGNATURE) && header.startsWith(WEBP_SIGNATURE, 8)) ||
            header.startsWith(FTYP_SIGNATURE, 4)
    }

    private fun ByteArray.startsWith(signature: ByteArray, offset: Int = 0): Boolean = size >= offset + signature.size && signature.indices.all { this[offset + it] == signature[it] }

    override fun getFilterList(data: JsonElement?) = getFilters(isLangNatural(), getEnforceLanguagePref())

    @Serializable
    class MpvImageDto(
        @SerialName("k") val key: String,
    )

    companion object {
        const val QUERY_PREFIX = "?f_apply=Apply+Filter"
        const val PREFIX_ID_SEARCH = "id:"

        private val FORUMS_URL = "https://forums.e-hentai.org".toHttpUrl()

        private const val MAX_CURSORS = 100
        private val GID_REGEX = Regex("""var\s+gid\s*=\s*(\d+)""")
        private val IMAGE_LIST_REGEX = Regex("""var\s+imagelist\s*=\s*(\[.*?]);""", RegexOption.DOT_MATCHES_ALL)

        private const val IMAGE_HEADER_SIZE = 12L
        private val IMAGE_SIGNATURES = listOf(
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
            byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            "GIF87a".encodeToByteArray(),
            "GIF89a".encodeToByteArray(),
            byteArrayOf(0xFF.toByte(), 0x0A),
            byteArrayOf(0, 0, 0, 0x0C, 0x4A, 0x58, 0x4C, 0x20, 0x0D, 0x0A, 0x87.toByte(), 0x0A),
        )
        private val RIFF_SIGNATURE = "RIFF".encodeToByteArray()
        private val WEBP_SIGNATURE = "WEBP".encodeToByteArray()
        private val FTYP_SIGNATURE = "ftyp".encodeToByteArray()

        private const val ENFORCE_LANGUAGE_PREF_KEY = "ENFORCE_LANGUAGE"
        private const val ENFORCE_LANGUAGE_PREF_TITLE = "Enforce Language"
        private const val ENFORCE_LANGUAGE_PREF_SUMMARY = "If checked, forces browsing of manga matching a language tag"
        private const val ENFORCE_LANGUAGE_PREF_DEFAULT_VALUE = false

        private const val ORIGINAL_IMAGE_PREF_KEY = "ORIGINAL_IMAGE"
        private const val ORIGINAL_IMAGE_PREF_TITLE = "Original Image"
        private const val ORIGINAL_IMAGE_PREF_SUMMARY = "If checked, if your account has permission, it will use the original image and the image enhancement process will be slower"
        private const val ORIGINAL_IMAGE_PREF_DEFAULT_VALUE = false

        private const val MEMBER_ID_PREF_KEY = "MEMBER_ID"
        private const val MEMBER_ID_PREF_TITLE = "ipb_member_id"
        private const val MEMBER_ID_PREF_SUMMARY = "ipb_member_id value"
        private const val MEMBER_ID_PREF_DEFAULT_VALUE = ""

        private const val PASS_HASH_PREF_KEY = "PASS_HASH"
        private const val PASS_HASH_PREF_TITLE = "ipb_pass_hash"
        private const val PASS_HASH_PREF_SUMMARY = "ipb_pass_hash value"
        private const val PASS_HASH_PREF_DEFAULT_VALUE = ""

        private const val IGNEOUS_PREF_KEY = "IGNEOUS"
        private const val IGNEOUS_PREF_TITLE = "igneous"
        private const val IGNEOUS_PREF_SUMMARY = "igneous value override"
        private const val IGNEOUS_PREF_DEFAULT_VALUE = ""

        private const val FORCE_EH = "FORCE_EH"
        private const val FORCE_EH_TITLE = "Force e-hentai"
        private const val FORCE_EH_SUMMARY = "Force e-hentai to avoid content on exhentai"
        private const val FORCE_EH_DEFAULT_VALUE = true
    }

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val forceEhPref = CheckBoxPreference(screen.context).apply {
            key = FORCE_EH
            title = FORCE_EH_TITLE
            summary = FORCE_EH_SUMMARY
            setDefaultValue(FORCE_EH_DEFAULT_VALUE)
        }

        val enforceLanguagePref = if (isLangNatural()) {
            CheckBoxPreference(screen.context).apply {
                key = "${ENFORCE_LANGUAGE_PREF_KEY}_$lang"
                title = ENFORCE_LANGUAGE_PREF_TITLE
                summary = ENFORCE_LANGUAGE_PREF_SUMMARY
                setDefaultValue(ENFORCE_LANGUAGE_PREF_DEFAULT_VALUE)
            }
        } else {
            null
        }

        val originalImagePref = CheckBoxPreference(screen.context).apply {
            key = "${ORIGINAL_IMAGE_PREF_KEY}_$lang"
            title = ORIGINAL_IMAGE_PREF_TITLE
            summary = ORIGINAL_IMAGE_PREF_SUMMARY
            setDefaultValue(ORIGINAL_IMAGE_PREF_DEFAULT_VALUE)
        }

        val memberIdPref = EditTextPreference(screen.context).apply {
            key = MEMBER_ID_PREF_KEY
            title = MEMBER_ID_PREF_TITLE
            summary = MEMBER_ID_PREF_SUMMARY
            setDefaultValue(MEMBER_ID_PREF_DEFAULT_VALUE)
        }

        val passHashPref = EditTextPreference(screen.context).apply {
            key = PASS_HASH_PREF_KEY
            title = PASS_HASH_PREF_TITLE
            summary = PASS_HASH_PREF_SUMMARY
            setDefaultValue(PASS_HASH_PREF_DEFAULT_VALUE)
        }

        val igneousPref = EditTextPreference(screen.context).apply {
            key = IGNEOUS_PREF_KEY
            title = IGNEOUS_PREF_TITLE
            summary = IGNEOUS_PREF_SUMMARY
            setDefaultValue(IGNEOUS_PREF_DEFAULT_VALUE)
        }

        screen.addPreference(forceEhPref)
        screen.addPreference(memberIdPref)
        screen.addPreference(passHashPref)
        screen.addPreference(igneousPref)
        screen.addPreference(originalImagePref)
        enforceLanguagePref?.let { screen.addPreference(it) }
    }

    private fun getEnforceLanguagePref(): Boolean = if (isLangNatural()) preferences.getBoolean("${ENFORCE_LANGUAGE_PREF_KEY}_$lang", ENFORCE_LANGUAGE_PREF_DEFAULT_VALUE) else false

    private fun getOriginalImagePref(): Boolean = preferences.getBoolean("${ORIGINAL_IMAGE_PREF_KEY}_$lang", ORIGINAL_IMAGE_PREF_DEFAULT_VALUE)

    private fun getCookieValue(cookieTitle: String, defaultValue: String, prefKey: String): String {
        val value = network.client.cookieJar.loadForRequest(FORUMS_URL)
            .firstOrNull { it.name == cookieTitle }
            ?.value

        return value ?: preferences.getString(prefKey, defaultValue) ?: defaultValue
    }

    private fun getPassHashPref(): String = getCookieValue(PASS_HASH_PREF_TITLE, PASS_HASH_PREF_DEFAULT_VALUE, PASS_HASH_PREF_KEY)

    private fun getMemberIdPref(): String = getCookieValue(MEMBER_ID_PREF_TITLE, MEMBER_ID_PREF_DEFAULT_VALUE, MEMBER_ID_PREF_KEY)

    private fun getIgneousPref(): String = getCookieValue(IGNEOUS_PREF_TITLE, IGNEOUS_PREF_DEFAULT_VALUE, IGNEOUS_PREF_KEY)

    private fun getForceEhPref(): Boolean = preferences.getBoolean(FORCE_EH, FORCE_EH_DEFAULT_VALUE)
}
