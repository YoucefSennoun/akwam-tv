package tv.akwam.client.ui.screens

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import tv.akwam.client.data.BrowseType
import tv.akwam.client.data.Card
import tv.akwam.client.data.SectionFilter
import tv.akwam.client.ui.CardGrid
import tv.akwam.client.ui.Focus
import tv.akwam.client.ui.Host
import tv.akwam.client.ui.Screen
import tv.akwam.client.ui.Theme
import tv.akwam.client.ui.Ui

/**
 * Generic archive screen: الأفلام / المسلسلات / التلفزيون / أضيف حديثًا.
 * One page is loaded at a time to keep memory flat on a 1 GB device.
 */
class BrowseScreen(
    host: Host,
    private val type: BrowseType
) : Screen(host) {

    private lateinit var page: Scaffold
    private lateinit var grid: CardGrid
    private lateinit var subtitle: TextView
    private lateinit var pagerHolder: LinearLayout
    private lateinit var filtersHolder: LinearLayout

    private var currentPage = 1
    private var currentCards: List<Card> = emptyList()
    private var hasNext = false
    private var selectedSection: Int? = null

    override fun build(): View {
        page = scaffold(topPaddingDp = 100)

        val header = pageHeader(type.label, subtitleFor())
        subtitle = header.getChildAt(1) as TextView
        page.column.addView(
            header,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        filtersHolder = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                Theme.dp(ctx, Theme.SCREEN_HPAD), 0,
                Theme.dp(ctx, Theme.SCREEN_HPAD), Theme.dp(ctx, 14)
            )
        }
        if (repo.sections(type).isNotEmpty()) {
            val scroller = HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
            }
            scroller.addView(
                filtersHolder,
                android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            page.column.addView(
                scroller,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            rebuildFilters()
        }

        grid = newGrid(portrait = true, cardWidthDp = 156)
        page.column.addView(
            grid,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        pagerHolder = LinearLayout(ctx)
        page.column.addView(
            pagerHolder,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        return page.frame
    }

    private fun subtitleFor(): String = when (type) {
        BrowseType.MOVIES -> "أفلام أكوام — مرّر بالريموت لاستكشاف الصفحات"
        BrowseType.SERIES -> "مسلسلات أكوام — كل المواسم والحلقات"
        BrowseType.SHOWS -> "برامج وتلفزيون أكوام"
        BrowseType.RECENT -> "آخر ما أضيف إلى الموقع"
    }

    private fun rebuildFilters() {
        filtersHolder.removeAllViews()
        val sections: List<SectionFilter> = repo.sections(type)
        sections.forEach { filter ->
            val chip = filterChip(filter.label, filter.id == selectedSection) {
                if (selectedSection == filter.id) return@filterChip
                selectedSection = filter.id
                currentPage = 1
                rebuildFilters()
                load()
            }
            filtersHolder.addView(
                chip,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = Theme.dp(ctx, 8) }
            )
        }
    }

    /** A chip that keeps its "selected" look when focus moves away. */
    private fun filterChip(label: String, selected: Boolean, action: () -> Unit): TextView =
        Ui.chip(ctx, label).apply {
            fun paint(focused: Boolean) {
                background = when {
                    focused -> Theme.pill(ctx, Theme.ACCENT)
                    selected -> Theme.pill(ctx, Theme.ACCENT_SOFT, Theme.ACCENT)
                    else -> Theme.pill(ctx, Theme.SURFACE_2, Theme.STROKE)
                }
                setTextColor(if (focused) Color.BLACK else Theme.TEXT)
            }
            paint(false)
            setOnFocusChangeListener { _, focused -> paint(focused) }
            setOnClickListener { action() }
        }

    override fun load() {
        loadInto(
            page.state,
            "جارٍ تحميل ${type.label}…",
            { repo.catalogue(type, currentPage, selectedSection) }
        ) { catalogue ->
            if (catalogue.cards.isEmpty() && currentPage > 1) {
                currentPage--
                load()
                return@loadInto
            }
            currentCards = catalogue.cards
            hasNext = catalogue.hasNext
            render()
        }
    }

    private fun render() {
        grid.setCards(currentCards, images)
        subtitle.text = "الصفحة $currentPage" +
            (if (currentCards.isNotEmpty()) "  •  ${currentCards.size} عنصر" else "")

        pagerHolder.removeAllViews()
        pagerHolder.addView(
            pager(
                hasPrevious = currentPage > 1,
                hasNext = hasNext,
                onPrevious = {
                    currentPage--
                    load()
                },
                onNext = {
                    currentPage++
                    load()
                }
            )
        )

        if (currentCards.isEmpty()) {
            page.state.empty(
                "لا توجد عناصر في هذه الصفحة.\nعد إلى الصفحة السابقة.",
                "الصفحة السابقة"
            ) {
                currentPage = maxOf(1, currentPage - 1)
                load()
            }
            return
        }

        page.state.hide()
        grid.post { if (grid.isAttachedToWindow) Focus.focusIn(grid) }
    }
}
