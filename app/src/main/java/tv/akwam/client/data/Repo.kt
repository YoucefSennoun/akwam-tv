package tv.akwam.client.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URLEncoder

/** Which archive a browse screen is showing. */
enum class BrowseType(val path: String, val label: String) {
    MOVIES("/movies", "الأفلام"),
    SERIES("/series", "المسلسلات"),
    SHOWS("/shows", "التلفزيون"),
    RECENT("/recent", "أضيف حديثًا")
}

/** One section filter on an archive page, e.g. "أفلام عربية". */
data class SectionFilter(val id: Int?, val label: String)

/**
 * Single source of truth for content. Every screen talks to this object; it
 * holds a small TTL cache so moving between screens never refetches the same
 * page, which matters on a 1 GB device with a slow Wi-Fi link.
 */
class Repo(val store: Store) {

    private data class Entry<T>(val value: T, val at: Long)

    private class Lru<K, V>(private val capacity: Int) :
        LinkedHashMap<K, V>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
            size > capacity
    }

    private val htmlCache = Lru<String, Entry<String>>(14)
    private val homeCache = Lru<String, Entry<HomeFeed>>(2)
    private val catalogueCache = Lru<String, Entry<Catalogue>>(10)
    private val detailCache = Lru<String, Entry<DetailInfo>>(12)
    private val episodeCache = Lru<String, Entry<EpisodeInfo>>(12)

    private val feedTtl = 3 * 60_000L
    private val detailTtl = 10 * 60_000L
    private val htmlTtl = 10 * 60_000L

    // ------------------------------------------------------------------ home
    suspend fun home(force: Boolean = false): HomeFeed = withContext(Dispatchers.IO) {
        val key = "home"
        val cached = synchronized(homeCache) { homeCache[key] }
        if (!force && cached != null && fresh(cached, feedTtl)) return@withContext cached.value
        val feed = Parsers.home(html("$BASE/one", force))
        synchronized(homeCache) { homeCache[key] = Entry(feed, now()) }
        feed
    }

    // -------------------------------------------------------------- archives
    suspend fun catalogue(
        type: BrowseType,
        page: Int = 1,
        section: Int? = null,
        force: Boolean = false
    ): Catalogue = withContext(Dispatchers.IO) {
        val url = buildUrl(type, page, section)
        val key = "cat:${type.name}:$page:${section ?: 0}"
        val cached = synchronized(catalogueCache) { catalogueCache[key] }
        if (!force && cached != null && fresh(cached, feedTtl)) return@withContext cached.value
        val result = Parsers.catalogue(html(url, force), page)
        synchronized(catalogueCache) { catalogueCache[key] = Entry(result, now()) }
        result
    }

    fun buildUrl(type: BrowseType, page: Int, section: Int?): String {
        val sb = StringBuilder(BASE).append(type.path)
        val sep = "?"
        sb.append(sep).append("page=").append(page)
        if (section != null && section > 0) sb.append("&section=").append(section)
        return sb.toString()
    }

    /** Section chips shown above a catalogue. */
    fun sections(type: BrowseType): List<SectionFilter> = when (type) {
        BrowseType.MOVIES -> listOf(
            SectionFilter(null, "الكل"),
            SectionFilter(29, "عربي"),
            SectionFilter(30, "أجنبي"),
            SectionFilter(31, "هندي"),
            SectionFilter(32, "تركي"),
            SectionFilter(33, "آسيوي")
        )
        BrowseType.SERIES -> listOf(
            SectionFilter(null, "الكل"),
            SectionFilter(29, "عربي"),
            SectionFilter(30, "أجنبي"),
            SectionFilter(31, "هندي"),
            SectionFilter(32, "تركي"),
            SectionFilter(33, "آسيوي")
        )
        BrowseType.SHOWS -> listOf(
            SectionFilter(null, "الكل"),
            SectionFilter(42, "برامج"),
            SectionFilter(46, "وثائقية"),
            SectionFilter(45, "مسرحيات"),
            SectionFilter(43, "مصارعة")
        )
        BrowseType.RECENT -> emptyList()
    }

    suspend fun search(query: String, page: Int = 1, force: Boolean = false): Catalogue =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty()) return@withContext Catalogue(emptyList(), page, false)
            val key = "q:$q:$page"
            val cached = synchronized(catalogueCache) { catalogueCache[key] }
            if (!force && cached != null && fresh(cached, feedTtl)) return@withContext cached.value
            val encoded = URLEncoder.encode(q, "UTF-8").replace("+", "%20")
            val url = if (page <= 1) "$BASE/search?q=$encoded"
            else "$BASE/search?q=$encoded&page=$page"
            val result = Parsers.search(html(url, force), q, page)
            synchronized(catalogueCache) { catalogueCache[key] = Entry(result, now()) }
            result
        }

    // --------------------------------------------------------------- details
    suspend fun detail(url: String, force: Boolean = false): DetailInfo =
        withContext(Dispatchers.IO) {
            val cached = synchronized(detailCache) { detailCache[url] }
            if (!force && cached != null && fresh(cached, detailTtl)) return@withContext cached.value
            val info = Parsers.detail(html(url, force), url)
            synchronized(detailCache) { detailCache[url] = Entry(info, now()) }
            info
        }

    suspend fun episode(url: String, force: Boolean = false): EpisodeInfo =
        withContext(Dispatchers.IO) {
            val cached = synchronized(episodeCache) { episodeCache[url] }
            if (!force && cached != null && fresh(cached, detailTtl)) return@withContext cached.value
            val info = Parsers.episode(html(url, force), url)
            synchronized(episodeCache) { episodeCache[url] = Entry(info, now()) }
            info
        }

    // ----------------------------------------------------------- watch pages
    /** Fetches the site's own watch page (used by the player modes). */
    suspend fun watchHtml(watchUrl: String, force: Boolean = false): String =
        withContext(Dispatchers.IO) { html(watchUrl, force) }

    suspend fun videoSources(watchUrl: String): List<VideoSource> =
        withContext(Dispatchers.IO) { Parsers.videoSources(html(watchUrl, false)) }

    // ------------------------------------------------------------------ utils
    private suspend fun html(url: String, force: Boolean): String {
        val cached = synchronized(htmlCache) { htmlCache[url] }
        if (!force && cached != null && fresh(cached, htmlTtl)) return cached.value
        return try {
            val body = Http.get(url)
            if (Http.isChallenge(body)) {
                throw IOException("Cloudflare")
            }
            synchronized(htmlCache) { htmlCache[url] = Entry(body, now()) }
            body
        } catch (e: IOException) {
            if (cached != null) {
                Diag.count("repo.stale")
                Diag.log("repo", "using stale copy of ${Diag.safeUrl(url)}")
                cached.value
            } else {
                throw e
            }
        }
    }

    private fun fresh(entry: Entry<*>, ttl: Long): Boolean =
        now() - entry.at < ttl

    fun invalidateAll() {
        synchronized(htmlCache) { htmlCache.clear() }
        synchronized(homeCache) { homeCache.clear() }
        synchronized(catalogueCache) { catalogueCache.clear() }
        synchronized(detailCache) { detailCache.clear() }
        synchronized(episodeCache) { episodeCache.clear() }
    }

    fun trim(evictAll: Boolean) {
        if (evictAll) {
            invalidateAll()
            Diag.count("repo.trim.full")
            return
        }
        trimTo(htmlCache, 6)
        trimTo(homeCache, 1)
        trimTo(catalogueCache, 4)
        trimTo(detailCache, 4)
        trimTo(episodeCache, 4)
        Diag.count("repo.trim.partial")
    }

    private fun <K, V> trimTo(map: LinkedHashMap<K, V>, keep: Int) {
        synchronized(map) {
            val iterator = map.keys.iterator()
            while (map.size > keep && iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
    }

    fun hostOf(url: String): String? = try {
        java.net.URL(url).host?.lowercase()
    } catch (e: Exception) {
        null
    }

    private fun now() = System.currentTimeMillis()

    companion object {
        const val BASE = Parsers.BASE
    }
}
