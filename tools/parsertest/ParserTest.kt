package tv.akwam.client.data

import java.io.File
import tv.akwam.client.data.Kind

/** Desktop harness: exercises the scrapers against saved live fixtures. */
object ParserTest {
    private val dir = File(System.getenv("FIXTURES") ?: "/tmp/opencode/akwam-evidence")

    @JvmStatic
    fun main(args: Array<String>) {
        val home = Parsers.home(File(dir, "home_one.html").readText())
        println("HOME featured=${home.featured.size} movies=${home.movies.size} series=${home.series.size} shows=${home.shows.size} recent=${home.recent.size}")
        home.featured.take(3).forEach { println("  F ${it.kind} | ${it.title} | ${it.year} | ${it.rating} | ${it.image?.take(70)}") }
        home.recent.take(3).forEach { println("  R ${it.kind} | ${it.title} | #${it.number} | ${it.url}") }

        for (f in listOf("movies.html", "series.html", "shows.html", "recent.html", "search.html")) {
            val cat = Parsers.catalogue(File(dir, f).readText(), 1)
            println("CAT $f cards=${cat.cards.size} next=${cat.hasNext} total=${cat.totalPages}")
            cat.cards.take(2).forEach { println("  ${it.kind} | ${it.title} | ${it.year} | ${it.quality} | ${it.rating}") }
        }

        for ((f, u) in listOf(
            "movie.html" to "https://akwam.ss/movie/11792/wildwood",
            "series_detail.html" to "https://akwam.ss/series/6009/x",
            "show_detail.html" to "https://akwam.ss/shows/3151/x"
        )) {
            val d = Parsers.detail(File(dir, f).readText(), u)
            println("DETAIL $f ${d.kind} | ${d.title} | ${d.year} | ${d.rating} | ${d.quality} | ${d.country} | ${d.language} | ${d.duration} | genres=${d.genres}")
            println("  synopsis=${d.synopsis.length} episodes=${d.episodes.size} options=${d.watchOptions.map { it.quality to it.url.substringAfterLast('/') }}")
            d.episodes.take(2).forEach { println("   EP ${it.title} | #${it.number} | img=${it.image != null} | ${it.url}") }
        }

        val ep = Parsers.episode(File(dir, "episode.html").readText(), "https://akwam.ss/episode/106730/x/الحلقة-8")
        println("EPISODE ${ep.title} | series=${ep.seriesTitle} | ${ep.seriesUrl} | #${ep.number} | options=${ep.watchOptions.size} related=${ep.related.size} desc=${ep.description.length}")

        val watch = File(dir, "watch_movie.html").readText()
        println("SOURCES ${Parsers.videoSources(watch).map { it.quality to it.url.substringAfterLast('/') }}")
    }
}
