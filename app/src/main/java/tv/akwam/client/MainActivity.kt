package tv.akwam.client

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.Toast
import tv.akwam.client.data.BrowseType
import tv.akwam.client.data.Card
import tv.akwam.client.data.Kind
import tv.akwam.client.data.Prefs
import tv.akwam.client.data.Repo
import tv.akwam.client.data.Store
import tv.akwam.client.player.PlayerActivity
import tv.akwam.client.ui.Host
import tv.akwam.client.ui.ImageLoader
import tv.akwam.client.ui.Screen
import tv.akwam.client.ui.Theme
import tv.akwam.client.ui.TopBar
import tv.akwam.client.ui.screens.BrowseScreen
import tv.akwam.client.ui.screens.DetailScreen
import tv.akwam.client.ui.screens.EpisodeScreen
import tv.akwam.client.ui.screens.FavoritesScreen
import tv.akwam.client.ui.screens.HistoryScreen
import tv.akwam.client.ui.screens.HomeScreen
import tv.akwam.client.ui.screens.SearchScreen
import tv.akwam.client.ui.screens.SettingsScreen

/**
 * The single activity of the app. It hosts a persistent top bar and a small
 * stack of screens (no Fragments, no Navigation component: one activity with
 * plain views is the cheapest option on a 1 GB device and keeps D-pad focus
 * restoration predictable).
 */
class MainActivity : Activity(), Host {

    private lateinit var content: FrameLayout
    private lateinit var topBar: TopBar
    private val stack = ArrayList<Screen>()
    private var section: TopBar.Section = TopBar.Section.HOME

    private val app: App get() = application as App

    override val ctx: Context get() = this
    override val repo: Repo get() = app.repo
    override val store: Store get() = app.store
    override val prefs: Prefs get() = app.prefs
    override val images: ImageLoader get() = app.images

    // ------------------------------------------------------------------ setup
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.animationsEnabled = !prefs.reducedMotion
        images.quality = prefs.imageQuality
        Theme.immersive(this)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Theme.BG)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        content = FrameLayout(this)
        root.addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        topBar = TopBar(this).apply { onSection = { switchTo(it) } }
        val barHolder = FrameLayout(this).apply {
            setPadding(0, Theme.dp(this@MainActivity, 10), 0, 0)
            isFocusable = false
        }
        barHolder.addView(topBar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(
            barHolder,
            FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP)
        )

        setContentView(root)
        switchTo(TopBar.Section.HOME, force = true)
    }

    // --------------------------------------------------------------- sections
    private fun create(target: TopBar.Section): Screen = when (target) {
        TopBar.Section.HOME -> HomeScreen(this)
        TopBar.Section.MOVIES -> BrowseScreen(this, BrowseType.MOVIES)
        TopBar.Section.SERIES -> BrowseScreen(this, BrowseType.SERIES)
        TopBar.Section.SHOWS -> BrowseScreen(this, BrowseType.SHOWS)
        TopBar.Section.RECENT -> BrowseScreen(this, BrowseType.RECENT)
        TopBar.Section.SEARCH -> SearchScreen(this)
        TopBar.Section.FAVORITES -> FavoritesScreen(this)
        TopBar.Section.HISTORY -> HistoryScreen(this)
        TopBar.Section.SETTINGS -> SettingsScreen(this)
    }

    private fun switchTo(target: TopBar.Section, force: Boolean = false) {
        if (!force && target == section && stack.isNotEmpty()) {
            stack.last().restoreFocus()
            return
        }
        clearStack()
        section = target
        topBar.active = target
        push(create(target))
    }

    private fun clearStack() {
        content.removeAllViews()
        stack.forEach { it.destroy() }
        stack.clear()
    }

    private fun push(screen: Screen) {
        stack.lastOrNull()?.onHide()
        content.removeAllViews()
        content.addView(
            screen.view(),
            FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        )
        stack.add(screen)
        screen.ensureLoaded()
        screen.onShow()
        content.post {
            if (stack.lastOrNull() === screen) screen.restoreFocus()
        }
    }

    // ------------------------------------------------------------------- host
    override fun openCard(card: Card) {
        if (!isAkwamPage(card.url)) {
            toast("رابط غير معروف، تم تجاهله")
            return
        }
        when (card.kind) {
            Kind.MOVIE, Kind.SERIES, Kind.SHOW -> openDetail(card.url)
            Kind.EPISODE -> openEpisode(card.url, null, card.title)
            else -> toast("نوع المحتوى غير مدعوم")
        }
    }

    override fun openSeries(url: String) = openDetail(url)

    override fun openDetail(url: String) {
        if (!isAkwamPage(url)) {
            toast("رابط غير معروف، تم تجاهله")
            return
        }
        push(DetailScreen(this, url))
    }

    override fun openEpisode(url: String, seriesUrl: String?, title: String) {
        if (!isAkwamPage(url)) {
            toast("رابط غير معروف، تم تجاهله")
            return
        }
        push(EpisodeScreen(this, url, title, seriesUrl))
    }

    override fun openEpisodes(seriesUrl: String, title: String) {
        openDetail(seriesUrl)
    }

    override fun play(pageUrl: String, title: String, seriesUrl: String?, startMs: Long) {
        if (!isAkwamPage(pageUrl)) {
            toast("رابط غير معروف، تم تجاهله")
            return
        }
        recordOpened(pageUrl, title, seriesUrl)
        val resumeAt = if (startMs >= 0L) startMs else store.resumePosition(pageUrl)
        launchPlayer(
            pageUrl = pageUrl,
            watchUrl = null,
            quality = null,
            title = title,
            seriesUrl = seriesUrl,
            startMs = resumeAt
        )
    }

    override fun playOption(
        pageUrl: String,
        watchUrl: String,
        quality: String,
        title: String,
        seriesUrl: String?,
        startMs: Long
    ) {
        recordOpened(pageUrl, title, seriesUrl)
        val resumeAt = if (startMs >= 0L) startMs else store.resumePosition(pageUrl)
        launchPlayer(
            pageUrl = pageUrl,
            watchUrl = watchUrl,
            quality = quality,
            title = title,
            seriesUrl = seriesUrl,
            startMs = resumeAt
        )
    }

    private fun recordOpened(pageUrl: String, title: String, seriesUrl: String?) {
        val kind = when {
            pageUrl.contains("/episode/") -> Kind.EPISODE
            pageUrl.contains("/movie/") -> Kind.MOVIE
            pageUrl.contains("/shows/") -> Kind.SHOW
            else -> Kind.SERIES
        }
        store.recordHistory(Card(pageUrl, title, null, kind), seriesUrl)
    }

    private fun launchPlayer(
        pageUrl: String,
        watchUrl: String?,
        quality: String?,
        title: String,
        seriesUrl: String?,
        startMs: Long
    ) {
        val intent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_PAGE, pageUrl)
            putExtra(PlayerActivity.EXTRA_TITLE, title)
            putExtra(PlayerActivity.EXTRA_START_MS, startMs)
            putExtra(PlayerActivity.EXTRA_MODE, prefs.playerMode)
            if (watchUrl != null) putExtra(PlayerActivity.EXTRA_WATCH, watchUrl)
            if (quality != null) putExtra(PlayerActivity.EXTRA_QUALITY, quality)
            if (seriesUrl != null) putExtra(PlayerActivity.EXTRA_SERIES, seriesUrl)
        }
        startActivity(intent)
    }

    override fun section(section: TopBar.Section) {
        switchTo(section)
    }

    override fun goBack() {
        if (stack.size > 1) {
            val top = stack.removeAt(stack.size - 1)
            content.removeAllViews()
            top.destroy()
            val back = stack.last()
            content.addView(
                back.view(),
                FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
            )
            back.onShow()
            back.restoreFocus()
        } else {
            finish()
        }
    }

    override fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------ input
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MENU -> {
                    switchTo(TopBar.Section.SETTINGS)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val top = stack.lastOrNull()
        if (top != null && top.onBack()) return
        goBack()
    }

    // -------------------------------------------------------------- lifecycle
    override fun onResume() {
        super.onResume()
        Theme.hideSystemUi(this)
        stack.lastOrNull()?.let { screen ->
            screen.onShow()
            content.post { screen.restoreFocus() }
        }
    }

    override fun onDestroy() {
        clearStack()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ utils
    private fun isAkwamPage(url: String): Boolean {
        if (!url.startsWith("https://")) return false
        val host = runCatching { java.net.URL(url).host }.getOrNull() ?: return false
        return host.equals("akwam.ss", ignoreCase = true) ||
            host.equals("www.akwam.ss", ignoreCase = true)
    }
}
