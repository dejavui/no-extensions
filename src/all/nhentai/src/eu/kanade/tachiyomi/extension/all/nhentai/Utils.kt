package eu.kanade.tachiyomi.extension.all.nhentai

private val SHORTEN_TITLE_REGEX = Regex("""(\[[^]]*]|[({][^)}]*[)}])""")

internal fun String.shortenTitle(): String = replace(SHORTEN_TITLE_REGEX, "").trim()

internal fun getArtists(data: Hentai): String = data.tags.filter { it.type == "artist" }.joinToString { it.name }

internal fun getGroups(data: Hentai): String? = data.tags.filter { it.type == "group" }.joinToString { it.name }.takeIf { it.isNotBlank() }

internal fun getTagDescription(data: Hentai): String {
    val tags = data.tags.groupBy { it.type }
    return buildString {
        tags["category"]?.joinToString { it.name }?.let {
            append("Categories: ", it, "\n")
        }
        tags["parody"]?.joinToString { it.name }?.let {
            append("Parodies: ", it, "\n")
        }
        tags["character"]?.joinToString { it.name }?.let {
            append("Characters: ", it, "\n")
        }
        append("\n")
    }
}

internal fun getTags(data: Hentai): String = data.tags.filter { it.type == "tag" }.map { it.name }.sorted().joinToString()
