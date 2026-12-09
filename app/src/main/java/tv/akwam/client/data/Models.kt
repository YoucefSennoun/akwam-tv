package tv.akwam.client.data

/** Content kinds the website links to. */
enum class Kind { EPISODE, SERIES, MOVIE, SHOW, UNKNOWN }

/**
 * One card as it appears on akwam.ss.
 *
 * The URL is the primary key: the site links movies, series, shows and
 * episodes by numeric id + slug, and the same title can exist in several
 * languages ("مدبلج", "مترجم") so the numeric id alone is not enough.
 */
data class Card(
    val url: String,
    val title: String,
    val image: String?,
    val kind: Kind,
    val year: String? = null,
    val rating: String? = null,
    val quality: String? = null,
    val genres: List<String> = emptyList(),
    val number: Int? = null,
    val ribbon: String? = null,
    val subtitle: String? = null
) {
    val isPlayable: Boolean get() = kind == Kind.EPISODE || kind == Kind.MOVIE || kind == Kind.SHOW

    /** "2026 • دراما • 8.0" for the small line under a poster. */
    fun caption(): String = listOfNotNull(
        year,
        genres.take(2).joinToString(" · ").ifBlank { null },
        rating
    ).joinToString("  •  ")
}

/** One server/quality of a title, e.g. 720p (watch page URL). */
data class WatchOption(
    val quality: String,
    val label: String,
    val url: String,
    val size: String? = null
)

/** Movie, series or show detail page. */
data class DetailInfo(
    val url: String,
    val title: String,
    val synopsis: String,
    val cover: String?,
    val kind: Kind,
    val year: String? = null,
    val rating: String? = null,
    val quality: String? = null,
    val country: String? = null,
    val language: String? = null,
    val duration: String? = null,
    val genres: List<String> = emptyList(),
    val episodes: List<Card> = emptyList(),
    val watchOptions: List<WatchOption> = emptyList()
)

/** Episode page. */
data class EpisodeInfo(
    val url: String,
    val title: String,
    val seriesTitle: String?,
    val seriesUrl: String?,
    val description: String,
    val cover: String?,
    val watchOptions: List<WatchOption> = emptyList(),
    val episodes: List<Card> = emptyList(),
    val related: List<Card> = emptyList(),
    val number: Int? = null
) {
    /** Index of this episode inside the series page's published list. */
    val indexInSeason: Int
        get() = episodes.indexOfFirst { samePage(it.url, url) }

    /** The site lists newest first, so the previous (older) episode is index + 1. */
    val previousInSeason: Card?
        get() {
            val i = indexInSeason
            return if (i >= 0 && i + 1 < episodes.size) episodes[i + 1] else null
        }

    /** Index - 1 is the next (newer) episode. */
    val nextInSeason: Card?
        get() {
            val i = indexInSeason
            return if (i > 0) episodes[i - 1] else null
        }

    companion object {
        fun samePage(a: String, b: String): Boolean =
            a.trimEnd('/').equals(b.trimEnd('/'), ignoreCase = true)
    }
}

/** One page of an archive or search result. */
data class Catalogue(
    val cards: List<Card>,
    val page: Int,
    val hasNext: Boolean,
    val totalPages: Int? = null
)

/** The curated blocks of the home page. */
data class HomeFeed(
    val featured: List<Card> = emptyList(),
    val movies: List<Card> = emptyList(),
    val series: List<Card> = emptyList(),
    val shows: List<Card> = emptyList(),
    val recent: List<Card> = emptyList()
) {
    val isEmpty: Boolean
        get() = featured.isEmpty() && movies.isEmpty() && series.isEmpty() &&
            shows.isEmpty() && recent.isEmpty()
}

/** A source URL extracted from the site's own <video> element (native mode). */
data class VideoSource(val url: String, val quality: String, val label: String)
