package tv.akwam.client.ui.screens

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import tv.akwam.client.data.Card
import tv.akwam.client.data.HomeFeed
import tv.akwam.client.ui.Carousel
import tv.akwam.client.ui.Hero
import tv.akwam.client.ui.Host
import tv.akwam.client.ui.Screen
import tv.akwam.client.ui.StateView
import tv.akwam.client.ui.Theme
import tv.akwam.client.ui.Ui

/**
 * Home: a billboard followed by rows of real content from akwam.ss. Rows are
 * the site's own curated blocks (المميزة / أفلام / مسلسلات / تلفزيون) plus the
 * user's local history and favourites.
 */
class HomeScreen(host: Host) : Screen(host) {

    private lateinit var column: LinearLayout
    private lateinit var state: StateView
    private var cached: HomeFeed? = null
    private var lastLocalSignature: String = ""

    override fun onShow() {
        val feed = cached ?: return
        if (localSignature() == lastLocalSignature) return
        render(feed, keepFocus = true)
    }

    private fun localSignature(): String =
        store.continueWatching(14).joinToString("|") { "${it.card.url}@${it.positionMs}/${it.durationMs}" } +
            "#" + store.favorites().joinToString(",") { it.url }

    override fun build(): View {
        val frame = FrameLayout(ctx).apply { setBackgroundColor(Theme.BG) }
        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            isFillViewport = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(0, 0, 0, Theme.dp(ctx, 48))
        }
        scroll.addView(
            column,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        frame.addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        state = StateView(ctx)
        frame.addView(
            state,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        return frame
    }

    override fun load() {
        loadInto(state, "جارٍ تحميل أكوام…", { repo.home() }) { feed -> render(feed) }
    }

    private fun render(feed: HomeFeed, keepFocus: Boolean = false) {
        cached = feed
        lastLocalSignature = localSignature()
        column.removeAllViews()

        if (feed.isEmpty) {
            state.empty(
                "لم نجد محتوى على الصفحة الرئيسية الآن.\nقد يكون الموقع مشغولًا، أعد المحاولة بعد قليل.",
                "إعادة المحاولة"
            ) { load() }
            return
        }

        val heroCard = feed.featured.firstOrNull { it.image != null }
            ?: feed.recent.firstOrNull { it.image != null }
            ?: feed.movies.firstOrNull { it.image != null }
            ?: feed.series.firstOrNull { it.image != null }

        if (heroCard != null) {
            val billboard = Hero(ctx)
            billboard.bind(
                heroCard,
                images,
                { card -> host.openCard(card) },
                { card -> host.openCard(card) }
            )
            column.addView(
                billboard,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    Theme.dp(ctx, 420)
                )
            )
        }

        val resume = store.continueWatching(14)
        if (resume.isNotEmpty()) {
            val entries = resume.associateBy { it.card.url }
            addRow(
                "متابعة المشاهدة",
                resume.map { it.card },
                onOpen = { card -> host.play(card.url, card.title, entries[card.url]?.seriesUrl) }
            ) { card -> entries[card.url]?.progress ?: 0f }
        }

        if (feed.recent.isNotEmpty()) addRow("أضيف حديثًا", feed.recent.take(24))
        if (feed.movies.isNotEmpty()) addRow("أفلام", feed.movies)
        if (feed.series.isNotEmpty()) addRow("مسلسلات", feed.series)
        if (feed.shows.isNotEmpty()) addRow("تلفزيون", feed.shows)

        val favourites = store.favorites().take(20)
        if (favourites.isNotEmpty()) addRow("قائمتك", favourites)

        column.addView(
            Ui.text(
                ctx,
                "المحتوى من موقع أكوام — akwam.ss",
                Theme.TINY,
                Theme.TEXT_FAINT
            ).apply {
                gravity = android.view.Gravity.CENTER
                setPadding(
                    Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 26),
                    Theme.dp(ctx, Theme.SCREEN_HPAD), 0
                )
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        state.hide()
        if (keepFocus) {
            root.post { restoreFocus() }
        } else {
            root.post { restoreFocus() }
        }
    }

    private fun addRow(
        title: String,
        cards: List<Card>,
        onOpen: ((Card) -> Unit)? = null,
        progress: (Card) -> Float = { 0f }
    ) {
        if (cards.isEmpty()) return
        val carousel: Carousel = newCarousel(title, portrait = true, cardWidthDp = 156)
        if (onOpen != null) carousel.onCardClick = onOpen
        carousel.setCards(cards, images, progress)
        column.addView(
            carousel,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        column.addView(
            View(ctx),
            LinearLayout.LayoutParams(1, Theme.dp(ctx, 8))
        )
    }
}
