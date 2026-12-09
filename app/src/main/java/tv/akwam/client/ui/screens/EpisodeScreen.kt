package tv.akwam.client.ui.screens

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import tv.akwam.client.data.Card
import tv.akwam.client.data.DetailInfo
import tv.akwam.client.data.EpisodeInfo
import tv.akwam.client.data.Kind
import tv.akwam.client.data.Playback
import tv.akwam.client.data.WatchOption
import tv.akwam.client.ui.Host
import tv.akwam.client.ui.Scrim
import tv.akwam.client.ui.Screen
import tv.akwam.client.ui.Theme
import tv.akwam.client.ui.ThumbView
import tv.akwam.client.ui.Ui

/**
 * Episode details: artwork, description, the play action, quality servers,
 * previous/next episode of the series and related titles.
 */
class EpisodeScreen(
    host: Host,
    private val url: String,
    private val knownTitle: String?,
    private val seriesHint: String? = null
) : Screen(host) {

    private lateinit var page: Scaffold
    private lateinit var cover: ThumbView
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var actions: LinearLayout
    private lateinit var descriptionView: TextView
    private lateinit var qualityHolder: LinearLayout
    private lateinit var navRow: LinearLayout
    private lateinit var episodesHolder: LinearLayout
    private lateinit var relatedHolder: LinearLayout

    private var info: EpisodeInfo? = null
    private var series: DetailInfo? = null

    override fun build(): View {
        page = scaffold(topPaddingDp = 0)

        val header = FrameLayout(ctx).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
        cover = ThumbView(ctx).apply {
            aspect = 16f / 9f
            cornerRadius = 0f
            showPlayGlyph = false
        }
        header.addView(
            cover,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        header.addView(
            Scrim(ctx),
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.BOTTOM or Gravity.START
            setPadding(
                Theme.dp(ctx, Theme.SCREEN_HPAD), 0,
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 24)
            )
        }

        titleView = Ui.text(ctx, knownTitle.orEmpty(), 32f, Theme.TEXT, maxLines = 2).apply {
            typeface = Theme.bold
            setLineSpacing(0f, 1.05f)
            setShadowLayer(Theme.dpf(ctx, 8f), 0f, Theme.dpf(ctx, 2f), 0xCC000000.toInt())
        }
        bottom.addView(titleView)

        metaView = Ui.text(ctx, "", Theme.SMALL, Theme.TEXT_DIM, maxLines = 1)
        bottom.addView(
            metaView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Theme.dp(ctx, 8) }
        )

        actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
        }
        bottom.addView(
            actions,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Theme.dp(ctx, 18) }
        )

        header.addView(
            bottom,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
        page.column.addView(
            header,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Theme.dp(ctx, 380)
            )
        )

        qualityHolder = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        page.column.addView(
            qualityHolder,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val descriptionBlock = paragraphBlock("الوصف")
        descriptionView = descriptionBlock.getChildAt(1) as TextView
        page.column.addView(
            descriptionBlock,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        navRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 4),
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 12)
            )
            clipChildren = false
        }
        page.column.addView(
            navRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        episodesHolder = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        page.column.addView(
            episodesHolder,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        relatedHolder = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        page.column.addView(
            relatedHolder,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        return page.frame
    }

    override fun load() {
        loadInto(page.state, "جارٍ تحميل الحلقة…", {
            val ep = repo.episode(url)
            val seriesUrl = ep.seriesUrl ?: seriesHint
            val detail = if (seriesUrl != null && ep.seriesUrl != null) {
                runCatching { repo.detail(seriesUrl) }.getOrNull()
            } else null
            ep.copy(episodes = detail?.episodes ?: emptyList()) to detail
        }) { (ep, detail) -> render(ep, detail) }
    }

    private fun render(episode: EpisodeInfo, detail: DetailInfo?) {
        info = episode
        series = detail

        titleView.text = episode.title
        images.load(episode.cover, cover, true)

        metaView.text = listOfNotNull(
            episode.seriesTitle,
            episode.number?.let { "الحلقة $it" },
            detail?.year
        ).joinToString("  •  ")

        descriptionView.text = episode.description
            .ifBlank { detail?.synopsis.orEmpty() }
            .ifBlank { "لا يوجد وصف متاح لهذه الحلقة على الموقع." }

        // ------------------------------------------------------------- actions
        actions.removeAllViews()
        val resume = store.resumeOf(episode.url)
        val best = bestOption(episode.watchOptions)
        val play: TextView
        if (resume != null) {
            play = Ui.actionButton(ctx, "متابعة من ${Playback.clock(resume.positionMs)}", icon = "▶")
            play.setOnClickListener { playWith(best, episode, resume.positionMs) }
            actions.addView(play)
            (play.layoutParams as LinearLayout.LayoutParams).marginEnd = Theme.dp(ctx, 12)

            val restart = Ui.actionButton(ctx, "من البداية", accent = false)
            restart.setOnClickListener { playWith(best, episode, 0L) }
            actions.addView(restart)
            (restart.layoutParams as LinearLayout.LayoutParams).marginEnd = Theme.dp(ctx, 12)
        } else {
            play = Ui.actionButton(ctx, "شاهد الآن", icon = "▶")
            play.setOnClickListener { playWith(best, episode, -1L) }
            actions.addView(play)
            (play.layoutParams as LinearLayout.LayoutParams).marginEnd = Theme.dp(ctx, 12)
        }

        val seriesUrl = episode.seriesUrl ?: seriesHint
        if (!seriesUrl.isNullOrBlank()) {
            val seriesButton = Ui.actionButton(ctx, "صفحة المسلسل", accent = false)
            seriesButton.setOnClickListener { host.openDetail(seriesUrl) }
            actions.addView(seriesButton)
            (seriesButton.layoutParams as LinearLayout.LayoutParams).marginEnd = Theme.dp(ctx, 12)
        }

        val card = Card(
            url = episode.url,
            title = episode.title,
            image = episode.cover,
            kind = Kind.EPISODE,
            number = episode.number
        )
        val favourite = Ui.actionButton(
            ctx,
            if (store.isFavorite(episode.url)) "✓ في قائمتي" else "＋ قائمتي",
            accent = false
        )
        favourite.setOnClickListener {
            val added = store.toggleFavorite(card)
            favourite.text = if (added) "✓ في قائمتي" else "＋ قائمتي"
            host.toast(if (added) "أُضيف إلى المفضلة" else "أُزيل من المفضلة")
        }
        actions.addView(favourite)

        // ------------------------------------------------------ quality servers
        qualityHolder.removeAllViews()
        if (episode.watchOptions.isNotEmpty()) {
            qualityHolder.addView(serverBlock(episode))
        }

        // ------------------------------------------------------- previous/next
        navRow.removeAllViews()
        val previous = episode.previousInSeason
        val next = episode.nextInSeason

        val previousButton = navButton(
            label = if (previous?.number != null) "السابقة · ${previous.number}" else "السابقة",
            enabled = previous != null
        ) {
            previous?.let { host.openEpisode(it.url, seriesUrl, it.title) }
        }
        navRow.addView(previousButton)
        (previousButton.layoutParams as LinearLayout.LayoutParams).marginEnd = Theme.dp(ctx, 12)

        val nextButton = navButton(
            label = if (next?.number != null) "التالية · ${next.number}" else "التالية",
            enabled = next != null
        ) {
            next?.let { host.openEpisode(it.url, seriesUrl, it.title) }
        }
        navRow.addView(nextButton)

        // ------------------------------------------------------------ carousels
        episodesHolder.removeAllViews()
        if (episode.episodes.isNotEmpty()) {
            val carousel = newCarousel("حلقات المسلسل", portrait = false, cardWidthDp = 250)
            carousel.onCardClick = { item ->
                host.openEpisode(item.url, seriesUrl, item.title)
            }
            carousel.setCards(episode.episodes, images)
            episodesHolder.addView(
                carousel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        relatedHolder.removeAllViews()
        if (episode.related.isNotEmpty()) {
            val carousel = newCarousel("مشابهة", portrait = false, cardWidthDp = 250)
            carousel.setCards(episode.related, images)
            relatedHolder.addView(
                carousel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        store.recordHistory(card, seriesUrl)

        page.state.hide()
        focusInitial(play)
    }

    private fun playWith(option: WatchOption?, episode: EpisodeInfo, startMs: Long) {
        if (option != null) {
            host.playOption(
                episode.url, option.url, option.quality,
                episode.title, episode.seriesUrl, startMs
            )
        } else {
            host.play(episode.url, episode.title, episode.seriesUrl, startMs)
        }
    }

    private fun serverBlock(episode: EpisodeInfo): LinearLayout {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 12),
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 4)
            )
        }
        box.addView(
            Ui.text(ctx, "سيرفرات المشاهدة", Theme.H3, Theme.TEXT, maxLines = 1).apply {
                typeface = Theme.medium
            }
        )
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
        }
        episode.watchOptions.take(4).forEach { option ->
            val label = buildString {
                append(option.quality)
                option.size?.let { append("  ·  ").append(it) }
            }
            val chip = Ui.chip(ctx, label)
            chip.setOnClickListener {
                host.playOption(
                    episode.url, option.url, option.quality,
                    episode.title, episode.seriesUrl, -1L
                )
            }
            row.addView(
                chip,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = Theme.dp(ctx, 8) }
            )
        }
        box.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Theme.dp(ctx, 10) }
        )
        return box
    }

    private fun bestOption(options: List<WatchOption>): WatchOption? {
        if (options.isEmpty()) return null
        val preferred = prefs.preferredQuality
        if (preferred != "auto") {
            options.firstOrNull { it.quality.equals(preferred, true) }?.let { return it }
        }
        return options.first()
    }

    private fun navButton(label: String, enabled: Boolean, action: () -> Unit): TextView {
        val button = Ui.actionButton(ctx, label, accent = false)
        button.isEnabled = enabled
        button.isFocusable = enabled
        button.alpha = if (enabled) 1f else 0.35f
        button.setOnClickListener { if (enabled) action() }
        return button
    }

    private fun paragraphBlock(title: String): LinearLayout {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 18),
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 6)
            )
        }
        box.addView(
            Ui.text(ctx, title, Theme.H3, Theme.TEXT, maxLines = 1).apply {
                typeface = Theme.medium
            }
        )
        box.addView(
            Ui.text(ctx, "", Theme.BODY, Theme.TEXT_DIM, maxLines = 14),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Theme.dp(ctx, 8) }
        )
        return box
    }
}
