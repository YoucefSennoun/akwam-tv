package tv.akwam.client.data

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import tv.akwam.client.util.Arabic
import tv.akwam.client.util.Arabic.clean
import tv.akwam.client.util.Arabic.stripBrand
import java.net.URL
import java.util.Locale

/**
 * HTML parsers for akwam.ss.
 *
 * These functions are deliberately free of `android.*` imports so they can be
 * exercised on a desktop JVM against saved fixtures (see tools/parsertest).
 *
 * The site is a classic server-rendered Laravel application. Every list is a
 * grid of `.entry-box` cards, and every detail page is `.page-film` with a
 * `.movie-cover` header, a "قصة" block, and a `.qualities` list of watch pages.
 */
object Parsers {

    const val BASE = "https://akwam.ss"

    private val YEAR = Regex("\\b(19|20)\\d{2}\\b")
    private val RATING = Regex("(\\d{1,2}(?:\\.\\d)?)\\s*/\\s*(\\d{1,2}(?:\\.\\d)?)")
    private val EPISODE_NUM = Regex("(?:الحلقة|حلقة)[\\s\\-_:]*([0-9]{1,4})", RegexOption.IGNORE_CASE)
    private val SIZE = Regex("(\\d+(?:\\.\\d+)?\\s*(?:GB|MB|gb|mb))")

    fun document(html: String, base: String = BASE + "/"): Document = Jsoup.parse(html, base)

    // ------------------------------------------------------------------- URL
    /** Absolute, percent-encoded URL. The site uses raw Arabic in href values. */
    fun absUrl(href: String, base: String = BASE + "/"): String? {
        val h = href.trim()
        if (h.isEmpty() || h.startsWith("javascript", true) || h.startsWith("#")) return null
        val absolute = try {
            if (h.startsWith("http://", true) || h.startsWith("https://", true)) h
            else URL(URL(base), h).toString()
        } catch (e: Exception) {
            if (h.startsWith("//")) "https:$h" else "$BASE/${h.trimStart('/')}"
        }
        return encodeUrl(absolute)
    }

    /** Encodes non-ASCII characters and spaces, keeping existing %XX escapes. */
    fun encodeUrl(url: String): String {
        val out = StringBuilder(url.length + 24)
        for (ch in url) {
            when {
                ch == ' ' -> out.append("%20")
                ch.code < 0x80 -> out.append(ch)
                else -> {
                    for (b in ch.toString().toByteArray(Charsets.UTF_8)) {
                        out.append('%')
                        out.append(String.format(Locale.US, "%02X", b.toInt() and 0xFF))
                    }
                }
            }
        }
        return out.toString()
    }

    fun kindOf(url: String): Kind = when {
        url.contains("/episode/") -> Kind.EPISODE
        url.contains("/movie/") -> Kind.MOVIE
        url.contains("/series/") -> Kind.SERIES
        url.contains("/shows/") -> Kind.SHOW
        else -> Kind.UNKNOWN
    }

    // ----------------------------------------------------------------- cards
    fun cards(scope: Element): List<Card> =
        scope.select(".entry-box").mapNotNull { card(it) }.distinctBy { it.url }

    fun card(box: Element): Card? {
        val anchor = box.selectFirst("a.box[href]")
            ?: box.selectFirst("h3 a[href]")
            ?: box.selectFirst("a[href*=/movie/], a[href*=/series/], a[href*=/shows/], a[href*=/episode/]")
            ?: return null
        val url = absUrl(anchor.attr("href")) ?: return null
        val kind = kindOf(url)
        if (kind == Kind.UNKNOWN) return null

        val title = (box.selectFirst("h3.entry-title")?.text()
            ?: box.selectFirst("h3")?.text()
            ?: anchor.attr("title"))
            .clean().stripBrand()
            .ifBlank { "بدون عنوان" }

        val image = bestImage(box.selectFirst("img"))

        val rating = box.selectFirst(".label.rating")?.text()?.clean()
            ?.takeIf { it.isNotEmpty() }
        val quality = box.selectFirst(".label.quality")?.text()?.clean()
            ?.takeIf { it.isNotEmpty() }

        val badges = box.select(".entry-body .badge, .badge").map { it.text().clean() }
            .filter { it.isNotEmpty() }
        val year = badges.firstOrNull { YEAR.matches(it) || it.matches(Regex("^(19|20)\\d{2}$")) }
        val genres = badges.filter { it != year && !it.contains("مسلسل", true) && it.length < 30 }
            .take(4)

        val seriesCount = box.selectFirst(".label.series")?.text()?.clean()
            ?.toIntOrNull()
        val ribbon = null

        return Card(
            url = url,
            title = title,
            image = image,
            kind = kind,
            year = year,
            rating = rating,
            quality = quality,
            genres = genres,
            number = if (kind == Kind.EPISODE) episodeNumber(title, url) else null,
            ribbon = ribbon,
            subtitle = seriesCount?.let { "$it حلقة" }
        )
    }

    /** All cards inside a widget whose header matches [headerText]. */
    private fun widgetCards(doc: Document, headerText: String): List<Card> {
        val header = doc.select("h2.header-title, .header-title").firstOrNull {
            it.text().clean().contains(headerText)
        } ?: return emptyList()
        val widget = header.parents().firstOrNull {
            it.hasClass("widget") || it.hasClass("widget-3")
        } ?: header.parent() ?: return emptyList()
        return cards(widget)
    }

    // ------------------------------------------------------------------ home
    fun home(html: String): HomeFeed {
        val doc = document(html, "$BASE/")
        val featured = widgetCards(doc, "المميزة")
        val movies = widgetCards(doc, "أفلام")
        val series = widgetCards(doc, "مسلسلات")
        val shows = widgetCards(doc, "تلفزيون")
        val recent = cards(doc)
            .filter { it.kind == Kind.EPISODE }
            .distinctBy { it.url }
            .take(24)
            .ifEmpty { cards(doc).filter { it.kind != Kind.SHOW }.distinctBy { it.url }.take(24) }

        if (featured.isEmpty() && movies.isEmpty() && series.isEmpty() && shows.isEmpty()) {
            // Markup drift fallback: every card on the page, split by kind.
            val all = cards(doc)
            return HomeFeed(
                featured = all.filter { it.image != null }.take(14),
                movies = all.filter { it.kind == Kind.MOVIE }.take(18),
                series = all.filter { it.kind == Kind.SERIES }.take(18),
                shows = all.filter { it.kind == Kind.SHOW }.take(18),
                recent = all.take(30)
            )
        }
        return HomeFeed(featured, movies, series, shows, recent)
    }

    // ------------------------------------------------------------- archives
    fun catalogue(html: String, page: Int = 1): Catalogue {
        val doc = document(html)
        val all = cards(doc)
        val pages = doc.select("a[href*=page=]").mapNotNull { pageNumberOf(it.attr("href")) }
        val total = pages.maxOrNull()
        val hasNext = (total != null && page < total) ||
            all.isNotEmpty() && doc.selectFirst("a[href*=\"page=${page + 1}\"]") != null
        return Catalogue(all, page, hasNext, total)
    }

    fun pageNumberOf(href: String): Int? =
        Regex("[?&]page=(\\d+)").find(href)?.groupValues?.get(1)?.toIntOrNull()

    fun search(html: String, query: String, page: Int = 1): Catalogue =
        catalogue(html, page)

    // --------------------------------------------------------------- details
    fun detail(html: String, url: String): DetailInfo {
        val doc = document(html, url)
        val coverBox = doc.selectFirst(".movie-cover") ?: doc.body()
        val title = doc.selectFirst("h1")?.text()?.clean()
            ?: doc.title().substringBefore("|").clean()
        val kind = kindOf(url)

        val cover = bestImage(coverBox.selectFirst("img"))
            ?: bestImage(doc.selectFirst(".entry-image img"))

        val synopsis = storyText(doc)

        val text = coverBox.text().clean()
        val rating = RATING.find(text)?.let { m ->
            val first = m.groupValues[1]
            val second = m.groupValues[2]
            // The site prints "10 / 8.0" (vote count / score).
            if (first == "10" && second != "10") second else second
        }
        val year = Regex("(19|20)\\d{2}")
            .find(lineValue(text, "السنة").orEmpty())?.value
            ?: YEAR.find(title)?.value
        val quality = lineValue(text, "جودة الفيلم")
            ?: lineValue(text, "الجودة")
        val country = lineValue(text, "انتاج")
        val language = lineValue(text, "اللغة")
        val duration = Regex("(\\d{1,4})\\s*دقيقة").find(text)?.value
        val genres = coverBox.select("a.badge-light[href*=category=], a[href*=category=]")
            .map { it.text().clean() }
            .filter { it.isNotEmpty() }
            .ifEmpty {
                coverBox.select(".badge-light, .badge-pill").map { it.text().clean() }
                    .filter {
                        it.isNotEmpty() && !it.contains("PG") && !it.contains("BOX") &&
                            !YEAR.matches(it)
                    }
            }
            .distinct()
            .take(5)

        val episodes = if (kind == Kind.SERIES) {
            parseEpisodeList(doc, url)
        } else emptyList()

        val options = watchOptions(doc, url)

        return DetailInfo(
            url = url,
            title = title,
            synopsis = synopsis,
            cover = cover,
            kind = kind,
            year = year,
            rating = rating,
            quality = quality,
            country = country,
            language = language,
            duration = duration,
            genres = genres,
            episodes = episodes,
            watchOptions = options
        )
    }

    private fun storyText(doc: Document): String {
        // Find the widget whose header contains "قصة", then take its body text.
        val header = doc.select("h2, .header-title").firstOrNull {
            it.text().clean().contains("قصة")
        }
        if (header != null) {
            val widget = header.parents().firstOrNull { it.hasClass("widget") } ?: header.parent()
            val body = widget?.selectFirst(".widget-body")
            val text = body?.text()?.clean().orEmpty()
            if (text.length > 30) return text
        }
        // Fallback: the largest paragraph-like block on the page.
        return doc.select("div.text-white.font-size-18, .story, .movie-cover .col-lg-9")
            .map { it.text().clean() }
            .filter { it.length > 40 }
            .maxByOrNull { it.length }
            .orEmpty()
    }

    private fun lineValue(text: String, label: String): String? {
        val i = text.indexOf(label)
        if (i < 0) return null
        val tail = text.substring(i + label.length).trimStart(' ', ':', '：', '-')
        val end = listOf("|", "اللغة", "الترجمة", "الجودة", "انتاج", "السنة", "مدة")
            .map { tail.indexOf(it) }
            .filter { it > 0 }
            .minOrNull() ?: tail.length
        return tail.substring(0, end).trim(' ', ':', '|', '-').ifBlank { null }
    }

    private fun parseEpisodeList(doc: Document, seriesUrl: String): List<Card> {
        val scope = doc.selectFirst("#series-episodes") ?: return emptyList()
        val result = LinkedHashMap<String, Card>()
        for (a in scope.select("h2 a[href*=/episode/], a[href*=/episode/]")) {
            val url = absUrl(a.attr("href"), seriesUrl) ?: continue
            val box = a.parents().firstOrNull {
                it.hasClass("bg-primary2") || it.hasClass("col-lg-4")
            } ?: a.parent()
            val heading = a.parents().firstOrNull { it.selectFirst("h2") != null }
            val title = (heading?.selectFirst("h2")?.text() ?: a.text()).clean()
            val img = bestImage(box.selectFirst("img"))
            val existing = result[url]
            if (existing != null) {
                if (existing.image == null && img != null) result[url] = existing.copy(image = img)
                continue
            }
            result[url] = Card(
                url = url,
                title = title,
                image = img,
                kind = Kind.EPISODE,
                number = episodeNumber(title, url),
                year = YEAR.find(title)?.value
            )
        }
        return result.values.toList()
    }

    // --------------------------------------------------------------- episode
    fun episode(html: String, url: String): EpisodeInfo {
        val doc = document(html, url)
        val title = doc.selectFirst("h1")?.text()?.clean()
            ?: doc.title().substringBefore("|").clean()
        val cover = bestImage(doc.selectFirst(".movie-cover img"))
            ?: bestImage(doc.selectFirst(".entry-image img"))
        val seriesAnchor = doc.select("a[href*=/series/], a[href*=/shows/]").firstOrNull {
            it.text().clean().isNotEmpty()
        }
        val seriesUrl = seriesAnchor?.let { absUrl(it.attr("href"), url) }
        val seriesTitle = seriesAnchor?.text()?.clean()

        val description = storyText(doc)
        val related = widgetCards(doc, "شاهد المزيد")
            .filter { it.kind == Kind.SERIES || it.kind == Kind.MOVIE || it.kind == Kind.SHOW }
            .take(14)

        return EpisodeInfo(
            url = url,
            title = title,
            seriesTitle = seriesTitle?.ifBlank { null },
            seriesUrl = seriesUrl,
            description = description,
            cover = cover,
            watchOptions = watchOptions(doc, url),
            episodes = emptyList(),
            related = related,
            number = episodeNumber(title, url)
        )
    }

    // ------------------------------------------------------------ watch pages
    /**
     * The `.qualities` blocks each contain a watch link; `data-quality` is
     * 4 = 720p, 3 = 480p, 2 = 360p. The label is also printed in the page.
     */
    fun watchOptions(doc: Document, pageUrl: String): List<WatchOption> {
        val result = LinkedHashMap<String, WatchOption>()
        for (row in doc.select(".qualities [data-quality]")) {
            val a = row.selectFirst("a[href*=/watch/]") ?: continue
            val url = absUrl(a.attr("href"), pageUrl) ?: continue
            if (result.containsKey(url)) continue
            val rank = row.attr("data-quality").toIntOrNull() ?: 0
            val quality = when (rank) {
                4 -> "720p"
                3 -> "480p"
                2 -> "360p"
                1 -> "240p"
                else -> "auto"
            }
            val text = row.text().clean()
            val size = SIZE.find(text)?.value
            result[url] = WatchOption(quality, quality, url, size)
        }
        if (result.isEmpty()) {
            for (a in doc.select("a[href*=/watch/]")) {
                val url = absUrl(a.attr("href"), pageUrl) ?: continue
                if (result.containsKey(url)) continue
                result[url] = WatchOption("auto", "تشغيل", url, null)
            }
        }
        return result.values.toList()
    }

    fun watchOptions(html: String, pageUrl: String): List<WatchOption> =
        watchOptions(document(html, pageUrl), pageUrl)

    /**
     * Sources from the site's own `<video>` element. Used only by the optional
     * native player: the WebView player never reads them.
     */
    fun videoSources(html: String): List<VideoSource> {
        val doc = document(html)
        val out = LinkedHashMap<String, VideoSource>()
        for (source in doc.select("video source[src]")) {
            val src = absUrl(source.attr("src")) ?: continue
            val label = source.attr("size").takeIf { it.isNotBlank() }?.let { "${it}p" }
                ?: source.attr("label").takeIf { it.isNotBlank() }
                ?: "auto"
            out[src] = VideoSource(src, qualityRank(label), label)
        }
        doc.selectFirst("video[src]")?.let { video ->
            val src = absUrl(video.attr("src")) ?: return@let
            if (!out.containsKey(src)) out[src] = VideoSource(src, "auto", "auto")
        }
        return out.values.sortedByDescending { qualityNumber(it.quality) }
    }

    fun watchSources(html: String) = videoSources(html)

    private fun qualityRank(label: String): String = when {
        label.startsWith("1080") -> "1080p"
        label.startsWith("720") -> "720p"
        label.startsWith("480") -> "480p"
        label.startsWith("360") -> "360p"
        else -> "auto"
    }

    private fun qualityNumber(label: String): Int = when {
        label.startsWith("1080") -> 1080
        label.startsWith("720") -> 720
        label.startsWith("480") -> 480
        label.startsWith("360") -> 360
        else -> 0
    }

    // ----------------------------------------------------------------- utils
    fun bestImage(img: Element?): String? {
        if (img == null) return null
        val lazy = img.attr("data-src")
        if (lazy.isNotBlank() && !lazy.startsWith("data:")) return absUrl(lazy)
        for (attr in listOf("data-lazy-src", "data-original")) {
            val v = img.attr(attr)
            if (v.isNotBlank() && !v.startsWith("data:")) return absUrl(v)
        }
        val src = img.attr("src")
        return if (src.isNotBlank() && !src.startsWith("data:") && !src.contains("placeholder")) {
            absUrl(src)
        } else null
    }

    fun episodeNumber(title: String, url: String): Int? {
        EPISODE_NUM.find(title)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        Regex("(?:الحلقة|حلقة)[-_ ]*([0-9]{1,4})", RegexOption.IGNORE_CASE)
            .find(decode(url))?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        return null
    }

    private fun decode(value: String): String = try {
        java.net.URLDecoder.decode(value, "UTF-8")
    } catch (e: Exception) {
        value
    }

    fun cleanTitle(value: String): String = value.clean().stripBrand()
}
