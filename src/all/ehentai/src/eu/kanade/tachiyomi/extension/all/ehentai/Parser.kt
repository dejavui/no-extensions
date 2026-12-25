package eu.kanade.tachiyomi.extension.all.ehentai

import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.UpdateStrategy
import keiyoushi.utils.asJsoup
import keiyoushi.utils.tryParseDateTime
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import org.jsoup.nodes.Document
import org.jsoup.nodes.TextNode
import java.time.ZoneOffset

object Parser {
    class ListingResult(val page: MangasPage, val nextCursor: String?)
    class RelatedInfo(val parentUrl: String?, val newerVersions: List<SManga>, val creatorTerms: List<String>)

    fun parseMangaPage(response: Response, ehLang: String, enforceLanguage: Boolean): ListingResult {
        val doc = response.asJsoup()
        val mangaElements = doc.select("table.itg td.glname")
            .let { elements ->
                if (enforceLanguage) {
                    elements.filter { element ->
                        element.selectFirst("div[title^=language]")?.let { it.text() == ehLang } ?: true
                    }
                } else {
                    elements
                }
            }

        val mangas = mangaElements.mapNotNull { element ->
            val link = element.selectFirst("a") ?: return@mapNotNull null
            val galleryTitle = link.selectFirst(".glink")?.text() ?: return@mapNotNull null

            SManga(
                url = ExGalleryMetadata.normalizeUrl(link.attr("href")),
                title = galleryTitle,
                thumbnailUrl = element.parent()?.selectFirst(".glthumb img")?.let { img ->
                    img.absUrl("data-src").ifEmpty { img.absUrl("src") }.ifEmpty { null }
                },
            )
        }

        val nextId = doc.selectFirst("a#unext[href]")?.absUrl("href")?.toHttpUrlOrNull()?.queryParameter("next")
            ?: doc.select("table.itg td.glname").lastOrNull()?.selectFirst("a")
                ?.let { ExGalleryMetadata.galleryId(it.attr("href")) }

        val hasNextPage = doc.select("a#unext[href]").hasText()
        return ListingResult(MangasPage(mangas, hasNextPage), nextId)
    }

    fun parseDetails(response: Response, storedUrl: String? = null): SManga = parseDetails(response.asJsoup(), response.request.url.encodedPath, storedUrl)

    fun parseDetails(doc: Document, galleryPath: String, storedUrl: String? = null): SManga {
        val metadata = ExGalleryMetadata().apply {
            url = if (ExGalleryMetadata.hasToken(galleryPath)) {
                ExGalleryMetadata.normalizeUrl(galleryPath)
            } else {
                storedUrl ?: galleryPath
            }
            title = doc.select("#gn").text().nullIfBlank()
            altTitle = doc.select("#gj").text().nullIfBlank()

            thumbnailUrl = doc.select("#gd1 div").attr("style").nullIfBlank()?.let {
                it.substring(it.indexOf('(') + 1 until it.lastIndexOf(')'))
            }
            category = doc.select("#gdc div").text().nullIfBlank()?.lowercase()
            uploader = doc.select("#gdn").text().nullIfBlank()

            doc.select("#gdd tr").forEach {
                it.select(".gdt1")
                    .text()
                    .nullIfBlank()
                    ?.let { left ->
                        it.select(".gdt2")
                            .text()
                            .nullIfBlank()
                            ?.let { right ->
                                ignore {
                                    when (
                                        left.removeSuffix(":")
                                            .lowercase()
                                    ) {
                                        "posted" -> datePosted = EX_DATE_FORMAT.tryParseDateTime(right, ZoneOffset.UTC).takeIf { date -> date != 0L }
                                        "visible" -> visible = right.nullIfBlank()
                                        "language" -> {
                                            language = right.removeSuffix(TR_SUFFIX).trim().nullIfBlank()
                                            translated = right.endsWith(TR_SUFFIX, true)
                                        }
                                        "file size" -> size = parseHumanReadableByteCount(right)?.toLong()
                                        "length" -> length = right.removeSuffix("pages").trim().nullIfBlank()?.toInt()
                                        "favorited" -> favorites = right.removeSuffix("times").trim().nullIfBlank()?.toInt()
                                    }
                                }
                            }
                    }
            }

            ignore {
                averageRating = doc.select("#rating_label")
                    .text()
                    .removePrefix("Average:")
                    .trim()
                    .nullIfBlank()
                    ?.toDouble()
                ratingCount = doc.select("#rating_count")
                    .text()
                    .nullIfBlank()
                    ?.toInt()
            }

            tags.clear()
            doc.select("#taglist tr").forEach {
                val namespace = it.select(".tc").text().removeSuffix(":")
                val currentTags = it.select("div").map { element ->
                    Tag(
                        element.text(),
                        element.hasClass("gtl"),
                    )
                }
                tags[namespace] = currentTags
            }
        }

        return SManga(
            url = metadata.url ?: storedUrl ?: galleryPath,
            title = metadata.title ?: metadata.altTitle ?: error("Title not found"),
            updateStrategy = UpdateStrategy.ONLY_FETCH_ONCE,
        ).apply {
            metadata.copyTo(this)
        }
    }

    fun parseRelatedInfo(doc: Document, formatTitle: (String) -> String = { it }): RelatedInfo {
        val parentUrl = doc.select("#gdd tr")
            .firstOrNull { it.selectFirst(".gdt1")?.text() == "Parent:" }
            ?.selectFirst(".gdt2 a")?.absUrl("href")

        val newerVersions = doc.select("#gnd a").map { link ->
            SManga(
                url = ExGalleryMetadata.normalizeUrl(link.attr("href")),
                title = formatTitle(link.text()),
            )
        }

        val creatorTerms = doc.select("#taglist tr").flatMap { row ->
            val namespace = row.selectFirst(".tc")?.text()?.removeSuffix(":")
            if (namespace !in CREATOR_NAMESPACES) return@flatMap emptyList()
            row.select("div").map { "$namespace:\"${it.text()}$\"" }
        }

        return RelatedInfo(parentUrl, newerVersions, creatorTerms)
    }

    fun parseParentHref(doc: Document): String? = doc.select("#gdd .gdt1")
        .firstOrNull { it.text().equals("parent:", ignoreCase = true) }
        ?.nextElementSibling()
        ?.selectFirst("a")
        ?.attr("href")

    fun parseVersionChapters(doc: Document, currentUrl: String): List<SChapter> {
        val galleryPath = doc.location().ifEmpty { currentUrl }
        val rootUrl = if (ExGalleryMetadata.hasToken(galleryPath)) {
            ExGalleryMetadata.normalizeUrl(galleryPath)
        } else {
            currentUrl
        }
        val rootPosted = doc.select("#gdd .gdt1")
            .firstOrNull { it.text().equals("posted:", ignoreCase = true) }
            ?.nextElementSibling()
            ?.text()
        val self = SChapter(
            url = rootUrl,
            name = "v1: ${doc.selectFirst("#gn")?.text().orEmpty()}",
            number = 1.0,
            dateUpload = rootPosted?.let { EX_DATE_FORMAT.tryParseDateTime(it, ZoneOffset.UTC) } ?: 0L,
        )

        val newerChapters = doc.select("#gnd a").mapIndexed { index, newGallery ->
            val link = newGallery.attr("href")
            val posted = (newGallery.nextSibling() as? TextNode)?.text()?.removePrefix(", added ")?.trim()
            SChapter(
                url = ExGalleryMetadata.normalizeUrl(link),
                name = "v${index + 2}: ${newGallery.text()}",
                number = index + 2.0,
                dateUpload = posted?.let { EX_DATE_FORMAT.tryParseDateTime(it, ZoneOffset.UTC) } ?: 0L,
            )
        }

        return newerChapters.reversed() + self
    }

    fun parseChapterPage(doc: Document): List<String> = doc.select("#gdt a").map { it.attr("abs:href") }

    fun nextPageUrl(doc: Document): String? = doc.select("a[onclick=return false]").last()?.let {
        if (it.text() == ">") it.attr("abs:href") else null
    }

    fun parseImageUrl(
        response: Response,
        getOriginal: Boolean,
        isGetBakImageUrl: Boolean = true,
    ): String {
        val doc = response.asJsoup()
        val imgUrl = doc.select("#img").attr("abs:src")
        val nlValue = NL_REGEX.find(doc.selectFirst("#loadfail")?.attr("onclick").orEmpty())?.groupValues?.get(1)

        if (getOriginal) {
            val originalUrl = doc.selectFirst("a[href*=/fullimg/]")?.attr("abs:href")
            if (!originalUrl.isNullOrEmpty()) {
                return originalUrl.toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("nl", nlValue)
                    .build()
                    .toString()
            }
        }

        if (imgUrl.isEmpty()) {
            val reason = doc.body().text().take(200).ifEmpty { "empty response" }
            throw Exception("Could not find image on page: $reason")
        }

        if (!isGetBakImageUrl) return imgUrl
        if (nlValue.isNullOrEmpty()) return imgUrl

        val bakUrl = response.request.url.newBuilder()
            .addQueryParameter("nl", nlValue)
            .toString()

        return "$imgUrl#$bakUrl"
    }

    private const val TR_SUFFIX = "TR"
    private val CREATOR_NAMESPACES = setOf("artist", "group")
    private val NL_REGEX = Regex("""nl\('(.+?)'\)""")
}
