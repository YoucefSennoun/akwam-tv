package tv.akwam.client.ui.screens

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import tv.akwam.client.data.Card
import tv.akwam.client.data.DetailInfo
import tv.akwam.client.data.Kind
import tv.akwam.client.data.WatchOption
import tv.akwam.client.ui.Host
import tv.akwam.client.ui.Scrim
import tv.akwam.client.ui.Screen
import tv.akwam.client.ui.Theme
import tv.akwam.client.ui.ThumbView
import tv.akwam.client.ui.Ui

/**
 * Movie / series / show details. Shows the original artwork, the site's
 * synopsis, metadata and the exact watch servers the page offers.
 */
class DetailScreen(
    host: Host,
    private val url: String
) : Screen(host) {

    private lateinit var page: Scaffold
    private lateinit var cover: ThumbView
    private lateinit var titleView: TextView
    private lateinit var metaView: TextView
    private lateinit var storyView: TextView
    private lateinit var actions: LinearLayout
    private lateinit var qualityHolder: LinearLayout
    private lateinit var episodesHolder: LinearLayout

    private var info: DetailInfo? = null

    private val isMovie: Boolean get() = url.contains("/movie/")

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

        titleView = Ui.text(ctx, "", 34f, Theme.TEXT, maxLines = 2).apply {
            typeface = Theme.bold
            setLineSpacing(0f, 1.05f)
            setShadowLayer(Theme.dpf(ctx, 8f), 0f, Theme.dpf(ctx, 2f), 0xCC000000.toInt())
        }
        bottom.addView(titleView)

        metaView = Ui.text(ctx, "", Theme.SMALL, Theme.TEXT_DIM, maxLines = 2)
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
                Theme.dp(ctx, 400)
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

        val storyBlock = block("القصة")
        storyView = storyBlock.getChildAt(1) as TextView
        page.column.addView(
            storyBlock,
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

        return page.frame
    }

    override fun load() {
        loadInto(
            page.state,
            "جارٍ تحميل التفاصيل…",
            { repo.detail(url) }
        ) { render(it) }
    }

    private fun render(detail: DetailInfo) {
        info = detail
        titleView.text = detail.title
        images.load(detail.cover, cover, true)
        storyView.text = detail.synopsis.ifBlank { "لا يوجد وصف متاح لهذا العمل على الموقع." }

        val kindLabel = when (detail.kind) {
            Kind.MOVIE -> "فيلم"
            Kind.SERIES -> "مسلسل"
            Kind.SHOW -> "تلفزيون"
            else -> "محتوى"
        }
        metaView.text = listOfNotNull(
            kindLabel,
            detail.year,
            detail.rating?.let { "★ $it" },
            detail.duration,
            detail.country,
            detail.genres.take(3).joinToString(" · ").ifBlank { null }
        ).joinToString("  •  ")

        actions.removeAllViews()
        val primary = Ui.actionButton(ctx, "شاهد الآن", icon = "▶")
        primary.setOnClickListener {
            val option = bestOption(detail.watchOptions)
            when {
                option != null -> host.playOption(
                    detail.url, option.url, option.quality,
                    detail.title, null, -1L
                )
                detail.episodes.isNotEmpty() -> {
                    val first = detail.episodes.first()
                    host.openEpisode(first.url, detail.url, first.title)
                }
                else -> host.toast("لا يوجد رابط مشاهدة على هذه الصفحة")
            }
        }
        actions.addView(primary)
        (primary.layoutParams as LinearLayout.LayoutParams).marginEnd = Theme.dp(ctx, 12)

        val favourite = Ui.actionButton(
            ctx,
            if (store.isFavorite(url)) "✓ في قائمتي" else "＋ قائمتي",
            accent = false
        )
        favourite.setOnClickListener {
            val card = Card(
                url = url,
                title = detail.title,
                image = detail.cover,
                kind = detail.kind,
                year = detail.year,
                rating = detail.rating,
                genres = detail.genres
            )
            val added = store.toggleFavorite(card)
            favourite.text = if (added) "✓ في قائمتي" else "＋ قائمتي"
            host.toast(if (added) "أُضيف إلى المفضلة" else "أُزيل من المفضلة")
        }
        actions.addView(favourite)

        // -------------------------------------------------- watch servers
        qualityHolder.removeAllViews()
        if (detail.watchOptions.isNotEmpty() && detail.episodes.isEmpty()) {
            qualityHolder.addView(serverBlock(detail, detail.watchOptions))
        }

        // -------------------------------------------------------- episodes
        episodesHolder.removeAllViews()
        if (detail.episodes.isNotEmpty()) {
            val carousel = newCarousel("الحلقات", portrait = false, cardWidthDp = 250)
            carousel.onCardClick = { item ->
                host.openEpisode(item.url, detail.url, item.title)
            }
            carousel.setCards(detail.episodes, images)
            episodesHolder.addView(
                carousel,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        page.state.hide()
        focusInitial(primary)
    }

    private fun serverBlock(detail: DetailInfo, options: List<WatchOption>): LinearLayout {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 12),
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 6)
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
        options.take(4).forEach { option ->
            val label = buildString {
                append(option.quality)
                option.size?.let { append("  ·  ").append(it) }
            }
            val chip = Ui.chip(ctx, label)
            chip.setOnClickListener {
                host.playOption(detail.url, option.url, option.quality, detail.title, null, -1L)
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

    private fun block(title: String): LinearLayout {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 14),
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 10)
            )
        }
        box.addView(
            Ui.text(ctx, title, Theme.H3, Theme.TEXT, maxLines = 1).apply {
                typeface = Theme.medium
            }
        )
        box.addView(
            Ui.text(ctx, "", Theme.BODY, Theme.TEXT_DIM, maxLines = 12),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = Theme.dp(ctx, 8) }
        )
        return box
    }
}
