package eu.kanade.tachiyomi.extension.vi.hentaivnisreal

import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.serialization.Serializable

fun getFilters(genres: List<GenreOption>?): FilterList = FilterList(
    buildList {
        add(SearchTypeFilter())
        add(StatusFilter())
        add(SortFilter())

        if (!genres.isNullOrEmpty()) {
            add(GenreFilter(genres.map { Genre(it.name, it.slug) }))
        }
    },
)

@Serializable
class GenreOption(
    val name: String,
    val slug: String,
)

class SearchTypeFilter :
    UriPartFilter(
        "Tìm trong",
        arrayOf(
            "Tất cả" to "all",
            "Tên truyện" to "title",
            "Tác giả" to "author",
            "Nhóm dịch" to "translator",
            "Nhân vật" to "character",
            "Doujinshi" to "doujinshi",
        ),
    )

class StatusFilter :
    UriPartFilter(
        "Tình trạng",
        arrayOf(
            "Tất cả" to "",
            "Đang tiến hành" to "ongoing",
            "Hoàn thành" to "completed",
        ),
    )

class SortFilter :
    UriPartFilter(
        "Sắp xếp",
        arrayOf(
            "Phù hợp nhất" to "",
            "Mới nhất" to "latest",
            "Cũ nhất" to "oldest",
            "Xem nhiều nhất (Ngày)" to "viewed-day",
            "Xem nhiều nhất (Tuần)" to "viewed-week",
            "Xem nhiều nhất (Tháng)" to "viewed-month",
            "Xem nhiều nhất (Tất cả)" to "most-viewed",
        ),
    )

class GenreFilter(genres: List<Genre>) : Filter.Group<Genre>("Thể loại", genres)

class Genre(name: String, val slug: String) : Filter.TriState(name)

open class UriPartFilter(displayName: String, val vals: Array<Pair<String, String>>) : Filter.Select<String>(displayName, vals.map { it.first }.toTypedArray()) {
    fun toUriPart() = vals[state].second
}
